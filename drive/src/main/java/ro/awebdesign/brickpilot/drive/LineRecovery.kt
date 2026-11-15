package ro.awebdesign.brickpilot.drive

import kotlin.math.abs
import kotlin.random.Random

/**
 * O comandă de mers ținută o vreme. Ce înseamnă a și b depinde de mașină:
 * șenilată / tipul 1 = viteza șenilei (roții) stângi și a celei drepte,
 * tipul 2 = unghiul roților (-1..1) și viteza de tracțiune.
 */
data class Move(val a: Float, val b: Float) {
    val isStop get() = a == 0f && b == 0f

    companion object {
        val STOP = Move(0f, 0f)
    }
}

/**
 * Revenirea pe linie după ce a fost pierdută, aceeași pentru toate mașinile.
 *
 * Cât timp vede linia, robotul își notează pașii. Un pas e o manevră (înainte, înapoi, arc sau rotire
 * spre o parte; la tipul 2: roțile stânga / drept / dreapta, înainte sau înapoi) cu tot ce s-a trimis la
 * motoare cât a durat ea, inclusiv pauzele dintre impulsurile șenilatei. Corecturile mici din aceeași
 * manevră nu fac pași noi. Când pierde linia:
 * 1. PAUSE: se oprește scurt; poate a fost doar un cadru rău;
 * 2. RETRACE: reface ultimii pași de la cel mai nou la cel mai vechi, fiecare inversat (vezi [Kind]),
 *    exact cum au fost: aceleași impulsuri, aceleași pauze, aceleași durate. Comprimate într-o mișcare
 *    continuă, șenilele s-ar roti mult mai mult decât la dus. Pașii refăcuți se consumă; dacă linia
 *    reapare și se pierde din nou, continuă cu ce a rămas;
 * 3. SEARCH: dacă pașii s-au terminat și tot nu o vede, se rotește în impulsuri scurte spre partea unde a
 *    fost linia, apoi spre cealaltă, apoi înapoi; apoi mișcări scurte la întâmplare. După fiecare impuls
 *    stă LOOK_MS, ca să se uite camera;
 * 4. LOST: după SEARCH_MS se oprește de tot.
 * Linia trebuie văzută FOUND_FRAMES cadre la rând ca revenirea să se încheie: un cadru fals nu o întrerupe.
 */
class LineRecovery(
    private val kind: Kind,
    private val maxSteps: Int = MAX_STEPS,
    private val random: Random = Random.Default
) {

    enum class Kind {
        /** Șenilată și tipul 1: ambele valori își schimbă semnul (înainte-dreapta devine înapoi-stânga). */
        TRACKS,

        /** Tipul 2: același unghi al roților, viteza inversată; arcul e refăcut cu spatele. */
        STEERING
    }

    enum class Phase { FOLLOW, PAUSE, RETRACE, SEARCH, LOST }

    /** Mișcările de căutare, în unitățile mașinii. side: +1 dreapta, -1 stânga. */
    interface SearchMoves {
        fun turn(side: Int): Move
        fun forward(): Move
        fun back(): Move
    }

    private class Segment(val move: Move, var durationMs: Long)

    private class Step(val maneuver: Int) {
        val segments = ArrayDeque<Segment>()
        // Doar timpul în mișcare: pauzele dintre impulsuri nu micșorează ce se reface
        val movingMs get() = segments.sumOf { if (it.move.isStop) 0L else it.durationMs }
    }

    /** Bucata în desfășurare: aceeași manevră (sau pauză), cu comanda medie ponderată cu timpul. */
    private class OpenSegment(val maneuver: Int, var lastMove: Move, var lastMs: Long) {
        var sumA = 0.0
        var sumB = 0.0
        var totalMs = 0L

        fun advance(nowMs: Long) {
            val dt = (nowMs - lastMs).coerceIn(0L, MAX_FRAME_GAP_MS)
            sumA += lastMove.a * dt
            sumB += lastMove.b * dt
            totalMs += dt
            lastMs = nowMs
        }

        fun average() = if (totalMs == 0L) lastMove else Move((sumA / totalMs).toFloat(), (sumB / totalMs).toFloat())
    }

    private val steps = ArrayDeque<Step>()
    // Aparține mereu pasului cel mai nou
    private var open: OpenSegment? = null

    @Volatile var phase = Phase.FOLLOW
        private set

    private var phaseSinceMs = 0L
    private var segmentStartMs = 0L
    private var foundFrames = 0
    private val plan = ArrayDeque<Segment>()

    /** Câți pași poate reface acum. */
    val stepCount get() = steps.size

    /** Prima comandă (fără pauze) a fiecărui pas ținut minte, de la cel mai vechi la cel mai nou. */
    val remembered: List<Move> get() = steps.mapNotNull { s -> s.segments.firstOrNull { !it.move.isStop }?.move }

    @Synchronized
    fun reset() {
        steps.clear()
        plan.clear()
        open = null
        phase = Phase.FOLLOW
        foundFrames = 0
    }

    /** Comanda trimisă la motoare cât timp robotul urmărește linia. */
    @Synchronized
    fun record(nowMs: Long, move: Move) {
        if (phase != Phase.FOLLOW) return
        val maneuver = maneuverOf(move)
        val current = open
        if (current != null) {
            current.advance(nowMs)
            if (current.maneuver == maneuver) {
                current.lastMove = move
                return
            }
            closeOpen(nowMs)
        }
        if (maneuver == NONE) {
            // O pauză face parte din pasul de dinainte (impulsurile șenilatei); înainte de primul pas, nimic
            if (steps.isNotEmpty()) open = OpenSegment(NONE, Move.STOP, nowMs)
            return
        }
        if (steps.lastOrNull()?.maneuver != maneuver) {
            steps.addLast(Step(maneuver))
            while (steps.size > maxSteps) steps.removeFirst()
        }
        open = OpenSegment(maneuver, move, nowMs)
    }

    /**
     * null = linia se vede, urmărirea normală continuă. Altfel, comanda de trimis la motoare.
     * searchSide: partea unde a fost linia ultima dată (+1 dreapta, -1 stânga, 0 necunoscut).
     */
    @Synchronized
    fun next(lineFound: Boolean, nowMs: Long, search: SearchMoves, searchSide: Int = 0): Move? {
        if (lineFound) {
            if (phase == Phase.FOLLOW) return null
            if (++foundFrames >= FOUND_FRAMES) {
                // Partea din bucata curentă deja refăcută nu mai trebuie refăcută data viitoare
                if (phase == Phase.RETRACE) consumeCurrent(nowMs)
                phase = Phase.FOLLOW
                plan.clear()
                return null
            }
            // Linia abia a reapărut: stăm pe loc un cadru, să vedem dacă e adevărată
            return Move.STOP
        }
        foundFrames = 0
        when (phase) {
            Phase.FOLLOW -> {
                closeOpen(nowMs)
                dropTrailingPause()
                enter(Phase.PAUSE, nowMs)
                return Move.STOP
            }
            Phase.PAUSE -> {
                if (nowMs - phaseSinceMs < PAUSE_MS) return Move.STOP
                if (steps.isNotEmpty()) {
                    enter(Phase.RETRACE, nowMs)
                    segmentStartMs = nowMs
                } else {
                    startSearch(nowMs, search, searchSide)
                }
            }
            else -> Unit
        }
        if (phase == Phase.RETRACE) {
            while (steps.isNotEmpty()) {
                val step = steps.last()
                val seg = step.segments.lastOrNull()
                if (seg == null) {
                    steps.removeLast()
                    continue
                }
                if (nowMs - segmentStartMs < seg.durationMs) return reverse(seg.move)
                step.segments.removeLast()
                segmentStartMs += seg.durationMs
            }
            startSearch(nowMs, search, searchSide)
        }
        if (phase == Phase.SEARCH) {
            if (nowMs - phaseSinceMs >= SEARCH_MS) {
                enter(Phase.LOST, nowMs)
                return Move.STOP
            }
            while (true) {
                if (plan.isEmpty()) addRandomMove(search)
                val seg = plan.first()
                if (nowMs - segmentStartMs < seg.durationMs) return seg.move
                plan.removeFirst()
                segmentStartMs += seg.durationMs
            }
        }
        return Move.STOP
    }

    private fun enter(p: Phase, nowMs: Long) {
        phase = p
        phaseSinceMs = nowMs
    }

    private fun closeOpen(nowMs: Long) {
        val s = open ?: return
        open = null
        s.advance(nowMs)
        val step = steps.lastOrNull() ?: return
        if (s.totalMs <= 0) return
        step.segments.addLast(Segment(if (s.maneuver == NONE) Move.STOP else s.average(), s.totalMs))
        // Un pas foarte lung (merge drept de mult) se reface doar pe ultima lui parte
        var extra = step.movingMs - MAX_STEP_MS
        while (extra > 0 && step.segments.isNotEmpty()) {
            val first = step.segments.first()
            when {
                first.move.isStop -> step.segments.removeFirst()
                first.durationMs <= extra -> {
                    extra -= first.durationMs
                    step.segments.removeFirst()
                }
                else -> {
                    first.durationMs -= extra
                    extra = 0
                }
            }
        }
    }

    /** Pauza de la sfârșit (era între impulsuri când a pierdut linia) nu are rost refăcută. */
    private fun dropTrailingPause() {
        val step = steps.lastOrNull() ?: return
        while (step.segments.lastOrNull()?.move?.isStop == true) step.segments.removeLast()
        if (step.segments.isEmpty()) steps.removeLast()
    }

    private fun consumeCurrent(nowMs: Long) {
        val step = steps.lastOrNull() ?: return
        val seg = step.segments.lastOrNull() ?: return
        seg.durationMs -= nowMs - segmentStartMs
        if (seg.durationMs <= MIN_SEGMENT_MS) step.segments.removeLast()
        if (step.segments.none { !it.move.isStop }) steps.removeLast()
    }

    private fun reverse(m: Move) = when (kind) {
        Kind.TRACKS -> Move(-m.a, -m.b)
        Kind.STEERING -> Move(m.a, -m.b)
    }

    private fun startSearch(nowMs: Long, search: SearchMoves, side: Int) {
        enter(Phase.SEARCH, nowMs)
        segmentStartMs = nowMs
        plan.clear()
        // Spre partea unde a fost linia, apoi de două ori pe atât de cealaltă parte a direcției de plecare,
        // apoi înapoi pe ea; câte un impuls scurt, cu o privire după fiecare
        val first = if (side != 0) side else 1
        repeat(SWEEP_PULSES) { addPulse(search.turn(first), SEARCH_PULSE_MS) }
        repeat(2 * SWEEP_PULSES) { addPulse(search.turn(-first), SEARCH_PULSE_MS) }
        repeat(SWEEP_PULSES) { addPulse(search.turn(first), SEARCH_PULSE_MS) }
    }

    private fun addPulse(move: Move, ms: Long) {
        plan.addLast(Segment(move, ms))
        plan.addLast(Segment(Move.STOP, LOOK_MS))
    }

    /** O mișcare scurtă la întâmplare, apoi o privire. */
    private fun addRandomMove(search: SearchMoves) {
        val move = when (random.nextInt(4)) {
            0 -> search.turn(1)
            1 -> search.turn(-1)
            2 -> search.back()
            else -> search.forward()
        }
        addPulse(move, random.nextLong(RANDOM_MIN_MS, RANDOM_MAX_MS + 1))
    }

    /**
     * Felul mișcării, ca regulatorul care schimbă puțin comanda la fiecare cadru să nu facă din fiecare
     * cadru un pas: înainte, înapoi, rotire pe loc, arc spre o parte (șenilată); unghi stânga / drept /
     * dreapta, înainte sau înapoi (tipul 2).
     */
    private fun maneuverOf(m: Move): Int {
        if (m.isStop) return NONE
        return when (kind) {
            Kind.TRACKS -> {
                val big = maxOf(abs(m.a), abs(m.b))
                when {
                    m.a * m.b < 0f && minOf(abs(m.a), abs(m.b)) > big * 0.3f -> if (m.a > 0f) PIVOT_RIGHT else PIVOT_LEFT
                    abs(m.a - m.b) <= big * STRAIGHT_RATIO -> if (m.a + m.b > 0f) FORWARD else BACKWARD
                    else -> {
                        val dir = if (m.a + m.b >= 0f) 0 else 1
                        (if (m.a > m.b) ARC_RIGHT else ARC_LEFT) + dir * 10
                    }
                }
            }
            Kind.STEERING -> {
                val side = when {
                    m.a > STEER_BUCKET -> 2
                    m.a < -STEER_BUCKET -> 0
                    else -> 1
                }
                100 + side + (if (m.b >= 0f) 0 else 10)
            }
        }
    }

    companion object {
        private const val NONE = -1
        private const val FORWARD = 1
        private const val BACKWARD = 2
        private const val PIVOT_LEFT = 3
        private const val PIVOT_RIGHT = 4
        private const val ARC_LEFT = 5
        private const val ARC_RIGHT = 6
        // Roțile care diferă cu mai puțin de atât (din cea mai rapidă) înseamnă mers drept
        const val STRAIGHT_RATIO = 0.25f
        // Tipul 2: unghiul de la care roțile sunt „virate”
        const val STEER_BUCKET = 0.2f
        // O gaură în cadre (aplicația oprită o clipă) nu lungește pasul
        const val MAX_FRAME_GAP_MS = 300L

        // Câți pași se țin minte („ultimii x pași”)
        const val MAX_STEPS = 12
        // Un pas foarte lung se reface doar pe ultima lui parte
        const val MAX_STEP_MS = 3000L
        const val MIN_SEGMENT_MS = 40L
        const val PAUSE_MS = 400L
        const val FOUND_FRAMES = 2
        // Căutarea: impulsuri scurte, câte o privire după fiecare
        const val SWEEP_PULSES = 3
        const val SEARCH_PULSE_MS = 300L
        const val LOOK_MS = 300L
        const val RANDOM_MIN_MS = 250L
        const val RANDOM_MAX_MS = 500L
        const val SEARCH_MS = 15_000L
    }
}

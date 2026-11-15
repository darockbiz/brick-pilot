package ro.awebdesign.brickpilot.pilot.line

import ro.awebdesign.brickpilot.drive.Drive
import ro.awebdesign.brickpilot.drive.Drivetrain
import ro.awebdesign.brickpilot.drive.LineRecovery
import ro.awebdesign.brickpilot.drive.Move
import ro.awebdesign.brickpilot.vision.line.LineResult
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Urmărirea liniei pentru tipul 1 (două roți motoare): pure pursuit, regulator PD ca rezervă.
 * Când pierde linia, LineRecovery reface înapoi ultimii pași (vitezele roților inversate), apoi caută.
 */
class LineFollower {

    enum class Mode { FOLLOW, PAUSE, RETRACE, SEARCH, LOST }

    @Volatile var mode = Mode.FOLLOW
        private set

    /** Factor de viteză, 1.0 = valorile de bază. */
    @Volatile var speedFactor = 1f

    /** Șenilata: la linie pierdută doar se oprește; întoarcerea o face LineRecovery din MainActivity, pe vitezele șenilelor. */
    @Volatile var stopWhenLost = false

    /** false = doar regulatorul pe poziția liniei (când vederea de sus nu e calibrată pentru cameră). */
    @Volatile var usePursuit = true

    private var missing = 0
    private var lastDrive: Drive? = null

    /** Factorul de viraj, independent de viteză; la tipul 2 e egal cu speedFactor. */
    @Volatile var turnFactor = 1f

    private var filtered = Float.NaN
    private var lastErr = 0f
    private var lastMs = 0L
    private var lastSeenMs = 0L
    /** +1 = dreapta, -1 = stânga; partea în care a fost linia ultima dată. */
    @Volatile var lastSide = 0
        private set
    // Pașii parcurși, ca vitezele roților, ca să se poată întoarce pe linie
    private val recovery = LineRecovery(LineRecovery.Kind.TRACKS)

    /** Pure pursuit pe linia văzută de sus, când detectorul o dă. */
    val pursuit = PurePursuit()
    fun reset() {
        mode = Mode.FOLLOW
        filtered = Float.NaN
        lastErr = 0f
        lastMs = 0L
        lastSeenMs = 0L
        lastSide = 0
        recovery.reset()
        missing = 0
        lastDrive = null
        pursuit.reset()
    }

    fun decide(r: LineResult, nowMs: Long): Drive {
        // La viteză mare contează mai mult benzile îndepărtate: robotul reacționează la curbă înainte să ajungă în ea
        val lookahead = ((speedFactor - LOOKAHEAD_FROM) / LOOKAHEAD_SPAN).coerceIn(0f, 1f)
        val raw = position(r, lookahead)
        if (raw.isNaN()) {
            // Un cadru sau două fără linie (mișcat, reflexie) nu înseamnă linie pierdută: pe telefon, fiecare oprea
            // robotul; până la LOST_FRAMES cadre la rând continuă cu ultima comandă
            missing++
            val coast = lastDrive
            if (!stopWhenLost && coast != null && missing < LOST_FRAMES) return coast
            lastMs = 0L
            filtered = Float.NaN
            if (stopWhenLost) {
                mode = Mode.LOST
                return Drive(0, 0)
            }
            // Linia a ieșit din imagine: întâi refacem înapoi ultimii pași, apoi căutăm
            val wheels = recovery.next(false, nowMs, searchMoves, lastSide) ?: Move.STOP
            mode = modeOf(recovery.phase)
            return fromWheels(wheels)
        }
        missing = 0
        // Linia trebuie confirmată câteva cadre înainte să se renunțe la întoarcere
        recovery.next(true, nowMs, searchMoves, lastSide)?.let { return fromWheels(it) }

        // Netezire, ca un cadru zgomotos să nu dea o smucitură
        val err = if (filtered.isNaN()) raw else filtered + SMOOTHING * (raw - filtered)
        filtered = err
        val dt = (nowMs - lastMs) / 1000f
        val dErr = if (lastMs > 0 && dt > 0f && dt < 0.3f) (err - lastErr) / dt else 0f
        lastErr = err
        lastMs = nowMs
        lastSeenMs = nowMs
        if (abs(err) > SIDE_DEADBAND) lastSide = if (err > 0) 1 else -1
        mode = Mode.FOLLOW

        // În curbe strânse încetinim, ca linia să nu iasă din imagine
        val forward = (BASE_FORWARD * (1f - SLOWDOWN * min(1f, abs(err)))).roundToInt()
        // Cu linia văzută de sus: curbura arcului spre punctul țintit. La două roți motoare,
        // turn / forward = curbură · jumătate din ecartament
        val k = if (usePursuit) pursuit.curvature(r.ground, speedFactor, nowMs) else Float.NaN
        val turn = if (!k.isNaN()) {
            (forward * k * PURSUIT_TRACK).roundToInt().coerceIn(-MAX_TURN, MAX_TURN)
        } else {
            // turn > 0 = dreapta, deci linia din dreapta (err > 0) trage robotul la dreapta
            (KP * err + KD * dErr).roundToInt().coerceIn(-MAX_TURN, MAX_TURN)
        }
        val d = drive(forward, turn)
        val m = Drivetrain.mix(d, invertLeft = false, invertRight = false)
        recovery.record(nowMs, Move(m.left.toFloat(), m.right.toFloat()))
        lastDrive = d
        return d
    }

    private fun drive(forward: Int, turn: Int) =
        Drive((forward * speedFactor).roundToInt(), (turn * turnFactor).roundToInt())

    /** Vitezele roților (stânga, dreapta) înapoi în comanda de mers: left = forward + turn. */
    private fun fromWheels(w: Move) =
        Drive(((w.a + w.b) / 2f).roundToInt(), ((w.a - w.b) / 2f).roundToInt())

    private fun wheelsOf(d: Drive): Move {
        val m = Drivetrain.mix(d, invertLeft = false, invertRight = false)
        return Move(m.left.toFloat(), m.right.toFloat())
    }

    private val searchMoves = object : LineRecovery.SearchMoves {
        override fun turn(side: Int) = wheelsOf(drive(0, SEARCH_TURN * side))
        override fun forward() = wheelsOf(drive(SEARCH_FORWARD, 0))
        override fun back() = wheelsOf(drive(-SEARCH_FORWARD, 0))
    }

    private fun modeOf(p: LineRecovery.Phase) = when (p) {
        LineRecovery.Phase.FOLLOW -> Mode.FOLLOW
        LineRecovery.Phase.PAUSE -> Mode.PAUSE
        LineRecovery.Phase.RETRACE -> Mode.RETRACE
        LineRecovery.Phase.SEARCH -> Mode.SEARCH
        LineRecovery.Phase.LOST -> Mode.LOST
    }

    companion object {
        // Ponderi pe benzi, de jos în sus (aceeași ordine ca LineDetector.BAND_Y)
        val BAND_WEIGHTS = floatArrayOf(0.35f, 0.25f, 0.2f, 0.12f, 0.08f)
        // Ponderile la viteză maximă: privirea merge spre benzile de sus
        val FAR_WEIGHTS = floatArrayOf(0.1f, 0.15f, 0.2f, 0.25f, 0.3f)
        const val LOOKAHEAD_FROM = 0.8f
        const val LOOKAHEAD_SPAN = 1.0f

        const val BASE_FORWARD = 30
        const val SLOWDOWN = 0.6f
        const val KP = 45f
        const val KD = 3f
        const val MAX_TURN = 45
        // Netezire ușoară: mai mult ar întârzia reacția cu câteva cadre
        const val SMOOTHING = 0.85f
        const val SIDE_DEADBAND = 0.1f
        const val SEARCH_TURN = 35
        const val SEARCH_FORWARD = 25
        // Linia contează pierdută doar după atâtea cadre la rând fără ea (~0,2 s)
        const val LOST_FRAMES = 6
        // Jumătate din ecartament, în unitățile vederii de sus: transformă curbura în diferența dintre roți
        const val PURSUIT_TRACK = 0.25f

        /** Poziția ponderată a liniei, NaN dacă nu e pe nicio bandă. */
        fun position(r: LineResult, lookahead: Float = 0f): Float {
            // Benzile apropiate contează mai mult, cele îndepărtate anticipează curbele
            var sum = 0f
            var weights = 0f
            for (b in r.positions.indices) {
                val p = r.positions[b]
                if (p.isNaN()) continue
                val w = BAND_WEIGHTS[b] + (FAR_WEIGHTS[b] - BAND_WEIGHTS[b]) * lookahead
                sum += p * w
                weights += w
            }
            return if (weights == 0f) Float.NaN else sum / weights
        }
    }
}

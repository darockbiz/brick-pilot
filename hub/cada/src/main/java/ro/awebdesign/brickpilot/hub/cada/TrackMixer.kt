package ro.awebdesign.brickpilot.hub.cada

import ro.awebdesign.brickpilot.drive.Drive
import ro.awebdesign.brickpilot.drive.Drivetrain
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Șenilată (CaDA C83001..C83003): merge drept, iar când virajul cerut e destul de mare se rotește pe loc,
 * cu șenilele în sensuri opuse: la stânga, dreapta înainte și stânga înapoi; la dreapta invers. Așa ia
 * curbele (un arc cu o șenilă oprită nu le lua). Între drept și rotire e histerezis și fiecare stare se ține
 * minim HOLD_MS, ca motoarele să apuce să pornească.
 *
 * Motoarele hubului nu pornesc sub ~60 % (0xCC), deci orice mișcare ținută continuu e deja rapidă.
 * Sliderele lucrează la fel, dar fiecare doar pe mișcarea lui: Speed pe mersul drept, Turn pe rotire
 * (înainte, Turn la 26 % dădea rotiri continue la ~70 %, care treceau de linie: zig-zag).
 * După o revenire pe linie, [beCautious] ține mersul drept la puterea minimă, în impulsuri, o vreme.
 * În prima jumătate a sliderului: puterea minimă, în impulsuri, cu partea din timp cât merge de la
 * MIN_DUTY (aproape de 0 %) la 1 (50 %); pauzele dau și camerei timp să vadă efectul. În a doua jumătate:
 * continuu, cu puterea tot mai mare. La 0 % mișcarea respectivă nu se face.
 */
class TrackMixer(
    private val pivotEnter: Float = PIVOT_ENTER,
    private val pivotExit: Float = PIVOT_EXIT,
    private val holdMs: Long = HOLD_MS,
    private val lineEnter: Float = LINE_PIVOT_ENTER,
    private val lineExit: Float = LINE_PIVOT_EXIT,
    private val lookMs: Long = PIVOT_LOOK_MS,
    private val stopWhenCentered: Boolean = true,
    private val onScale: Float = 1f
) {

    enum class Motion { STOP, STRAIGHT, PIVOT_LEFT, PIVOT_RIGHT }

    /** Ce face acum (pentru afișare și teste). */
    @Volatile var motion = Motion.STOP
        private set

    private var changedAtMs = Long.MIN_VALUE
    // Începutul impulsurilor de mers și al celor de rotire
    private var driveClockMs = Long.MIN_VALUE
    private var pivotClockMs = Long.MIN_VALUE
    private var cautiousUntilMs = Long.MIN_VALUE

    /** Până la untilMs mersul drept are puterea minimă, în impulsuri, oricât ar fi sliderul Speed. */
    @Synchronized
    fun beCautious(untilMs: Long) {
        cautiousUntilMs = maxOf(cautiousUntilMs, untilMs)
    }

    fun isCautious(nowMs: Long) = nowMs < cautiousUntilMs

    @Synchronized
    fun reset() {
        motion = Motion.STOP
        changedAtMs = Long.MIN_VALUE
        driveClockMs = Long.MIN_VALUE
        pivotClockMs = Long.MIN_VALUE
    }

    /** Și uită prudența (la START și STOP). */
    @Synchronized
    fun resetAll() {
        reset()
        cautiousUntilMs = Long.MIN_VALUE
        pivotGain = 1f
        pivotBoost = PIVOT_BOOST_START
        gyroPower = GYRO_START_POWER
        stepRotating = false
        gyroTurningFloor = PIVOT_MAX
        lookUntilMs = 0L
        settling = false
        gyroLeadS = GYRO_LEAD_S
    }

    /** speedFactor și turnFactor sunt cele deja aplicate comenzii d de către LineFollower și ceilalți. */
    @Synchronized
    fun mix(
        d: Drive, speedFactor: Float, turnFactor: Float,
        invertA: Boolean, invertB: Boolean, nowMs: Long
    ): Drivetrain.PortSpeeds {
        if (d.forward == 0 && d.turn == 0) {
            reset()
            return Drivetrain.PortSpeeds(0, 0)
        }
        val dir = sign(d.forward.toFloat()).toInt().let { if (it == 0) 1 else it }
        return apply(choose(d, speedFactor, turnFactor), dir, speedFactor, turnFactor, invertA, invertB, nowMs)
    }

    /**
     * Modul linie: decizia vine direct din unde e linia în imagine (-1 stânga .. 1 dreapta, NaN = nu se
     * vede), nu din comanda regulatorului. Linia mult într-o parte: rotire pe loc spre ea; aproape de centru:
     * drept. Comanda de viraj a regulatorului (pure pursuit) e mică chiar cu linia la marginea imaginii,
     * așa că un prag pe ea lăsa robotul să meargă drept din curbă.
     */
    @Synchronized
    fun mixLine(
        linePosition: Float, speedFactor: Float, turnFactor: Float,
        invertA: Boolean, invertB: Boolean, nowMs: Long,
        yawDeg: Float = Float.NaN, yawRateDegS: Float = 0f
    ): Drivetrain.PortSpeeds {
        if (linePosition.isNaN()) {
            reset()
            return Drivetrain.PortSpeeds(0, 0)
        }
        val offset = abs(linePosition)
        val side = if (linePosition > 0f) Motion.PIVOT_RIGHT else Motion.PIVOT_LEFT
        val wanted = when {
            // Se rotește în continuare cât linia e încă în partea spre care se rotește
            motion == side && offset >= lineExit -> side
            // Rotire nouă (sau în partea cealaltă) doar dacă linia e clar într-o parte; altfel drept, nu salt
            // direct de la rotire stânga la rotire dreapta
            offset >= lineEnter -> side
            else -> Motion.STRAIGHT
        }
        // Linia a ajuns la centru: rotirea se oprește imediat (doar pornirea unei mișcări cere HOLD_MS)
        val immediate = stopWhenCentered && isPivot(motion) && wanted == Motion.STRAIGHT
        val previous = motion
        val started = changeMotion(wanted, nowMs, immediate)
        if (started && isPivot(wanted)) {
            // Rotire într-o parte, imediat după una în partea cealaltă: a trecut de linie, impulsurile sunt prea lungi
            if (isPivot(previous) && previous != wanted) pivotGain = maxOf(pivotGain * GAIN_DOWN, MIN_PIVOT_GAIN)
            if (isPivot(previous) && previous != wanted) pivotBoost = maxOf(pivotBoost - 1, 0)
            cycleStartPos = linePosition
            linePivotOnMs = pulseFor(offset, turnFactor)
        }
        if (!isPivot(motion)) return apply(motion, 1, speedFactor, turnFactor, invertA, invertB, nowMs)
        if (!yawDeg.isNaN()) return gyroPivot(offset, started, turnFactor, invertA, invertB, nowMs, yawDeg, yawRateDegS)

        // Mișcă și uită-te: un impuls cu atât mai lung cu cât linia e mai departe, apoi o pauză fixă în care
        // camera vede unde a ajuns; abia după ea, următorul impuls (cu lungimea din poziția de atunci)
        var elapsed = nowMs - pivotClockMs
        var period = linePivotOnMs + lookMs
        if (elapsed >= period) {
            pivotClockMs += period * (elapsed / period)
            learn(linePosition)
            linePivotOnMs = pulseFor(offset, turnFactor)
            elapsed = nowMs - pivotClockMs
            period = linePivotOnMs + lookMs
        }
        val p = if (elapsed < linePivotOnMs) minOf(linePivotPower(turnFactor) + pivotBoost, PIVOT_MAX) else 0
        val s = if (motion == Motion.PIVOT_RIGHT) 1 else -1
        val left = s * p
        val right = -s * p
        return Drivetrain.PortSpeeds(a = if (invertA) -left else left, b = if (invertB) -right else right)
    }

    // ---------------- Rotirea cu giroscopul ----------------

    private var stepRotating = false
    private var stepStartYaw = 0f
    private var stepAngle = 0f
    private var stepStartMs = 0L
    private var lookUntilMs = 0L
    private var lastPowerCheckMs = 0L

    /** Puterea rotirii cu giroscop, reglată din viteza de rotire măsurată. */
    @Volatile var gyroPower = GYRO_START_POWER
        private set
    private var gyroTurningFloor = PIVOT_MAX

    // Oprirea învățată: cu cât înainte de țintă se taie puterea (secunde × viteza de rotire)
    @Volatile var gyroLeadS = GYRO_LEAD_S
        private set
    @Volatile var lastOvershootDeg = 0f
        private set
    private var settling = false
    private var stopMs = 0L
    private var stopSpeed = 0f

    /** Ultimul pas: cu câte grade trebuia să se rotească (pentru jurnal). */
    val gyroStepDeg get() = stepAngle

    /**
     * Rotire în pași de unghi măsurat: din poziția liniei, un unghi țintă (linia la 0,4 = 10°); se rotește
     * până giroscopul arată unghiul (cu o anticipare pentru inerție), apoi stă GYRO_LOOK_MS cât camera vede
     * noua poziție, apoi pasul următor. Puterea nu se ghicește: dacă robotul nu se rotește, crește; dacă se
     * rotește mai repede decât permite sliderul Turn, scade. Cu impulsuri pe timp, pe telefon rotirea fie nu
     * pornea (sub ~20), fie smucea imaginea cu 40 px într-un cadru.
     */
    private fun gyroPivot(
        offset: Float, started: Boolean, turnFactor: Float,
        invertA: Boolean, invertB: Boolean, nowMs: Long, yaw: Float, rate: Float
    ): Drivetrain.PortSpeeds {
        val right = motion == Motion.PIVOT_RIGHT
        // După oprire: așteaptă să stea pe loc, apoi învață cât a depășit ținta (comanda de oprire ajunge la
        // motoare cu ~0,4 s întârziere: Bluetooth, hub, inerție; pe telefon, ținta 16° a devenit 40°)
        if (!stepRotating && settling && !started) {
            if (abs(rate) < GYRO_REST_RATE || nowMs - stopMs > GYRO_SETTLE_MAX_MS) {
                settling = false
                val turnedFinal = if (right) stepStartYaw - yaw else yaw - stepStartYaw
                if (stopSpeed > GYRO_MIN_RATE) {
                    gyroLeadS = (gyroLeadS + 0.5f * (turnedFinal - stepAngle) / stopSpeed).coerceIn(GYRO_LEAD_MIN_S, GYRO_LEAD_MAX_S)
                }
                lastOvershootDeg = turnedFinal - stepAngle
                lookUntilMs = nowMs + GYRO_LOOK_MS
            }
        }
        if (started || (!stepRotating && !settling && nowMs >= lookUntilMs)) {
            settling = false
            stepRotating = true
            stepStartYaw = yaw
            stepAngle = (offset * GYRO_DEG_PER_OFFSET).coerceIn(GYRO_MIN_STEP_DEG, GYRO_MAX_STEP_DEG)
            stepStartMs = nowMs
            lastPowerCheckMs = nowMs
        }
        if (stepRotating) {
            // Unghiul și viteza în sensul cerut (dreapta = unghiul scade)
            val turned = if (right) stepStartYaw - yaw else yaw - stepStartYaw
            val speed = if (right) -rate else rate
            val lead = maxOf(0f, speed) * gyroLeadS
            if (turned + lead >= stepAngle || nowMs - stepStartMs > GYRO_STEP_MAX_MS) {
                stepRotating = false
                settling = true
                stopMs = nowMs
                stopSpeed = speed
                lookUntilMs = Long.MAX_VALUE
            } else if (nowMs - stepStartMs >= GYRO_GRACE_MS && nowMs - lastPowerCheckMs >= GYRO_CHECK_MS) {
                lastPowerCheckMs = nowMs
                if (speed < GYRO_MIN_RATE) {
                    gyroPower = minOf(gyroPower + 2, PIVOT_MAX)
                } else {
                    // Cea mai mică putere la care s-a rotit: sub ea nu mai coboară, altfel rămâne blocat între
                    // „prea repede” și „nu se mișcă” (frecarea șenilelor pe loc e mare)
                    gyroTurningFloor = minOf(gyroTurningFloor, gyroPower)
                    if (speed > gyroMaxRate(turnFactor)) gyroPower = maxOf(gyroPower - 1, gyroTurningFloor)
                }
            }
        }
        val p = if (stepRotating) gyroPower else 0
        val s = if (right) 1 else -1
        val left = s * p
        val rightTrack = -s * p
        return Drivetrain.PortSpeeds(a = if (invertA) -left else left, b = if (invertB) -rightTrack else rightTrack)
    }

    // Cât ține impulsul de rotire curent în modul linie
    private var linePivotOnMs = PIVOT_ON_MAX_MS

    /**
     * Cât de lungi sunt impulsurile de rotire față de cele de bază, învățat din mers. Pe telefon, impulsuri de
     * ~180 ms la puterea minimă nu porneau motoarele: robotul „se rotea” 12 s pe loc. Cât de lung trebuie să
     * fie depinde de baterie și de podea, așa că îl învață din ce vede camera: dacă după un impuls linia nu
     * s-a apropiat de centru, următorul e mai lung; dacă a trecut de centru, mai scurt.
     */
    @Volatile var pivotGain = 1f
        private set

    /**
     * Cât se adaugă la puterea de rotire, învățat la fel: pe loc, șenilele trebuie să alunece lateral pe
     * podea și cer mai multă forță decât mersul drept. Pe telefon, rotirea la puterea minimă nu mișca
     * robotul deloc (15 s cu impulsul la maxim), deși mersul drept pornea de la ea.
     */
    @Volatile var pivotBoost = PIVOT_BOOST_START
        private set
    // Unde era linia (cu semn) la începutul impulsului curent
    private var cycleStartPos = Float.NaN

    private fun pulseFor(offset: Float, turnFactor: Float): Long =
        (linePivotOn(offset, turnFactor, lineEnter) * onScale * pivotGain).toLong().coerceIn(PIVOT_ON_FLOOR_MS, PIVOT_ON_CEIL_MS)

    /** La începutul unui impuls nou: cât s-a apropiat linia de centru după cel de dinainte. */
    private fun learn(pos: Float) {
        val before = cycleStartPos
        cycleStartPos = pos
        if (before.isNaN()) return
        // Linia a trecut în partea cealaltă: impulsul a fost prea lung
        val crossed = before * pos < 0f && abs(pos) > lineExit
        val progress = abs(before) - abs(pos)
        pivotGain = when {
            crossed || progress > OVERSHOOT_PROGRESS -> maxOf(pivotGain * GAIN_DOWN, MIN_PIVOT_GAIN)
            progress < STALL_PROGRESS -> minOf(pivotGain * GAIN_UP, MAX_PIVOT_GAIN)
            else -> pivotGain
        }
        // Nu s-a mișcat deloc: mai multă putere; a trecut de linie: puțin mai puțină
        if (!crossed && progress < STALL_PROGRESS) pivotBoost = minOf(pivotBoost + BOOST_STEP, PIVOT_MAX - FORWARD_MIN)
        else if (crossed) pivotBoost = maxOf(pivotBoost - 1, 0)
    }

    /** Schimbă mișcarea dacă s-a ținut destul (sau imediat); true dacă a schimbat-o. */
    private fun changeMotion(wanted: Motion, nowMs: Long, immediate: Boolean = false): Boolean {
        if (wanted == motion) return false
        if (!immediate && changedAtMs != Long.MIN_VALUE && nowMs - changedAtMs < holdMs) return false
        val wasPivot = isPivot(motion)
        motion = wanted
        changedAtMs = nowMs
        // O mișcare nouă începe cu un impuls, nu cu o pauză
        if (isPivot(wanted)) pivotClockMs = nowMs
        else if (wasPivot || driveClockMs == Long.MIN_VALUE) driveClockMs = nowMs
        return true
    }

    private fun apply(
        wanted: Motion, dir: Int, speedFactor: Float, turnFactor: Float,
        invertA: Boolean, invertB: Boolean, nowMs: Long
    ): Drivetrain.PortSpeeds {
        changeMotion(wanted, nowMs)
        val left: Int
        val right: Int
        when (motion) {
            Motion.PIVOT_LEFT, Motion.PIVOT_RIGHT -> {
                val side = if (motion == Motion.PIVOT_RIGHT) 1 else -1
                val p = turnPulse(turnFactor).powerAt(nowMs - pivotClockMs)
                left = side * p
                right = -side * p
            }
            else -> {
                val factor = if (isCautious(nowMs)) minOf(speedFactor, CAUTIOUS_FACTOR) else speedFactor
                val p = dir * drivePulse(factor).powerAt(nowMs - driveClockMs)
                left = p
                right = p
            }
        }
        return Drivetrain.PortSpeeds(a = if (invertA) -left else left, b = if (invertB) -right else right)
    }

    /** Mișcarea cerută, din raportul dintre viraj și mers, fără sliderele aplicate. */
    private fun choose(d: Drive, speedFactor: Float, turnFactor: Float): Motion {
        val forward = abs(d.forward / max(speedFactor, 0.01f))
        val turn = d.turn / max(turnFactor, 0.01f)
        val side = sign(turn).toInt()
        if (d.forward == 0) return if (side > 0) Motion.PIVOT_RIGHT else Motion.PIVOT_LEFT
        val ratio = abs(turn) / max(forward, 1f)
        val threshold = if (isPivot(motion)) pivotExit else pivotEnter
        return when {
            side == 0 || ratio < threshold -> Motion.STRAIGHT
            side > 0 -> Motion.PIVOT_RIGHT
            else -> Motion.PIVOT_LEFT
        }
    }

    private fun isPivot(m: Motion) = m == Motion.PIVOT_LEFT || m == Motion.PIVOT_RIGHT

    /** O putere dată în impulsuri: onMs din fiecare periodMs; periodMs == onMs = continuu, 0 = deloc. */
    class Pulse(val power: Int, val onMs: Long, val periodMs: Long) {
        val duty get() = if (periodMs <= 0) 0f else onMs.toFloat() / periodMs

        fun powerAt(elapsedMs: Long): Int = when {
            periodMs <= 0 || power == 0 -> 0
            onMs >= periodMs -> power
            elapsedMs.mod(periodMs) < onMs -> power
            else -> 0
        }
    }

    companion object {
        // Din raportul viraj / mers: se rotește pe loc când virajul cerut e cel puțin cât mersul înainte și
        // revine la drept sub 0,35. Alese prin simulare (TrackDriveTest): cu 0,25 / 0,15 (ca înainte), pe linie
        // dreaptă rotirile își schimbau sensul de ~70 de ori în 20 s; cu acestea de 3 ori, iar curbele de
        // 25 cm și 40 cm se iau și încet, și repede
        const val PIVOT_ENTER = 1.0f
        const val PIVOT_EXIT = 0.35f
        // Modul linie: poziția liniei (-1..1) de la care se rotește spre ea și sub care revine la drept
        const val LINE_PIVOT_ENTER = 0.3f
        const val LINE_PIVOT_EXIT = 0.1f
        // Cât privește înainte poziția folosită în modul linie (0 = benzile de jos, 1 = cele de sus). Doar partea
        // apropiată: pe telefon, capătul îndepărtat al benzii făcea poziția să sară dintr-o parte în alta
        const val LINE_LOOKAHEAD = 0f
        const val HOLD_MS = 250L

        // Un impuls de mers mai scurt de 0,4 s abia pornește șenilele (încercat pe podea)
        const val DRIVE_ON_MS = 400L
        // Rotirea e mai scurtă: la aceeași putere întoarce robotul mult
        const val PIVOT_ON_MS = 300L
        // Modul linie: impulsul de rotire, după cât de departe e linia, și pauza în care camera se uită
        const val PIVOT_ON_MIN_MS = 200L
        const val PIVOT_ON_MAX_MS = 350L
        const val PIVOT_ON_FLOOR_MS = 150L
        const val PIVOT_LOOK_MS = 300L
        const val PIVOT_ON_CEIL_MS = 700L
        // Învățarea lungimii impulsului de rotire: sub cât progres e „nu s-a mișcat”, peste cât „a trecut de
        // centru”, și cu cât se lungește sau se scurtează
        const val STALL_PROGRESS = 0.04f
        const val OVERSHOOT_PROGRESS = 0.35f
        const val GAIN_UP = 1.3f
        const val GAIN_DOWN = 0.8f
        const val MIN_PIVOT_GAIN = 0.6f
        const val MAX_PIVOT_GAIN = 3f
        // Rotirea pornește puțin peste puterea minimă (14 -> 20, 0xD3) și urcă cu BOOST_STEP când nu se mișcă
        const val PIVOT_BOOST_START = 6
        // Rotirea cu giroscop: grade pe unitate de poziție a liniei, pas minim / maxim, anticiparea opririi,
        // cât timp cel mult, pauza de privire, puterea de start și cât de des se reglează ea
        const val GYRO_DEG_PER_OFFSET = 25f
        const val GYRO_MIN_STEP_DEG = 3f
        const val GYRO_MAX_STEP_DEG = 25f
        const val GYRO_LEAD_S = 0.3f
        const val GYRO_LEAD_MIN_S = 0.05f
        const val GYRO_LEAD_MAX_S = 0.8f
        // Sub atât (°/s) robotul stă; după oprire se așteaptă repausul cel mult atât
        const val GYRO_REST_RATE = 8f
        const val GYRO_SETTLE_MAX_MS = 800L
        const val GYRO_STEP_MAX_MS = 1500L
        const val GYRO_LOOK_MS = 250L
        const val GYRO_START_POWER = 20
        const val GYRO_GRACE_MS = 200L
        const val GYRO_CHECK_MS = 100L
        const val GYRO_MIN_RATE = 15f

        /** Viteza maximă de rotire din sliderul Turn: 40 °/s la 0 %, 140 °/s la 100 %. */
        fun gyroMaxRate(turnFactor: Float) = 40f + 100f * sliderPosition(turnFactor)
        const val BOOST_STEP = 3
        // Cea mai mică parte din timp în mișcare, aproape de 0 %: pauza nu trece de ~0,9 s la mers
        const val MIN_DUTY = 0.3f

        // Comenzile hubului: FORWARD_MIN = cea mai mică putere care mișcă șenilele
        const val FORWARD_MIN = CadaHubController.SPEED_LOW
        const val FORWARD_MAX = CadaHubController.SPEED_HIGH
        // Rotirea nu urcă până la maxim: pe loc, șenilele întorc robotul foarte repede
        const val PIVOT_MAX = 45

        /** Poziția sliderului, 0..1, din factorul 0,4 .. 2. */
        fun sliderPosition(factor: Float) = ((factor - 0.4f) / 1.6f).coerceIn(0f, 1f)

        private fun pulseFor(factor: Float, onMs: Long, maxPower: Int): Pulse {
            val s = sliderPosition(factor)
            if (s < STOPPED_SLIDER) return Pulse(0, 0, 0)
            if (s < 0.5f) {
                val duty = MIN_DUTY + (1f - MIN_DUTY) * s * 2f
                return Pulse(FORWARD_MIN, onMs, (onMs / duty).toLong())
            }
            val power = FORWARD_MIN + (maxPower - FORWARD_MIN) * (s - 0.5f) * 2f
            return Pulse(power.roundToInt(), onMs, onMs)
        }

        /** Mersul drept, din sliderul Speed. */
        fun drivePulse(speedFactor: Float) = pulseFor(speedFactor, DRIVE_ON_MS, FORWARD_MAX)

        /**
         * Modul linie: cât ține un impuls de rotire. Cu cât linia e mai departe de centru, cu atât mai lung
         * (PIVOT_ON_MIN_MS .. PIVOT_ON_MAX_MS); în prima jumătate a sliderului Turn, mai scurt (până la 60 %).
         * Impulsuri scurte, cu o privire după fiecare: în simulare (TrackDriveTest), cu 300..450 ms robotul
         * schimba sensul rotirii de ~30 de ori în 20 s pe linie dreaptă, cu 150..225 ms de 2 ori, iar curbele
         * se luau la fel. Dacă pe robot impulsul e prea scurt ca să-l miște, sliderul Turn îl lungește.
         */
        fun linePivotOn(offset: Float, turnFactor: Float, enter: Float = LINE_PIVOT_ENTER): Long {
            val far = ((offset - enter) / (1f - enter)).coerceIn(0f, 1f)
            val base = PIVOT_ON_MIN_MS + (PIVOT_ON_MAX_MS - PIVOT_ON_MIN_MS) * far
            val s = sliderPosition(turnFactor)
            val scale = if (s < 0.5f) 0.6f + 0.8f * s else 1f
            return maxOf(PIVOT_ON_FLOOR_MS, (base * scale).toLong())
        }

        /** Modul linie: puterea rotirii; puterea minimă în prima jumătate a sliderului Turn, chiar și la 0 %. */
        fun linePivotPower(turnFactor: Float): Int {
            val s = sliderPosition(turnFactor)
            if (s < 0.5f) return FORWARD_MIN
            return (FORWARD_MIN + (PIVOT_MAX - FORWARD_MIN) * (s - 0.5f) * 2f).roundToInt()
        }

        /** Rotirea pe loc, din sliderul Turn. */
        fun turnPulse(turnFactor: Float) = pulseFor(turnFactor, PIVOT_ON_MS, PIVOT_MAX)

        // Mersul prudent după o revenire pe linie: ca sliderul Speed la 25 %
        const val CAUTIOUS_FACTOR = 0.8f
        const val CAUTIOUS_MS = 3000L

        // Sub 1 % din slider: oprit
        private const val STOPPED_SLIDER = 0.01f
    }
}

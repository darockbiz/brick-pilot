package ro.awebdesign.brickpilot

import org.junit.Assert.assertTrue
import org.junit.Test
import ro.awebdesign.brickpilot.drive.Drivetrain
import ro.awebdesign.brickpilot.pilot.line.LineFollower
import ro.awebdesign.brickpilot.vision.line.LineResult
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mașina reală (poze de pe telefon): hub CaDA, două roți motoare în spate (A stânga, B dreapta) și o roată
 * liberă în față. Pista: un cerc mic. Simularea folosește exact lanțul din aplicație pentru CaDA pe roți
 * (LineFollower fără pure pursuit, Drivetrain.mix) și motoarele CaDA cu zona lor moartă.
 */
class CadaWheelsTest {

    private fun f(pct: Int) = 0.4f + 1.6f * pct / 100f

    /** Viteza roții (m/s) pentru comanda -100..100, ca motorByte: orice comandă nenulă pornește de la ~60 %. */
    private fun wheelSpeed(cmd: Int): Float {
        if (cmd == 0) return 0f
        val span = ((abs(cmd) - 14) / 56f).coerceIn(0f, 1f)
        val v = V_START + (V_MAX - V_START) * span
        return if (cmd > 0) v else -v
    }

    private class Run(val laps: Float, val lostFrames: Int, val worstOffset: Float)

    /** Robotul pornește pe cerc, cu fața de-a lungul lui; cercul se închide spre stânga (sens trigonometric). */
    private fun circle(radius: Float, speedPct: Int, turnPct: Int, seconds: Int = 60, startHeadingDeg: Float = 0f, straightOnly: Boolean = false, dropout: Float = 0f): Run {
        val rnd = java.util.Random(3)
        val f = LineFollower().also {
            it.usePursuit = false
            it.speedFactor = f(speedPct)
            it.turnFactor = f(turnPct)
        }
        val cx = -radius
        var x = 0f
        var y = 0f
        var heading = Math.toRadians(startHeadingDeg.toDouble()).toFloat()
        val queue = ArrayDeque<Pair<Int, Int>>()
        var travelled = 0f
        var lastAngle = atan2(y, x - cx)
        var lost = 0
        var worst = 0f
        val dt = 1f / 30
        for (frame in 0 until 30 * seconds) {
            val now = 1000L + frame * 33L
            val positions = FloatArray(5) { b ->
                val px = x + BAND_DIST[b] * sin(heading)
                val py = y + BAND_DIST[b] * cos(heading)
                val nx = cos(heading)
                val ny = -sin(heading)
                val qx = px - cx
                val qy = py
                val bq = qx * nx + qy * ny
                val c = qx * qx + qy * qy - radius * radius
                val disc = bq * bq - c
                if (disc < 0f) Float.NaN else {
                    val s1 = -bq + sqrt(disc)
                    val s2 = -bq - sqrt(disc)
                    val s = if (abs(s1) < abs(s2)) s1 else s2
                    (s / HALF_VIEW).let { if (abs(it) > 1f) Float.NaN else it }
                }
            }
            // Cadre mișcate sau reflexii: o parte din cadre nu văd linia, la întâmplare
            val seen = if (rnd.nextFloat() < dropout) FloatArray(5) { Float.NaN } else positions
            val r = LineResult(seen, 640, 480, now)
            if (!LineResult(positions, 640, 480, now).found) lost++
            val d = f.decide(r, now).let { if (straightOnly) ro.awebdesign.brickpilot.drive.Drive(it.forward, 0) else it }
            val m = Drivetrain.mix(d, invertLeft = false, invertRight = false)
            queue.addLast(m.left to m.right)
            val (l, rr) = if (queue.size > DELAY_FRAMES) queue.removeFirst() else 0 to 0
            val vl = wheelSpeed(l)
            val vr = wheelSpeed(rr)
            heading += (vl - vr) / TRACK * dt
            x += (vl + vr) / 2 * sin(heading) * dt
            y += (vl + vr) / 2 * cos(heading) * dt
            worst = maxOf(worst, abs(hypot(x - cx, y) - radius))
            val angle = atan2(y, x - cx)
            var da = angle - lastAngle
            if (da > Math.PI) da -= (2 * Math.PI).toFloat()
            if (da < -Math.PI) da += (2 * Math.PI).toFloat()
            travelled += da
            lastAngle = angle
        }
        return Run(travelled / (2 * Math.PI).toFloat(), lost, worst)
    }

    @Test
    fun followsTheSmallCircleWithTheSettingsFromThePhone() {
        // Speed 8 %, Turn 5 % și 0 % (capturile de ecran), cercul de pe podea: ~36 cm diametru
        for (turn in listOf(0, 5)) {
            val r = circle(0.18f, 8, turn)
            assertTrue("turn $turn %: ture ${r.laps}, cadre fără linie: ${r.lostFrames}, abatere ${r.worstOffset * 100} cm",
                r.laps >= 1f && r.lostFrames < 30 && r.worstOffset < 0.06f)
        }
    }

    @Test
    fun followsALargerCircleAtSeveralSettings() {
        for (speed in listOf(8, 30, 60)) for (turn in listOf(5, 30, 60)) {
            val r = circle(0.25f, speed, turn)
            assertTrue("speed $speed %, turn $turn %: ture ${r.laps}, fără linie ${r.lostFrames}, abatere ${r.worstOffset * 100} cm",
                r.laps >= 1f && r.lostFrames < 30 && r.worstOffset < 0.06f)
        }
    }

    @Test
    fun framesWithoutTheLineNowAndThenDoNotStopIt() {
        // 15 % din cadre fără linie, la întâmplare: înainte fiecare oprea robotul și îl dădea înapoi
        val r = circle(0.18f, 8, 5, dropout = 0.15f)
        assertTrue("ture: ${r.laps}, cadre fără linie reală: ${r.lostFrames}, abatere ${r.worstOffset * 100} cm",
            r.laps >= 1f && r.lostFrames < 30 && r.worstOffset < 0.06f)
    }

    @Test
    fun startingCrookedItStillGetsOnTheCircle() {
        for (start in listOf(-20f, 20f)) {
            val r = circle(0.18f, 8, 5, startHeadingDeg = start)
            assertTrue("pornit la $start°: ture ${r.laps}, fără linie ${r.lostFrames}", r.laps >= 1f && r.lostFrames < 30)
        }
    }

    @Test
    fun report() {
        for ((rad, s, t) in listOf(Triple(0.18f, 8, 0), Triple(0.18f, 8, 5), Triple(0.25f, 8, 5), Triple(0.25f, 60, 60), Triple(0.15f, 8, 5))) {
            val r = circle(rad, s, t)
            println("QA raza ${rad * 100} cm speed $s turn $t: ture %.2f, fără linie ${r.lostFrames}, abatere %.1f cm".format(r.laps, r.worstOffset * 100))
        }
        val drop = circle(0.18f, 8, 5, dropout = 0.15f)
        println("QA raza 18 cm cu 15 %% cadre pierdute: ture %.2f, fără linie reală ${drop.lostFrames}, abatere %.1f cm".format(drop.laps, drop.worstOffset * 100))
        val bad = circle(0.18f, 8, 5, straightOnly = true)
        println("QA control negativ (mereu drept): ture %.2f, fără linie ${bad.lostFrames}".format(bad.laps))
        assertTrue("controlul negativ trebuia să eșueze", bad.laps < 1f || bad.lostFrames >= 30)
    }

    companion object {
        val BAND_DIST = floatArrayOf(0.10f, 0.14f, 0.18f, 0.22f, 0.26f) // m, de jos în sus
        const val HALF_VIEW = 0.15f     // m, jumătatea lățimii văzute
        const val V_START = 0.08f       // m/s, cât merge o roată la pragul de pornire (0xCC)
        const val V_MAX = 0.5f          // m/s la maxim
        const val TRACK = 0.12f         // m, distanța dintre roțile motoare
        const val DELAY_FRAMES = 4
    }
}

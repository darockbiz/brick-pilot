package ro.awebdesign.brickpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.awebdesign.brickpilot.drive.Drive
import ro.awebdesign.brickpilot.pilot.line.LineFollower
import ro.awebdesign.brickpilot.pilot.target.ObjectFollower
import ro.awebdesign.brickpilot.testing.OpenCvForTests
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer.Companion.COLS
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer.Companion.FINE_COLS
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer.Companion.FINE_ROWS
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer.Companion.ROWS
import ro.awebdesign.brickpilot.vision.floor.FloorResult
import ro.awebdesign.brickpilot.vision.line.LineDetector
import ro.awebdesign.brickpilot.vision.line.LineResult
import ro.awebdesign.brickpilot.vision.target.ObjectTracker
import kotlin.math.abs

/** Recunoașterea liniei și a țintei pe imagini sintetice, plus regulile de mers care depind de ele. */
class VisionTest {

    init {
        OpenCvForTests.load()
    }

    // ---------------- Linia ----------------

    @Test
    fun strayDarkSpotOnOneBandIsNotALine() {
        // Doar o pată pe banda de jos, fără continuare în sus: nu e o linie
        val pos = LineDetector { }.detect(640, 480) { x, y -> if (x in 100..120 && y > 440) 20 else 160 }
        assertTrue(pos.all { it.isNaN() })
    }

    @Test
    fun spotNextToTheLineIsIgnored() {
        // Linia la centru pe toate benzile, o pată pe o singură bandă în dreapta
        val pos = LineDetector { }.detect(640, 480) { x, y ->
            if (x in 300..340) 30 else if (x in 520..540 && y in 350..370) 20 else 160
        }
        for (p in pos) assertEquals(0f, p, 0.03f)
    }

    @Test
    fun keepsTrackedLineWhenASideLineAppears() {
        val d = LineDetector { }
        // Întâi doar linia noastră, în stânga
        d.detect(640, 480) { x, _ -> if (x in 140..180) 30 else 160 }
        // Apoi apare și o linie completă în dreapta; rămânem pe cea urmărită
        val pos = d.detect(640, 480) { x, _ -> if (x in 140..180 || x in 460..500) 30 else 160 }
        for (p in pos) assertEquals(-0.5f, p, 0.03f)
    }

    @Test
    fun shadowEdgeIsNotALine() {
        // Jumătatea dreaptă a podelei e în umbră: o margine, nu o bandă închisă între două zone deschise
        val pos = LineDetector { }.detect(640, 480) { x, _ -> if (x > 420) 40 else 160 }
        assertTrue(pos.all { it.isNaN() })
    }

    // Arc de cerc care pornește de jos, de la x = 320, și se curbează la dreapta
    private fun arc(radius: Float, tape: Float): (Int, Int) -> Int = { x, y ->
        if (abs(kotlin.math.hypot(x - (320f + radius), y - 480f) - radius) < tape / 2) 30 else 160
    }

    @Test
    fun sharpCurveIsNotLost() {
        // Pe partea orizontală a curbei, punctele de lângă centru cad tot pe bandă; linia nu trebuie respinsă
        // Pe cadrele de pe robot banda are 25-28 px din 640; 40-55 px trebuie găsite și în curbele strânse.
        // O bandă de 65 px în curbă se vede la fel de lată ca un picior negru (0,14), deci nu mai e acceptată
        for (tape in listOf(40f, 55f)) for (radius in listOf(400f, 250f, 150f)) {
            val r = LineDetector { }.detectFull(640, 480, arc(radius, tape))
            assertTrue("bandă $tape, rază $radius: linia lipsește", r.found && r.ground.size >= 4)
        }
    }

    @Test
    fun uCurveStaysOnTheBranchInFrontOfTheRobot() {
        // Rază 150: un rând taie linia de două ori. Jos, linia e la centru, nu între cele două ramuri
        val pos = LineDetector { }.detect(640, 480, arc(150f, 45f))
        assertEquals(0f, pos[0], 0.1f)
    }

    @Test
    fun wideTapeCloseToTheCameraIsFound() {
        // 50 px din 640 (0,078, ca banda din poza de referință)
        val pos = LineDetector { }.detect(640, 480) { x, _ -> if (x in 295..345) 30 else 160 }
        for (p in pos) assertEquals(0f, p, 0.05f)
    }

    @Test
    fun aWideDarkStripeIsAnObjectNotTheBand() {
        // 90 px din 640 (0,14): cât de lat se vedea piciorul / pantalonul luat drept linie
        val pos = LineDetector { }.detect(640, 480) { x, _ -> if (x in 275..365) 30 else 160 }
        for (p in pos) assertTrue("obiect lat luat drept linie", p.isNaN())
    }

    @Test
    fun type1RetracesBackwardsAfterLosingTheLine() {
        val f = LineFollower()
        var t = 1000L
        repeat(30) { f.decide(LineResult(FloatArray(5) { 0.5f }, 640, 480, 0), t); t += 33 }
        // Câteva cadre fără linie merge mai departe (poate au fost cadre mișcate), apoi stă pe loc scurt,
        // apoi reface pasul înapoi
        var back = f.decide(LineResult(FloatArray(5) { Float.NaN }, 640, 480, 0), t)
        assertEquals(LineFollower.Mode.FOLLOW, f.mode)
        assertTrue("merge mai departe", back.forward > 0)
        repeat(LineFollower.LOST_FRAMES - 1) { t += 33; back = f.decide(LineResult(FloatArray(5) { Float.NaN }, 640, 480, 0), t) }
        assertEquals(LineFollower.Mode.PAUSE, f.mode)
        assertEquals(0, back.forward)
        while (f.mode == LineFollower.Mode.PAUSE) {
            t += 33
            back = f.decide(LineResult(FloatArray(5) { Float.NaN }, 640, 480, 0), t)
        }
        assertEquals(LineFollower.Mode.RETRACE, f.mode)
        assertTrue("înapoi", back.forward < 0)
        assertTrue("refăcând virajul la dreapta: înapoi cu turn negativ", back.turn < 0)
    }

    // ---------------- Ținta după culoare ----------------

    private val floorY = 150
    private val floorU = 128
    private val floorV = 128

    /** Podea cenușie, un obiect roșu și opțional un obstacol albastru (perete, mobilă). */
    private fun scene(redCol: Int, redRow: Int, blueCol: Int = -1, blueRow: Int = -1, near: Boolean = true): FloorResult {
        val fy = IntArray(FINE_COLS * FINE_ROWS) { floorY }
        val fu = IntArray(FINE_COLS * FINE_ROWS) { floorU }
        val fv = IntArray(FINE_COLS * FINE_ROWS) { floorV }
        fun paint(col: Int, row: Int, y: Int, u: Int, v: Int) {
            for (r in row - 2..row + 2) for (c in col - 2..col + 2) {
                if (r !in 0 until FINE_ROWS || c !in 0 until FINE_COLS) continue
                val i = r * FINE_COLS + c
                fy[i] = y; fu[i] = u; fv[i] = v
            }
        }
        paint(redCol, redRow, 90, 100, 190)
        if (blueCol >= 0) paint(blueCol, blueRow, 90, 190, 100)
        // Grila mare marchează obstacolele aproximativ unde sunt obiectele, ca la FloorAnalyzer
        val obstacle = BooleanArray(COLS * ROWS)
        fun mark(col: Int, row: Int) {
            val gc = col * COLS / FINE_COLS
            val frac = row / FINE_ROWS.toFloat()
            if (frac < FloorAnalyzer.TOP_IGNORE) return
            val gr = ((frac - FloorAnalyzer.TOP_IGNORE) / (1 - FloorAnalyzer.TOP_IGNORE) * ROWS).toInt().coerceIn(0, ROWS - 1)
            obstacle[gr * COLS + gc] = true
        }
        if (near) mark(redCol, redRow)
        if (blueCol >= 0) mark(blueCol, blueRow)
        return FloorResult(
            obstacle, FloatArray(COLS * ROWS), floorY.toFloat(), floorU.toFloat(), floorV.toFloat(),
            FloatArray(3), 640, 480, 0, fy, fu, fv
        )
    }

    @Test
    fun locksOnTheNearestObjectAndFollowsItsColor() {
        val tr = ObjectTracker()
        // Roșu aproape, în dreapta: devine ținta
        val first = tr.track(scene(redCol = 30, redRow = 26))
        assertTrue(tr.locked)
        assertNotNull(first)
        assertTrue(first!!.bearing > 0.3f)
        // Apare un obstacol albastru mai aproape, în stânga: ținta rămâne obiectul roșu
        val next = tr.track(scene(redCol = 28, redRow = 22, blueCol = 8, blueRow = 27))
        assertNotNull(next)
        assertTrue("rămâne pe obiectul roșu", next!!.bearing > 0.2f)
    }

    @Test
    fun forgetsTheTargetAfterItIsGoneForAWhile() {
        val tr = ObjectTracker()
        tr.track(scene(redCol = 20, redRow = 26))
        assertTrue(tr.locked)
        val empty = scene(redCol = -10, redRow = -10, near = false)
        repeat(ObjectTracker.LOST_FRAMES + 1) { assertNull(tr.track(empty)) }
        assertFalse(tr.locked)
    }

    @Test
    fun followerIgnoresOtherObstaclesOnceLocked() {
        val f = ObjectFollower()
        f.decide(scene(redCol = 32, redRow = 24), 1000)
        // Obstacolul albastru e mai aproape și în stânga; robotul virează totuși spre dreapta, spre țintă
        val d = f.decide(scene(redCol = 32, redRow = 22, blueCol = 6, blueRow = 28), 1033)
        assertTrue(f.locked)
        assertTrue(d.turn > 0)
    }

    // ---------------- Urmărirea la tipul 2 ----------------

    @Test
    fun type2FollowPointsTheWheelsAtTheTarget() {
        val f = ObjectFollower()
        val d = f.decide(scene(redCol = 34, redRow = 16), 1000)
        val s = f.steering(d, 1f)
        assertTrue("roțile spre dreapta, spre țintă", s.steer > 0)
        assertTrue(s.speed > 0)
    }

    @Test
    fun type2FollowBacksOffStraight() {
        val f = ObjectFollower()
        // Ținta lipită de robot, puțin în dreapta: înapoi, dar fără roțile bracate invers
        val d = f.decide(scene(redCol = 22, redRow = 29), 1000)
        val s = f.steering(d, 1f)
        assertTrue(s.speed < 0)
        assertEquals(0f, s.steer, 0.001f)
    }

    @Test
    fun type2FollowCreepsToTurnTowardsASideTarget() {
        val f = ObjectFollower()
        val s = f.steering(Drive(0, 30), 1f)
        // Fără țintă nu se mișcă deloc
        assertEquals(0, s.speed)
        f.decide(scene(redCol = 36, redRow = 25), 1000)
        val creep = f.steering(Drive(0, 30), 1f)
        assertTrue(creep.steer > 0 && creep.speed > 0)
        assertTrue(abs(creep.speed) < 30)
    }
}

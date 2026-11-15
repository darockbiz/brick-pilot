package ro.awebdesign.brickpilot.vision.line

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import ro.awebdesign.brickpilot.testing.OpenCvForTests

/** Cadre reale de pe telefon: bandă pe parchet, rosturi și umbre. */
class RealFrameTest {

    companion object {
        // Banda neagră la scara cadrelor de 640 px: ~6,5 % din lățime jos, pe jumătate la marginea zonei analizate
        const val BAND = 42
        const val BAND_FAR = 19
    }

    init {
        OpenCvForTests.load()
    }

    private fun frame(name: String): Mat = Imgcodecs.imread("src/test/resources/frames/$name", Imgcodecs.IMREAD_GRAYSCALE)

    private fun show(r: LineResult) = r.positions.joinToString(" ") { if (it.isNaN()) "--" else "%.2f".format(it) }

    /** Parchetul real de pe mașină, cu benzile șterse: rosturile subțiri rămân. */
    private fun floorWithSeams(): Mat {
        val m = frame("tape_on_parquet.png")
        val tape = Mat()
        Imgproc.threshold(m, tape, 90.0, 255.0, Imgproc.THRESH_BINARY_INV)
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        Imgproc.morphologyEx(tape, tape, Imgproc.MORPH_OPEN, k)
        Imgproc.dilate(tape, tape, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0)))
        val around = Mat()
        Imgproc.medianBlur(m, around, 51)
        around.copyTo(m, tape)
        return m
    }

    // Pictează o bandă dreaptă, care se îngustează cu perspectiva
    private fun withTape(m: Mat, cx: Int, bottomWidth: Int, topWidth: Int): Mat {
        val top = (480 * LineDetector.ROI_TOP).toInt() - 30
        for (y in top until 480) {
            val half = (topWidth + (bottomWidth - topWidth) * (y - top) / (480 - top)) / 2.0
            for (x in (cx - half).toInt()..(cx + half).toInt()) m.put(y, x, byteArrayOf(30))
        }
        return m
    }

    @Test
    fun oldThinTapeIsNotTheBand() {
        // Cadru vechi de pe mașină, cu banda de 6-8 mm: în fața robotului (benzile de jos) nu e luată drept bandă
        val r = LineDetector { }.detectMat(frame("tape_on_parquet.png"), 0)
        assertTrue("a luat banda subțire drept bandă: ${show(r)}", r.positions.take(3).all { it.isNaN() })
    }

    /** Captură de pe telefon: bandă groasă jos în dreapta, cu un rost subțire lipit de ea. */
    private fun thickBandWithSeam(): Mat {
        val shot = Imgcodecs.imread("src/test/resources/frames/thick_band_with_seam.jpg")
        val view = shot.submat(362, 1780, 0, 1080)
        // Linia galbenă desenată de aplicație se șterge cu ce e în jur
        val hsv = Mat()
        Imgproc.cvtColor(view, hsv, Imgproc.COLOR_BGR2HSV)
        val yellow = Mat()
        Core.inRange(hsv, Scalar(20.0, 120.0, 150.0), Scalar(40.0, 255.0, 255.0), yellow)
        Imgproc.dilate(yellow, yellow, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
        val gray = Mat()
        Imgproc.cvtColor(view, gray, Imgproc.COLOR_BGR2GRAY)
        val around = Mat()
        Imgproc.medianBlur(gray, around, 31)
        around.copyTo(gray, yellow)
        return gray
    }

    @Test
    fun aThinSeamTouchingTheBandIsIgnored() {
        // Captură ținută în mână, aproape de podea: banda apare de 0,14 din lățime, mai lată decât o vede
        // robotul (0,04), deci poate fi respinsă ca obiect. Ce contează: linia nu sare niciodată pe rost
        val r = LineDetector { }.detectMat(thickBandWithSeam(), 0)
        var i = 0
        while (i < r.curve.size) {
            // Banda e doar jos în dreapta; rostul urcă pe mijloc, pe la x = 0
            assertTrue("linia a sărit pe rost la x=${r.curve[i]}, y=${r.curve[i + 1]}", r.curve[i] > 0.1f && r.curve[i + 1] > 0.75f)
            i += 2
        }
    }

    @Test
    fun seamsAloneAreNotALine() {
        val r = LineDetector { }.detectMat(floorWithSeams(), 0)
        assertTrue("a luat un rost drept linie: ${show(r)}", !r.found)
    }

    @Test
    fun seamsAndShadowsAreNotALine() {
        val r = LineDetector { }.detectMat(frame("seams_and_shadows.png"), 0)
        assertTrue("a luat un rost sau o umbră drept linie: ${show(r)}", !r.found)
    }

    @Test
    fun bandOnTheRealFloorIsFound() {
        val r = LineDetector { }.detectMat(withTape(floorWithSeams(), 320, BAND, BAND_FAR), 0)
        assertTrue("banda lipsește: ${show(r)}", r.positions.none { it.isNaN() })
        for (p in r.positions) assertEquals(0f, p, 0.05f)
    }

    @Test
    fun aSlightlyNarrowerBandIsStillFound() {
        // 80 % din lățimea benzii: marja de siguranță
        val r = LineDetector { }.detectMat(withTape(floorWithSeams(), 320, BAND * 8 / 10, BAND_FAR * 8 / 10), 0)
        assertTrue("banda puțin mai îngustă lipsește: ${show(r)}", r.positions.count { !it.isNaN() } >= 4)
        for (p in r.positions) if (!p.isNaN()) assertEquals(0f, p, 0.05f)
    }

    // Un obiect mare și negru pe podea (pantof, geantă, picior de mobilă), cu perspectivă
    private fun withBlackObject(m: Mat, cx: Int, bottomWidth: Int, topWidth: Int, fromY: Int): Mat {
        for (y in fromY until 480) {
            val half = (topWidth + (bottomWidth - topWidth) * (y - fromY) / (480 - fromY)) / 2.0
            for (x in (cx - half).toInt()..(cx + half).toInt()) if (x in 0 until 640) m.put(y, x, byteArrayOf(25))
        }
        return m
    }

    @Test
    fun theBlackLegFromThePhoneIsNotALine() {
        // Cadru salvat de telefon la un „salt” al liniei: piciorul / pantalonul negru, 0,14 din lățime
        val r = LineDetector { }.detectMat(frame("black_leg_jump.png"), 0)
        assertTrue("piciorul luat drept linie: ${show(r)}", !r.found)
    }

    @Test
    fun aLargeBlackObjectIsNotALine() {
        for (width in listOf(BAND * 3, BAND * 4)) {
            val r = LineDetector { }.detectMat(withBlackObject(floorWithSeams(), 400, width, width * 6 / 10, 260), 0)
            assertTrue("obiect lat de $width px luat drept linie: ${show(r)}", !r.found)
        }
    }

    @Test
    fun theBandWinsOverALargeBlackObjectNextToIt() {
        val m = withBlackObject(withTape(floorWithSeams(), 200, BAND, BAND_FAR), 480, BAND * 4, BAND * 5 / 2, 260)
        val r = LineDetector { }.detectMat(m, 0)
        assertTrue("banda lipsește: ${show(r)}", r.found)
        for (p in r.positions) if (!p.isNaN()) assertTrue("a ales obiectul: ${show(r)}", p < 0f)
    }

    @Test
    fun aTapeThreeTimesNarrowerIsIgnored() {
        val r = LineDetector { }.detectMat(withTape(floorWithSeams(), 320, BAND / 3, BAND_FAR / 3), 0)
        assertTrue("a luat o bandă de trei ori mai îngustă: ${show(r)}", !r.found)
    }

    @Test
    fun seamsDoNotReplaceALostTape() {
        val d = LineDetector { }
        assertTrue(d.detectMat(withTape(floorWithSeams(), 320, BAND, BAND_FAR), 0).found)
        // Banda iese din imagine, rămân rosturile
        val r = d.detectMat(floorWithSeams(), 33)
        assertTrue("a sărit pe un rost: ${show(r)}", !r.found)
    }

    @Test
    fun tapeThroughAShadowIsNotLost() {
        // O umbră largă peste jumătate din podea, banda trece prin ea
        val m = withTape(floorWithSeams(), 320, BAND, BAND_FAR)
        val shadow = m.submat(200, 480, 280, 640)
        val darker = Mat()
        shadow.convertTo(darker, -1, 0.6, 0.0)
        darker.copyTo(shadow)
        val r = LineDetector { }.detectMat(m, 0)
        assertTrue("linia s-a pierdut în umbră: ${show(r)}", r.positions.count { !it.isNaN() } >= 3)
        for (p in r.positions) if (!p.isNaN()) assertEquals(0f, p, 0.06f)
    }

    // ---------------- Poza de referință: banda neagră pe parchet, cu rosturi și o umbră ----------------

    private fun reference(): Mat = frame("black_band_reference.jpg")

    @Test
    fun referenceBandIsFoundOnEveryRow() {
        val r = LineDetector { }.detectMat(reference(), 0)
        assertTrue("banda lipsește pe unele rânduri: ${show(r)}", r.positions.none { it.isNaN() })
        // Banda e aproape de mijloc: x 365..400 din 768
        for (p in r.positions) assertEquals(-0.02f, p, 0.06f)
    }

    @Test
    fun referenceLineStaysOnTheBand() {
        val r = LineDetector { }.detectMat(reference(), 0)
        var i = 0
        while (i < r.curve.size) {
            assertEquals("linia a ieșit de pe bandă la y=${r.curve[i + 1]}", -0.02f, r.curve[i], 0.1f)
            i += 2
        }
    }

    @Test
    fun referenceFloorWithoutTheBandIsEmpty() {
        // Aceeași podea, cu banda ștearsă: rămân rosturile și umbra, care nu sunt o bandă
        val m = reference()
        val tape = Mat()
        Imgproc.threshold(m, tape, 90.0, 255.0, Imgproc.THRESH_BINARY_INV)
        Imgproc.morphologyEx(tape, tape, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
        // Lat pe orizontală: acoperă și reflexiile de pe bandă, care sunt mai deschise decât pragul
        Imgproc.dilate(tape, tape, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(61.0, 25.0)))
        // Banda se umple cu podeaua din jur
        org.opencv.photo.Photo.inpaint(m.clone(), tape, m, 15.0, org.opencv.photo.Photo.INPAINT_TELEA)
        val r = LineDetector { }.detectMat(m, 0)
        assertTrue("a luat un rost sau umbra drept bandă: ${show(r)}", !r.found)
    }

    // ---------------- Cadre salvate de robot în clipa în care „pierdea” linia (banda se vede clar) ----------------

    @Test
    fun theBandSeenByTheRobotIsFound() {
        // Ultima poziție bună înainte de fiecare cadru: +0,53, +0,93, +0,91
        for ((name, last) in listOf("robot_band_1.png" to 0.53f, "robot_band_2.png" to 0.93f, "robot_band_3.png" to 0.91f)) {
            val r = LineDetector { }.detectMat(frame(name), 0)
            assertTrue("$name: banda lipsește", r.found)
            assertEquals("$name: ${show(r)}", last, r.positions[0], 0.15f)
        }
    }
}

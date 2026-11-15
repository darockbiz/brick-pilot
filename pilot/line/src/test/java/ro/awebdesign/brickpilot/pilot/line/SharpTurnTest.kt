package ro.awebdesign.brickpilot.pilot.line

import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import ro.awebdesign.brickpilot.testing.OpenCvForTests
import ro.awebdesign.brickpilot.vision.line.LineDetector
import ro.awebdesign.brickpilot.vision.line.LineResult

/**
 * Captură de pe telefon (mașina de tip 2): banda intră jos în dreapta și cotește strâns la stânga, aproape
 * orizontal. Citită pe rânduri, linia părea ușor în dreapta (+0,19), iar mașina mergea înainte, pierdea
 * banda, dădea înapoi și tot așa.
 */
class SharpTurnTest {

    init {
        OpenCvForTests.load()
    }

    /** Doar imaginea camerei din captură, cu linia galbenă desenată de aplicație ștearsă. */
    private fun frame(): Mat {
        val shot = Imgcodecs.imread("src/test/resources/frames/sharp_left_turn.jpg")
        val view = shot.submat(0, 918, 632, 1856)
        val hsv = Mat()
        Imgproc.cvtColor(view, hsv, Imgproc.COLOR_BGR2HSV)
        val yellow = Mat()
        Core.inRange(hsv, Scalar(20.0, 120.0, 150.0), Scalar(40.0, 255.0, 255.0), yellow)
        Imgproc.dilate(yellow, yellow, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
        val gray = Mat()
        Imgproc.cvtColor(view, gray, Imgproc.COLOR_BGR2GRAY)
        org.opencv.photo.Photo.inpaint(gray.clone(), yellow, gray, 9.0, org.opencv.photo.Photo.INPAINT_TELEA)
        return gray
    }

    private fun show(r: LineResult) = r.positions.joinToString(" ") { if (it.isNaN()) "--" else "%.2f".format(it) }

    @Test
    fun theBandIsFollowedAroundTheCornerToTheLeft() {
        val r = LineDetector { }.detectMat(frame(), 0)
        assertTrue("banda lipsește", r.found)
        // Jos banda e în dreapta; mai departe pe ea, tot mai spre stânga (pe rânduri, toate erau în dreapta)
        val seen = r.positions.filter { !it.isNaN() }
        assertTrue("pozițiile nu merg spre stânga: ${show(r)}", seen.zipWithNext().all { (a, b) -> b < a })
        assertTrue("pozițiile nu merg spre stânga: ${show(r)}", seen.last() < seen.first() - 0.4f)
        val endX = r.curve[r.curve.size - 2]
        assertTrue("traseul nu ajunge în stânga: x = $endX", endX < -0.5f)
    }

    @Test
    fun theSteeringCarTurnsLeft() {
        val r = LineDetector { }.detectMat(frame(), 0)
        val c = LineSteerController().also { it.speedFactor = 0.4f + 1.6f * 0.75f }
        val cmd = c.decide(r, 1000)
        assertTrue("virează la dreapta sau drept: ${cmd.steer}", cmd.steer < -0.1f)
    }
}

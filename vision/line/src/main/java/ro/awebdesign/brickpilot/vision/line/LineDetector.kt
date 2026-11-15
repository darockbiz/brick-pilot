package ro.awebdesign.brickpilot.vision.line

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import ro.awebdesign.brickpilot.vision.GroundView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Linia găsită într-un cadru.
 * positions: poziția liniei pe benzile din BAND_Y, -1 stânga .. 1 dreapta, NaN unde lipsește.
 * curve: linia din imagine, perechi (x -1..1, y 0..1 de sus în jos), pentru desen.
 * ground: aceeași linie văzută de sus, perechi (lateral -1..1, înainte 0..1); robotul e la (0, 0).
 */
class LineResult(
    val positions: FloatArray,
    val frameWidth: Int,
    val frameHeight: Int,
    val timestampMs: Long,
    val curve: FloatArray = FloatArray(0),
    val ground: FloatArray = FloatArray(0)
) {
    val found get() = positions.any { !it.isNaN() }
}

/**
 * Găsește banda neagră de pe podea, cu OpenCV:
 * 1. prag adaptiv + „cu adevărat negru”, cu histerezis: reflexiile de pe bandă rămân, umbrele largi
 *    și lumina inegală nu contează;
 * 2. rămân doar zonele în care încape o elipsă de 70 % din lățimea benzii (scalată cu perspectiva):
 *    rosturile de parchet, zgârieturile și petele dispar, curbele rămân întregi;
 * 3. componente conexe: candidatul trebuie să arate ca o bandă, cu lățimea benzii și margini paralele
 *    pe toată lungimea, și să fie mai închis decât podeaua de ambele părți (nu marginea unei umbre);
 * 4. dintre candidați câștigă cel care pornește din fața robotului și e cel mai aproape de linia
 *    din cadrul anterior;
 * 5. banda aleasă e urmărită de-a lungul ei, de jos, oricât ar coti (și în unghi drept);
 * 6. linia aleasă e trecută în vederea de sus (perspectivă), ca regulatorul să știe geometria reală.
 */
class LineDetector(private val onResult: (LineResult) -> Unit) : ImageAnalysis.Analyzer {

    // Cât de îngustă poate fi banda față de BAND_WIDTH (reglabil pentru teste)
    internal var minBandRatio = MIN_BAND_RATIO

    private val gray = Mat()
    private val upright = Mat()
    private val small = Mat()
    private val blurred = Mat()
    private val binary = Mat()
    private val dark = Mat()
    private val labels = Mat()
    private val stats = Mat()
    private val centroids = Mat()
    private val openKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
    private val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
    private val opened = Mat()
    private val stripOut = Mat()
    // Cadrul analizat înainte de cel curent, pentru diagnostic
    private val previous = Mat()

    /**
     * Diagnostic: salvează cadrul de dinainte și pe cel curent ca imagini (de chemat din onResult, pe același
     * fir). Așa un salt al liniei văzut pe robot se poate reface pe calculator, pe aceleași imagini.
     */
    fun saveRecent(dir: java.io.File, tag: String) {
        dir.mkdirs()
        if (!previous.empty()) org.opencv.imgcodecs.Imgcodecs.imwrite(java.io.File(dir, "$tag-a.png").path, previous)
        if (!upright.empty()) org.opencv.imgcodecs.Imgcodecs.imwrite(java.io.File(dir, "$tag-b.png").path, upright)
    }
    private val nearDark = Mat()
    private val weak = Mat()
    private var nearKernelMat: Mat? = null
    private var nearKernelWidth = -1

    private fun nearKernel(w: Int): Mat {
        if (w != nearKernelWidth) {
            nearKernelMat?.release()
            val k = max(3, (w * BAND_WIDTH * 0.5).roundToInt())
            nearKernelMat = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble()))
            nearKernelWidth = w
        }
        return nearKernelMat!!
    }

    // Unde a pornit linia (jos, în fața robotului) în cadrul anterior, -1..1
    private var lastBottomX = Float.NaN
    private var missedFrames = 0
    private var lockedThickness = Double.NaN
    internal var thicknessLock = true
    private var lastMeasuredWidth = Double.NaN

    /** Diagnostic: de ce au fost respinși candidații în ultimul cadru (doar pentru jurnal). */
    @Volatile var lastRejects = ""
        private set

    fun reset() {
        lastBottomX = Float.NaN
        missedFrames = 0
        lockedThickness = Double.NaN
    }

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            val w = image.width
            val h = image.height
            val buf = plane.buffer
            val row = ByteArray(w)
            if (gray.rows() != h || gray.cols() != w) gray.create(h, w, CvType.CV_8UC1)
            // Doar luminanța: o linie neagră se vede clar în Y
            for (y in 0 until h) {
                buf.position(y * plane.rowStride)
                if (plane.pixelStride == 1) {
                    buf.get(row, 0, w)
                } else {
                    for (x in 0 until w) row[x] = buf.get(y * plane.rowStride + x * plane.pixelStride)
                }
                gray.put(y, 0, row)
            }
            when (image.imageInfo.rotationDegrees) {
                90 -> Core.rotate(gray, upright, Core.ROTATE_90_CLOCKWISE)
                180 -> Core.rotate(gray, upright, Core.ROTATE_180)
                270 -> Core.rotate(gray, upright, Core.ROTATE_90_COUNTERCLOCKWISE)
                else -> gray.copyTo(upright)
            }
            onResult(detectMat(upright, System.currentTimeMillis()))
            upright.copyTo(previous)
        } finally {
            image.close()
        }
    }

    /** Pentru teste: lum(x, y) dă luminanța 0..255 în cadrul văzut drept. Întoarce pozițiile pe benzi. */
    fun detect(width: Int, height: Int, lum: (Int, Int) -> Int): FloatArray = detectFull(width, height, lum).positions

    fun detectFull(width: Int, height: Int, lum: (Int, Int) -> Int): LineResult {
        val m = Mat(height, width, CvType.CV_8UC1)
        val row = ByteArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = lum(x, y).coerceIn(0, 255).toByte()
            m.put(y, 0, row)
        }
        val r = detectMat(m, 0)
        m.release()
        return r
    }

    /** Cadrul drept (luminanță), de orice mărime. */
    fun detectMat(frame: Mat, timestampMs: Long): LineResult {
        val fw = frame.cols()
        val fh = frame.rows()
        val w = WORK_WIDTH
        val h = (fh * WORK_WIDTH.toFloat() / fw).roundToInt()
        Imgproc.resize(frame, small, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val top = (h * ROI_TOP).toInt()
        val roi = small.submat(top, h, 0, w)
        val rh = h - top

        Imgproc.GaussianBlur(roi, blurred, Size(3.0, 3.0), 0.0)
        val block = (w * ADAPTIVE_BLOCK).toInt() or 1
        Imgproc.adaptiveThreshold(
            blurred, binary, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, block, ADAPTIVE_C
        )
        // Linia e cu adevărat neagră: mult mai închisă decât podeaua. Umbrele și plăcile gri
        // nu ajung aici, deci nu se mai lipesc de linie într-un singur bloc
        val samples = ByteArray(w * rh)
        blurred.get(0, 0, samples)
        val sorted = IntArray(samples.size / MEDIAN_STEP) { samples[it * MEDIAN_STEP].toInt() and 0xFF }
        sorted.sort()
        val floor = sorted[sorted.size * FLOOR_PERCENTILE / 100].toDouble()
        Imgproc.threshold(blurred, dark, floor * DARK_RATIO, 255.0, Imgproc.THRESH_BINARY_INV)
        // Histerezis: reflexiile de pe bandă sunt doar „închise”, nu negre. Le păstrăm doar lângă un
        // pixel negru (la cel mult o jumătate de bandă), ca banda să nu se îngusteze sau să se rupă acolo;
        // o umbră departe de bandă rămâne afară
        Imgproc.dilate(dark, nearDark, nearKernel(w))
        Imgproc.threshold(blurred, weak, floor * WEAK_RATIO, 255.0, Imgproc.THRESH_BINARY_INV)
        Core.bitwise_and(weak, nearDark, weak)
        Core.bitwise_or(dark, weak, dark)
        Core.bitwise_and(binary, dark, binary)
        Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_OPEN, openKernel)
        Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_CLOSE, closeKernel)
        // Tot ce e mai îngust decât banda dispare aici, înainte de componente: un rost lipit de bandă
        // ar fi altfel un singur obiect cu ea și linia ar sări pe el
        keepBandWide(binary, w, rh)

        val n = Imgproc.connectedComponentsWithStats(binary, labels, stats, centroids, 8)
        val gb = ByteArray(w * rh)
        blurred.get(0, 0, gb)
        val lb = IntArray(w * rh)
        labels.get(0, 0, lb)

        var rejArea = 0
        var rejSpan = 0
        var rejThick = 0
        var rejLock = 0
        var rejWidth = 0
        var rejSides = 0
        val widthsSeen = StringBuilder()
        var best = -1
        var bestScore = Float.NEGATIVE_INFINITY
        var bestRows: FloatArray? = null
        var bestThickness = 0.0
        for (label in 1 until n) {
            val area = stats.get(label, Imgproc.CC_STAT_AREA)[0]
            val bw = stats.get(label, Imgproc.CC_STAT_WIDTH)[0]
            val bh = stats.get(label, Imgproc.CC_STAT_HEIGHT)[0]
            val by = stats.get(label, Imgproc.CC_STAT_TOP)[0]
            if (area < w * rh * MIN_AREA) { rejArea++; continue }
            // O linie se întinde pe o bună parte din înălțime; o pată sau un capăt de linie, nu
            if (bh < rh * MIN_SPAN) { rejSpan++; continue }
            // Grosimea medie: aria împărțită la lungime. Prea groasă = umbră, mobilă, nu bandă
            val thickness = area / max(1.0, hypot(bw, bh))
            if (thickness > w * MAX_THICKNESS) { rejThick++; continue }
            // Odată prinsă linia, ținem minte cât e de groasă: un rost mult mai subțire nu o poate înlocui
            if (thicknessLock && !lockedThickness.isNaN() && thickness < lockedThickness * LOCK_MIN_RATIO) { rejLock++; continue }

            val rows = rowCenters(lb, label, w, rh)
            lastMeasuredWidth = Double.NaN
            // O bandă: două margini aproape paralele, la lățimea benzii (cu perspectivă), și în curbe
            val bandWidth = bandWidth(lb, label, w, rh, rows)
            widthsSeen.append(" %.3f".format(lastMeasuredWidth))
            if (bandWidth.isNaN()) { rejWidth++; continue }
            if (!darkerThanBothSides(gb, lb, label, w, rh)) { rejSides++; continue }

            val bottomRow = (by + bh).toInt()
            val bottomX = lowestCenter(rows)
            // Pornește din fața robotului și are lățimea benzii: mult mai probabil să fie linia noastră
            var score = bh.toFloat() / rh + (if (bottomRow >= rh - rh * BOTTOM_ZONE) 1f else 0f) -
                abs(ln(bandWidth / BAND_WIDTH)).toFloat() * WIDTH_WEIGHT
            if (!lastBottomX.isNaN() && !bottomX.isNaN()) score -= abs(bottomX - lastBottomX) / w * 2f * TRACK_WEIGHT
            if (score > bestScore) {
                bestScore = score
                best = label
                bestRows = rows
                bestThickness = thickness
            }
        }
        roi.release()
        lastRejects = "candidați ${n - 1}: mici $rejArea, scurți $rejSpan, prea groși $rejThick, " +
            "sub grosimea ținută minte $rejLock (%.1f), lățime greșită $rejWidth, nu mai închiși ca podeaua $rejSides; lățimi$widthsSeen".format(lockedThickness)

        val positions = FloatArray(BAND_Y.size) { Float.NaN }
        val rows = bestRows
        if (best < 0 || rows == null) {
            if (++missedFrames > FORGET_AFTER_FRAMES) {
                lastBottomX = Float.NaN
                lockedThickness = Double.NaN
            }
            return LineResult(positions, fw, fh, timestampMs)
        }
        missedFrames = 0
        lastBottomX = lowestCenter(rows)
        lockedThickness = if (lockedThickness.isNaN()) bestThickness else lockedThickness + LOCK_ADAPT * (bestThickness - lockedThickness)

        // Banda urmărită de-a lungul ei, de unde intră jos. Citită pe rânduri, o bandă care cotește într-o
        // parte (aproape orizontală) dădea pe fiecare rând mijlocul bucății orizontale: linia părea la centru
        // sau chiar în partea opusă, iar robotul nu afla că trebuie să vireze
        val path = tracePath(lb, best, w, rh, rows)
        val lengths = DoubleArray(path.size)
        for (i in 1 until path.size) lengths[i] = lengths[i - 1] + hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y)
        val startY = path.firstOrNull()?.y ?: 0.0
        for (b in BAND_Y.indices) {
            // Cât de departe pe bandă e rândul benzii, pentru o bandă dreaptă care urcă vertical
            val ry = (h * BAND_Y[b]).toInt() - top
            val along = startY - ry
            positions[b] = if (along < -BAND_SEARCH || path.isEmpty()) Float.NaN else {
                val p = pointAt(path, lengths, maxOf(0.0, along))
                if (p == null) Float.NaN else (p.x / w * 2.0 - 1.0).toFloat()
            }
        }

        // Linia în imagine și văzută de sus, tot de-a lungul benzii
        val pts = ArrayList<Point>()
        val curve = ArrayList<Float>()
        for (p in path) {
            pts.add(Point(p.x, p.y + top))
            curve.add((p.x / w * 2.0 - 1.0).toFloat())
            curve.add(((p.y + top) / h).toFloat())
        }
        val ground = if (pts.size >= 2) GroundView.toGround(pts, w, h, top) else FloatArray(0)
        return LineResult(positions, fw, fh, timestampMs, curve.toFloatArray(), ground)
    }

    // Centrul liniei pe fiecare rând al zonei analizate (în pixeli din imaginea mică), NaN unde lipsește
    private fun rowCenters(lb: IntArray, label: Int, w: Int, rh: Int): FloatArray {
        val out = FloatArray(rh) { Float.NaN }
        // De jos în sus: într-o curbă în U un rând taie linia de două ori; rămânem pe ramura de dedesubt
        var prev = if (lastBottomX.isNaN()) w / 2f else lastBottomX
        for (y in rh - 1 downTo 0) {
            val base = y * w
            var best = Float.NaN
            var x = 0
            while (x < w) {
                if (lb[base + x] != label) {
                    x++
                    continue
                }
                val start = x
                while (x < w && lb[base + x] == label) x++
                val center = (start + x - 1) / 2f
                if (best.isNaN() || abs(center - prev) < abs(best - prev)) best = center
            }
            if (!best.isNaN()) {
                out[y] = best
                prev = best
            }
        }
        return out
    }

    /**
     * Mijlocul benzii, de jos (de unde intră în imagine) până unde se termină, oricât ar coti. La fiecare
     * pas privește un evantai de direcții (±TRACE_FAN_DEG față de direcția de mers) la distanța unui pas și
     * merge spre mijlocul porțiunii care cade pe bandă. Puncte (x, y) în pixelii zonei analizate.
     */
    private fun tracePath(lb: IntArray, label: Int, w: Int, rh: Int, rows: FloatArray): List<Point> {
        val out = ArrayList<Point>()
        val y0 = rows.indices.reversed().firstOrNull { !rows[it].isNaN() } ?: return out
        var x = rows[y0].toDouble()
        var y = y0.toDouble()
        out.add(Point(x, y))
        var dx = 0.0
        var dy = -1.0
        val fan = Math.toRadians(TRACE_FAN_DEG)
        val stepAngle = Math.toRadians(TRACE_ANGLE_STEP_DEG)
        val count = (2 * fan / stepAngle).toInt() + 1
        val hits = BooleanArray(count)
        var travelled = 0.0
        while (out.size < MAX_TRACE_POINTS && travelled < 3.0 * (w + rh)) {
            val step = (w * BAND_WIDTH * perspectiveScale(y.toInt().coerceIn(0, rh - 1), rh) * TRACE_STEP_RATIO)
                .coerceIn(TRACE_STEP_MIN, TRACE_STEP_MAX)
            for (i in 0 until count) {
                val a = -fan + i * stepAngle
                val vx = dx * cos(a) - dy * sin(a)
                val vy = dx * sin(a) + dy * cos(a)
                val px = (x + step * vx).roundToInt()
                val py = (y + step * vy).roundToInt()
                hits[i] = px in 0 until w && py in 0 until rh && lb[py * w + px] == label &&
                    !visited(out, px.toDouble(), py.toDouble(), step)
            }
            // Cea mai lungă porțiune continuă de direcții care cad pe bandă; mijlocul ei e mijlocul benzii
            var bestStart = -1
            var bestLen = 0
            var i = 0
            while (i < count) {
                if (!hits[i]) { i++; continue }
                val s = i
                while (i < count && hits[i]) i++
                if (i - s > bestLen) { bestLen = i - s; bestStart = s }
            }
            if (bestLen == 0) break
            val a = -fan + (bestStart + (bestLen - 1) / 2.0) * stepAngle
            val nx = dx * cos(a) - dy * sin(a)
            val ny = dx * sin(a) + dy * cos(a)
            dx = nx
            dy = ny
            x += step * dx
            y += step * dy
            travelled += step
            out.add(Point(x, y))
        }
        return out
    }

    /** Lângă un punct deja parcurs (fără ultimele două): la capătul benzii traseul s-ar întoarce pe ea. */
    private fun visited(path: List<Point>, x: Double, y: Double, step: Double): Boolean {
        for (i in 0 until path.size - 2) {
            if (hypot(path[i].x - x, path[i].y - y) < step * 0.9) return true
        }
        return false
    }

    /** Punctul de pe traseu la distanța along de la început, sau null dacă traseul e mai scurt. */
    private fun pointAt(path: List<Point>, lengths: DoubleArray, along: Double): Point? {
        if (path.size == 1) return if (along <= BAND_SEARCH) path[0] else null
        if (along > lengths.last()) return null
        var i = 1
        while (i < path.size - 1 && lengths[i] < along) i++
        val seg = lengths[i] - lengths[i - 1]
        val t = if (seg <= 0.0) 0.0 else ((along - lengths[i - 1]) / seg).coerceIn(0.0, 1.0)
        return Point(path[i - 1].x + t * (path[i].x - path[i - 1].x), path[i - 1].y + t * (path[i].y - path[i - 1].y))
    }

    /** Cât de lată apare podeaua pe rândul y al zonei analizate față de rândul de jos (perspectivă). */
    private fun perspectiveScale(y: Int, rh: Int): Double {
        val near = 2.0 * GroundView.TOP_HALF_WIDTH
        return near + (1.0 - near) * y / max(1, rh - 1)
    }

    /**
     * Păstrează doar zonele negre în care încape o elipsă cât MIN_BAND_RATIO din lățimea benzii.
     * Elipsa se micșorează spre partea de sus, ca banda văzută în perspectivă, și încape în bandă
     * oricum ar fi întoarsă, deci și în curbe. Rosturile, zgârieturile și petele mici dispar.
     */
    private fun keepBandWide(mask: Mat, w: Int, rh: Int) {
        mask.copyTo(stripOut)
        val strips = BAND_STRIPS
        for (s in 0 until strips) {
            val a = rh * s / strips
            val b = rh * (s + 1) / strips
            val scale = perspectiveScale((a + b) / 2, rh)
            val kw = max(3, (w * BAND_WIDTH * minBandRatio * scale).roundToInt())
            val kh = max(3, (kw * VERTICAL_SQUASH).roundToInt())
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kw.toDouble(), kh.toDouble()))
            // Fâșia plus o margine, ca elipsa să vadă și rândurile vecine
            val from = max(0, a - kh)
            val to = min(rh, b + kh)
            val src = mask.submat(from, to, 0, w)
            // Întâi umplem reflexiile și zgârieturile deschise de pe bandă, apoi păstrăm ce e destul de lat
            val fill = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE, Size(max(3, kw / 2).toDouble(), max(3, kh / 2).toDouble())
            )
            Imgproc.morphologyEx(src, opened, Imgproc.MORPH_CLOSE, fill)
            Imgproc.morphologyEx(opened, opened, Imgproc.MORPH_OPEN, kernel)
            fill.release()
            opened.submat(a - from, b - from, 0, w).copyTo(stripOut.submat(a, b, 0, w))
            src.release()
            kernel.release()
        }
        stripOut.copyTo(mask)
    }

    /**
     * Lățimea perpendiculară a candidatului, ca fracție din lățimea cadrului la rândul de jos (mediana pe rânduri),
     * sau NaN dacă nu arată ca o bandă: prea îngust, prea lat sau cu margini care nu merg paralel.
     * Pe fiecare rând, bucata orizontală tăiată din bandă e mai lungă când banda e înclinată; panta locală
     * a centrelor corectează asta, deci și o curbă își păstrează lățimea.
     */
    private fun bandWidth(lb: IntArray, label: Int, w: Int, rh: Int, rows: FloatArray): Double {
        val widths = ArrayList<Double>()
        var y = 0
        while (y < rh) {
            val c = rows[y]
            val up = rows.getOrNull(y - SLOPE_SPAN) ?: Float.NaN
            val down = rows.getOrNull(y + SLOPE_SPAN) ?: Float.NaN
            if (!c.isNaN() && !up.isNaN() && !down.isNaN()) {
                val cx = c.roundToInt().coerceIn(0, w - 1)
                if (lb[y * w + cx] == label) {
                    var l = cx
                    var r = cx
                    while (l > 0 && lb[y * w + l - 1] == label) l--
                    while (r < w - 1 && lb[y * w + r + 1] == label) r++
                    // O bucată care atinge marginea cadrului e tăiată; nu-i știm lățimea
                    if (l > 0 && r < w - 1) {
                        val slope = (down - up) / (2.0 * SLOPE_SPAN)
                        val perpendicular = (r - l + 1) / sqrt(1.0 + slope * slope)
                        widths.add(perpendicular / (w * perspectiveScale(y, rh)))
                    }
                }
            }
            y += BAND_ROW_STEP
        }
        if (widths.size < MIN_BAND_ROWS) return Double.NaN
        widths.sort()
        val median = widths[widths.size / 2]
        lastMeasuredWidth = median
        if (median < BAND_WIDTH * minBandRatio || median > BAND_WIDTH * MAX_BAND_RATIO) return Double.NaN
        val parallel = widths.count { it >= median * PARALLEL_LOW && it <= median * PARALLEL_HIGH }
        return if (parallel >= widths.size * PARALLEL_OK) median else Double.NaN
    }

    /**
     * O bandă e mai închisă decât podeaua de ambele părți. Marginea unei umbre e închisă doar pe o
     * parte, iar pragul adaptiv o marchează totuși ca o fâșie; aici o eliminăm.
     */
    private fun darkerThanBothSides(gb: ByteArray, lb: IntArray, label: Int, w: Int, rh: Int): Boolean {
        var checked = 0
        var good = 0
        var y = 0
        while (y < rh) {
            // Capetele liniei pe acest rând: în curbă linia poate fi lungă pe orizontală, deci comparăm
            // cu podeaua de dincolo de capete, nu la o distanță fixă de centru
            var first = -1
            var last = -1
            var sum = 0
            var cnt = 0
            for (x in 0 until w) {
                if (lb[y * w + x] == label) {
                    if (first < 0) first = x
                    last = x
                    sum += gb[y * w + x].toInt() and 0xFF
                    cnt++
                }
            }
            if (cnt > 0) {
                val inside = sum / cnt
                val l = first - SIDE_GAP
                val r = last + SIDE_GAP
                val left = if (l >= 0) gb[y * w + l].toInt() and 0xFF else -1
                val right = if (r < w) gb[y * w + r].toInt() and 0xFF else -1
                if (left >= 0 || right >= 0) {
                    checked++
                    val okL = left < 0 || left - inside >= SIDE_CONTRAST
                    val okR = right < 0 || right - inside >= SIDE_CONTRAST
                    if (okL && okR) good++
                }
            }
            y += 4
        }
        return checked > 0 && good >= checked * SIDE_OK_FRACTION
    }

    private fun lowestCenter(rows: FloatArray): Float {
        for (y in rows.indices.reversed()) if (!rows[y].isNaN()) return rows[y]
        return Float.NaN
    }

    companion object {
        // Benzile, ca fracție din înălțimea cadrului, de jos în sus (pentru desen și regulatorul simplu)
        val BAND_Y = floatArrayOf(0.95f, 0.85f, 0.75f, 0.65f, 0.55f)
        const val WORK_WIDTH = 480
        // Partea de sus a cadrului e prea departe; analizăm de aici în jos
        const val ROI_TOP = 0.45f
        // Fereastra pragului adaptiv, din lățime, și cât de închis trebuie să fie un pixel față de ea
        const val ADAPTIVE_BLOCK = 0.3f
        const val ADAPTIVE_C = 12.0
        // Linia e sub această fracție din luminozitatea podelei
        const val DARK_RATIO = 0.55
        // Reflexiile de pe bandă: sub această fracție, dar doar lângă pixeli negri
        const val WEAK_RATIO = 0.8
        // Podeaua e luată din zona luminoasă a imaginii: obiectele închise din cadru nu o trag în jos
        const val FLOOR_PERCENTILE = 70
        const val MEDIAN_STEP = 16
        const val MIN_AREA = 0.002
        // Linia trebuie să acopere cel puțin atât din înălțimea zonei analizate
        const val MIN_SPAN = 0.2
        const val MAX_THICKNESS = 0.2
        // Lățimea benzii negre pe rândul de jos, ca fracție din lățimea cadrului (măsurată pe poza de
        // referință și pe un cadru de pe robot: ~30 px din 480)
        const val BAND_WIDTH = 0.065
        // Se acceptă o bandă mai îngustă (camera prinsă mai jos sau mai înclinată o vede mai subțire), dar nu un rost
        // sau o bandă de două ori mai îngustă. Cu 0,7, pe cadrele salvate de robot banda clar vizibilă era
        // respinsă și robotul „pierdea” linia: 28 din 36 de cadre găsite, cu 0,55: 32 (lipsesc doar cele mișcate)
        const val MIN_BAND_RATIO = 0.55
        // Cel mult atât de lată: pe cadrele de pe robot banda are 0,039-0,044 din lățime, în poza de referință
        // 0,078; un picior / pantalon negru care trecea drept linie avea 0,140-0,171 (cu 3,5 se accepta până la 0,227; 2,0 = 0,130)
        const val MAX_BAND_RATIO = 2.0
        // Pe verticală podeaua apare mai turtită decât pe orizontală; contează când banda merge într-o parte
        const val VERTICAL_SQUASH = 0.6
        const val BAND_STRIPS = 4
        // Marginile benzii sunt paralele: majoritatea rândurilor au lățimea apropiată de mediană
        const val PARALLEL_LOW = 0.6
        const val PARALLEL_HIGH = 1.6
        const val PARALLEL_OK = 0.6
        const val SLOPE_SPAN = 6
        const val BAND_ROW_STEP = 3
        const val MIN_BAND_ROWS = 5
        const val WIDTH_WEIGHT = 0.5f
        const val SIDE_GAP = 7
        const val SIDE_CONTRAST = 40
        const val SIDE_OK_FRACTION = 0.6
        const val BOTTOM_ZONE = 0.25
        const val TRACK_WEIGHT = 0.8f
        // Cât de subțire poate fi un candidat față de linia urmărită și cât de repede se adaptează grosimea
        const val LOCK_MIN_RATIO = 0.55
        const val LOCK_ADAPT = 0.05
        const val FORGET_AFTER_FRAMES = 45
        const val BAND_SEARCH = 4
        // Urmărirea benzii: pasul (din lățimea benzii), evantaiul de direcții și câte puncte cel mult
        const val TRACE_STEP_RATIO = 0.6
        const val TRACE_STEP_MIN = 4.0
        const val TRACE_STEP_MAX = 20.0
        const val TRACE_FAN_DEG = 100.0
        const val TRACE_ANGLE_STEP_DEG = 4.0
        const val MAX_TRACE_POINTS = 200
    }
}

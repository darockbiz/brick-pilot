package ro.awebdesign.brickpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.awebdesign.brickpilot.drive.Drive
import ro.awebdesign.brickpilot.drive.LineRecovery
import ro.awebdesign.brickpilot.drive.Move
import ro.awebdesign.brickpilot.hub.cada.CadaHubController
import ro.awebdesign.brickpilot.hub.cada.TrackMixer
import ro.awebdesign.brickpilot.hub.cada.TrackMixer.Motion
import ro.awebdesign.brickpilot.pilot.line.LineFollower
import ro.awebdesign.brickpilot.vision.line.LineResult
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tan

/** Șenilata CaDA C83001..C83003: drept sau rotire pe loc cu șenilele în sensuri opuse, fiecare din sliderul lui. */
class TrackDriveTest {

    private val mixer = TrackMixer()

    /** Factorul pentru sliderul la pct %. */
    private fun f(pct: Int) = 0.4f + 1.6f * pct / 100f

    private fun mix(forward: Int, turn: Int, now: Long = 0L, speed: Float = f(60), turnF: Float = f(60)) =
        mixer.mix(Drive(forward, turn), speed, turnF, invertA = false, invertB = false, nowMs = now)

    // ---------------- Drept și rotire pe loc ----------------

    @Test
    fun straightAheadDrivesBothTracksEqually() {
        val p = mix(70, 0, speed = 2f)
        assertEquals(TrackMixer.FORWARD_MAX, p.a)
        assertEquals(TrackMixer.FORWARD_MAX, p.b)
        assertEquals(Motion.STRAIGHT, mixer.motion)
    }

    @Test
    fun smallCorrectionsStayStraight() {
        val p = mix(80, 10)
        assertEquals(p.a, p.b)
    }

    @Test
    fun mediumCorrectionsStayStraightToo() {
        // Raport 0,6: înainte devenea rotire pe loc, iar pe linia dreaptă robotul mergea în zig-zag
        val p = mix(40, 24)
        assertEquals(Motion.STRAIGHT, mixer.motion)
        assertEquals(p.a, p.b)
    }

    @Test
    fun aCurveSpinsWithTheTracksInOppositeDirections() {
        // Curba la dreapta: stânga înainte, dreapta înapoi, cu aceeași putere
        val right = mix(30, 40)
        assertEquals(Motion.PIVOT_RIGHT, mixer.motion)
        assertTrue(right.a > 0)
        assertEquals(-right.a, right.b)
        // Curba la stânga: invers
        val left = TrackMixer().mix(Drive(30, -40), f(60), f(60), false, false, 0L)
        assertTrue(left.b > 0)
        assertEquals(-left.b, left.a)
    }

    @Test
    fun turningLeftOnTheSpotRunsRightForwardAndLeftBackward() {
        val p = mix(0, -40)
        assertTrue(p.a < 0 && p.b > 0)
    }

    @Test
    fun hysteresisKeepsTheSpinWhileTheCorrectionShrinksALittle() {
        mix(30, 33, now = 0L)
        assertEquals(Motion.PIVOT_RIGHT, mixer.motion)
        // 0,5 e sub pragul de intrare (1,0), dar peste cel de ieșire (0,35)
        mix(30, 15, now = TrackMixer.HOLD_MS + 10)
        assertEquals(Motion.PIVOT_RIGHT, mixer.motion)
        mix(30, 6, now = 2 * TrackMixer.HOLD_MS + 20)
        assertEquals(Motion.STRAIGHT, mixer.motion)
    }

    @Test
    fun aStateIsHeldLongEnoughForTheMotorsToStart() {
        mix(10, 40, now = 1000L)
        assertEquals(Motion.PIVOT_RIGHT, mixer.motion)
        mix(60, 0, now = 1000L + TrackMixer.HOLD_MS - 1)
        assertEquals(Motion.PIVOT_RIGHT, mixer.motion)
        mix(60, 0, now = 1000L + TrackMixer.HOLD_MS)
        assertEquals(Motion.STRAIGHT, mixer.motion)
    }

    @Test
    fun stopIsImmediateEvenDuringTheHold() {
        mix(60, 40, now = 1000L)
        val p = mix(0, 0, now = 1001L)
        assertEquals(0, p.a)
        assertEquals(0, p.b)
    }

    @Test
    fun theDecisionDoesNotDependOnTheSliders() {
        // Același viraj cerut: aceeași mișcare oricum ar fi sliderele
        for (speed in listOf(8, 50, 100)) for (turn in listOf(5, 26, 100)) {
            val m = TrackMixer()
            m.mix(Drive((30 * f(speed)).toInt(), (40 * f(turn)).toInt()), f(speed), f(turn), false, false, 0L)
            assertEquals("speed $speed %, turn $turn %", Motion.PIVOT_RIGHT, m.motion)
        }
    }

    // ---------------- Sliderele: fiecare doar pe mișcarea lui ----------------

    @Test
    fun lowSlidersUseTheSmallestPowerInPulses() {
        // Speed 8 %, Turn 26 % (valorile de pe telefon): puterea minimă, nu 29 (0xDA) ca înainte
        assertEquals(TrackMixer.FORWARD_MIN, TrackMixer.drivePulse(f(8)).power)
        assertEquals(TrackMixer.FORWARD_MIN, TrackMixer.turnPulse(f(26)).power)
        assertEquals(0xCC, CadaHubController.motorByte(TrackMixer.turnPulse(f(26)).power))
        assertTrue(TrackMixer.drivePulse(f(8)).duty < 0.5f)
        assertTrue(TrackMixer.turnPulse(f(26)).duty < 1f)
    }

    @Test
    fun timeSpentMovingGrowsWithTheSlider() {
        var last = 0f
        for (pct in 1..50) {
            val d = TrackMixer.drivePulse(f(pct)).duty
            assertTrue("slider $pct %", d >= last)
            last = d
        }
        assertEquals(1f, TrackMixer.drivePulse(f(50)).duty, 0.001f)
        assertEquals(0, TrackMixer.drivePulse(f(0)).power)
    }

    @Test
    fun theUpperHalfRaisesThePower() {
        assertEquals(TrackMixer.FORWARD_MIN, TrackMixer.drivePulse(f(50)).power)
        assertEquals(TrackMixer.FORWARD_MAX, TrackMixer.drivePulse(f(100)).power)
        assertEquals(TrackMixer.PIVOT_MAX, TrackMixer.turnPulse(f(100)).power)
    }

    @Test
    fun atLowSpeedItNeverStandsStillLong() {
        for (pct in 1..50) {
            val p = TrackMixer.drivePulse(f(pct))
            assertTrue("slider $pct %: pauză ${p.periodMs - p.onMs} ms", p.periodMs - p.onMs <= 1000)
        }
    }

    @Test
    fun forwardSpeedDoesNotDependOnTheTurnSlider() {
        for (turnF in listOf(f(0), f(26), f(100))) {
            val p = TrackMixer().mix(Drive(40, 0), f(70), turnF, false, false, 0L)
            assertEquals(TrackMixer.drivePulse(f(70)).power, p.a)
            assertEquals(TrackMixer.drivePulse(f(70)).power, p.b)
        }
    }

    @Test
    fun spinPowerDoesNotDependOnTheSpeedSlider() {
        for (speedF in listOf(f(1), f(8), f(100))) {
            val p = TrackMixer().mix(Drive(0, 40), speedF, f(80), false, false, 0L)
            assertEquals(TrackMixer.turnPulse(f(80)).power, p.a)
        }
    }

    @Test
    fun afterARecoveryItDrivesSlowlyForAWhile() {
        val m = TrackMixer()
        m.beCautious(5000L)
        val slow = m.mix(Drive(40, 0), f(80), f(50), false, false, 1000L)
        assertEquals(TrackMixer.FORWARD_MIN, slow.a)
        assertTrue(m.isCautious(4999L))
        m.reset()
        val fast = m.mix(Drive(40, 0), f(80), f(50), false, false, 5000L)
        assertEquals(TrackMixer.drivePulse(f(80)).power, fast.a)
    }

    @Test
    fun lowSpeedDrivesInPulsesStartingWithMovement() {
        val pulse = TrackMixer.drivePulse(f(8))
        assertEquals(TrackMixer.FORWARD_MIN, mix(40, 0, now = 1000L, speed = f(8)).a)
        assertEquals(0, mix(40, 0, now = 1000L + pulse.onMs, speed = f(8)).a)
        assertEquals(TrackMixer.FORWARD_MIN, mix(40, 0, now = 1000L + pulse.periodMs, speed = f(8)).a)
    }

    @Test
    fun aSpinStartsWithAPulseNotAPause() {
        mix(40, 0, now = 1000L, speed = f(8), turnF = f(26))
        mix(40, 0, now = 1600L, speed = f(8), turnF = f(26))
        val spin = mix(0, 40, now = 1700L, speed = f(8), turnF = f(26))
        assertEquals(TrackMixer.FORWARD_MIN, spin.a)
    }

    @Test
    fun speedSliderCoversTheWholeUsefulRange() {
        assertEquals(0xCC, CadaHubController.motorByte(TrackMixer.FORWARD_MIN))
        assertEquals(0xFF, CadaHubController.motorByte(TrackMixer.FORWARD_MAX))
    }

    @Test
    fun invertFlipsOneTrack() {
        val p = mixer.mix(Drive(50, 0), f(60), f(60), invertA = true, invertB = false, nowMs = 0L)
        assertEquals(-p.b, p.a)
        assertTrue(p.b > 0)
    }

    @Test
    fun lostLineStopsTheLineFollowerInsteadOfSearching() {
        val f = LineFollower().also { it.stopWhenLost = true }
        f.decide(LineResult(FloatArray(5) { -0.6f }, 640, 480, 0), 1000)
        val d = f.decide(LineResult(FloatArray(5) { Float.NaN }, 640, 480, 0), 1100)
        assertEquals(0, d.forward)
        assertEquals(0, d.turn)
    }

    // ---------------- În buclă închisă: robotul pe o linie dreaptă ----------------

    /**
     * Model simplu de șenilată: puterea minimă dă V_MIN, rotirea pe loc întoarce cu OMEGA_MIN; comanda
     * ajunge la șenile după DELAY_FRAMES cadre (cameră + Bluetooth). Camera vede linia la distanțele
     * din BAND_DIST, în fața robotului.
     */
    private fun simulate(
        startOffset: Float, startHeading: Float, speedPct: Int, turnPct: Int,
        m: TrackMixer = TrackMixer(), look: Float = TrackMixer.LINE_LOOKAHEAD, startupMs: Long = 0L,
        gyro: Boolean = true, pivotFriction: Int = 0
    ): Pair<Int, Float> {
        val f = LineFollower().also { it.stopWhenLost = true; it.speedFactor = f(speedPct); it.turnFactor = f(turnPct) }
        var x = startOffset
        var heading = startHeading
        val queue = ArrayDeque<Pair<Int, Int>>()
        var held = 0L
        var lastOmega = 0f
        var lastCmd = 0 to 0
        var lastSpin = 0
        var spinFlips = 0
        var worst = 0f
        val dt = 1f / 30
        for (frame in 0 until 30 * 20) {
            val now = 1000L + frame * 33L
            // Unde e linia (x = 0) față de robot, pe fiecare bandă, -1..1 pe jumătatea câmpului văzut
            val positions = FloatArray(5) { b ->
                val ahead = BAND_DIST[b]
                val lateral = (-x - ahead * tan(heading)) * cos(heading)
                (lateral / HALF_VIEW).let { if (abs(it) > 1f) Float.NaN else it }
            }
            val seen = LineResult(positions, 640, 480, now)
            f.decide(seen, now)
            // La fel ca în aplicație (MainActivity.sendTrackLine), fără întoarcerea pe linie
            val p = m.mixLine(
                LineFollower.position(seen, look), f.speedFactor, f.turnFactor, false, false, now,
                if (gyro) -Math.toDegrees(heading.toDouble()).toFloat() else Float.NaN, -Math.toDegrees(lastOmega.toDouble()).toFloat()
            )
            queue.addLast(p.a to p.b)
            val (l, r) = if (queue.size > DELAY_FRAMES) queue.removeFirst() else 0 to 0
            // Motorul repornește doar când își schimbă sensul (sau pornește din oprit), nu când i se schimbă puțin puterea
            held = if (sign(l.toFloat()) == sign(lastCmd.first.toFloat()) && sign(r.toFloat()) == sign(lastCmd.second.toFloat())) held + 33 else 33
            lastCmd = l to r
            // Motoarele CaDA pornesc doar dacă aceeași comandă e ținută destul
            // Pe loc, șenilele trebuie să alunece lateral: sub pivotFriction robotul nu se rotește
            val stuck = l * r < 0 && abs(l) < pivotFriction
            val moving = held >= startupMs && !stuck
            val vl = if (moving) l / TrackMixer.FORWARD_MIN.toFloat() * V_MIN else 0f
            val vr = if (moving) r / TrackMixer.FORWARD_MIN.toFloat() * V_MIN else 0f
            val v = (vl + vr) / 2
            val omega = (vl - vr) / TRACK
            lastOmega = omega
            heading += omega * dt
            x += v * sin(heading) * dt
            worst = maxOf(worst, abs(x))
            if (l * r < 0) {
                val s = if (l > 0) 1 else -1
                if (lastSpin != 0 && s != lastSpin) spinFlips++
                lastSpin = s
            }
        }
        return spinFlips to worst
    }

    @Test
    fun onAStraightLineItDoesNotZigZag() {
        // Valorile de pe telefon: Speed 8 %, Turn 26 %; pornește la 3 cm de linie, întors 10°
        val (flips, worst) = simulate(0.03f, Math.toRadians(10.0).toFloat(), 8, 26)
        // Prioritatea e să prindă curbele: o corectură la ~2 s pe dreapta (zig-zag-ul vechi: ~70 în 20 s)
        assertTrue("rotirile pe loc își schimbă sensul de $flips ori", flips <= 12)
        assertTrue("s-a depărtat de linie cu ${worst * 100} cm", worst < 0.06f)
    }

    @Test
    fun aBigOffsetIsCorrectedWithoutOscillating() {
        val (flips, worst) = simulate(0.06f, Math.toRadians(-20.0).toFloat(), 30, 40)
        assertTrue("rotirile pe loc își schimbă sensul de $flips ori", flips <= 25)
        assertTrue("s-a depărtat de linie cu ${worst * 100} cm", worst < 0.12f)
    }

    /**
     * Curbă la stânga de rază radius, cu tot lanțul din aplicație: LineFollower, TrackMixer,
     * LineRecovery (întoarcere, căutare) și mersul prudent după o revenire. Întoarce cât din sfertul de
     * cerc a parcurs (0..1) și de câte ori a pierdut linia.
     */
    private fun simulateCurve(
        radius: Float, speedPct: Int, turnPct: Int,
        m: TrackMixer = TrackMixer(), look: Float = TrackMixer.LINE_LOOKAHEAD, startupMs: Long = 0L,
        gyro: Boolean = true, pivotFriction: Int = 0, debug: Boolean = false
    ): Pair<Float, Int> {
        val f = LineFollower().also { it.stopWhenLost = true; it.speedFactor = f(speedPct); it.turnFactor = f(turnPct) }
        val rec = LineRecovery(LineRecovery.Kind.TRACKS)
        val search = object : LineRecovery.SearchMoves {
            override fun turn(side: Int): Move {
                val p = maxOf(TrackMixer.FORWARD_MIN, TrackMixer.turnPulse(f(turnPct)).power).toFloat()
                return Move(side * p, -side * p)
            }
            override fun forward() = Move(14f, 14f)
            override fun back() = Move(-14f, -14f)
        }
        // Centrul curbei la stânga robotului; robotul pornește pe linie, cu fața înainte (+y)
        val cx = -radius
        var x = 0f
        var y = 0f
        var heading = 0f
        val queue = ArrayDeque<Pair<Int, Int>>()
        var held = 0L
        var lastOmega = 0f
        var lastCmd = 0 to 0
        var losses = 0
        var progress = 0f
        val dt = 1f / 30
        for (frame in 0 until 30 * 40) {
            val now = 1000L + frame * 33L
            // Pe fiecare bandă: unde taie linia dreapta laterală a robotului, la distanța benzii
            val positions = FloatArray(5) { b ->
                val px = x + BAND_DIST[b] * sin(heading)
                val py = y + BAND_DIST[b] * cos(heading)
                val nx = cos(heading)
                val ny = -sin(heading)
                // |P + s·n - C|² = R², cu rădăcina cea mai apropiată
                val qx = px - cx
                val qy = py
                val bq = qx * nx + qy * ny
                val c = qx * qx + qy * qy - radius * radius
                val disc = bq * bq - c
                if (disc < 0f) Float.NaN else {
                    val s1 = -bq + kotlin.math.sqrt(disc)
                    val s2 = -bq - kotlin.math.sqrt(disc)
                    val s = if (abs(s1) < abs(s2)) s1 else s2
                    (s / HALF_VIEW).let { if (abs(it) > 1f) Float.NaN else it }
                }
            }
            val r = LineResult(positions, 640, 480, now)
            f.decide(r, now)
            val before = rec.phase
            val back = rec.next(r.found, now, search, f.lastSide)
            if (before == LineRecovery.Phase.FOLLOW && rec.phase != before) losses++
            val cmd = if (back != null) {
                m.reset()
                back.a.toInt() to back.b.toInt()
            } else {
                val p = m.mixLine(
                    LineFollower.position(r, look), f.speedFactor, f.turnFactor, false, false, now,
                    if (gyro) -Math.toDegrees(heading.toDouble()).toFloat() else Float.NaN, -Math.toDegrees(lastOmega.toDouble()).toFloat()
                )
                rec.record(now, Move(p.a.toFloat(), p.b.toFloat()))
                p.a to p.b
            }
            if (debug && frame % 3 == 0 && frame < 300) println("DBG $frame ${m.motion} pos=%.2f cmd=$cmd yaw=%.1f pow=${m.gyroPower} found=${r.found} rec=${rec.phase}".format(LineFollower.position(r, look), -Math.toDegrees(heading.toDouble())))
            queue.addLast(cmd)
            val (l, rr) = if (queue.size > DELAY_FRAMES) queue.removeFirst() else 0 to 0
            held = if (sign(l.toFloat()) == sign(lastCmd.first.toFloat()) && sign(rr.toFloat()) == sign(lastCmd.second.toFloat())) held + 33 else 33
            lastCmd = l to rr
            // Pe loc, șenilele trebuie să alunece lateral: sub pivotFriction robotul nu se rotește
            val stuck = l * rr < 0 && abs(l) < pivotFriction
            val moving = held >= startupMs && !stuck
            val vl = if (moving) l / TrackMixer.FORWARD_MIN.toFloat() * V_MIN else 0f
            val vr = if (moving) rr / TrackMixer.FORWARD_MIN.toFloat() * V_MIN else 0f
            lastOmega = (vl - vr) / TRACK
            heading += lastOmega * dt
            x += (vl + vr) / 2 * sin(heading) * dt
            y += (vl + vr) / 2 * cos(heading) * dt
            // Cât a înaintat pe sfertul de cerc: unghiul față de centru, de la 0 la 90°
            val angle = kotlin.math.atan2(y, x - cx)
            progress = maxOf(progress, (angle / (Math.PI.toFloat() / 2)).coerceIn(0f, 1f))
            if (progress >= 1f) break
        }
        return progress to losses
    }

    @Test
    fun aTightLeftCurveIsTakenAtLowSpeed() {
        val (progress, losses) = simulateCurve(0.25f, 8, 26)
        assertTrue("a parcurs ${progress * 100} % din curbă, a pierdut linia de $losses ori", progress >= 1f)
    }

    @Test
    fun aTightLeftCurveIsTakenAtTheSpeedFromThePhone() {
        // Speed 64 %, Turn 56 %: valorile de la sfârșitul testului de pe telefon
        val (progress, losses) = simulateCurve(0.25f, 64, 56)
        assertTrue("a parcurs ${progress * 100} % din curbă, a pierdut linia de $losses ori", progress >= 1f)
    }

    @Test
    fun aWiderCurveIsTakenAtTheSpeedFromThePhone() {
        val (progress, losses) = simulateCurve(0.4f, 64, 56)
        assertTrue("a parcurs ${progress * 100} % din curbă, a pierdut linia de $losses ori", progress >= 1f)
    }

    @Test
    fun aVeryTightCurveIsTakenToo() {
        val (progress, losses) = simulateCurve(0.15f, 64, 56)
        assertTrue("a parcurs ${progress * 100} % din curbă, a pierdut linia de $losses ori", progress >= 1f && losses == 0)
    }

    @Test
    fun aLineFarToOneSideSpinsTowardsIt() {
        // Din jurnal: linia la 0,76 și 0,92, iar robotul mergea drept, fiindcă comanda de viraj era mică
        val m = TrackMixer()
        val p = m.mixLine(0.76f, f(64), f(56), false, false, 0L)
        assertEquals(Motion.PIVOT_RIGHT, m.motion)
        assertTrue(p.a > 0 && p.b < 0)
        val l = TrackMixer().mixLine(-0.5f, f(64), f(56), false, false, 0L)
        assertTrue(l.a < 0 && l.b > 0)
        TrackMixer().also { it.mixLine(0.05f, f(64), f(56), false, false, 0L); assertEquals(Motion.STRAIGHT, it.motion) }
    }

    // ---------------- Rotirea în modul linie: mișcă și uită-te ----------------

    // Ca pe telefon: un impuls sub ~300 ms nu pornește motoarele (robotul „se rotea” 12 s pe loc)
    private val STARTUP = 300L

    @Test
    fun withMotorsThatNeedTimeToStartItStillCorrects() {
        val m = TrackMixer()
        val (_, worst) = simulate(0.05f, Math.toRadians(-20.0).toFloat(), 64, 26, m, startupMs = STARTUP, gyro = false)
        assertTrue("s-a depărtat de linie cu ${worst * 100} cm", worst < 0.12f)
        assertTrue("impulsul nu s-a lungit: x${m.pivotGain}", m.pivotGain > 1f)
    }

    @Test
    fun withMotorsThatNeedTimeToStartCurvesAreTaken() {
        for (speed in listOf(8, 64)) for (turn in listOf(0, 26, 60)) {
            val (progress, losses) = simulateCurve(0.25f, speed, turn, startupMs = STARTUP, gyro = false)
            assertTrue("speed $speed %, turn $turn %: a parcurs ${progress * 100} %, pierdut $losses", progress >= 1f)
        }
    }

    // ---------------- Rotirea cu giroscop ----------------

    // Pe loc, sub ~20 șenilele nu alunecă; 26 e peste puterea de start, ca robotul să trebuiască s-o crească singur
    private val FRICTION = 26

    @Test
    fun withTheGyroItFindsThePowerThatTurnsAndCorrects() {
        val m = TrackMixer()
        val (flips, worst) = simulate(0.05f, Math.toRadians(-20.0).toFloat(), 8, 26, m, startupMs = STARTUP, pivotFriction = FRICTION)
        assertTrue("putere ${m.gyroPower}", m.gyroPower >= FRICTION)
        assertTrue("s-a depărtat de linie cu ${worst * 100} cm", worst < 0.12f)
        assertTrue("rotirile își schimbă sensul de $flips ori", flips <= 12)
    }

    @Test
    fun withTheGyroCurvesAreTaken() {
        for (speed in listOf(8, 64)) for (turn in listOf(0, 26, 60)) {
            val (progress, losses) = simulateCurve(0.25f, speed, turn, startupMs = STARTUP, pivotFriction = FRICTION)
            assertTrue("speed $speed %, turn $turn %: a parcurs ${progress * 100} %, pierdut $losses", progress >= 1f)
        }
    }

    @Test
    fun aGyroStepStopsAtTheTargetAngle() {
        val m = TrackMixer()
        // Linia la 0,8 dreapta: pas de 20°; giroscopul arată rotirea spre dreapta (unghiul scade)
        assertTrue(m.mixLine(0.8f, f(50), f(26), false, false, 0L, 0f, 0f).a > 0)
        assertTrue(m.mixLine(0.8f, f(50), f(26), false, false, 100L, -10f, -20f).a > 0)
        assertEquals(0, m.mixLine(0.8f, f(50), f(26), false, false, 200L, -15f, -20f).a)
    }

    @Test
    fun afterAnOvershootTheNextStepStopsEarlier() {
        // Pe telefon: ținta 16°, oprit la 23°, a mai mers 17° după oprire
        val m = TrackMixer()
        val before = m.gyroLeadS
        m.mixLine(0.8f, f(50), f(26), false, false, 0L, 0f, 0f)
        m.mixLine(0.8f, f(50), f(26), false, false, 300L, -20f, -60f)
        // s-a oprit; inerția îl mai duce până la -40°, apoi stă
        m.mixLine(0.8f, f(50), f(26), false, false, 500L, -35f, -40f)
        m.mixLine(0.8f, f(50), f(26), false, false, 800L, -40f, 0f)
        assertTrue("anticipare $before -> ${m.gyroLeadS}", m.gyroLeadS > before)
        assertTrue(m.lastOvershootDeg > 15f)
    }

    @Test
    fun aGyroStepRaisesThePowerWhenTheRobotDoesNotTurn() {
        val m = TrackMixer()
        var t = 0L
        while (t < 1000L) { m.mixLine(0.8f, f(50), f(26), false, false, t, 0f, 0f); t += 33 }
        assertTrue("putere ${m.gyroPower}", m.gyroPower > TrackMixer.GYRO_START_POWER)
    }

    @Test
    fun aSpinThatCrossesTheCentreShortensTheNextPulse() {
        val m = TrackMixer()
        val on = TrackMixer.linePivotOn(0.8f, f(26))
        m.mixLine(0.8f, f(50), f(26), false, false, 0L)
        // Linia a ajuns în partea cealaltă, dar încă e în rotire dreapta până la sfârșitul impulsului și privirii
        m.mixLine(-0.5f, f(50), f(26), false, false, on + TrackMixer.PIVOT_LOOK_MS + 5)
        assertTrue("x${m.pivotGain}", m.pivotGain < 1f)
    }

    @Test
    fun aLowerTurnSliderMeansSmallerSpins() {
        // Înainte Turn schimba doar cât de des vin impulsurile, nu cât de mult se rotește la fiecare
        assertTrue(TrackMixer.linePivotOn(0.8f, f(0)) < TrackMixer.linePivotOn(0.8f, f(40)))
        assertTrue(TrackMixer.linePivotOn(0.4f, f(26)) < TrackMixer.linePivotOn(0.9f, f(26)))
        assertTrue(TrackMixer.linePivotOn(0.8f, f(0)) >= TrackMixer.PIVOT_ON_FLOOR_MS)
        assertEquals(TrackMixer.FORWARD_MIN, TrackMixer.linePivotPower(f(0)))
    }

    @Test
    fun afterEverySpinPulseItStopsToLook() {
        val m = TrackMixer()
        val on = TrackMixer.linePivotOn(0.8f, f(26))
        assertTrue(m.mixLine(0.8f, f(50), f(26), false, false, 0L).a > 0)
        assertEquals(0, m.mixLine(0.8f, f(50), f(26), false, false, on + 10).a)
        assertTrue(m.mixLine(0.8f, f(50), f(26), false, false, on + TrackMixer.PIVOT_LOOK_MS + 10).a > 0)
    }

    @Test
    fun aSpinStopsAtOnceWhenTheLineIsCentred() {
        val m = TrackMixer()
        m.mixLine(0.8f, f(50), f(26), false, false, 0L)
        m.mixLine(0.05f, f(50), f(26), false, false, 50L)
        assertEquals(Motion.STRAIGHT, m.motion)
    }

    @Test
    fun itDoesNotJumpFromASpinLeftToASpinRight() {
        // Din jurnal: rotire stânga cu linia la -0,62, apoi rotire dreapta cu linia la +0,20
        val m = TrackMixer()
        m.mixLine(-0.62f, f(50), f(26), false, false, 0L)
        m.mixLine(0.20f, f(50), f(26), false, false, 400L)
        assertEquals(Motion.STRAIGHT, m.motion)
        m.mixLine(0.6f, f(50), f(26), false, false, 800L)
        assertEquals(Motion.PIVOT_RIGHT, m.motion)
    }

    companion object {
        val BAND_DIST = floatArrayOf(0.08f, 0.12f, 0.16f, 0.20f, 0.24f) // m, de jos în sus
        const val HALF_VIEW = 0.12f     // m, jumătatea lățimii văzute
        const val V_MIN = 0.12f         // m/s la puterea minimă
        const val TRACK = 0.14f         // m, distanța dintre șenile
        const val DELAY_FRAMES = 4
    }
}

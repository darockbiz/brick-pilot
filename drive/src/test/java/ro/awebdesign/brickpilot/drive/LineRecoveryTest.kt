package ro.awebdesign.brickpilot.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Revenirea pe linie: pașii refăcuți invers, apoi căutarea. */
class LineRecoveryTest {

    private val fwd = Move(14f, 14f)
    private val right = Move(36f, -36f)
    private val left = Move(-36f, 36f)

    private val search = object : LineRecovery.SearchMoves {
        override fun turn(side: Int) = Move(30f * side, -30f * side)
        override fun forward() = Move(14f, 14f)
        override fun back() = Move(-14f, -14f)
    }

    /** Ține comanda m de la t la t + ms, cu un cadru la 33 ms, ca în aplicație. */
    private fun LineRecovery.hold(m: Move, from: Long, ms: Long): Long {
        var t = from
        while (t < from + ms) {
            assertNull(next(true, t, search))
            record(t, m)
            t += 33
        }
        return t
    }

    /** Ce trimite robotul la motoare, cadru cu cadru, cât timp nu vede linia. */
    private fun LineRecovery.lostFor(from: Long, ms: Long): List<Pair<Long, Move>> {
        val out = ArrayList<Pair<Long, Move>>()
        var t = from
        while (t < from + ms) {
            out.add(t to next(false, t, search)!!)
            t += 33
        }
        return out
    }

    /** Mișcările distincte, în ordine, cu cât au durat. */
    private fun segments(frames: List<Pair<Long, Move>>): List<Pair<Move, Long>> {
        val out = ArrayList<Pair<Move, Long>>()
        var start = frames.first().first
        var cur = frames.first().second
        for ((t, m) in frames.drop(1) + (frames.last().first + 33 to Move(Float.NaN, Float.NaN))) {
            if (m != cur) {
                out.add(cur to (t - start))
                start = t
                cur = m
            }
        }
        return out
    }

    @Test
    fun tracksUndoForwardRightForwardAsBackLeftBack() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = 1000L
        t = r.hold(fwd, t, 1000)
        t = r.hold(right, t, 500)
        t = r.hold(fwd, t, 800)
        val moves = segments(r.lostFor(t, 4000)).filter { !it.first.isStop }
        // Înapoi, stânga, înapoi: exact inversul, de la ultimul pas spre primul
        assertEquals(Move(-14f, -14f), moves[0].first)
        assertEquals(left, moves[1].first)
        assertEquals(Move(-14f, -14f), moves[2].first)
        // Cu aceeași durată, la un cadru distanță
        assertEquals(800.0, moves[0].second.toDouble(), 70.0)
        assertEquals(500.0, moves[1].second.toDouble(), 70.0)
        assertEquals(1000.0, moves[2].second.toDouble(), 70.0)
    }

    @Test
    fun steeringKeepsTheWheelAngleAndReversesTheSpeed() {
        val r = LineRecovery(LineRecovery.Kind.STEERING)
        var t = 1000L
        t = r.hold(Move(0f, 30f), t, 600)
        t = r.hold(Move(0.7f, 30f), t, 400)
        t = r.hold(Move(0f, 30f), t, 600)
        val moves = segments(r.lostFor(t, 3000)).filter { !it.first.isStop }
        // Spate, dreapta cu spatele (același unghi), spate
        assertEquals(Move(0f, -30f), moves[0].first)
        assertEquals(Move(0.7f, -30f), moves[1].first)
        assertEquals(Move(0f, -30f), moves[2].first)
    }

    @Test
    fun itStopsBrieflyBeforeGoingBack() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        val t = r.hold(fwd, 1000, 1000)
        val frames = r.lostFor(t, LineRecovery.PAUSE_MS - 10)
        assertTrue(frames.all { it.second.isStop })
        assertEquals(LineRecovery.Phase.PAUSE, r.phase)
    }

    @Test
    fun forwardPulsesAreOneStepReplayedWithTheirPauses() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = 1000L
        repeat(3) {
            t = r.hold(fwd, t, 400)
            t = r.hold(Move.STOP, t, 600)
        }
        assertEquals(1, r.stepCount)
        // Aceleași impulsuri, înapoi: comprimate într-unul continuu, șenilele ar merge mai departe decât la dus
        // După cele trei impulsuri înapoi începe căutarea (rotiri)
        val moves = segments(r.lostFor(t, 4000)).filter { !it.first.isStop }
        for (m in moves.take(3)) {
            assertEquals(Move(-14f, -14f), m.first)
            assertEquals(400.0, m.second.toDouble(), 70.0)
        }
        assertEquals(LineRecovery.Phase.SEARCH, r.phase)
        assertTrue("după întoarcere urmează rotiri", moves.drop(3).all { it.first.a * it.first.b < 0 })
    }

    @Test
    fun regulatorNoiseInOneManeuverIsOneStepWithTheAverageCommand() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = 1000L
        // Arc la dreapta cu comanda care tremură de la un cadru la altul
        repeat(30) { i ->
            r.next(true, t, search)
            r.record(t, Move(40f + (i % 3), 20f - (i % 2)))
            t += 33
        }
        assertEquals(1, r.stepCount)
        val back = r.lostFor(t, 600).last().second
        assertEquals(-41f, back.a, 1f)
        assertEquals(-19.5f, back.b, 1f)
    }

    @Test
    fun aSingleFalseFrameDoesNotEndTheRetrace() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = r.hold(fwd, 1000, 2000)
        r.lostFor(t, 600).also { t += 600 }
        assertEquals(LineRecovery.Phase.RETRACE, r.phase)
        // Un cadru cu „linie”: stă pe loc, nu se întoarce la urmărire
        assertEquals(Move.STOP, r.next(true, t, search))
        t += 33
        assertEquals(Move(-14f, -14f), r.next(false, t, search))
        assertEquals(LineRecovery.Phase.RETRACE, r.phase)
    }

    @Test
    fun foundAgainItFollowsAndKeepsTheRestOfThePath() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = 1000L
        t = r.hold(fwd, t, 1000)
        t = r.hold(right, t, 500)
        // Pierde linia, reface rotirea pe jumătate, apoi o vede două cadre
        r.lostFor(t, LineRecovery.PAUSE_MS + 250).also { t += LineRecovery.PAUSE_MS + 250 }
        r.next(true, t, search)
        assertNull(r.next(true, t + 33, search))
        assertEquals(LineRecovery.Phase.FOLLOW, r.phase)
        // Restul drumului rămâne: rotirea neterminată și mersul înainte de dinainte
        assertEquals(listOf(fwd, right), r.remembered)
    }

    @Test
    fun onlyTheLastStepsAreKept() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        var t = 1000L
        repeat(20) { i -> t = r.hold(if (i % 2 == 0) fwd else right, t, 200) }
        r.next(false, t, search)
        assertEquals(LineRecovery.MAX_STEPS, r.stepCount)
    }

    @Test
    fun searchTurnsInShortPulsesWithALookAfterEach() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        val frames = r.lostFor(1000, LineRecovery.PAUSE_MS + 2000)
        val segs = segments(frames.filter { it.first >= 1000 + LineRecovery.PAUSE_MS + 33 })
        for ((m, ms) in segs.dropLast(1)) {
            if (m.isStop) assertEquals(LineRecovery.LOOK_MS.toDouble(), ms.toDouble(), 70.0)
            else assertEquals(LineRecovery.SEARCH_PULSE_MS.toDouble(), ms.toDouble(), 70.0)
        }
    }

    @Test
    fun withoutStepsItSweepsTowardsTheLastSideThenTheOther() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS, random = Random(1))
        var t = 1000L
        val frames = ArrayList<Move>()
        while (t < 1000 + LineRecovery.PAUSE_MS + 4 * LineRecovery.SWEEP_PULSES * (LineRecovery.SEARCH_PULSE_MS + LineRecovery.LOOK_MS)) {
            frames.add(r.next(false, t, search, searchSide = -1)!!)
            t += 33
        }
        val turns = frames.filter { !it.isStop }.distinct()
        // Întâi spre stânga (unde a fost linia), apoi spre dreapta
        assertEquals(search.turn(-1), turns[0])
        assertEquals(search.turn(1), turns[1])
        assertEquals(LineRecovery.Phase.SEARCH, r.phase)
    }

    @Test
    fun afterTheSweepItTriesRandomMovesThenGivesUp() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS, random = Random(7))
        var t = 1000L
        val seen = HashSet<Move>()
        while (t < 1000 + LineRecovery.PAUSE_MS + LineRecovery.SEARCH_MS - 100) {
            seen.add(r.next(false, t, search, searchSide = 1)!!)
            t += 33
        }
        // Pe lângă rotiri a încercat și mers înainte sau înapoi
        assertTrue(search.forward() in seen || search.back() in seen)
        t += 200
        assertEquals(Move.STOP, r.next(false, t, search))
        assertEquals(LineRecovery.Phase.LOST, r.phase)
    }

    @Test
    fun searchEndsAsSoonAsTheLineIsConfirmed() {
        val r = LineRecovery(LineRecovery.Kind.TRACKS)
        r.lostFor(1000, 1500)
        assertEquals(LineRecovery.Phase.SEARCH, r.phase)
        r.next(true, 2500, search)
        assertNull(r.next(true, 2533, search))
    }
}

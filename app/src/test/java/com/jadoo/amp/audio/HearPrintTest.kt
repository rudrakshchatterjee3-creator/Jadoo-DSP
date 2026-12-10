package com.jadoo.amp.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class HearPrintTest {
    private val n = HearPrint.TEST_FREQS_HZ.size

    /** Thresholds (dBFS) of a listener whose hearing departs from normal by [lossDb]. */
    private fun ear(base: Float = -60f, lossDb: FloatArray = FloatArray(n)) =
        FloatArray(n) { base + HearPrint.NORMAL_THRESHOLD_DB[it] + lossDb[it] }

    private fun profile(left: FloatArray, right: FloatArray = left) = HearPrint.Profile(left, right, 1f, 1f, 1L)

    // ── The curve rule (per ear) ──────────────────────────────────────

    @Test
    fun normalHearingGetsAFlatCurveAtAnyVolume() {
        for (base in listOf(-80f, -60f, -35f)) {
            HearPrint.compensationAtTestPoints(ear(base), 1f).forEach { assertEquals(0f, it, 1e-4f) }
        }
    }

    @Test
    fun halfGainWithCapsAndCuts() {
        val loss = FloatArray(n)
        loss[5] = 8f    // 4 kHz: 8 dB less -> +4
        loss[8] = 30f   // 8 kHz: far less -> capped at +6
        loss[10] = 30f  // 12 kHz: capped at +4
        loss[4] = -10f  // 3 kHz: unusually sensitive -> -5, capped at -3
        val c = HearPrint.rawCompensation(ear(lossDb = loss), HearPrint.DEFAULT_STRENGTH)
        assertEquals(4f, c[5], 1e-4f)
        assertEquals(6f, c[8], 1e-4f)
        assertEquals(4f, c[10], 1e-4f)
        assertEquals(-3f, c[4], 1e-4f)
        assertEquals(0f, c[2], 1e-4f)
    }

    @Test
    fun strengthScalesAndZeroIsFlat() {
        val t = ear(lossDb = FloatArray(n).also { it[5] = 8f })
        assertEquals(0f, HearPrint.rawCompensation(t, 0f)[5], 1e-4f)
        assertEquals(2f, HearPrint.rawCompensation(t, 0.25f)[5], 1e-4f)
        assertEquals(6f, HearPrint.rawCompensation(t, 1f)[5], 1e-4f)
    }

    @Test
    fun smoothingSoftensAnIsolatedSpikeButKeepsTheCaps() {
        val t = ear(lossDb = FloatArray(n).also { it[5] = 12f; it[10] = 40f })
        val raw = HearPrint.rawCompensation(t, 1f)
        val c = HearPrint.compensationAtTestPoints(t, 1f)
        assertEquals(6f, raw[5], 1e-4f)
        assertTrue("spike softened: ${c[5]}", c[5] < raw[5] && c[5] > 0.5f * raw[5])
        assertTrue("neighbours pick up a little", c[4] > 0f && c[6] > 0f)
        for (i in 0 until n) assertTrue("cap at $i", c[i] <= HearPrint.MAX_BOOST_DB[i] + 1e-4f && c[i] >= -HearPrint.MAX_CUT_DB - 1e-4f)
        assertTrue(c[10] <= 4f + 1e-4f)
    }

    @Test
    fun aFlatShapeStaysFlatUnderSmoothing() {
        HearPrint.compensationAtTestPoints(ear(lossDb = FloatArray(n) { 10f }), 1f).forEach { assertEquals(0f, it, 1e-4f) }
    }

    @Test
    fun neverCutsPresenceOrAir() {
        val t = ear(lossDb = FloatArray(n).also { for (i in 4..7) it[i] = -12f })
        assertTrue(HearPrint.rawCompensation(t, 1f)[5] < 0f)
        val c = HearPrint.compensationAtTestPoints(t, 1f)
        for (i in 0 until n) if (HearPrint.TEST_FREQS_HZ[i] >= 1000f) assertTrue("no cut at $i: ${c[i]}", c[i] >= 0f)
    }

    @Test
    fun lowMidsNeverOutLiftTheTreble() {
        val c = HearPrint.compensationAtTestPoints(ear(lossDb = FloatArray(n).also { it[0] = 20f; it[1] = 12f }), 1f)
        assertEquals(0f, c[0], 1e-4f)
        assertEquals(0f, c[1], 1e-4f)
        val both = FloatArray(n).also { it[0] = 20f; it[1] = 12f; for (i in 5..8) it[i] = 12f }
        val d = HearPrint.compensationAtTestPoints(ear(lossDb = both), 1f)
        assertTrue(d[0] <= 2f + 1e-4f && d[0] > 0f)
    }

    @Test
    fun anyProfileTiltsLevelOrBrighter() {
        val rnd = Random(7)
        repeat(500) {
            val c = HearPrint.compensationAtTestPoints(ear(lossDb = FloatArray(n) { (rnd.nextGaussian() * 10).toFloat() }), rnd.nextFloat())
            val low = (0 until n).filter { HearPrint.TEST_FREQS_HZ[it] < 1000f }.map { c[it] }.average()
            val high = (0 until n).filter { HearPrint.TEST_FREQS_HZ[it] >= 2000f }.map { c[it] }.average()
            assertTrue("tilt ${high - low}", high - low >= -1e-4)
            for (i in 0 until n) if (HearPrint.TEST_FREQS_HZ[i] >= 1000f) assertTrue(c[i] >= 0f)
        }
    }

    @Test
    fun autoEqShareIsNotCorrectedTwice() {
        val t = ear(lossDb = FloatArray(n).also { it[7] = 6f })
        assertEquals(3f, HearPrint.rawCompensation(t, 0.5f)[7], 1e-4f)
        assertEquals(0f, HearPrint.rawCompensation(t, 0.5f, FloatArray(n).also { it[7] = 6f })[7], 1e-4f)
    }

    @Test
    fun bandMappingFadesBassAndHoldsTheTop() {
        val atTest = FloatArray(n) { it.toFloat() }
        val bands = HearPrint.toBands(atTest)
        val f = EqBands.frequencies
        for (b in f.indices) if (f[b] <= 100f) assertEquals(0f, bands[b], 0f)
        assertEquals(2f, bands[f.indexOfFirst { it == 1000f }], 1e-4f)
        assertEquals(atTest.last(), bands[f.indexOfFirst { it == 16000f }], 1e-4f)
        val i16 = f.indexOfFirst { it == 1600f }
        assertTrue(bands[i16] > 2f && bands[i16] < 3f)
        val b160 = HearPrint.toBands(FloatArray(n).also { it[0] = 4f })[f.indexOfFirst { it == 160f }]
        assertTrue("160 Hz fades toward 0: $b160", b160 > 0f && b160 < 4f)
    }

    // ── Two ears ──────────────────────────────────────────────────────

    @Test
    fun identicalEarsHaveNoDifference() {
        val c = HearPrint.bandCurves(profile(ear(lossDb = FloatArray(n).also { it[8] = 10f })), 0.5f)
        c.difference.forEach { assertEquals(0f, it, 1e-5f) }
        assertTrue(c.mean.any { it > 1f })
    }

    @Test
    fun aQuieterEarIsNotTurnedUpOnlyReshaped() {
        // The right ear hears everything 12 dB less: same shape, so the same curve.
        val left = ear(lossDb = FloatArray(n).also { it[8] = 10f })
        val right = ear(lossDb = FloatArray(n) { 12f }.also { it[8] = 22f })
        val c = HearPrint.bandCurves(profile(left, right), 0.5f)
        c.difference.forEach { assertEquals(0f, it, 1e-4f) }
    }

    @Test
    fun earsDifferByAtMostTheCapAndKeepTheirMean() {
        // Left hears 8 kHz 30 dB less, right is normal there.
        val left = ear(lossDb = FloatArray(n).also { it[8] = 30f })
        val right = ear()
        val l = HearPrint.compensationAtTestPoints(left, 1f)
        val r = HearPrint.compensationAtTestPoints(right, 1f)
        val c = HearPrint.bandCurves(profile(left, right), 1f)
        for (b in c.left.indices) {
            assertTrue("band $b diff ${c.difference[b]}", abs(c.difference[b]) <= HearPrint.MAX_EAR_DIFF_DB + 1e-4f)
        }
        // The shared part is untouched by the cap.
        val meanAtTest = FloatArray(n) { (l[it] + r[it]) / 2f }
        val expected = HearPrint.toBands(meanAtTest)
        for (b in c.mean.indices) assertEquals(expected[b], c.mean[b], 1e-4f)
        assertTrue(c.difference.any { it > 1f })
    }

    @Test
    fun noProfileOrIncompleteMeansZeros() {
        val none = HearPrint.bandCurves(null, 0.5f)
        assertTrue(none.left.all { it == 0f } && none.right.all { it == 0f })
        val partial = profile(ear(), ear().also { it[3] = Float.NaN })
        assertFalse(partial.complete)
        assertTrue(HearPrint.bandCurves(partial, 0.5f).mean.all { it == 0f })
    }

    @Test
    fun gapsAreFilledFromTheNeighboursLoss() {
        val full = ear(lossDb = FloatArray(n) { it.toFloat() })
        val holes = full.copyOf().also { it[4] = Float.NaN; it[6] = Float.NaN; it[10] = Float.NaN }
        val filled = HearPrint.fillGaps(holes)
        // 3 kHz sits between 2 and 4 kHz: its loss lands between theirs.
        val loss = { t: FloatArray, i: Int -> t[i] - HearPrint.NORMAL_THRESHOLD_DB[i] }
        assertTrue(loss(filled, 4) > loss(full, 3) && loss(filled, 4) < loss(full, 5))
        // 12 kHz is past the last measured point: it holds the 10 kHz loss.
        assertEquals(loss(full, 9), loss(filled, 10), 1e-4f)
        for (i in 0 until n) if (!holes[i].isNaN()) assertEquals(full[i], filled[i], 0f)
    }

    // ── Storage ───────────────────────────────────────────────────────

    @Test
    fun codecRoundTripsBothEarsAndRejectsGarbage() {
        val p = HearPrint.Profile(ear(lossDb = FloatArray(n) { 3f }), ear(lossDb = FloatArray(n) { 5f }), 2.5f, Float.NaN, 1_700_000_000_000L)
        val back = HearPrint.decode(HearPrint.encode(p))!!
        for (i in 0 until n) {
            assertEquals(p.left[i], back.left[i], 0.051f)
            assertEquals(p.right[i], back.right[i], 0.051f)
        }
        assertEquals(2.5f, back.retestLeftDb, 1e-4f)
        assertTrue(back.retestRightDb.isNaN())
        assertEquals(p.takenAtMillis, back.takenAtMillis)
        assertEquals("", HearPrint.encode(null))
        assertNull(HearPrint.decode(""))
        assertNull(HearPrint.decode("v2|x|y"))
        assertNull(HearPrint.decode("v1|1|1|1|1,2|3,4"))
        assertNull(HearPrint.decode("v2|1|1|1,2,3"))
        assertNull(HearPrint.decode("v4|1|1|1|1,2|3,4"))
    }

    @Test
    fun oldBothEarResultsReadAsTheSameForEachEar() {
        val t = ear(lossDb = FloatArray(n) { 4f })
        val v3 = "v3|5|10|" + t.joinToString(",") { (it * 10).toInt().toString() }
        val p = HearPrint.decode(v3)!!
        assertTrue(p.complete)
        assertTrue(p.left.contentEquals(p.right))
        assertEquals(1f, p.retestLeftDb, 1e-4f)
        assertEquals(1f, p.retestRightDb, 1e-4f)
        HearPrint.bandCurves(p, 1f).difference.forEach { assertEquals(0f, it, 0f) }
    }

    @Test
    fun oldNineToneResultsAreReadOntoTheNewGrid() {
        val oldNormal = floatArrayOf(11.4f, 4.4f, 2.4f, -1.3f, -5.6f, -5.4f, 4.4f, 12.6f, 12.6f)
        val old = oldNormal.joinToString(",") { ((-60f + it + 4f) * 10).toInt().toString() }
        val p = HearPrint.decode("v2|5|10|$old")!!
        assertTrue(p.complete)
        for (i in 0 until n) assertEquals(-56f + HearPrint.NORMAL_THRESHOLD_DB[i], p.left[i], 0.11f)
        assertEquals(p, HearPrint.decode(HearPrint.encode(p)))
    }

    @Test
    fun reliabilityNeedsBothRetestsWithinTolerance() {
        assertTrue(HearPrint.Profile(ear(), ear(), 8f, 3f).reliable)
        assertFalse(HearPrint.Profile(ear(), ear(), 8f, 9f).reliable)
        assertFalse(HearPrint.Profile(ear(), ear(), Float.NaN, 1f).reliable)
    }

    // ── The test itself ───────────────────────────────────────────────

    @Test
    fun rampRisesAndHolds() {
        val r = ToneRamp(-70f)
        repeat(50) { r.step(0.02f) }            // 1 s
        assertEquals(-70f + HearPrint.RAMP_DB_PER_SEC, r.levelDb, 1e-3f)
        assertFalse(r.early)
        r.hold()
        repeat(50) { r.step(0.02f) }
        assertEquals(-65f, r.levelDb, 1e-3f)
        val quick = ToneRamp(-70f)
        quick.step(0.1f); quick.hold()
        assertTrue(quick.early)
    }

    @Test
    fun rampGivesUpAtTheTop() {
        val r = ToneRamp(HearPrint.MAX_LEVEL_DB - 1f)
        repeat(500) { if (!r.notHeard) r.step(0.02f) }
        assertTrue(r.notHeard)
        assertEquals(HearPrint.MAX_LEVEL_DB, r.levelDb, 0f)
    }

    /**
     * Runs a whole test against a simulated listener. [truth] gives each ear's
     * true thresholds; the listener taps [reactionSec] after the tone crosses
     * them (plus noise), and on the tones in [slips] taps far too late once.
     * Returns the profile and the seconds the test took, with a gap, a hold
     * check and a tap on Next per tone.
     */
    private fun simulate(
        truth: Array<FloatArray>,
        seed: Long,
        slips: Set<HearTestSession.Tone> = emptySet(),
        noiseDb: Float = 1.5f,
        reactionSec: Float = 0.4f
    ): Pair<HearPrint.Profile, Float> {
        val rnd = Random(seed)
        val s = HearTestSession()
        var seconds = 0f
        val slipped = HashSet<HearTestSession.Tone>()
        var guard = 0
        while (guard++ < 200) {
            val tone = s.next() ?: break
            seconds += 0.4f + rnd.nextFloat() * 0.9f   // silent gap
            val start = s.startLevelDb(tone)
            val t = truth[tone.ear.ordinal][tone.point] + (rnd.nextGaussian() * noiseDb).toFloat()
            val extra = if (tone in slips && slipped.add(tone)) 25f else 0f
            var elapsed = 0f
            fun run(from: Float): ToneRamp {
                val heardAt = maxOf(from, t) + extra
                val ramp = ToneRamp(from)
                // Rises until the listener has heard it for their reaction time.
                while (!ramp.held && !ramp.notHeard) {
                    ramp.step(0.02f); elapsed += 0.02f
                    if ((ramp.levelDb - heardAt) / HearPrint.RAMP_DB_PER_SEC >= reactionSec) ramp.hold()
                }
                return ramp
            }
            var ramp = run(start)
            // As on screen: a tap right at the start replays it once from lower.
            if (ramp.early) ramp = run((start - HearPrint.EARLY_RESTART_DB).coerceAtLeast(HearPrint.MIN_LEVEL_DB))
            seconds += elapsed + 0.5f + 0.7f          // check the held tone, tap Next
            s.submit(tone, if (ramp.held) ramp.levelDb else HearPrint.MAX_LEVEL_DB)
        }
        return s.profile(1L) to seconds
    }

    private fun trueEars(rnd: Random, base: Float): Array<FloatArray> {
        val shape = FloatArray(n) { (rnd.nextGaussian() * 4).toFloat() }
        return Array(2) { e -> FloatArray(n) { base + HearPrint.NORMAL_THRESHOLD_DB[it] + shape[it] + e * 2f } }
    }

    @Test
    fun aSteadyListenerFinishesBothEarsInAboutTwoMinutes() {
        val rnd = Random(11)
        var worst = 0f
        repeat(30) { k ->
            val truth = trueEars(rnd, -58f - rnd.nextFloat() * 20f)
            val (p, secs) = simulate(truth, k.toLong())
            assertTrue(p.complete)
            worst = maxOf(worst, secs)
            for (e in 0..1) for (i in HearPrint.ORDER) {
                val est = if (e == 0) p.left[i] else p.right[i]
                // Reaction time lifts every tone by about the same amount; the anchor removes that.
                val bias = 0.4f * HearPrint.RAMP_DB_PER_SEC
                assertTrue("ear $e tone $i est $est truth ${truth[e][i]}", abs(est - truth[e][i] - bias) <= 5f)
            }
        }
        assertTrue("slowest run $worst s", worst < 150f)
    }

    @Test
    fun theCurveMatchesTheTrueEarsDespiteTheReactionDelay() {
        val rnd = Random(5)
        repeat(20) { k ->
            val truth = trueEars(rnd, -65f)
            val (p, _) = simulate(truth, 100L + k)
            val est = HearPrint.bandCurves(p, 0.5f)
            // The ideal sees the same played pitches, so this checks the measuring, not the fill-in.
            fun played(t: FloatArray) = HearPrint.fillGaps(FloatArray(n) { if (it in HearPrint.ORDER) t[it] else Float.NaN })
            val ideal = HearPrint.bandCurves(HearPrint.Profile(played(truth[0]), played(truth[1]), 0f, 0f), 0.5f)
            for (b in est.mean.indices) assertTrue("band $b ${est.mean[b]} vs ${ideal.mean[b]}", abs(est.mean[b] - ideal.mean[b]) <= 1.5f)
        }
    }

    @Test
    fun aSlipIsCaughtAndThrownOut() {
        val rnd = Random(3)
        repeat(20) { k ->
            val truth = trueEars(rnd, -62f)
            val slip = HearTestSession.Tone(HearTestSession.Ear.Left, 7)  // 6 kHz, tapped 25 dB late once
            val (p, _) = simulate(truth, 200L + k, slips = setOf(slip))
            val bias = 0.4f * HearPrint.RAMP_DB_PER_SEC
            assertTrue("slip kept: ${p.left[7]} vs ${truth[0][7]}", abs(p.left[7] - truth[0][7] - bias) <= 6f)
        }
    }

    @Test
    fun aRealDipThatRepeatsIsKept() {
        val truth = trueEars(Random(1), -62f)
        truth[1][8] += 30f   // right ear really hears 8 kHz far less
        val (p, _) = simulate(truth, 9L)
        assertTrue("dip kept: ${p.right[8]} vs ${truth[1][8]}", abs(p.right[8] - truth[1][8]) <= 6f)
    }

    @Test
    fun redoClearsOnlyThatToneAndPlaysItNext() {
        val s = HearTestSession()
        val first = s.next()!!
        s.submit(first, -60f)
        val second = s.next()!!
        s.submit(second, -62f)
        s.redo(first)
        assertEquals(first, s.next())
        assertEquals(0, s.readingCount(first))
        assertEquals(1, s.readingCount(second))
        s.submit(first, -61f)
        assertEquals(-61f, s.value(first), 0f)
        assertFalse(s.next() == first)
    }

    @Test
    fun aSkippedEarGetsTheOtherEarsResult() {
        val s = HearTestSession()
        s.submit(HearTestSession.Tone(HearTestSession.Ear.Left, 2), -60f)
        s.skip(HearTestSession.Ear.Left)
        assertEquals(0, s.readingCount(HearTestSession.Tone(HearTestSession.Ear.Left, 2)))
        assertEquals(HearPrint.ORDER.size, s.total)
        var asked = 0
        while (true) {
            val t = s.next() ?: break
            assertEquals(HearTestSession.Ear.Right, t.ear)
            s.submit(t, -60f + HearPrint.NORMAL_THRESHOLD_DB[t.point])
            asked++
        }
        assertTrue(asked in HearPrint.ORDER.size..HearPrint.ORDER.size + 2)
        val p = s.profile(1L)
        assertTrue(p.complete)
        assertTrue(p.left.contentEquals(p.right))
        assertEquals(p.retestRightDb, p.retestLeftDb, 0f)
    }

    @Test
    fun theRightEarStartsFromTheLeftEarsAnswer() {
        val s = HearTestSession()
        val left = HearTestSession.Tone(HearTestSession.Ear.Left, 5)
        val right = HearTestSession.Tone(HearTestSession.Ear.Right, 5)
        s.submit(left, -66f)
        assertEquals(-66f - HearPrint.START_MARGIN_DB, s.startLevelDb(right), 1e-4f)
        assertEquals(HearPrint.FIRST_START_DB, HearTestSession().startLevelDb(left), 0f)
    }

    @Test
    fun theSessionNeverAsksForMoreThanItsBudget() {
        // A listener who answers at random: the test still ends.
        val rnd = Random(8)
        val s = HearTestSession()
        var count = 0
        while (count < 200) {
            val t = s.next() ?: break
            s.submit(t, -90f + rnd.nextFloat() * 80f)
            count++
        }
        val perEar = HearPrint.ORDER.size + 1 + HearPrint.MAX_RECHECKS * 2 + 4
        assertTrue("asked $count", count <= 2 * perEar)
        assertTrue(s.profile(1L).complete)
    }
}

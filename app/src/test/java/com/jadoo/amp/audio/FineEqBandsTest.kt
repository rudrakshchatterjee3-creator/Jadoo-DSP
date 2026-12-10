package com.jadoo.amp.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FineEqBandsTest {
    /** Same mapping as AOSP DPFrequency and DpResponseTest: a band owns bins up to round(cutoff × block / rate). */
    private fun binsPerBand(cutoffs: FloatArray, block: Int, rate: Int): IntArray {
        val counts = IntArray(cutoffs.size)
        var next = 0
        for (b in cutoffs.indices) {
            val stop = (0.5f + cutoffs[b] * block / rate).toInt()
            counts[b] = maxOf(0, stop - next + 1)
            next = maxOf(next, stop + 1)
        }
        return counts
    }

    @Test
    fun layoutIsConsistent() {
        assertEquals(FineEqBands.count, FineEqBands.frequencies.size)
        assertEquals(FineEqBands.count, FineEqBands.cutoffFrequencies.size)
        assertEquals(FineEqBands.count, FineEqBands.labels.size)
        assertEquals(20_000f, FineEqBands.cutoffFrequencies.last(), 0.01f)
    }

    @Test
    fun cutoffsStrictlyAscendAndEachLabelSitsInItsBand() {
        val c = FineEqBands.cutoffFrequencies
        for (i in 1 until c.size) assertTrue("cutoff $i", c[i] > c[i - 1])
        for (i in c.indices) {
            val lo = if (i == 0) 0f else c[i - 1]
            val f = FineEqBands.frequencies[i]
            assertTrue("band $i ($f Hz) outside $lo..${c[i]}", f > lo && f <= c[i])
        }
    }

    @Test
    fun everyFineBandOwnsBinsAtTheChosenFrame() {
        for (rate in listOf(44_100, 48_000)) {
            val counts = binsPerBand(FineEqBands.cutoffFrequencies, DpResponse.blockSize(rate), rate)
            assertTrue("$rate: ${counts.toList()}", counts.all { it >= 1 })
        }
    }

    @Test
    fun lowCutoffsStayClearOfRoundingEdges() {
        // The six one-bin bands: a cutoff whose bin position is within 0.1 of
        // x.5 could flip to the neighbouring bin and leave a band empty; keep
        // a margin at both rates.
        for (rate in listOf(44_100, 48_000)) {
            val block = DpResponse.blockSize(rate)
            for (i in 0 until 6) {
                val pos = FineEqBands.cutoffFrequencies[i] * block / rate
                val frac = pos - kotlin.math.floor(pos)
                assertTrue("$rate band $i at bin $pos", kotlin.math.abs(frac - 0.5f) > 0.1f)
            }
        }
    }

    @Test
    fun mappingRowsSumToOne() {
        PreEqResample.fineFromCoarse.forEachIndexed { i, row -> assertEquals("fine $i", 1f, row.sum(), 0.001f) }
        PreEqResample.coarseFromFine.forEachIndexed { j, row -> assertEquals("coarse $j", 1f, row.sum(), 0.001f) }
    }

    @Test
    fun flatCurvesSurviveBothWays() {
        val coarse = FloatArray(EqBands.count) { 3f }
        for (i in 0 until FineEqBands.count) assertEquals(3f, PreEqResample.coarseToFine(coarse, i), 0.001f)
        val fine = FloatArray(FineEqBands.count) { -4f }
        for (j in 0 until EqBands.count) {
            assertEquals(-4f, PreEqResample.levelInCoarse(fine, j), 0.001f)
            assertEquals(-4f, PreEqResample.peakInCoarse(fine, j), 0.001f)
        }
        assertTrue(PreEqResample.interpolateToFine(coarse).all { it == 3f })
    }

    @Test
    fun aFineBandInsideACoarseBandTakesItsGainExactly() {
        // Fine 1k (894-1118 Hz) lies wholly inside coarse 1k (794-1265 Hz).
        val coarse = FloatArray(EqBands.count).also { it[8] = 6f }
        val i = FineEqBands.frequencies.indexOfFirst { it == 1000f }
        assertEquals(6f, PreEqResample.coarseToFine(coarse, i), 0.001f)
        // A fine band far away gets nothing.
        assertEquals(0f, PreEqResample.coarseToFine(coarse, FineEqBands.count - 1), 0.001f)
    }

    @Test
    fun aNarrowFineBoostIsSeenByThePeakButAveragedForLevel() {
        val fine = FloatArray(FineEqBands.count)
        fine[FineEqBands.frequencies.indexOfFirst { it == 2000f }] = 9f
        val j = EqBands.frequencies.indexOfFirst { it == 1600f }  // coarse 1265-2000 Hz
        assertEquals(9f, PreEqResample.peakInCoarse(fine, j), 0.001f)
        val level = PreEqResample.levelInCoarse(fine, j)
        assertTrue("level $level", level > 0f && level < 9f)
    }

    @Test
    fun reducingAnInterpolatedPresetStaysClose() {
        val preset = floatArrayOf(4f, 3f, 2f, 1f, 0f, -1f, -1f, 0f, 1f, 2f, 3f, 3f, 2f, 1f, 0f)
        val back = PreEqResample.reduceToCoarse(PreEqResample.interpolateToFine(preset))
        for (j in preset.indices) assertEquals("band $j", preset[j], back[j], 1.0f)
    }
}

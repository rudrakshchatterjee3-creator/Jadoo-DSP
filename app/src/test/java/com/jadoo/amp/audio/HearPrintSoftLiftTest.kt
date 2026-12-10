package com.jadoo.amp.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HearPrint's soft-detail lift on the Bluetooth plan.
 *
 * The promise: on the loud part of each zone's range (from hot - span up)
 * the plan plays exactly as without the lift, so the approved Bluetooth
 * voicing of loud passages is untouched; quieter passages get more, up to
 * the whole extra lift, and nothing is ever below what it was.
 */
class HearPrintSoftLiftTest {
    private val engine = DspEngine()
    private val voicing = AnalogBassVoicing()

    private fun plan(pre: FloatArray, soft: FloatArray, hiRes: Boolean = false) =
        engine.planBluetoothMbc(hiRes, DbfbMode.Off, false, voicing, false, 0.5f, 1f, 1f, pre, pre, null, false, soft)

    /** A compressor's gain at [level] dBFS in-band, knee ignored. */
    private fun gainDb(band: MbcBandSpec, level: Float): Float {
        val reduction = if (band.ratio > 1f && level > band.threshold) (1f / band.ratio - 1f) * (level - band.threshold) else 0f
        return band.postGain + reduction
    }

    /** A typical HearPrint result: treble lift, nothing below 1 kHz. */
    private val hearing = FloatArray(EqBands.count) { i -> if (EqBands.frequencies[i] >= 2000f) 4f else 0f }

    @Test
    fun loudPassagesPlayExactlyAsBefore() {
        val soft = HearPrint.softLift(hearing)
        val without = plan(hearing, FloatArray(EqBands.count), hiRes = true)
        val with = plan(hearing, soft, hiRes = true)
        assertEquals(without.map { it.cutoffFrequency }, with.map { it.cutoffFrequency })
        for (zone in without.indices) {
            val a = without[zone]
            val b = with[zone]
            if (b.postGain == a.postGain) continue  // no lift in this zone
            // From the old threshold (hot - span) up to well past the hot level: same gain.
            var level = a.threshold
            while (level <= a.threshold + 30f) {
                assertEquals("zone $zone at $level dB", gainDb(a, level), gainDb(b, level), 0.01f)
                level += 1f
            }
        }
    }

    @Test
    fun quietPassagesGetTheWholeExtraLift() {
        val soft = HearPrint.softLift(hearing)
        val without = plan(hearing, FloatArray(EqBands.count), hiRes = true)
        val with = plan(hearing, soft, hiRes = true)
        var lifted = 0
        for (zone in without.indices) {
            val extra = with[zone].postGain - without[zone].postGain
            if (extra <= 0f) continue
            lifted++
            val quiet = with[zone].threshold - 1f
            assertEquals(extra, gainDb(with[zone], quiet) - gainDb(without[zone], quiet), 0.01f)
            // Never below the plan without it, at any level.
            for (level in -90..0) assertTrue(gainDb(with[zone], level.toFloat()) >= gainDb(without[zone], level.toFloat()) - 0.01f)
            assertTrue(with[zone].ratio <= DspEngine.BT_BOOST_MAX_RATIO + 1e-3f)
        }
        assertTrue("the treble zones carry the lift", lifted >= 2)
    }

    @Test
    fun noHearPrintMeansNoChange() {
        val flat = FloatArray(EqBands.count)
        val a = plan(flat, flat)
        val b = plan(flat, HearPrint.softLift(flat))
        for (i in a.indices) {
            assertEquals(a[i].postGain, b[i].postGain, 0f)
            assertEquals(a[i].threshold, b[i].threshold, 0f)
            assertEquals(a[i].ratio, b[i].ratio, 0f)
        }
    }

    @Test
    fun softLiftIsAShareNeverACutAndCapped() {
        val curve = floatArrayOf(-3f, 0f, 2f, 6f, 9f, 20f).let { c -> FloatArray(EqBands.count) { c[it % c.size] } }
        HearPrint.softLift(curve).forEachIndexed { i, v ->
            assertTrue(v >= 0f)
            assertTrue(v <= HearPrint.SOFT_LIFT_MAX_DB)
            if (curve[i] > 0f) assertEquals(minOf(curve[i] * HearPrint.SOFT_LIFT_SHARE, HearPrint.SOFT_LIFT_MAX_DB), v, 1e-4f)
        }
    }
}

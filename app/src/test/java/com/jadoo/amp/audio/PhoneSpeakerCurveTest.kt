package com.jadoo.amp.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSpeakerCurveTest {
    private val curve = FloatArray(EqBands.count) { DeviceType.PhoneSpeaker.correctionDb(it, 0.85f) }

    @Test
    fun curveOnItsOwnNeedsNoInputTrim() {
        // The lifts are paid for by the sub-bass cut: no volume is taken back.
        assertEquals(0f, DspEngine().levelMatchTrimDb(curve, curve, FloatArray(EqBands.count)), 0.001f)
    }

    @Test
    fun voiceStaysAtBypass() {
        for (hz in listOf(1000f, 1600f, 2500f)) {
            assertEquals(0f, curve[EqBands.frequencies.toList().indexOf(hz)], 0.001f)
        }
    }

    @Test
    fun subBassIsCutAndNothingBelow160HzIsBoosted() {
        for (i in 0 until EqBands.count) {
            if (EqBands.frequencies[i] < 160f) assertTrue(curve[i] < 0f)
        }
        assertTrue(curve.all { it <= 2f })
    }

    @Test
    fun notTaperedByQualityTier() {
        for (i in 0 until EqBands.count) {
            assertEquals(curve[i], DeviceType.PhoneSpeaker.correctionDb(i, 0f), 0.001f)
        }
    }

    @Test
    fun onlyOfferedOnThePhoneSpeaker() {
        assertTrue(DeviceType.PhoneSpeaker.allowedOn(speaker = true))
        assertFalse(DeviceType.PhoneSpeaker.allowedOn(speaker = false))
        assertTrue(DeviceType.General.allowedOn(speaker = true))
        assertTrue(DeviceType.General.allowedOn(speaker = false))
        for (t in DeviceType.entries) {
            if (t != DeviceType.General && t != DeviceType.PhoneSpeaker) {
                assertFalse(t.allowedOn(speaker = true))
                assertTrue(t.allowedOn(speaker = false))
            }
        }
    }
}

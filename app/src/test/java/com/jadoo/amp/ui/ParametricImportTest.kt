package com.jadoo.amp.ui

import com.jadoo.amp.audio.AutoEq
import com.jadoo.amp.audio.DigitalFilterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ParametricImportTest {

    // ── Typed band values (the numeric entry on each slider) ────────────

    @Test
    fun typedFrequencyAcceptsKiloAndHertzSuffixes() {
        assertEquals(1200f, parseTypedValue("1.2k", kiloHz = true)!!, 1e-3f)
        assertEquals(1200f, parseTypedValue("1200 Hz", kiloHz = true)!!, 1e-3f)
        assertEquals(1500f, parseTypedValue("1,5 kHz", kiloHz = true)!!, 1e-3f)
        assertEquals(20f, parseTypedValue("20", kiloHz = true)!!, 1e-3f)
    }

    @Test
    fun typedGainAcceptsDbSuffixAndComma() {
        assertEquals(-3.5f, parseTypedValue("-3,5 dB", kiloHz = false)!!, 1e-4f)
        assertEquals(2f, parseTypedValue("  +2 ", kiloHz = false)!!, 1e-4f)
    }

    @Test
    fun typedQIsPlainNumber() {
        assertEquals(0.7f, parseTypedValue("0.7", kiloHz = false)!!, 1e-4f)
    }

    @Test
    fun typedValueRejectsNonNumbers() {
        assertNull(parseTypedValue("", kiloHz = true))
        assertNull(parseTypedValue("abc", kiloHz = false))
        assertNull(parseTypedValue("NaN", kiloHz = false))
        assertNull(parseTypedValue("1k", kiloHz = false)) // k only means kilo for frequency
    }

    // ── Pasted or picked AutoEQ text (Import on the AutoEQ screen) ──────

    @Test
    fun importParsesPastedAutoEqTextWithWindowsLineEndings() {
        val text = "Preamp: -6.2 dB\r\n" +
            "Filter 1: ON PK Fc 105 Hz Gain -2.1 dB Q 0.7\r\n" +
            "Filter 2: ON LS Fc 80 Hz Gain 4.0 dB Q 0.7\r\n" +
            "Filter 3: OFF PK Fc 1000 Hz Gain 1.0 dB Q 1.0\r\n"
        val profile = AutoEq.parseParametricEq(text)
        assertNotNull(profile)
        assertEquals(-6.2f, profile!!.preampDb, 1e-4f)
        // The disabled filter is skipped, so two bands come through.
        assertEquals(2, profile.bands.size)
        assertEquals(DigitalFilterEngine.FilterType.Peak, profile.bands[0].type)
        assertEquals(105f, profile.bands[0].frequencyHz, 1e-3f)
        assertEquals(-2.1f, profile.bands[0].gainDb, 1e-4f)
        assertEquals(DigitalFilterEngine.FilterType.LowShelf, profile.bands[1].type)
        assertEquals(80f, profile.bands[1].frequencyHz, 1e-3f)
    }

    @Test
    fun importRejectsTextWithNoFilters() {
        assertNull(AutoEq.parseParametricEq("Hello, this is not an EQ file."))
        assertNull(AutoEq.parseParametricEq(""))
    }
}

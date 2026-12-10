package com.jadoo.amp.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerSaveTest {

    private fun battery(percent: Int = 80, charging: Boolean = false, saver: Boolean = false) =
        BatteryState(batteryPercent = percent, charging = charging, powerSave = saver)

    @Test
    fun offAndHealthyBatteryIsNotLowPower() {
        assertFalse(lowPowerActive(manual = false, battery()))
        assertFalse(lowPowerActive(manual = false, battery(percent = 16)))
    }

    @Test
    fun manualSwitchAlwaysTurnsItOn() {
        assertTrue(lowPowerActive(manual = true, battery()))
        assertTrue(lowPowerActive(manual = true, battery(percent = 100, charging = true)))
    }

    @Test
    fun lowBatteryTurnsItOnByItself() {
        assertEquals(15, LOW_BATTERY_PERCENT)
        assertTrue(lowPowerActive(manual = false, battery(percent = 15)))
        assertTrue(lowPowerActive(manual = false, battery(percent = 0)))
        assertFalse(lowPowerActive(manual = false, battery(percent = 16)))
    }

    @Test
    fun batterySaverTurnsItOnByItself() {
        assertTrue(lowPowerActive(manual = false, battery(percent = 90, saver = true)))
        assertTrue(lowPowerActive(manual = false, battery(percent = 90, charging = true, saver = true)))
    }

    @Test
    fun chargingOrUnknownLevelIsNotLow() {
        assertFalse(lowPowerActive(manual = false, battery(percent = 10, charging = true)))
        assertFalse(lowPowerActive(manual = false, battery(percent = -1)))
    }

    @Test
    fun lowPowerAsksFor60Hz() {
        assertEquals(60f, preferredRefreshRate(lowPower = true, supportedHz = listOf(60f, 90f, 120f)), 0f)
    }

    @Test
    fun normalAsksForTheHighestRate() {
        assertEquals(120f, preferredRefreshRate(lowPower = false, supportedHz = listOf(60f, 120f, 90f)), 0f)
        assertEquals(0f, preferredRefreshRate(lowPower = false, supportedHz = emptyList()), 0f)
    }
}

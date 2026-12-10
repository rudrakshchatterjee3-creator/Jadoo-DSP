package com.jadoo.amp.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerCommandTest {

    @Test
    fun parseAcceptsTheThreeWords() {
        assertEquals(PowerCommand.ON, PowerCommand.parse("on"))
        assertEquals(PowerCommand.OFF, PowerCommand.parse("off"))
        assertEquals(PowerCommand.TOGGLE, PowerCommand.parse("toggle"))
    }

    @Test
    fun parseIgnoresCaseAndSpaces() {
        assertEquals(PowerCommand.ON, PowerCommand.parse("  ON "))
        assertEquals(PowerCommand.OFF, PowerCommand.parse("Off"))
        assertEquals(PowerCommand.TOGGLE, PowerCommand.parse("\tToggle\n"))
    }

    @Test
    fun parseRejectsUnknownAndMissing() {
        assertNull(PowerCommand.parse(null))
        assertNull(PowerCommand.parse(""))
        assertNull(PowerCommand.parse("yes"))
        assertNull(PowerCommand.parse("true"))
        assertNull(PowerCommand.parse("1"))
    }

    @Test
    fun onAndOffIgnoreCurrentState() {
        assertEquals(true, PowerCommand.ON.resolve(current = false))
        assertEquals(true, PowerCommand.ON.resolve(current = true))
        assertEquals(false, PowerCommand.OFF.resolve(current = false))
        assertEquals(false, PowerCommand.OFF.resolve(current = true))
    }

    @Test
    fun toggleFlipsCurrentState() {
        assertEquals(true, PowerCommand.TOGGLE.resolve(current = false))
        assertEquals(false, PowerCommand.TOGGLE.resolve(current = true))
    }

    @Test
    fun wireNameRoundTripsThroughParse() {
        PowerCommand.values().forEach { command ->
            assertEquals(command, PowerCommand.parse(command.wireName))
        }
    }
}

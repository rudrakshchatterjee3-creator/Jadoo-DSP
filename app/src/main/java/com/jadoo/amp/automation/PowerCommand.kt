package com.jadoo.amp.automation

/**
 * Master power requests from outside the Dashboard: the Quick Settings tile
 * and Tasker. Kept free of Android types so the parsing can be unit tested.
 *
 * Tasker contract (see docs/TASKER.md):
 *  - In:  action [ACTION_POWER], extra [EXTRA_STATE] = "on" | "off" | "toggle"
 *  - Out: action [ACTION_POWER_CHANGED], extra [EXTRA_ENABLED] (boolean)
 */
enum class PowerCommand {
    ON, OFF, TOGGLE;

    /** The power state this command leaves behind, given the current one. */
    fun resolve(current: Boolean): Boolean = when (this) {
        ON -> true
        OFF -> false
        TOGGLE -> !current
    }

    /** The lowercase word used on the wire ("on", "off", "toggle"). */
    val wireName: String get() = name.lowercase()

    companion object {
        const val ACTION_POWER = "com.jadoo.amp.action.POWER"
        const val EXTRA_STATE = "state"
        const val ACTION_POWER_CHANGED = "com.jadoo.amp.action.POWER_CHANGED"
        const val EXTRA_ENABLED = "enabled"

        /** Parses a wire word, ignoring case and surrounding spaces. Null when unknown. */
        fun parse(value: String?): PowerCommand? = when (value?.trim()?.lowercase()) {
            "on" -> ON
            "off" -> OFF
            "toggle" -> TOGGLE
            else -> null
        }
    }
}

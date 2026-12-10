package com.jadoo.amp.ui.theme

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Battery level at or below which low-power mode turns on by itself. Android's
 * own low-battery warning sits at the same level.
 */
const val LOW_BATTERY_PERCENT = 15

/** What the system reports about the battery right now. */
data class BatteryState(val batteryPercent: Int, val charging: Boolean, val powerSave: Boolean = false)

/**
 * Should the low-power visuals be on? Pure, so the decision is unit-tested.
 *
 * - [manual]: the user switched low-power mode on. Always on.
 * - Android's battery saver is on: on.
 * - The battery is at or below [LOW_BATTERY_PERCENT] and not charging: on.
 *   A charging phone does not count, and an unknown level (-1) does not count.
 */
fun lowPowerActive(manual: Boolean, battery: BatteryState): Boolean =
    manual || battery.powerSave ||
        (!battery.charging && battery.batteryPercent in 0..LOW_BATTERY_PERCENT)

/** Reads the battery state from the sticky battery broadcast. */
fun readBatteryState(context: Context): BatteryState {
    // A null receiver returns the sticky battery broadcast without registering anything.
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val saver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    return batteryToState(battery, saver)
}

/** Turns the battery broadcast into a [BatteryState]. Null intent → unknown level. */
internal fun batteryToState(battery: Intent?, powerSave: Boolean = false): BatteryState {
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    return BatteryState(percent, charging, powerSave)
}

/**
 * Whether low-power mode is active right now. Live: a receiver follows the
 * battery level and battery saver, so the mode turns on or off without a restart. The theme
 * reads this once and turns off the decorative motion and the glass blur from it.
 */
@Composable
fun rememberLowPowerActive(manual: Boolean): Boolean {
    val context = LocalContext.current
    val state = remember(context) { mutableStateOf(readBatteryState(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                state.value = readBatteryState(context)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return lowPowerActive(manual, state.value)
}

/** Refresh rate asked for in low-power mode. */
const val LOW_POWER_REFRESH_HZ = 60f

/**
 * The refresh rate to request: [LOW_POWER_REFRESH_HZ] in low-power mode,
 * otherwise the highest rate the display supports. Pure, so it is unit-tested.
 * 0 means "no preference" (no modes reported).
 */
fun preferredRefreshRate(lowPower: Boolean, supportedHz: List<Float>): Float =
    if (lowPower) LOW_POWER_REFRESH_HZ else (supportedHz.maxOrNull() ?: 0f)

/** Asks the window for the refresh rate [preferredRefreshRate] picks. The system may still limit it. */
fun applyPreferredRefreshRate(activity: Activity, lowPower: Boolean) {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display
    else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay
    val rate = preferredRefreshRate(lowPower, display?.supportedModes?.map { it.refreshRate } ?: emptyList())
    val attrs = activity.window.attributes
    if (attrs.preferredRefreshRate != rate) {
        attrs.preferredRefreshRate = rate
        activity.window.attributes = attrs
    }
}

package com.jadoo.amp.ui.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln

/**
 * The app's haptic vocabulary.
 *
 * Direction is felt, not just heard: a value going DOWN gives a light tick
 * and a value going UP a full-strength one. Crossing a detent (0 dB, a decade
 * line) gives one crisp click, and hitting the end of a range a softer click,
 * so a slider can be set by feel.
 *
 * Built from VibrationEffect composition primitives where the motor supports
 * them (API 30+, most phones with a linear motor): those are short, tuned
 * pulses, which is what makes a tick feel sharp instead of buzzy. Older or
 * cheaper motors fall back to the predefined tick/click effects (API 29) and
 * then to short one-shots with amplitude.
 *
 * Every call is posted to its own thread: a slider drag can request a tick per
 * frame, and a vibrator binder call on the main thread costs frames. Ticks
 * closer together than [MIN_INTERVAL_MS] are dropped, so a fast swipe reads as
 * a clean ratchet rather than one smeared buzz.
 *
 * Uses the TOUCH usage, so the system's own "Touch feedback" switch and
 * intensity (Android 13+) still apply on top of the in-app switch.
 */
class JadooHaptics internal constructor(
    private val vibrator: Vibrator?,
    val enabled: Boolean
) {
    private enum class Kind { Down, Up, Detent, Edge, Select, Confirm, ToggleOn, ToggleOff, PowerOn, PowerOff, Reject }

    private val primitives: Boolean = vibrator != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        vibrator.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_TICK,
            VibrationEffect.Composition.PRIMITIVE_CLICK
        )
    private val rise: Boolean = primitives &&
        vibrator!!.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
            VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
        )
    private val amplitude: Boolean = vibrator?.hasAmplitudeControl() == true

    @Volatile private var lastTickAt = 0L

    /** A value stepped down: light and low. */
    fun stepDown() = play(Kind.Down, throttle = true)
    /** A value stepped up: firmer and brighter than [stepDown]. */
    fun stepUp() = play(Kind.Up, throttle = true)
    /** Landed on or crossed a detent (0 dB, a decade). The sharpest click. */
    fun detent() = play(Kind.Detent, throttle = false)
    /** Hit the end of a range. */
    fun edge() = play(Kind.Edge, throttle = false)
    /** Picked an option: a tab, a chip, a band. */
    fun select() = play(Kind.Select, throttle = false)
    /** A button press or a saved action. */
    fun confirm() = play(Kind.Confirm, throttle = false)
    fun toggle(on: Boolean) = play(if (on) Kind.ToggleOn else Kind.ToggleOff, throttle = false)
    fun power(on: Boolean) = play(if (on) Kind.PowerOn else Kind.PowerOff, throttle = false)
    fun reject() = play(Kind.Reject, throttle = false)

    /** [up] true → [stepUp], false → [stepDown]. */
    fun step(up: Boolean) = if (up) stepUp() else stepDown()

    /**
     * A value step whose strength follows where the value now sits in its
     * range, [fraction] 0 (bottom) .. 1 (top): a faint tick near the bottom,
     * a firm one near the top, every step in between a little stronger or
     * weaker than the last, the way a Taptic Engine ratchet feels. Going up
     * is a touch brighter than going down at the same place.
     */
    fun level(fraction: Float, up: Boolean) {
        val v = vibrator ?: return
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTickAt < MIN_INTERVAL_MS) return
        lastTickAt = now
        val f = fraction.coerceIn(0f, 1f)
        val strength = (LEVEL_MIN + (1f - LEVEL_MIN) * f) * (if (up) 1f else 0.9f)
        val effect = when {
            primitives && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, strength).compose()
            amplitude -> VibrationEffect.createOneShot(6L + (6f * f).toLong(), (30 + 225 * strength).toInt().coerceIn(1, 255))
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> VibrationEffect.createPredefined(
                if (f < 0.5f) VibrationEffect.EFFECT_TICK else VibrationEffect.EFFECT_CLICK)
            else -> VibrationEffect.createOneShot(8L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        handler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(effect, TOUCH_AUDIO_ATTRIBUTES)
                }
            } catch (_: Exception) { }
        }
    }

    private fun play(kind: Kind, throttle: Boolean) {
        val v = vibrator ?: return
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (throttle && now - lastTickAt < MIN_INTERVAL_MS) return
        lastTickAt = now
        val effect = effectFor(kind) ?: return
        handler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(effect, TOUCH_AUDIO_ATTRIBUTES)
                }
            } catch (_: Exception) {
                // A vibrator HAL refusing an effect is never worth a crash.
            }
        }
    }

    private fun effectFor(kind: Kind): VibrationEffect? = when {
        primitives && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> composed(kind)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> predefined(kind)
        else -> oneShot(kind)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun composed(kind: Kind): VibrationEffect {
        val c = VibrationEffect.startComposition()
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        // Only TICK and CLICK: the shortest, sharpest pulses. LOW_TICK and
        // THUD are low-frequency waveforms; on linear motors tuned like
        // vivo's they felt longer and STRONGER than a full tick, so "down"
        // read as the heavier direction and every step felt muffled.
        // Direction is carried by strength of the same crisp tick.
        when (kind) {
            Kind.Down -> c.addPrimitive(tick, 0.45f)
            Kind.Up -> c.addPrimitive(tick, 1f)
            Kind.Detent -> c.addPrimitive(click, 1f)
            Kind.Edge -> c.addPrimitive(click, 0.6f)
            Kind.Select -> c.addPrimitive(tick, 1f)
            Kind.Confirm -> c.addPrimitive(click, 0.7f)
            Kind.ToggleOn -> {
                c.addPrimitive(tick, 0.5f)
                c.addPrimitive(click, 0.9f, 40)
            }
            Kind.ToggleOff -> {
                c.addPrimitive(click, 0.5f)
                c.addPrimitive(tick, 0.45f, 40)
            }
            Kind.PowerOn -> {
                if (rise) c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.6f)
                c.addPrimitive(click, 1f, if (rise) 10 else 0)
            }
            Kind.PowerOff -> {
                c.addPrimitive(click, 0.6f)
                if (rise) c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.5f, 20)
            }
            Kind.Reject -> {
                c.addPrimitive(click, 0.7f)
                c.addPrimitive(click, 0.7f, 70)
            }
        }
        return c.compose()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun predefined(kind: Kind): VibrationEffect = VibrationEffect.createPredefined(
        when (kind) {
            Kind.Down -> VibrationEffect.EFFECT_TICK
            Kind.Up, Kind.Select -> VibrationEffect.EFFECT_CLICK
            Kind.Detent, Kind.Edge, Kind.ToggleOn, Kind.PowerOn -> VibrationEffect.EFFECT_HEAVY_CLICK
            Kind.Confirm, Kind.ToggleOff, Kind.PowerOff -> VibrationEffect.EFFECT_CLICK
            Kind.Reject -> VibrationEffect.EFFECT_DOUBLE_CLICK
        }
    )

    private fun oneShot(kind: Kind): VibrationEffect {
        val (ms, amp) = when (kind) {
            Kind.Down -> 6L to 70
            Kind.Up, Kind.Select -> 9L to 170
            Kind.Detent, Kind.Edge, Kind.ToggleOn, Kind.PowerOn -> 14L to 255
            Kind.Confirm, Kind.ToggleOff, Kind.PowerOff -> 10L to 190
            Kind.Reject -> 20L to 220
        }
        return VibrationEffect.createOneShot(ms, if (amplitude) amp else VibrationEffect.DEFAULT_AMPLITUDE)
    }

    companion object {
        /** Shortest gap between two drag ticks. Below this they blur into a buzz. */
        private const val MIN_INTERVAL_MS = 22L

        /** [level]'s strength at the bottom of a range; 1 at the top. */
        private const val LEVEL_MIN = 0.18f

        private val TOUCH_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        private val handler: Handler by lazy {
            Handler(HandlerThread("jadoo-haptics").apply { start() }.looper)
        }

        /** Does nothing; the default outside the app's theme (previews, tests). */
        val None = JadooHaptics(null, false)

        fun create(context: Context, enabled: Boolean): JadooHaptics {
            val vibrator = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
            } catch (_: Exception) { null }
            return JadooHaptics(vibrator?.takeIf { it.hasVibrator() }, enabled)
        }
    }
}

val LocalJadooHaptics = staticCompositionLocalOf { JadooHaptics.None }

/** Provides the app's haptics to [content]; [enabled] is the in-app switch. */
@Composable
fun ProvideJadooHaptics(enabled: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val haptics = remember(context, enabled) { JadooHaptics.create(context, enabled) }
    CompositionLocalProvider(LocalJadooHaptics provides haptics, content = content)
}

/**
 * Turns a continuously changing value into ratchet clicks.
 *
 * The value is cut into steps ([scale] maps it first, so a frequency can step
 * in thirds of an octave). Moving into a new step plays [JadooHaptics.stepUp]
 * or [JadooHaptics.stepDown] by direction; crossing or landing on one of
 * [detents] plays [JadooHaptics.detent]; reaching either end of [range] plays
 * [JadooHaptics.edge] once.
 */
class ValueHaptics(
    private val haptics: JadooHaptics,
    private val step: Float,
    private val range: ClosedFloatingPointRange<Float>,
    private val detents: FloatArray = FloatArray(0),
    private val scale: (Float) -> Float = { it }
) {
    private var last: Float = Float.NaN
    private var lastBucket = 0

    private fun bucket(v: Float) = floor(scale(v) / step + 0.5f).toInt()

    /** Where [v] sits in [range], 0..1, measured on the same [scale] the steps use. */
    private fun fraction(v: Float): Float {
        val lo = scale(range.start); val hi = scale(range.endInclusive)
        return if (hi > lo) ((scale(v) - lo) / (hi - lo)).coerceIn(0f, 1f) else 0.5f
    }

    /** Feed every new value, in order. */
    fun onValue(value: Float) {
        if (last.isNaN()) { reset(value); return }
        if (value == last) return
        val previous = last
        val b = bucket(value)
        last = value
        val atEdge = value <= range.start || value >= range.endInclusive
        val wasAtEdge = previous <= range.start || previous >= range.endInclusive
        if (atEdge && !wasAtEdge) { lastBucket = b; haptics.edge(); return }
        val crossed = detents.any { d ->
            (previous < d && value >= d) || (previous > d && value <= d)
        }
        if (crossed) { lastBucket = b; haptics.detent(); return }
        if (b != lastBucket) {
            haptics.level(fraction(value), up = b > lastBucket)
            lastBucket = b
        }
    }

    /** Starts tracking from [value] without a click, e.g. at drag start. */
    fun reset(value: Float) {
        last = value
        lastBucket = bucket(value)
    }

    /**
     * Re-syncs when the value moved without passing through [onValue] (a
     * stepper, a typed value, a preset), so the next drag does not click for
     * the jump.
     */
    fun follow(current: Float) {
        if (last.isNaN() || abs(current - last) > 1e-4f) reset(current)
    }

    companion object {
        /** Log2 scale: with step 1/3 a click every third of an octave. */
        val octaves: (Float) -> Float = { ln(it.coerceAtLeast(1e-3f)) / ln(2f) }
    }
}

/** Remembers a [ValueHaptics] for the current [LocalJadooHaptics]. */
@Composable
fun rememberValueHaptics(
    step: Float,
    range: ClosedFloatingPointRange<Float>,
    detents: FloatArray = FloatArray(0),
    scale: (Float) -> Float = { it }
): ValueHaptics {
    val haptics = LocalJadooHaptics.current
    return remember(haptics, step, range) { ValueHaptics(haptics, step, range, detents, scale) }
}

/** Plays a click for a discrete +/- step and an edge thud when [atLimit]. */
fun JadooHaptics.discreteStep(up: Boolean, atLimit: Boolean) {
    if (atLimit) edge() else step(up)
}

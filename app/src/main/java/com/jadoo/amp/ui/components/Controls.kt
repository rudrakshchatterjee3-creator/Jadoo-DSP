package com.jadoo.amp.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.haptics.ValueHaptics
import com.jadoo.amp.ui.theme.GlassLevel
import com.jadoo.amp.ui.theme.JadooTheme
import com.jadoo.amp.ui.theme.LocalUiStyle
import com.jadoo.amp.ui.theme.UiStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The app's control set: one button family, one stepper, one slider, one
 * value field and one tab strip. Every screen uses these instead of drawing
 * its own, so radii, press feedback and haptics agree everywhere.
 *
 * Radii come from JadooTheme.shapes only: controls on `control`, the tab
 * indicator nested inside its strip at strip radius minus the strip padding,
 * so the curves stay concentric.
 */

/** Button weight, highest first. One [Primary] per screen at most. */
enum class JadooButtonStyle { Primary, Tonal, Outline, Text }

/**
 * The app's button. Presses shrink it slightly on a spring and give a click
 * through [LocalJadooHaptics]; radius is the theme's control radius, not a pill.
 */
@Composable
fun JadooButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: JadooButtonStyle = JadooButtonStyle.Tonal,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    /** Called with true while the button is held down and false on release (hold-to-compare). */
    onPressedChange: ((Boolean) -> Unit)? = null
) {
    val haptics = LocalJadooHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    if (onPressedChange != null) {
        val latest by rememberUpdatedState(onPressedChange)
        LaunchedEffect(pressed) { latest(pressed) }
        DisposableEffect(Unit) { onDispose { latest(false) } }
    }
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, JadooTheme.motion.fastSpec(), label = "btn_press")
    val shape = JadooTheme.shapes.control
    val click = { haptics.confirm(); onClick() }
    val mod = modifier.heightIn(min = 48.dp).scale(scale)
    val padding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
    val scheme = MaterialTheme.colorScheme
    when (style) {
        JadooButtonStyle.Primary -> Button(
            onClick = click, modifier = mod, enabled = enabled, shape = shape,
            interactionSource = interaction, contentPadding = padding,
            colors = if (destructive) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
                     else ButtonDefaults.buttonColors()
        ) { content() }
        JadooButtonStyle.Tonal -> FilledTonalButton(
            onClick = click, modifier = mod, enabled = enabled, shape = shape,
            interactionSource = interaction, contentPadding = padding,
            colors = jadooTonalButtonColors(), border = jadooTonalButtonBorder()
        ) { content() }
        JadooButtonStyle.Outline -> OutlinedButton(
            onClick = click, modifier = mod, enabled = enabled, shape = shape,
            interactionSource = interaction, contentPadding = padding,
            colors = if (destructive) ButtonDefaults.outlinedButtonColors(contentColor = scheme.error)
                     else ButtonDefaults.outlinedButtonColors()
        ) { content() }
        JadooButtonStyle.Text -> TextButton(
            onClick = click, modifier = mod, enabled = enabled, shape = shape,
            interactionSource = interaction,
            colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = scheme.error)
                     else ButtonDefaults.textButtonColors()
        ) { content() }
    }
}

/**
 * A square −/+ stepper key. One press = one step; holding repeats, starting
 * after 380 ms and speeding up, with a haptic tick per step (handled by the
 * caller's [onStep], which knows the direction and the limits).
 */
@Composable
fun StepperButton(
    icon: ImageVector,
    contentDescription: String,
    onStep: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp
) {
    val step by rememberUpdatedState(onStep)
    var pressed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, JadooTheme.motion.expressive, label = "stepper_press")
    val shape = JadooTheme.shapes.control
    val fill by animateColorAsState(
        if (pressed) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        JadooTheme.motion.fastSpec(), label = "stepper_fill")
    Box(
        modifier
            .size(size)
            .scale(scale)
            .clip(shape)
            .jadooControlBackground(fill, shape)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
                onClick { if (enabled) step(); enabled }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    step()
                    val repeat: Job = scope.launch {
                        delay(380)
                        var gap = 110L
                        while (true) {
                            step()
                            delay(gap)
                            gap = (gap * 0.86f).toLong().coerceAtLeast(35L)
                        }
                    }
                    waitForUpOrCancellation()
                    repeat.cancel()
                    pressed = false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon, null, Modifier.size(20.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onSurface
                   else MaterialTheme.colorScheme.onSurface.copy(alpha = JadooTheme.alpha.disabled)
        )
    }
}

/**
 * The app's slider, in the expressive style: a thick rounded track split
 * around a slim vertical handle, the filled part glowing in the accent from
 * [origin] (0 dB for a gain, the left end otherwise) to the handle, and a
 * small stop dot at the far end. Held, the handle grows and a bubble with
 * [label] floats above it; pulled past either end the track stretches like
 * rubber and springs back. A value that changes from outside (a stepper, a
 * preset, undo) glides to its place on a spring instead of jumping.
 * [haptics] turns the drag into a ratchet whose strength follows the value.
 *
 * Own gesture handling, not Material's Slider: that one set the value on
 * finger-down, so a page scroll that started on a slider moved it. Here the
 * value changes only once a drag has gone past the touch slop mostly
 * sideways; a mostly vertical swipe is left alone for the scroll. A tap
 * (lifted before the slop) seeks to where it landed. A drag that starts on the handle moves it by the finger's
 * travel (no jump); one that starts on the track jumps to the finger first.
 * Accessibility services set it through the progress semantics.
 */
@Composable
fun JadooSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    origin: Float = valueRange.start,
    accent: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    haptics: ValueHaptics? = null,
    onValueChangeFinished: (() -> Unit)? = null,
    /** Extra marks on the track (e.g. decade lines), in value units. */
    marks: FloatArray = FloatArray(0),
    /** Shown in a bubble above the handle while it is held. */
    label: String? = null
) {
    var active by remember { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val inactive = MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.10f else 0.08f)
    val markColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f)
    val trackAccent = if (enabled) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f)
    val bubbleBg = MaterialTheme.colorScheme.inverseSurface
    val bubbleFg = MaterialTheme.colorScheme.inverseOnSurface
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
    val bubbleStyle = MaterialTheme.typography.labelLarge.copy(
        fontWeight = FontWeight.SemiBold, color = bubbleFg, fontFeatureSettings = "tnum")

    val shown = value.coerceIn(valueRange)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val currentValue by rememberUpdatedState(shown)
    val change by rememberUpdatedState { v: Float ->
        haptics?.let { it.follow(currentValue); it.onValue(v) }
        onValueChange(v)
    }
    val finished by rememberUpdatedState(onValueChangeFinished)

    // Where the handle is drawn, 0..1. Follows the finger exactly while held;
    // otherwise springs to a value set from outside.
    val position = remember { androidx.compose.animation.core.Animatable((shown - valueRange.start) / span) }
    val target = (shown - valueRange.start) / span
    // Reduced motion and low-power mode: the handle, grip and rubber band snap.
    val moving by rememberUpdatedState(JadooTheme.motion.enabled)
    LaunchedEffect(target, active) {
        if (active || !moving) position.snapTo(target)
        else position.animateTo(target, androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f))
    }
    // Rubber band past the ends, in px (signed), springs back on release.
    val stretch = remember { androidx.compose.animation.core.Animatable(0f) }
    val grip by animateFloatAsState(if (active && enabled) 1f else 0f,
        if (moving) androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 600f)
        else androidx.compose.animation.core.snap(), label = "slider_grip")
    val scope = rememberCoroutineScope()

    Canvas(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(shown, valueRange)
                if (!enabled) disabled()
                setProgress { t ->
                    if (!enabled) return@setProgress false
                    change(t.coerceIn(valueRange)); finished?.invoke(); true
                }
            }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                val inset = HANDLE_HALF.toPx()
                fun usable() = (size.width - 2 * inset).coerceAtLeast(1f)
                fun rawFraction(x: Float): Float {
                    val f = (x - inset) / usable()
                    return if (rtl) 1f - f else f
                }
                fun handleX(v: Float): Float {
                    val f = (v - valueRange.start) / span
                    return inset + (if (rtl) 1f - f else f) * usable()
                }
                val maxStretch = 14.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    val onHandle = kotlin.math.abs(down.position.x - handleX(currentValue)) < 28.dp.toPx()
                    // Phase 1: decide. Nothing is consumed, so a vertical
                    // swipe reaches the scroll container untouched.
                    while (true) {
                        val event = awaitPointerEvent()
                        val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (c.isConsumed || event.changes.count { it.pressed } > 1) return@awaitEachGesture
                        if (!c.pressed) {
                            // A tap (lifted before the slop): seek there. The
                            // handle glides over on its spring.
                            c.consume()
                            val v = valueRange.start + rawFraction(c.position.x).coerceIn(0f, 1f) * span
                            if (v != currentValue) { change(v); finished?.invoke() }
                            return@awaitEachGesture
                        }
                        val d = c.position - down.position
                        val ax = kotlin.math.abs(d.x); val ay = kotlin.math.abs(d.y)
                        if (ay > slop && ay >= ax) return@awaitEachGesture
                        if (ax > slop && ax > ay) { c.consume(); break }
                    }
                    // Phase 2: drag.
                    active = true
                    val startFraction = (currentValue - valueRange.start) / span
                    val startX = down.position.x
                    if (!onHandle) change(valueRange.start + rawFraction(startX).coerceIn(0f, 1f) * span)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            c.consume()
                            val raw = if (onHandle) startFraction + (c.position.x - startX) / usable() * (if (rtl) -1f else 1f)
                                      else rawFraction(c.position.x)
                            // Past an end: the track gives a little, with resistance.
                            val over = when { raw < 0f -> raw; raw > 1f -> raw - 1f; else -> 0f } * usable()
                            val give = maxStretch * kotlin.math.tanh(over / (maxStretch * 4f))
                            scope.launch { stretch.snapTo(give) }
                            val v = valueRange.start + raw.coerceIn(0f, 1f) * span
                            if (v != currentValue) change(v)
                        }
                    } finally {
                        active = false
                        scope.launch {
                            if (moving) stretch.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 400f))
                            else stretch.snapTo(0f)
                        }
                        finished?.invoke()
                    }
                }
            }
    ) {
        val inset = HANDLE_HALF.toPx()
        val s = stretch.value
        // The stretch widens the track toward the side being pulled.
        val left = if (s < 0f) s else 0f
        val right = size.width + (if (s > 0f) s else 0f)
        val usable = (right - left - 2 * inset).coerceAtLeast(1f)
        fun x(f: Float): Float {
            val c = f.coerceIn(0f, 1f)
            return left + inset + (if (rtl) 1f - c else c) * usable
        }
        val trackH = 16.dp.toPx()
        val top = (size.height - trackH) / 2f
        val r = CornerRadius(trackH / 2f)
        val gap = 6.dp.toPx()
        val handleW = (4.dp + 2.dp * grip).toPx()
        val handleH = (36.dp + 8.dp * grip).toPx()
        val hx = x(position.value)
        val ox = x((origin.coerceIn(valueRange) - valueRange.start) / span)
        val originInside = origin > valueRange.start && origin < valueRange.endInclusive

        // Inactive track: everything outside the handle's gap.
        val gapL = hx - handleW / 2f - gap
        val gapR = hx + handleW / 2f + gap
        if (gapL - left > 0.5f) drawRoundRect(inactive, Offset(left, top), Size(gapL - left, trackH), r)
        if (right - gapR > 0.5f) drawRoundRect(inactive, Offset(gapR, top), Size(right - gapR, trackH), r)

        // Active track: from the origin (or the start edge) to the handle's gap.
        val fromX = if (originInside) ox else if (rtl) right else left
        val toX = if (hx >= fromX) gapL else gapR
        val aL = minOf(fromX, toX); val aR = maxOf(fromX, toX)
        if (aR - aL > 0.5f && kotlin.math.abs(hx - fromX) > gap) {
            val towardsHandle = if (hx >= fromX) listOf(trackAccent.copy(alpha = 0.55f), trackAccent)
                                else listOf(trackAccent, trackAccent.copy(alpha = 0.55f))
            // Glow under the fill, stronger while held.
            val glow = (0.16f + 0.18f * grip)
            for (k in 1..3) {
                val g = k * 2.5.dp.toPx()
                drawRoundRect(trackAccent.copy(alpha = glow / (k * 1.6f)), Offset(aL - g / 2f, top - g),
                              Size(aR - aL + g, trackH + 2 * g), CornerRadius(trackH / 2f + g))
            }
            drawRoundRect(androidx.compose.ui.graphics.Brush.horizontalGradient(towardsHandle, startX = aL, endX = aR),
                          Offset(aL, top), Size(aR - aL, trackH), r)
            // A soft highlight along the top edge: the fill reads as lit, not flat.
            drawRoundRect(Color.White.copy(alpha = if (dark) 0.14f else 0.22f), Offset(aL + trackH / 4f, top + 2.dp.toPx()),
                          Size((aR - aL - trackH / 2f).coerceAtLeast(0f), 2.dp.toPx()), CornerRadius(1.dp.toPx()))
        }

        // Stop dot at the far end of the inactive track, and the origin / extra marks.
        val endX = if (rtl) left + trackH / 2f else right - trackH / 2f
        if (kotlin.math.abs(endX - hx) > handleW + gap + 4.dp.toPx()) {
            drawCircle(trackAccent.copy(alpha = 0.85f), 2.dp.toPx(), Offset(endX, size.height / 2f))
        }
        val marksToDraw = buildList {
            if (originInside) add(origin)
            marks.forEach { add(it) }
        }
        for (m in marksToDraw) {
            val mx = x((m - valueRange.start) / span)
            if (kotlin.math.abs(mx - hx) < handleW / 2f + gap + 3.dp.toPx()) continue
            drawCircle(markColor, 2.dp.toPx(), Offset(mx, size.height / 2f))
        }

        // Handle: a slim lit pill, with a halo while held.
        if (grip > 0f) {
            drawRoundRect(trackAccent.copy(alpha = 0.22f * grip), Offset(hx - handleW / 2f - 6.dp.toPx(), (size.height - handleH) / 2f - 4.dp.toPx()),
                          Size(handleW + 12.dp.toPx(), handleH + 8.dp.toPx()), CornerRadius(handleW / 2f + 6.dp.toPx()))
        }
        drawRoundRect(trackAccent, Offset(hx - handleW / 2f, (size.height - handleH) / 2f), Size(handleW, handleH),
                      CornerRadius(handleW / 2f))

        // Value bubble above the handle while held.
        if (label != null && grip > 0.02f) {
            val layout = textMeasurer.measure(label, bubbleStyle)
            val padH = 10.dp.toPx(); val padV = 6.dp.toPx()
            val w = layout.size.width + 2 * padH
            val h = layout.size.height + 2 * padV
            val bx = (hx - w / 2f).coerceIn(-inset, size.width - w + inset)
            val by = (size.height - handleH) / 2f - h - 8.dp.toPx() - 6.dp.toPx() * (1f - grip)
            val a = grip.coerceIn(0f, 1f)
            drawRoundRect(bubbleBg.copy(alpha = a), Offset(bx, by), Size(w, h), CornerRadius(h / 2f))
            drawText(layout, topLeft = Offset(bx + padH, by + padV), alpha = a)
        }
    }
}

/** Half the handle's touch width: the handle's centre never gets closer than this to an end. */
private val HANDLE_HALF = 10.dp

/**
 * A value read-out. With [onClick] it is a field you tap to type the value;
 * without, a plain read-out in the same box so the two never look different.
 */
@Composable
fun ValueField(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    accent: Color? = null
) {
    val shape = JadooTheme.shapes.chip
    val haptics = LocalJadooHaptics.current
    // Tappable values carry a pencil and a hairline outline, so "tap to type"
    // is visible instead of a secret; read-only values stay plain.
    val editable = onClick != null
    Row(
        modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .jadooControlBackground(MaterialTheme.colorScheme.surfaceContainerHighest, shape)
            .then(if (editable) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape) else Modifier)
            .then(if (editable) Modifier.clickable(role = Role.Button) { haptics.select(); onClick?.invoke() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = accent ?: MaterialTheme.colorScheme.onSurface
        )
        if (editable) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Default.Edit, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * One labelled numeric control: label and value on top, then − slider +.
 * Steppers move by [step] (or by [stepFn] when given, for log values) and
 * the value is tappable to type when [onEdit] is set.
 */
@Composable
fun ParameterControl(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    origin: Float = valueRange.start,
    accent: Color = MaterialTheme.colorScheme.primary,
    haptics: ValueHaptics? = null,
    step: Float = 0.1f,
    stepFn: ((Float, Boolean) -> Float)? = null,
    sliderToValue: ((Float) -> Float)? = null,
    valueToSlider: ((Float) -> Float)? = null,
    enabled: Boolean = true,
    onEdit: (() -> Unit)? = null,
    decreaseDescription: String,
    increaseDescription: String
) {
    val h = LocalJadooHaptics.current
    fun stepped(up: Boolean) {
        val next = (stepFn?.invoke(value, up) ?: if (up) value + step else value - step).coerceIn(valueRange)
        if (next == value) { h.edge(); return }
        val atLimit = next <= valueRange.start || next >= valueRange.endInclusive
        val crossedOrigin = origin > valueRange.start && origin < valueRange.endInclusive &&
            ((value < origin && next >= origin) || (value > origin && next <= origin))
        when {
            atLimit -> h.edge()
            crossedOrigin -> h.detent()
            else -> {
                // Strength follows the position, on the slider's own scale (log for frequency).
                val toSlider = valueToSlider ?: { it }
                val lo = toSlider(valueRange.start); val hi = toSlider(valueRange.endInclusive)
                h.level(if (hi > lo) (toSlider(next) - lo) / (hi - lo) else 0.5f, up)
            }
        }
        haptics?.reset(next)
        onValueChange(next)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                 modifier = Modifier.weight(1f))
            ValueField(valueText, onClick = onEdit)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepperButton(Icons.Default.Remove, decreaseDescription, onStep = { stepped(up = false) }, enabled = enabled)
            val toSlider = valueToSlider ?: { it }
            val fromSlider = sliderToValue ?: { it }
            val sliderRange = if (valueToSlider != null) 0f..1f else valueRange
            JadooSlider(
                value = toSlider(value),
                onValueChange = { s ->
                    val v = fromSlider(s).coerceIn(valueRange)
                    haptics?.let { it.follow(value); it.onValue(v) }
                    onValueChange(v)
                },
                valueRange = sliderRange,
                origin = toSlider(origin),
                accent = accent,
                enabled = enabled,
                label = valueText,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    .semantics { contentDescription = label; stateDescription = valueText }
            )
            StepperButton(Icons.Default.Add, increaseDescription, onStep = { stepped(up = true) }, enabled = enabled)
        }
    }
}

/**
 * A tab strip: a control-radius track with a sliding indicator nested inside
 * it at a concentric radius. Selection springs across and ticks.
 */
@Composable
fun JadooTabs(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalJadooHaptics.current
    val outer = JadooTheme.shapes.control
    val inset = 4.dp
    val innerRadius = if (LocalUiStyle.current == UiStyle.LiquidGlass) 12.dp else 8.dp
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(outer)
            .jadooControlBackground(MaterialTheme.colorScheme.surfaceContainerHigh, outer, GlassLevel.Card)
            .padding(inset)
    ) {
        val count = options.size.coerceAtLeast(1)
        val itemWidth = maxWidth / count
        val indicatorX by animateDpAsState(itemWidth * selected, JadooTheme.motion.standardSpec(), label = "tab_x")
        Box(
            Modifier
                .offset(x = indicatorX)
                .width(itemWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(innerRadius))
                .background(MaterialTheme.colorScheme.primary)
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selected
                val color by animateColorAsState(
                    if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    JadooTheme.motion.fastSpec(), label = "tab_label")
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(innerRadius))
                        .clickable(role = Role.Tab) {
                            if (index != selected) { haptics.select(); onSelect(index) }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                         color = color, maxLines = 1)
                }
            }
        }
    }
}

/**
 * A screen's title block. Every full screen uses this one style, so moving
 * between screens never changes the size of the heading.
 */
@Composable
fun ScreenTitle(title: String, modifier: Modifier = Modifier, subtitle: String? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        subtitle?.let {
            Spacer(Modifier.height(2.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

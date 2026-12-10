package com.jadoo.amp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jadoo.amp.R
import com.jadoo.amp.audio.EqBands
import com.jadoo.amp.audio.FineEqBands
import com.jadoo.amp.audio.PreEqResample
import com.jadoo.amp.settings.SavedEqPreset
import com.jadoo.amp.ui.components.GlassPinnedLayout
import com.jadoo.amp.ui.components.GlassTopBar
import com.jadoo.amp.ui.components.GroupHeader
import com.jadoo.amp.ui.components.JadooAlertDialog
import com.jadoo.amp.ui.components.JadooButton
import com.jadoo.amp.ui.components.JadooButtonStyle
import com.jadoo.amp.ui.components.JadooSurface
import com.jadoo.amp.ui.components.JadooTabs
import com.jadoo.amp.ui.components.ScreenTitle
import com.jadoo.amp.ui.components.glassContentSource
import com.jadoo.amp.ui.components.jadooControlBackground
import com.jadoo.amp.ui.components.jadooMenuBorder
import com.jadoo.amp.ui.components.jadooMenuContainer
import com.jadoo.amp.ui.components.jadooMenuShape
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.haptics.rememberValueHaptics
import com.jadoo.amp.ui.theme.JadooTheme
import com.jadoo.amp.ui.theme.LocalUiStyle
import com.jadoo.amp.ui.theme.UiStyle
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val GEQ_MIN = -15f
private const val GEQ_MAX = 15f

private fun bandLabels(advanced: Boolean) = if (advanced) FineEqBands.labels else EqBands.labels

/** "1.25 kHz", "63 Hz" from a band label. */
private fun bandName(label: String) = if (label.endsWith("k")) "${label.dropLast(1)} kHz" else "$label Hz"

private fun formatDb(db: Float) = String.format(Locale.US, "%+.1f", db).replace("+0.0", "0.0").replace("-0.0", "0.0")

private fun snapDb(db: Float): Float {
    val g = db.coerceIn(GEQ_MIN, GEQ_MAX)
    return if (abs(g) < 0.3f) 0f else (g * 2f).roundToInt() / 2f
}

/** A curve in the other mode's layout, the same way the service converts it. */
internal fun graphicCurveForMode(gains: FloatArray, advanced: Boolean): FloatArray = when {
    advanced && gains.size == EqBands.count -> PreEqResample.interpolateToFine(gains)
    !advanced && gains.size == FineEqBands.count -> PreEqResample.reduceToCoarse(gains)
    else -> gains
}

/**
 * The Graphic EQ, full screen. Standard (15 bands) or Advanced (27), only one
 * plays. Three ways to edit, all on the same curve:
 *  - the curve: sweep sideways to draw it, drag up/down to move one band,
 *    tap to pick a band, double-tap to zero it;
 *  - the fader rail under it, one capsule per band;
 *  - the -/+ steppers for the picked band (0.5 dB).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun GraphicEqScreen(
    advanced: Boolean,
    advancedUnavailable: Boolean,
    gains: FloatArray,
    enabled: Boolean,
    graphicEqOff: Boolean,
    savedPresets: List<SavedEqPreset>,
    defaultPresets: List<SavedEqPreset>,
    builtInPresets: Map<String, FloatArray>,
    presetLabel: @Composable (String) -> String,
    selectedPresetName: String?,
    onPresetNameChanged: (String?) -> Unit,
    onAdvancedChanged: (Boolean) -> Unit,
    onBandChanged: (Int, Float) -> Unit,
    /** A whole curve in the current mode's layout (15 or 27 gains). */
    onApplyCurve: (FloatArray) -> Unit,
    onSavePreset: (String, FloatArray) -> Unit,
    onDeletePreset: (String) -> Unit,
    onShowSaveDialog: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalJadooHaptics.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val labels = bandLabels(advanced)
    val count = labels.size
    var selected by remember { mutableIntStateOf(-1) }
    LaunchedEffect(advanced) { selected = -1 }
    var confirmReset by remember { mutableStateOf(false) }
    var contextMenuPreset by remember { mutableStateOf<SavedEqPreset?>(null) }

    val flattened = stringResource(R.string.geq_flattened)
    val undoLabel = stringResource(R.string.peq_undo)

    // ── Undo / redo: one step per gesture (edits closer than 700 ms are one) ──
    val history = remember { mutableStateListOf<FloatArray>() }
    val future = remember { mutableStateListOf<FloatArray>() }
    val lastEditAt = remember { longArrayOf(0L) }
    val latestGains by rememberUpdatedState(gains)
    LaunchedEffect(advanced) { history.clear(); future.clear() }
    fun beginEdit(force: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (force || now - lastEditAt[0] > 700L) {
            val snap = latestGains.copyOf()
            if (history.lastOrNull()?.contentEquals(snap) != true) {
                history.add(snap)
                if (history.size > 60) history.removeAt(0)
            }
            future.clear()
        }
        lastEditAt[0] = now
    }
    fun undo() {
        val prev = history.removeLastOrNull() ?: run { haptics.reject(); return }
        future.add(latestGains.copyOf()); lastEditAt[0] = 0L
        onApplyCurve(prev); haptics.confirm()
    }
    fun redo() {
        val next = future.removeLastOrNull() ?: run { haptics.reject(); return }
        history.add(latestGains.copyOf()); lastEditAt[0] = 0L
        onApplyCurve(next); haptics.confirm()
    }
    fun setBand(i: Int, db: Float) {
        if (i !in 0 until count) return
        val v = (db.coerceIn(GEQ_MIN, GEQ_MAX) * 10f).roundToInt() / 10f
        if (v == latestGains.getOrNull(i)) return
        beginEdit()
        onBandChanged(i, v)
    }
    fun applyCurve(curve: FloatArray) { beginEdit(force = true); onApplyCurve(curve) }
    fun flatten() {
        applyCurve(FloatArray(count))
        onPresetNameChanged(null)
        haptics.confirm()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(flattened, undoLabel, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo()
        }
    }

    val glass = LocalUiStyle.current == UiStyle.LiquidGlass
    val topBar: @Composable RowScope.() -> Unit = {
        IconButton(onClick = onNavigateBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.scr_cd_back))
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = ::undo, enabled = history.isNotEmpty()) {
            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.peq_undo))
        }
        IconButton(onClick = ::redo, enabled = future.isNotEmpty()) {
            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.peq_redo))
        }
        IconButton(onClick = { haptics.select(); confirmReset = true }, enabled = enabled && gains.any { it != 0f }) {
            Icon(Icons.Default.RestartAlt, contentDescription = stringResource(R.string.scr_reset))
        }
    }

    Box(modifier.fillMaxSize()) {
        GlassPinnedLayout(Modifier.fillMaxSize(), header = { if (glass) GlassTopBar(content = topBar) }) { headerTop ->
            val dimens = JadooTheme.dimens
            Column(
                modifier = (if (glass) Modifier.fillMaxSize().glassContentSource() else Modifier.fillMaxSize())
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = dimens.screenPadding)
                    .padding(top = headerTop, bottom = dimens.xxxl),
                verticalArrangement = Arrangement.spacedBy(dimens.md)
            ) {
                if (!glass) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = topBar)
                ScreenTitle(
                    title = stringResource(R.string.geq_title),
                    subtitle = stringResource(if (advanced) R.string.geq_sub_advanced else R.string.geq_sub_standard)
                )

                JadooTabs(
                    options = listOf(stringResource(R.string.geq_mode_standard), stringResource(R.string.geq_mode_advanced)),
                    selected = if (advanced) 1 else 0,
                    onSelect = { tab -> if ((tab == 1) != advanced) onAdvancedChanged(tab == 1) }
                )

                if (advanced && advancedUnavailable) {
                    NoteCard(stringResource(R.string.geq_unavailable), warning = true)
                } else if (graphicEqOff) {
                    NoteCard(stringResource(R.string.geq_off_note))
                }

                GraphicEqCurve(
                    gains = gains,
                    labels = labels,
                    selected = selected,
                    enabled = enabled,
                    onSelect = { selected = it },
                    onBandChanged = ::setBand,
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
                Text(
                    stringResource(R.string.geq_graph_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = dimens.sm)
                )

                FaderRail(
                    gains = gains,
                    labels = labels,
                    selected = selected,
                    enabled = enabled,
                    onSelect = { selected = it },
                    onBandChanged = ::setBand
                )

                BandStepper(
                    label = labels.getOrNull(selected),
                    gainDb = gains.getOrNull(selected),
                    enabled = enabled && selected >= 0,
                    onStep = { delta -> setBand(selected, snapDb(gains[selected] + delta)) },
                    onZero = { setBand(selected, 0f); haptics.detent() }
                )

                if (advanced) {
                    Text(
                        stringResource(R.string.geq_advanced_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = dimens.sm)
                    )
                }

                // ── Presets ─────────────────────────────────────────────────
                GroupHeader(stringResource(R.string.geq_presets))
                val matchedPresetName = remember(gains, savedPresets, advanced) {
                    builtInPresets.entries.find { graphicCurveForMode(it.value, advanced).contentEquals(gains) }?.key
                        ?: savedPresets.find { graphicCurveForMode(it.gains, advanced).contentEquals(gains) }?.name
                }
                val selectedPreset = selectedPresetName?.let { n ->
                    builtInPresets[n]?.let { SavedEqPreset(n, it) } ?: savedPresets.find { it.name == n }
                }
                val overwriteTarget = savedPresets.find { it.name == selectedPresetName }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JadooButton(
                        stringResource(R.string.dash_eq_save_current),
                        onClick = onShowSaveDialog,
                        modifier = Modifier.weight(1f),
                        style = JadooButtonStyle.Tonal,
                        icon = Icons.Default.Save,
                        enabled = enabled
                    )
                    if (selectedPreset != null && !graphicCurveForMode(selectedPreset.gains, advanced).contentEquals(gains)) {
                        JadooButton(
                            stringResource(R.string.dash_eq_revert_named, presetLabel(selectedPreset.name)),
                            onClick = { applyCurve(graphicCurveForMode(selectedPreset.gains, advanced)); haptics.confirm() },
                            modifier = Modifier.weight(1f),
                            style = JadooButtonStyle.Outline,
                            icon = Icons.Default.RestartAlt,
                            enabled = enabled
                        )
                    }
                }
                if (overwriteTarget != null && !graphicCurveForMode(overwriteTarget.gains, advanced).contentEquals(gains)) {
                    TextButton(onClick = { onSavePreset(overwriteTarget.name, gains.copyOf()); haptics.confirm() }, enabled = enabled) {
                        Icon(Icons.Default.Save, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.dash_overwrite_named, overwriteTarget.name))
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    builtInPresets.forEach { (name, curve) ->
                        PresetPill(
                            text = presetLabel(name),
                            curve = curve,
                            selected = name == matchedPresetName,
                            enabled = enabled,
                            onClick = {
                                onPresetNameChanged(name)
                                applyCurve(graphicCurveForMode(curve, advanced))
                                haptics.select()
                            }
                        )
                    }
                    savedPresets.forEach { preset ->
                        val default = defaultPresets.find { it.name == preset.name }
                        val editedDefault = default != null && !default.gains.contentEquals(preset.gains)
                        val pristineDefault = default != null && !editedDefault
                        Box {
                            PresetPill(
                                text = if (editedDefault) stringResource(R.string.dash_eq_preset_edited, preset.name) else preset.name,
                                curve = preset.gains,
                                selected = preset.name == matchedPresetName,
                                enabled = enabled,
                                badge = if (preset.isAdvanced) stringResource(R.string.geq_badge_advanced) else null,
                                onClick = {
                                    onPresetNameChanged(preset.name)
                                    applyCurve(graphicCurveForMode(preset.gains, advanced))
                                    haptics.select()
                                },
                                onLongClick = { haptics.select(); contextMenuPreset = preset }
                            )
                            DropdownMenu(
                                expanded = contextMenuPreset?.name == preset.name,
                                onDismissRequest = { contextMenuPreset = null },
                                shape = jadooMenuShape(),
                                containerColor = jadooMenuContainer(),
                                border = jadooMenuBorder()
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.dash_eq_overwrite_current)) },
                                    onClick = {
                                        onSavePreset(preset.name, gains.copyOf())
                                        onPresetNameChanged(preset.name)
                                        contextMenuPreset = null
                                    }
                                )
                                if (editedDefault && default != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.dash_eq_restore_default)) },
                                        onClick = {
                                            onDeletePreset(preset.name)
                                            if (selectedPresetName == preset.name) applyCurve(graphicCurveForMode(default.gains, advanced))
                                            contextMenuPreset = null
                                        }
                                    )
                                }
                                if (!pristineDefault && !editedDefault) DropdownMenuItem(
                                    text = { Text(stringResource(R.string.dash_delete), color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        onDeletePreset(preset.name)
                                        if (matchedPresetName == preset.name) onPresetNameChanged(null)
                                        contextMenuPreset = null
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }

    if (confirmReset) {
        JadooAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.geq_reset_title)) },
            text = { Text(stringResource(R.string.geq_reset_text)) },
            confirmButton = {
                TextButton(onClick = { confirmReset = false; flatten() }) {
                    Text(stringResource(R.string.scr_reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.dash_cancel)) } }
        )
    }
}

@Composable
private fun NoteCard(text: String, warning: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (warning) scheme.errorContainer else scheme.secondaryContainer
    val fg = if (warning) scheme.onErrorContainer else scheme.onSecondaryContainer
    Row(
        Modifier.fillMaxWidth().clip(JadooTheme.shapes.inner).background(bg).padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(Icons.Default.Info, null, Modifier.size(18.dp), tint = fg)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = fg)
    }
}

// ── Curve ───────────────────────────────────────────────────────────────

/** Evenly spaced band positions, as on a graphic EQ's front panel. */
private fun bandX(i: Int, count: Int, left: Float, width: Float) =
    left + (i + 0.5f) / count * width

/** Smooth path through the band points (Catmull-Rom as cubic Béziers). */
private fun smoothPath(points: List<Offset>): Path {
    val p = Path()
    if (points.isEmpty()) return p
    p.moveTo(points[0].x, points[0].y)
    for (i in 0 until points.lastIndex) {
        val p0 = points[(i - 1).coerceAtLeast(0)]
        val p1 = points[i]
        val p2 = points[i + 1]
        val p3 = points[(i + 2).coerceAtMost(points.lastIndex)]
        val c1 = Offset(p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f)
        val c2 = Offset(p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f)
        p.cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
    }
    return p
}

private fun DrawScope.curveWithFill(points: List<Offset>, zeroY: Float, color: Color, strokePx: Float, top: Float, bottom: Float) {
    if (points.size < 2) return
    val line = smoothPath(points)
    val area = Path().apply {
        addPath(line)
        lineTo(points.last().x, zeroY)
        lineTo(points.first().x, zeroY)
        close()
    }
    drawPath(area, Brush.verticalGradient(
        listOf(color.copy(alpha = 0.26f), color.copy(alpha = 0.04f), color.copy(alpha = 0.26f)),
        startY = top, endY = bottom))
    drawPath(line, color, style = Stroke(strokePx, cap = StrokeCap.Round))
}

/**
 * The editable curve. Every band is visible at once; no scrolling.
 * Sweep sideways: draw (each band under the finger takes the finger's level,
 * bands skipped by a fast sweep are filled in). Drag up/down: move the band
 * under the finger from where it was, no jump. Tap: pick. Double-tap: 0 dB.
 * Nothing changes on touch-down, so a stray touch never moves the curve.
 */
@Composable
private fun GraphicEqCurve(
    gains: FloatArray,
    labels: List<String>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onBandChanged: (Int, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalJadooHaptics.current
    val scheme = MaterialTheme.colorScheme
    val gridColor = scheme.outlineVariant.copy(alpha = 0.35f)
    val zeroColor = scheme.outline.copy(alpha = 0.6f)
    val curveColor = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.38f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = scheme.onSurfaceVariant, fontFeatureSettings = "tnum")
    val bubbleStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = scheme.inverseOnSurface,
                               fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val gainH = rememberValueHaptics(0.5f, GEQ_MIN..GEQ_MAX, floatArrayOf(0f))
    var active by remember { mutableIntStateOf(-1) }
    val latest by rememberUpdatedState(gains)
    val change by rememberUpdatedState(onBandChanged)
    val pick by rememberUpdatedState(onSelect)
    val isEnabled by rememberUpdatedState(enabled)
    val count = labels.size
    val lastTap = remember { longArrayOf(0L, -1L) }
    val description = stringResource(R.string.geq_graph_hint)

    JadooSurface(modifier = modifier, shape = JadooTheme.shapes.card, color = scheme.surfaceContainerLow) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(count) {
                    val left = 30.dp.toPx(); val right = 10.dp.toPx()
                    val top = 16.dp.toPx(); val bottom = 24.dp.toPx()
                    fun plotW() = size.width - left - right
                    fun plotH() = size.height - top - bottom
                    fun bandAt(x: Float) = (((x - left) / plotW()) * count).toInt().coerceIn(0, count - 1)
                    fun dbOf(y: Float) = GEQ_MAX - ((y - top) / plotH()).coerceIn(0f, 1f) * (GEQ_MAX - GEQ_MIN)
                    val dbPerPx = (GEQ_MAX - GEQ_MIN) / plotH()
                    val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!isEnabled) return@awaitEachGesture
                        down.consume()
                        val slop = viewConfiguration.touchSlop
                        val startBand = bandAt(down.position.x)
                        var mode = 0 // 0 undecided, 1 vertical (one band), 2 draw
                        var upAt = -1L
                        val startDb = latest.getOrElse(startBand) { 0f }
                        var lastBand = startBand
                        var lastDb = startDb
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) { upAt = c.uptimeMillis; break }
                                c.consume()
                                val d = c.position - down.position
                                if (mode == 0) {
                                    if (d.getDistance() < slop) continue
                                    mode = if (abs(d.x) > abs(d.y)) 2 else 1
                                    pick(startBand)
                                    gainH.reset(startDb)
                                }
                                if (mode == 1) {
                                    active = startBand
                                    val db = snapDb(startDb - d.y * dbPerPx)
                                    gainH.onValue(db)
                                    change(startBand, db)
                                } else {
                                    val band = bandAt(c.position.x)
                                    val db = snapDb(dbOf(c.position.y))
                                    active = band
                                    if (band != lastBand) {
                                        // Fill every band a fast sweep skipped, along a straight line.
                                        val fromDb = lastDb
                                        val step = if (band > lastBand) 1 else -1
                                        var k = lastBand + step
                                        while (k != band) {
                                            val t = (k - lastBand).toFloat() / (band - lastBand)
                                            change(k, snapDb(fromDb + (db - fromDb) * t))
                                            k += step
                                        }
                                        haptics.select()
                                        pick(band)
                                        lastBand = band
                                    }
                                    gainH.onValue(db)
                                    change(band, db)
                                    lastDb = db
                                }
                            }
                        } finally {
                            active = -1
                        }
                        if (mode == 0 && upAt >= 0) {
                            val double = upAt - lastTap[0] < doubleTapMs && lastTap[1] == startBand.toLong()
                            lastTap[0] = if (double) 0L else upAt
                            lastTap[1] = startBand.toLong()
                            if (double) {
                                if (latest.getOrElse(startBand) { 0f } != 0f) { haptics.detent(); change(startBand, 0f) }
                            } else {
                                haptics.select()
                            }
                            pick(startBand)
                        }
                    }
                }
        ) {
            val left = 30.dp.toPx(); val right = 10.dp.toPx()
            val top = 16.dp.toPx(); val bottom = 24.dp.toPx()
            val plotW = size.width - left - right
            val plotH = size.height - top - bottom
            fun yOf(db: Float) = top + (GEQ_MAX - db.coerceIn(GEQ_MIN, GEQ_MAX)) / (GEQ_MAX - GEQ_MIN) * plotH
            val hair = 1.dp.toPx()

            for (db in listOf(-12f, -6f, 0f, 6f, 12f)) {
                val y = yOf(db)
                drawLine(if (db == 0f) zeroColor else gridColor, Offset(left, y), Offset(left + plotW, y),
                         if (db == 0f) 1.5f * hair else hair)
                val t = measurer.measure(if (db > 0) "+${db.toInt()}" else "${db.toInt()}", labelStyle)
                drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y - t.size.height / 2f))
            }

            // Selected band: a soft column behind it.
            if (selected in 0 until count) {
                val x = bandX(selected, count, left, plotW)
                val w = plotW / count
                drawRoundRect(curveColor.copy(alpha = 0.10f), Offset(x - w / 2f, top), Size(w, plotH),
                              CornerRadius(w / 2f))
            }

            val labelStep = if (count > 15) 3 else 2
            for (i in 0 until count) {
                val x = bandX(i, count, left, plotW)
                drawLine(gridColor.copy(alpha = 0.18f), Offset(x, top), Offset(x, top + plotH), hair)
                if (i % labelStep == 0) {
                    val t = measurer.measure(labels[i], labelStyle)
                    val tx = (x - t.size.width / 2f).coerceIn(left, size.width - t.size.width)
                    drawText(t, topLeft = Offset(tx, top + plotH + 6.dp.toPx()))
                }
            }

            val points = List(count) { i -> Offset(bandX(i, count, left, plotW), yOf(gains.getOrElse(i) { 0f })) }
            curveWithFill(points, yOf(0f), curveColor, 2.5f * hair, top, top + plotH)

            val r = (if (count > 15) 3.5f else 4.5f).dp.toPx()
            points.forEachIndexed { i, pt ->
                if (i == selected) {
                    drawCircle(curveColor.copy(alpha = 0.22f), r * 3.2f, pt)
                    drawCircle(scheme.surface, r * 1.8f, pt)
                    drawCircle(curveColor, r * 1.8f, pt, style = Stroke(2.dp.toPx()))
                } else {
                    drawCircle(scheme.surface, r + hair, pt)
                    drawCircle(curveColor, r, pt)
                }
            }

            if (active in 0 until count) {
                val pt = points[active]
                val text = "${bandName(labels[active])} · ${formatDb(gains.getOrElse(active) { 0f })} dB"
                val t = measurer.measure(text, bubbleStyle)
                val padX = 10.dp.toPx(); val padY = 6.dp.toPx()
                val w = t.size.width + 2 * padX; val h = t.size.height + 2 * padY
                val bx = (pt.x - w / 2f).coerceIn(4.dp.toPx(), size.width - w - 4.dp.toPx())
                val above = pt.y - 44.dp.toPx() - h / 2f
                val by = if (above < 2.dp.toPx()) pt.y + 28.dp.toPx() else above
                drawRoundRect(scheme.inverseSurface, Offset(bx, by), Size(w, h), CornerRadius(h / 2f))
                drawText(t, topLeft = Offset(bx + padX, by + padY))
            }
        }
    }
}

// ── Fader rail ──────────────────────────────────────────────────────────

/**
 * One capsule fader per band, scrolling sideways; the picked band is brought
 * into view. A vertical drag moves the fader from where it was (relative, so
 * grabbing it never jumps); a sideways drag scrolls the rail.
 */
@Composable
private fun FaderRail(
    gains: FloatArray,
    labels: List<String>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onBandChanged: (Int, Float) -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(selected, labels.size) {
        if (selected < 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val fullyVisible = visible.any { it.index == selected } &&
            visible.first().index < selected && visible.last().index > selected
        if (!fullyVisible) listState.animateScrollToItem((selected - 2).coerceAtLeast(0))
    }
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth().height(232.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 2.dp)
    ) {
        itemsIndexed(labels, key = { i, _ -> "${labels.size}-$i" }) { i, label ->
            Fader(
                label = label,
                gainDb = gains.getOrElse(i) { 0f },
                selected = i == selected,
                enabled = enabled,
                onSelect = { onSelect(i) },
                onChange = { onBandChanged(i, it) }
            )
        }
    }
}

@Composable
private fun Fader(
    label: String,
    gainDb: Float,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onChange: (Float) -> Unit
) {
    val haptics = LocalJadooHaptics.current
    val scheme = MaterialTheme.colorScheme
    val accent = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.38f)
    val bg by animateColorAsState(
        if (selected) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surfaceContainerHigh,
        JadooTheme.motion.fastSpec(), label = "fader_bg")
    val gainH = rememberValueHaptics(0.5f, GEQ_MIN..GEQ_MAX, floatArrayOf(0f))
    val latest by rememberUpdatedState(gainDb)
    val change by rememberUpdatedState(onChange)
    val select by rememberUpdatedState(onSelect)
    val isEnabled by rememberUpdatedState(enabled)
    var dragging by remember { mutableStateOf(false) }
    val lastTap = remember { longArrayOf(0L) }
    val name = bandName(label)
    val shape = RoundedCornerShape(22.dp)

    Column(
        Modifier
            .width(48.dp)
            .fillMaxHeight()
            .clip(shape)
            .jadooControlBackground(bg, shape)
            .then(if (selected) Modifier.border(1.5.dp, accent, shape) else Modifier)
            .semantics {
                contentDescription = name
                stateDescription = "${formatDb(latest)} dB"
            }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            formatDb(gainDb),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (dragging || selected) FontWeight.Bold else FontWeight.Medium,
            color = if (gainDb == 0f) scheme.onSurfaceVariant else accent
        )
        Spacer(Modifier.height(6.dp))
        Canvas(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!isEnabled) return@awaitEachGesture
                        val slop = viewConfiguration.touchSlop
                        val start = latest
                        val pad = 10.dp.toPx()
                        val dbPerPx = (GEQ_MAX - GEQ_MIN) / (size.height - 2 * pad)
                        var drag = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                            if (!c.pressed) {
                                if (!drag) {
                                    val double = c.uptimeMillis - lastTap[0] < doubleTapMs
                                    lastTap[0] = if (double) 0L else c.uptimeMillis
                                    select()
                                    if (double && latest != 0f) { haptics.detent(); change(0f) } else haptics.select()
                                }
                                break
                            }
                            if (c.isConsumed) return@awaitEachGesture
                            val d = c.position - down.position
                            if (!drag) {
                                if (d.getDistance() < slop) continue
                                // Sideways: leave it to the rail's scroll.
                                if (abs(d.x) > abs(d.y)) return@awaitEachGesture
                                drag = true; dragging = true
                                select(); gainH.reset(start)
                            }
                            c.consume()
                            val db = snapDb(start - d.y * dbPerPx)
                            gainH.onValue(db)
                            change(db)
                        }
                        dragging = false
                    }
                }
        ) {
            val pad = 10.dp.toPx()
            val trackW = 6.dp.toPx()
            val cx = size.width / 2f
            val h = size.height - 2 * pad
            fun yOf(db: Float) = pad + (GEQ_MAX - db.coerceIn(GEQ_MIN, GEQ_MAX)) / (GEQ_MAX - GEQ_MIN) * h
            // Track and its 0 dB tick.
            drawRoundRect(scheme.onSurface.copy(alpha = 0.10f), Offset(cx - trackW / 2f, pad), Size(trackW, h),
                          CornerRadius(trackW / 2f))
            drawLine(scheme.outline.copy(alpha = 0.7f), Offset(cx - 9.dp.toPx(), yOf(0f)), Offset(cx + 9.dp.toPx(), yOf(0f)),
                     1.5.dp.toPx())
            for (db in listOf(-10f, -5f, 5f, 10f)) {
                drawLine(scheme.outline.copy(alpha = 0.3f), Offset(cx - 5.dp.toPx(), yOf(db)), Offset(cx + 5.dp.toPx(), yOf(db)),
                         1.dp.toPx())
            }
            // Fill from 0 dB to the value.
            val y0 = yOf(0f); val y = yOf(gainDb)
            if (gainDb != 0f) {
                drawRoundRect(accent, Offset(cx - trackW / 2f, minOf(y0, y)), Size(trackW, abs(y - y0)),
                              CornerRadius(trackW / 2f))
            }
            // Knob: a pill.
            val kw = 26.dp.toPx(); val kh = 14.dp.toPx()
            drawRoundRect(scheme.surface, Offset(cx - kw / 2f, y - kh / 2f), Size(kw, kh), CornerRadius(kh / 2f))
            drawRoundRect(accent, Offset(cx - kw / 2f, y - kh / 2f), Size(kw, kh), CornerRadius(kh / 2f),
                          style = Stroke(2.dp.toPx()))
            if (dragging) drawCircle(accent.copy(alpha = 0.18f), kw, Offset(cx, y))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

// ── Stepper for the picked band ─────────────────────────────────────────

@Composable
private fun BandStepper(
    label: String?,
    gainDb: Float?,
    enabled: Boolean,
    onStep: (Float) -> Unit,
    onZero: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val shape = JadooTheme.shapes.inner
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .jadooControlBackground(scheme.surfaceContainerHigh, shape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val name = label?.let { bandName(it) }
        IconButton(onClick = { onStep(-0.5f) }, enabled = enabled && (gainDb ?: 0f) > GEQ_MIN) {
            Icon(Icons.Default.Remove, contentDescription = stringResource(R.string.geq_step_down, name ?: ""))
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                name ?: stringResource(R.string.geq_pick_band),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant
            )
            if (gainDb != null) {
                Text(
                    "${formatDb(gainDb)} dB",
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = enabled && gainDb != 0f, onClick = onZero)
                        .padding(horizontal = 6.dp)
                )
            }
        }
        IconButton(onClick = { onStep(0.5f) }, enabled = enabled && (gainDb ?: 0f) < GEQ_MAX) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.geq_step_up, name ?: ""))
        }
    }
}

// ── Preset pill: name plus a tiny drawing of its curve ──────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetPill(
    text: String,
    curve: FloatArray,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    badge: String? = null,
    onLongClick: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val shape = JadooTheme.shapes.chip
    val fill by animateColorAsState(
        if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
        JadooTheme.motion.fastSpec(), label = "preset_pill")
    val ink = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .jadooControlBackground(fill, shape)
            .then(if (selected) Modifier.border(BorderStroke(1.5.dp, scheme.primary), shape) else Modifier)
            .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(width = 26.dp, height = 16.dp)) {
            val n = curve.size
            if (n < 2) return@Canvas
            val pts = List(n) { i ->
                Offset(i / (n - 1f) * size.width,
                       size.height / 2f - curve[i].coerceIn(-12f, 12f) / 12f * size.height / 2f)
            }
            drawPath(smoothPath(pts), ink.copy(alpha = 0.8f), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
        }
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
        if (badge != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                badge,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = scheme.primary,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            )
        }
    }
}

// ── Dashboard preview ───────────────────────────────────────────────────

/**
 * The Graphic EQ on the home screen: the whole curve at a glance, no
 * scrolling, no editing; a tap opens [GraphicEqScreen].
 */
@Composable
fun GraphicEqPreview(
    gains: FloatArray,
    advanced: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val labels = bandLabels(advanced)
    val count = labels.size
    val curveColor = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.38f)
    val gridColor = scheme.outlineVariant.copy(alpha = 0.35f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = scheme.onSurfaceVariant, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val shape = JadooTheme.shapes.inner
    val description = stringResource(R.string.geq_preview_cd, count)
    Column(
        modifier
            .clip(shape)
            .jadooControlBackground(scheme.surfaceContainerLow, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (advanced) R.string.geq_mode_advanced else R.string.geq_mode_standard),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(stringResource(R.string.geq_preview_edit), style = MaterialTheme.typography.labelLarge,
                 color = scheme.primary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val bottomPad = 16.dp.toPx()
            val plotH = size.height - bottomPad
            fun yOf(db: Float) = (GEQ_MAX - db.coerceIn(GEQ_MIN, GEQ_MAX)) / (GEQ_MAX - GEQ_MIN) * plotH
            val hair = 1.dp.toPx()
            drawLine(scheme.outline.copy(alpha = 0.5f), Offset(0f, yOf(0f)), Offset(size.width, yOf(0f)), hair)
            for (db in listOf(-12f, -6f, 6f, 12f)) drawLine(gridColor, Offset(0f, yOf(db)), Offset(size.width, yOf(db)), hair)
            val points = List(count) { i -> Offset(bandX(i, count, 0f, size.width), yOf(gains.getOrElse(i) { 0f })) }
            curveWithFill(points, yOf(0f), curveColor, 2.dp.toPx(), 0f, plotH)
            val r = (if (count > 15) 2f else 2.75f).dp.toPx()
            points.forEach { drawCircle(curveColor, r, it) }
            val step = if (count > 15) 3 else 2
            for (i in 0 until count step step) {
                val t = measurer.measure(labels[i], labelStyle)
                val tx = (points[i].x - t.size.width / 2f).coerceIn(0f, size.width - t.size.width)
                drawText(t, topLeft = Offset(tx, plotH + 3.dp.toPx()))
            }
        }
    }
}

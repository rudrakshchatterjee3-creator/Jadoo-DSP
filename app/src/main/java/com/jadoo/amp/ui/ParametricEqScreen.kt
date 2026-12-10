package com.jadoo.amp.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.unit.sp
import com.jadoo.amp.R
import com.jadoo.amp.audio.AutoEq
import com.jadoo.amp.audio.DigitalFilterEngine
import com.jadoo.amp.audio.PeqBandCodec
import com.jadoo.amp.settings.ParametricPreset
import com.jadoo.amp.settings.ParametricPresetPreferences
import com.jadoo.amp.ui.components.FeatureGroup
import com.jadoo.amp.ui.components.GlassPinnedLayout
import com.jadoo.amp.ui.components.GlassTopBar
import com.jadoo.amp.ui.components.GroupHeader
import com.jadoo.amp.ui.components.JadooAlertDialog
import com.jadoo.amp.ui.components.JadooButton
import com.jadoo.amp.ui.components.JadooButtonStyle
import com.jadoo.amp.ui.components.JadooSurface
import com.jadoo.amp.ui.components.JadooTabs
import com.jadoo.amp.ui.components.NavRow
import com.jadoo.amp.ui.components.ParameterControl
import com.jadoo.amp.ui.components.ScreenTitle
import com.jadoo.amp.ui.components.glassContentSource
import com.jadoo.amp.ui.components.jadooControlBackground
import com.jadoo.amp.ui.components.jadooSwitchColors
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.haptics.ValueHaptics
import com.jadoo.amp.ui.haptics.rememberValueHaptics
import com.jadoo.amp.ui.theme.JadooTheme
import com.jadoo.amp.ui.theme.LocalUiStyle
import com.jadoo.amp.ui.theme.UiStyle
import com.jadoo.amp.ui.theme.lchToColor
import com.jadoo.amp.ui.theme.toLch
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The sixteen parametric band colours, derived from the active scheme rather
 * than hardcoded: a golden-angle hue ramp from the scheme's primary, so band
 * 1 is the brand accent and the set moves with a custom seed. Lightness
 * alternates by ±7 so neighbouring bands stay apart in peripheral vision.
 * Chroma is floored so a near-grey seed still yields distinguishable bands.
 */
@Composable
private fun rememberBandColors(): List<Color> {
    val primary = MaterialTheme.colorScheme.primary
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return remember(primary, isDark) {
        val (_, chroma, hue) = primary.toLch()
        val baseL = if (isDark) 72f else 48f
        val c = chroma.coerceAtLeast(38f)
        List(DigitalFilterEngine.MAX_BANDS) { i ->
            lchToColor(
                lightness = baseL + if (i % 2 == 0) 7f else -7f,
                chroma = c,
                hue = (hue + i * 137.5f) % 360f
            )
        }
    }
}

/** Filter types whose biquad ignores gain (see DigitalFilterEngine coefficients). */
private fun DigitalFilterEngine.FilterType.usesGain(): Boolean =
    this == DigitalFilterEngine.FilterType.Peak ||
        this == DigitalFilterEngine.FilterType.LowShelf ||
        this == DigitalFilterEngine.FilterType.HighShelf

private val FILTER_TYPES = listOf(
    DigitalFilterEngine.FilterType.Peak,
    DigitalFilterEngine.FilterType.LowShelf,
    DigitalFilterEngine.FilterType.HighShelf,
    DigitalFilterEngine.FilterType.LowPass,
    DigitalFilterEngine.FilterType.HighPass,
    DigitalFilterEngine.FilterType.BandPass,
    DigitalFilterEngine.FilterType.Notch
)

private const val F_MIN = DigitalFilterEngine.MIN_FREQUENCY_HZ
private const val F_MAX = DigitalFilterEngine.MAX_FREQUENCY_HZ
private const val G_MIN = DigitalFilterEngine.MIN_GAIN_DB
private const val G_MAX = DigitalFilterEngine.MAX_GAIN_DB
private const val Q_MIN = DigitalFilterEngine.MIN_Q
private const val Q_MAX = DigitalFilterEngine.MAX_Q
private const val PREAMP_MIN = -12f
private const val PREAMP_MAX = 12f

private fun logToUnit(v: Float, lo: Float, hi: Float) =
    ((log10(v.coerceIn(lo, hi)) - log10(lo)) / (log10(hi) - log10(lo))).coerceIn(0f, 1f)

private fun unitToLog(u: Float, lo: Float, hi: Float) =
    10f.pow(log10(lo) + u.coerceIn(0f, 1f) * (log10(hi) - log10(lo)))

private fun DigitalFilterEngine.BiquadBandState.toFilterBand() =
    DigitalFilterEngine.FilterBand(isEnabled, type, frequency, gain, q)

private fun encodeBank(bands: List<DigitalFilterEngine.BiquadBandState>): String =
    PeqBandCodec.encode(bands.map { it.toFilterBand() })

@Composable
fun ParametricEqScreen(
    bandStates: List<DigitalFilterEngine.BiquadBandState>,
    modifier: Modifier = Modifier,
    preampDb: Float = 0f,
    onBandTypeChanged: (Int, DigitalFilterEngine.FilterType) -> Unit,
    onBandFrequencyChanged: (Int, Float) -> Unit,
    onBandGainChanged: (Int, Float) -> Unit,
    onBandQChanged: (Int, Float) -> Unit,
    onBandEnabledChanged: (Int, Boolean) -> Unit,
    onPreampChanged: (Float) -> Unit = {},
    onResetAllBands: () -> Unit,
    autoEqProfileName: String = "",
    onOpenAutoEq: (() -> Unit)? = null,
    /** Applies AutoEQ-format text (pasted), the same way a downloaded AutoEQ profile is applied. */
    onApplyEqText: ((AutoEq.Profile, String) -> Unit)? = null,
    parametricPresets: List<ParametricPreset> = emptyList(),
    onSaveParametricPreset: (String, Float) -> Unit = { _, _ -> },
    onLoadParametricPreset: (ParametricPreset) -> Unit = {},
    onDeleteParametricPreset: (String) -> Unit = {},
    onNavigateBack: () -> Unit
) {
    val bandColors = rememberBandColors()
    val haptics = LocalJadooHaptics.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var selectedBandIndex by remember {
        mutableIntStateOf(bandStates.indexOfFirst { it.isEnabled }.coerceAtLeast(0))
    }
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Edit, 1 = List
    // Bands switched off on this screen stay in view (dimmed) so they can be
    // switched back on; only "Remove band" takes one away.
    val parked = remember { mutableStateListOf<Int>() }
    fun present(i: Int) = bandStates.getOrNull(i)?.let { it.isEnabled || i in parked } == true
    val selectedBand = bandStates.getOrNull(selectedBandIndex)?.takeIf { present(selectedBandIndex) }
    var confirmReset by remember { mutableStateOf(false) }

    val resetDone = stringResource(R.string.peq_reset_done)
    val undoLabel = stringResource(R.string.peq_undo)
    val pasteFailed = stringResource(R.string.peq_paste_failed)
    val pastedName = stringResource(R.string.peq_pasted_name)
    val shareTitle = stringResource(R.string.peq_share_title)

    // ── Undo / redo ──────────────────────────────────────────────────────
    // A snapshot of the whole bank is taken when an edit begins: a drag, a
    // stepper run or a slider sweep is one step (edits closer than 700 ms
    // together are one), and so is a preset load, a paste or a reset.
    val history = remember { mutableStateListOf<ParametricPreset>() }
    val future = remember { mutableStateListOf<ParametricPreset>() }
    val lastEditAt = remember { longArrayOf(0L) }
    val latestBands by rememberUpdatedState(bandStates)
    val latestPreamp by rememberUpdatedState(preampDb)
    fun snapshot() = ParametricPreset("", latestPreamp, encodeBank(latestBands))
    fun beginEdit(force: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (force || now - lastEditAt[0] > 700L) {
            val snap = snapshot()
            val last = history.lastOrNull()
            if (last == null || last.bands != snap.bands || abs(last.preampDb - snap.preampDb) > 0.01f) {
                history.add(snap)
                if (history.size > 60) history.removeAt(0)
            }
            future.clear()
        }
        lastEditAt[0] = now
    }
    fun undo() {
        val prev = history.removeLastOrNull() ?: run { haptics.reject(); return }
        future.add(snapshot()); lastEditAt[0] = 0L
        onLoadParametricPreset(prev); haptics.confirm()
    }
    fun redo() {
        val next = future.removeLastOrNull() ?: run { haptics.reject(); return }
        history.add(snapshot()); lastEditAt[0] = 0L
        onLoadParametricPreset(next); haptics.confirm()
    }

    fun setType(i: Int, t: DigitalFilterEngine.FilterType) { beginEdit(force = true); onBandTypeChanged(i, t) }
    fun setFreq(i: Int, f: Float) { beginEdit(); onBandFrequencyChanged(i, f) }
    fun setGain(i: Int, g: Float) { beginEdit(); onBandGainChanged(i, g) }
    fun setQ(i: Int, q: Float) { beginEdit(); onBandQChanged(i, q) }
    fun setPreamp(v: Float) { beginEdit(); onPreampChanged(v) }
    fun setEnabled(i: Int, on: Boolean) {
        beginEdit(force = true)
        if (on) parked.remove(i) else if (i !in parked) parked.add(i)
        onBandEnabledChanged(i, on)
    }

    /** A fresh band in a slot nobody is using: never brings back an old band's settings. */
    fun addBand(type: DigitalFilterEngine.FilterType = DigitalFilterEngine.FilterType.Peak,
                freq: Float = 1000f, gain: Float = 0f, q: Float = 1f) {
        val free = bandStates.indexOfFirst { !it.isEnabled && it.index !in parked }
            .takeIf { it >= 0 } ?: bandStates.indexOfFirst { !it.isEnabled }
        if (free == -1) { haptics.reject(); return }
        beginEdit(force = true)
        parked.remove(free)
        onBandTypeChanged(free, type)
        onBandFrequencyChanged(free, freq.coerceIn(F_MIN, F_MAX))
        onBandGainChanged(free, gain.coerceIn(G_MIN, G_MAX))
        onBandQChanged(free, q.coerceIn(Q_MIN, Q_MAX))
        onBandEnabledChanged(free, true)
        selectedBandIndex = free
        haptics.confirm()
    }

    /** Off, back to its defaults, out of the strip. */
    fun removeBand(i: Int) {
        beginEdit(force = true)
        val d = DigitalFilterEngine.defaultBand(i)
        onBandEnabledChanged(i, false)
        onBandTypeChanged(i, d.type)
        onBandFrequencyChanged(i, d.frequencyHz)
        onBandGainChanged(i, d.gainDb)
        onBandQChanged(i, d.q)
        parked.remove(i)
        selectedBandIndex = bandStates.indexOfFirst { it.index != i && (it.isEnabled || it.index in parked) }.coerceAtLeast(0)
        haptics.confirm()
    }

    fun resetAll() {
        beginEdit(force = true)
        parked.clear()
        onResetAllBands()
        haptics.confirm()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(resetDone, undoLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun loadPreset(preset: ParametricPreset) {
        beginEdit(force = true)
        parked.clear()
        onLoadParametricPreset(preset)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(preset.name, undoLabel, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun pasteEq() {
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        val profile = clip?.let { AutoEq.parseParametricEq(it) }
        if (profile == null || onApplyEqText == null) {
            haptics.reject()
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(pasteFailed) }
            return
        }
        beginEdit(force = true)
        parked.clear()
        onApplyEqText(profile, pastedName)
        haptics.confirm()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(pastedName, undoLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun shareEq() {
        val text = exportAutoEqText(bandStates, preampDb)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, shareTitle))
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
        IconButton(onClick = ::shareEq) {
            Icon(Icons.Default.Share, contentDescription = stringResource(R.string.peq_share))
        }
        IconButton(onClick = { haptics.select(); confirmReset = true }) {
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
                title = stringResource(R.string.scr_peq_title),
                subtitle = stringResource(
                    R.string.scr_peq_summary,
                    bandStates.count { it.isEnabled },
                    DigitalFilterEngine.MAX_BANDS,
                    String.format(Locale.US, "%+.1f dB", preampDb)
                )
            )

            JadooTabs(
                options = listOf(stringResource(R.string.peq_tab_edit), stringResource(R.string.peq_tab_list)),
                selected = selectedTab,
                onSelect = { selectedTab = it }
            )

            val tabFade = JadooTheme.motion.fade
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn(tabFade) togetherWith fadeOut(tabFade) },
                label = "peq_tab"
            ) { tab ->
                if (tab == 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(dimens.md)) {
                        EqGraph(
                            bandStates = bandStates,
                            bandColors = bandColors,
                            selectedBandIndex = selectedBandIndex,
                            onSelectBand = { selectedBandIndex = it },
                            onBandFreqGainChanged = { index, freq, gain ->
                                setFreq(index, freq)
                                if (gain != null) setGain(index, gain)
                            },
                            onBandQChanged = { i, q -> setQ(i, q) },
                            onAddBandAt = { f, g -> addBand(freq = f, gain = g) },
                            modifier = Modifier.fillMaxWidth().height(260.dp)
                        )
                        Text(
                            stringResource(R.string.peq_graph_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = dimens.sm)
                        )
                        BandStrip(
                            bandStates = bandStates,
                            bandColors = bandColors,
                            selectedIndex = selectedBandIndex,
                            visible = ::present,
                            onSelect = { selectedBandIndex = it },
                            onAdd = { addBand() }
                        )
                        if (selectedBand != null) {
                            BandEditor(
                                band = selectedBand,
                                color = bandColors[selectedBandIndex % bandColors.size],
                                onTypeChanged = { setType(selectedBandIndex, it) },
                                onFrequencyChanged = { setFreq(selectedBandIndex, it) },
                                onGainChanged = { setGain(selectedBandIndex, it) },
                                onQChanged = { setQ(selectedBandIndex, it) },
                                onEnabledChanged = { setEnabled(selectedBandIndex, it) },
                                onRemove = { removeBand(selectedBandIndex) }
                            )
                        } else {
                            EmptyBandCard(
                                onAdd = { addBand() },
                                onQuick = { t, f, g, q -> addBand(t, f, g, q) }
                            )
                        }
                        PreampCard(preampDb, ::setPreamp)
                    }
                } else {
                    BandTable(
                        bandStates = bandStates,
                        bandColors = bandColors,
                        preampDb = preampDb,
                        selectedBandIndex = selectedBandIndex,
                        visible = ::present,
                        onOpenBand = { selectedBandIndex = it; selectedTab = 0 },
                        onBandEnabledChanged = ::setEnabled,
                        onAdd = { addBand(); selectedTab = 0 }
                    )
                }
            }

            if (onOpenAutoEq != null) {
                FeatureGroup {
                    NavRow(
                        icon = Icons.Default.Headphones,
                        title = stringResource(R.string.scr_peq_headphone_correction),
                        value = autoEqProfileName.ifBlank { stringResource(R.string.scr_peq_load_autoeq) },
                        accent = autoEqProfileName.isNotBlank(),
                        onClick = onOpenAutoEq
                    )
                }
            }

            PresetBar(
                presets = parametricPresets,
                activeBank = remember(bandStates) { encodeBank(bandStates) },
                preampDb = preampDb,
                onSave = { name -> onSaveParametricPreset(name, preampDb) },
                onLoad = ::loadPreset,
                onDelete = onDeleteParametricPreset,
                onPaste = if (onApplyEqText != null) ::pasteEq else null
            )
        }
    }
    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }

    if (confirmReset) {
        JadooAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.scr_peq_reset_title)) },
            text = { Text(stringResource(R.string.scr_peq_reset_text, DigitalFilterEngine.MAX_BANDS)) },
            confirmButton = {
                TextButton(onClick = { confirmReset = false; resetAll() }) {
                    Text(stringResource(R.string.scr_reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.dash_cancel)) } }
        )
    }
}

// ── Graph ───────────────────────────────────────────────────────────────

/**
 * The editable response. Points sit on their band's centre frequency and
 * gain (gainless types sit on the 0 dB line and move sideways only).
 *
 * Gestures: tap a point to select it; drag the selected point to move it;
 * pinch with two fingers anywhere on the graph to change the selected
 * band's Q; double-tap a point to put its gain
 * back to 0 dB; double-tap empty space to add a band there. Only the selected
 * point moves, so a thumb scrolling the page across another point never
 * drags it (the bug in the old screen). Drags land on clean values (0.5 dB,
 * round frequencies) and click every 0.5 dB and sixth of an octave, firmly
 * through 0 dB and the 100 Hz / 1 kHz / 10 kHz lines.
 */
@Composable
private fun EqGraph(
    bandStates: List<DigitalFilterEngine.BiquadBandState>,
    bandColors: List<Color>,
    selectedBandIndex: Int,
    onSelectBand: (Int) -> Unit,
    onBandFreqGainChanged: (Int, Float, Float?) -> Unit,
    onBandQChanged: (Int, Float) -> Unit,
    onAddBandAt: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalJadooHaptics.current
    val responsePoints = remember(bandStates) { calculateFrequencyResponse(bandStates) }
    val selected = bandStates.getOrNull(selectedBandIndex)?.takeIf { it.isEnabled }
    val selectedPoints = remember(selected) { selected?.let { calculateFrequencyResponse(listOf(it)) } }
    val scheme = MaterialTheme.colorScheme
    val gridColor = scheme.outlineVariant.copy(alpha = 0.35f)
    val zeroColor = scheme.outline.copy(alpha = 0.6f)
    val curveColor = scheme.primary
    val labelStyle = TextStyle(fontSize = 10.sp, color = scheme.onSurfaceVariant, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()

    val gainH = rememberValueHaptics(0.5f, G_MIN..G_MAX, floatArrayOf(0f))
    val freqH = rememberValueHaptics(1f / 6f, F_MIN..F_MAX, floatArrayOf(100f, 1000f, 10000f), ValueHaptics.octaves)
    val qH = rememberValueHaptics(0.25f, Q_MIN..Q_MAX, floatArrayOf(1f), ValueHaptics.octaves)
    // The band being dragged, for the value bubble above the finger.
    var dragging by remember { mutableIntStateOf(-1) }
    val bubbleStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = scheme.inverseOnSurface,
                                fontFeatureSettings = "tnum")
    val emptyText = stringResource(R.string.peq_graph_empty)
    val emptyStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = scheme.onSurfaceVariant)

    val bands by rememberUpdatedState(bandStates)
    val select by rememberUpdatedState(onSelectBand)
    val move by rememberUpdatedState(onBandFreqGainChanged)
    val setQ by rememberUpdatedState(onBandQChanged)
    val add by rememberUpdatedState(onAddBandAt)
    val current by rememberUpdatedState(selectedBandIndex)
    val lastTap = remember { longArrayOf(0L, -2L) } // time, target (-1 = empty)
    val graphDescription = stringResource(R.string.peq_graph_hint)

    JadooSurface(modifier = modifier, shape = JadooTheme.shapes.card, color = scheme.surfaceContainerLow) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = graphDescription }
                .pointerInput(Unit) {
                    val left = 30.dp.toPx(); val right = 12.dp.toPx()
                    val top = 12.dp.toPx(); val bottom = 22.dp.toPx()
                    fun plotW() = size.width - left - right
                    fun plotH() = size.height - top - bottom
                    fun xOf(f: Float) = left + logToUnit(f, F_MIN, F_MAX) * plotW()
                    fun yOf(db: Float) = top + (1f - (db.coerceIn(G_MIN, G_MAX) - G_MIN) / (G_MAX - G_MIN)) * plotH()
                    fun fOf(x: Float) = unitToLog((x - left) / plotW(), F_MIN, F_MAX)
                    fun dbOf(y: Float) = G_MIN + (1f - ((y - top) / plotH()).coerceIn(0f, 1f)) * (G_MAX - G_MIN)
                    fun pointOf(b: DigitalFilterEngine.BiquadBandState) =
                        Offset(xOf(b.frequency), yOf(if (b.type.usesGain()) b.gain else 0f))
                    val hitRadius = 28.dp.toPx()
                    val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis

                    fun tapped(target: Int, at: Offset, time: Long) {
                        val double = time - lastTap[0] < doubleTapMs && lastTap[1] == target.toLong()
                        lastTap[0] = if (double) 0L else time
                        lastTap[1] = target.toLong()
                        if (!double) return
                        if (target >= 0) {
                            val b = bands.getOrNull(target) ?: return
                            if (b.type.usesGain() && b.gain != 0f) {
                                haptics.detent(); move(target, b.frequency, 0f)
                            }
                        } else {
                            add(niceFrequency(fOf(at.x)), snapGain(dbOf(at.y), 0.5f))
                        }
                    }

                    // Pinch: two fingers anywhere on the graph set the Q of the
                    // selected band (or of the point under the first finger),
                    // fingers apart = a wider bell = lower Q.
                    suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.pinch(target: Int) {
                        if (target != current) { haptics.select(); select(target) }
                        qH.reset(bands.getOrNull(target)?.q ?: return)
                        var from = 0f
                        var fromQ = bands[target].q
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            event.changes.forEach { it.consume() }
                            if (pressed.isEmpty()) return
                            if (pressed.size < 2) { from = 0f; continue }
                            val d = (pressed[0].position - pressed[1].position).getDistance()
                            val band = bands.getOrNull(target) ?: return
                            if (from == 0f) { from = d; fromQ = band.q; continue }
                            if (d <= 0f) continue
                            val q = (fromQ * from / d).coerceIn(Q_MIN, Q_MAX)
                            qH.onValue(q)
                            setQ(target, (q * 100f).roundToInt() / 100f)
                        }
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        val hit = bands.withIndex()
                            .filter { it.value.isEnabled }
                            .map { it.index to (pointOf(it.value) - down.position).getDistance() }
                            .filter { it.second < hitRadius }
                            .minByOrNull { it.second }?.first ?: -1
                        val onSelected = hit >= 0 && hit == current
                        // Decide: tap, scroll, pinch or (on the selected point) drag.
                        // Off the selected point nothing is consumed until a
                        // second finger lands, so a one-finger swipe scrolls the page.
                        var upAt = -1L
                        var drag = false
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                val target = when {
                                    bands.getOrNull(current)?.isEnabled == true -> current
                                    hit >= 0 -> hit
                                    else -> -1
                                }
                                if (target >= 0) pinch(target)
                                return@awaitEachGesture
                            }
                            val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                            if (!c.pressed) { upAt = c.uptimeMillis; break }
                            if (c.isConsumed) return@awaitEachGesture
                            val moved = (c.position - down.position).getDistance() > slop
                            if (onSelected) {
                                c.consume()
                                if (moved) { drag = true; break }
                            } else if (moved) return@awaitEachGesture
                        }
                        if (!drag) {
                            if (hit >= 0 && hit != current) { haptics.select(); select(hit) }
                            tapped(hit, down.position, upAt)
                            return@awaitEachGesture
                        }
                        val start = bands[hit]
                        val grab = pointOf(start) - down.position
                        gainH.reset(start.gain); freqH.reset(start.frequency)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    dragging = -1
                                    pinch(hit)
                                    return@awaitEachGesture
                                }
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                val band = bands.getOrNull(hit) ?: break
                                dragging = hit
                                val target = c.position + grab
                                val f = niceFrequency(fOf(target.x))
                                val g = if (band.type.usesGain()) snapGain(dbOf(target.y), 0.5f) else null
                                // Detents and steps by whichever axis moved this frame.
                                if (g != null) gainH.onValue(g)
                                freqH.onValue(f)
                                move(hit, f, g)
                                event.changes.forEach { it.consume() }
                            }
                        } finally {
                            dragging = -1
                        }
                    }
                }
        ) {
            val left = 30.dp.toPx(); val right = 12.dp.toPx()
            val top = 12.dp.toPx(); val bottom = 22.dp.toPx()
            val plotW = size.width - left - right
            val plotH = size.height - top - bottom
            fun xOf(f: Float) = left + logToUnit(f, F_MIN, F_MAX) * plotW
            fun yOf(db: Float) = top + (1f - (db.coerceIn(G_MIN, G_MAX) - G_MIN) / (G_MAX - G_MIN)) * plotH
            val hair = 1.dp.toPx()

            // Grid: minor decades, labelled decades, dB every 5 with labels at ±10 and 0.
            for (f in listOf(50f, 200f, 500f, 2000f, 5000f)) {
                drawLine(gridColor.copy(alpha = 0.18f), Offset(xOf(f), top), Offset(xOf(f), top + plotH), hair)
            }
            for ((f, label) in listOf(20f to "20", 100f to "100", 1000f to "1k", 10000f to "10k", 20000f to "20k")) {
                val x = xOf(f)
                if (f != 20f && f != 20000f) drawLine(gridColor, Offset(x, top), Offset(x, top + plotH), hair)
                val t = measurer.measure(label, labelStyle)
                val tx = (x - t.size.width / 2f).coerceIn(left, size.width - right - t.size.width)
                drawText(t, topLeft = Offset(tx, top + plotH + 5.dp.toPx()))
            }
            for (db in listOf(-15f, -10f, -5f, 0f, 5f, 10f, 15f)) {
                val y = yOf(db)
                drawLine(if (db == 0f) zeroColor else gridColor, Offset(left, y), Offset(left + plotW, y),
                         if (db == 0f) 1.5f * hair else hair)
                if (db == 0f || abs(db) == 10f) {
                    val t = measurer.measure(if (db > 0) "+${db.toInt()}" else "${db.toInt()}", labelStyle)
                    drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y - t.size.height / 2f))
                }
            }

            // Selected band's own contribution, faint, in its colour.
            val selColor = bandColors[selectedBandIndex % bandColors.size]
            selectedPoints?.let { pts ->
                val p = Path()
                pts.forEachIndexed { i, pt -> if (i == 0) p.moveTo(xOf(pt.frequency), yOf(pt.gain)) else p.lineTo(xOf(pt.frequency), yOf(pt.gain)) }
                val area = Path().apply { addPath(p); lineTo(xOf(pts.last().frequency), yOf(0f)); lineTo(xOf(pts.first().frequency), yOf(0f)); close() }
                drawPath(area, selColor.copy(alpha = 0.14f))
                drawPath(p, selColor.copy(alpha = 0.55f), style = Stroke(1.5f * hair))
            }

            // Combined response, filled towards 0 dB.
            if (responsePoints.size >= 2) {
                val path = Path()
                responsePoints.forEachIndexed { i, pt ->
                    if (i == 0) path.moveTo(xOf(pt.frequency), yOf(pt.gain)) else path.lineTo(xOf(pt.frequency), yOf(pt.gain))
                }
                val area = Path().apply {
                    addPath(path)
                    lineTo(xOf(responsePoints.last().frequency), yOf(0f))
                    lineTo(xOf(responsePoints.first().frequency), yOf(0f))
                    close()
                }
                drawPath(area, Brush.verticalGradient(
                    listOf(curveColor.copy(alpha = 0.22f), curveColor.copy(alpha = 0.03f), curveColor.copy(alpha = 0.22f)),
                    startY = top, endY = top + plotH))
                drawPath(path, curveColor, style = Stroke(2.5f * hair, cap = StrokeCap.Round))
            }

            // Points: numbered discs; the selected one ringed with a halo.
            val r = 11.dp.toPx()
            bandStates.forEachIndexed { i, b ->
                if (!b.isEnabled) return@forEachIndexed
                val c = bandColors[i % bandColors.size]
                val center = Offset(xOf(b.frequency), yOf(if (b.type.usesGain()) b.gain else 0f))
                val isSel = i == selectedBandIndex
                if (isSel) {
                    drawCircle(c.copy(alpha = 0.22f), r * 2f, center)
                    drawCircle(scheme.surface, r + 3.dp.toPx(), center)
                    drawCircle(c, r + 3.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                }
                drawCircle(c, r, center)
                val num = measurer.measure("${i + 1}", TextStyle(
                    fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    color = if (c.luminance() > 0.45f) Color.Black else Color.White))
                drawText(num, topLeft = center - Offset(num.size.width / 2f, num.size.height / 2f))
            }

            if (bandStates.none { it.isEnabled }) {
                val t = measurer.measure(emptyText, emptyStyle)
                drawText(t, topLeft = Offset(left + (plotW - t.size.width) / 2f, top + plotH * 0.28f))
            }

            // While dragging, the values ride above the finger instead of under it.
            bandStates.getOrNull(dragging)?.takeIf { it.isEnabled }?.let { b ->
                val center = Offset(xOf(b.frequency), yOf(if (b.type.usesGain()) b.gain else 0f))
                val text = if (b.type.usesGain()) "${formatFrequency(b.frequency)} · ${String.format(Locale.US, "%+.1f dB", b.gain)}"
                           else formatFrequency(b.frequency)
                val t = measurer.measure(text, bubbleStyle)
                val padX = 10.dp.toPx(); val padY = 6.dp.toPx()
                val w = t.size.width + 2 * padX; val h = t.size.height + 2 * padY
                val bx = (center.x - w / 2f).coerceIn(4.dp.toPx(), size.width - w - 4.dp.toPx())
                val above = center.y - 52.dp.toPx() - h / 2f
                val by = if (above < 4.dp.toPx()) center.y + 36.dp.toPx() else above
                drawRoundRect(scheme.inverseSurface, Offset(bx, by), androidx.compose.ui.geometry.Size(w, h),
                              androidx.compose.ui.geometry.CornerRadius(h / 2f))
                drawText(t, topLeft = Offset(bx + padX, by + padY))
            }
        }
    }
}

/** Rounds to [step] dB and pulls the last third of a dB onto 0, so 0 dB is easy to hit by feel. */
private fun snapGain(db: Float, step: Float = 0.1f): Float {
    val g = db.coerceIn(G_MIN, G_MAX)
    return if (abs(g) < 0.35f) 0f else ((g / step).roundToInt() * step).let { (it * 10f).roundToInt() / 10f }
}

/** A round frequency near [hz]: whole Hz below 100, then 5, 10 and 100 Hz steps. */
private fun niceFrequency(hz: Float): Float {
    val f = hz.coerceIn(F_MIN, F_MAX)
    val step = when { f < 100f -> 1f; f < 1000f -> 5f; f < 10000f -> 10f; else -> 100f }
    return ((f / step).roundToInt() * step).coerceIn(F_MIN, F_MAX)
}

// ── Band strip ──────────────────────────────────────────────────────────

/** The bands in use (on, or switched off here) as chips under the graph, then an Add chip. */
@Composable
private fun BandStrip(
    bandStates: List<DigitalFilterEngine.BiquadBandState>,
    bandColors: List<Color>,
    selectedIndex: Int,
    visible: (Int) -> Boolean,
    onSelect: (Int) -> Unit,
    onAdd: () -> Unit
) {
    val haptics = LocalJadooHaptics.current
    val shape = JadooTheme.shapes.chip
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(JadooTheme.dimens.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        bandStates.forEachIndexed { i, b ->
            if (!visible(i)) return@forEachIndexed
            val c = bandColors[i % bandColors.size]
            val sel = i == selectedIndex
            val off = !b.isEnabled
            val fill by animateColorAsState(
                if (sel) c.copy(alpha = 0.24f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                JadooTheme.motion.fastSpec(), label = "band_chip")
            val chipLabel = stringResource(R.string.scr_peq_band_n, i + 1) + ", " + stringResource(peqFilterTypeRes(b.type)) +
                ", " + formatFrequency(b.frequency) + (if (off) ", " + stringResource(R.string.scr_off) else "")
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .clip(shape)
                    .jadooControlBackground(fill, shape)
                    .border(if (sel) 1.5.dp else 0.dp, if (sel) c else Color.Transparent, shape)
                    .selectable(selected = sel, role = Role.Tab) { if (!sel) { haptics.select(); onSelect(i) } }
                    .semantics { contentDescription = chipLabel }
                    .alpha(if (off) 0.55f else 1f)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape)
                    .then(if (off) Modifier.border(1.5.dp, c, CircleShape) else Modifier.background(c)))
                Spacer(Modifier.width(8.dp))
                Text("${i + 1}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text(shortFrequency(b.frequency),
                     style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val canAdd = bandStates.any { !it.isEnabled }
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .clip(shape)
                .jadooControlBackground(MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (canAdd) 1f else 0.4f), shape)
                .clickable(enabled = canAdd, role = Role.Button, onClick = onAdd)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.peq_add_band), style = MaterialTheme.typography.labelLarge,
                 fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

// ── Band editor ─────────────────────────────────────────────────────────

@Composable
private fun BandEditor(
    band: DigitalFilterEngine.BiquadBandState,
    color: Color,
    onTypeChanged: (DigitalFilterEngine.FilterType) -> Unit,
    onFrequencyChanged: (Float) -> Unit,
    onGainChanged: (Float) -> Unit,
    onQChanged: (Float) -> Unit,
    onEnabledChanged: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val haptics = LocalJadooHaptics.current
    val dimens = JadooTheme.dimens
    var editing by remember { mutableStateOf<String?>(null) } // "f" | "g" | "q"
    val freqH = rememberValueHaptics(1f / 6f, F_MIN..F_MAX, floatArrayOf(100f, 1000f, 10000f), ValueHaptics.octaves)
    val gainH = rememberValueHaptics(0.5f, G_MIN..G_MAX, floatArrayOf(0f))
    val qH = rememberValueHaptics(0.25f, Q_MIN..Q_MAX, floatArrayOf(1f), ValueHaptics.octaves)
    // A sixth of an octave per press: 25 Hz to 3.2 kHz in 42 presses, not 84,
    // and holding speeds up. Exact values are a tap on the number away.
    val freqStep = 2f.pow(1f / 6f)
    val qStep = 2f.pow(1f / 8f)
    val on = band.isEnabled
    val primary = FILTER_TYPES.take(3)
    var moreTypes by remember(band.index) { mutableStateOf(band.type !in primary) }
    val label = stringResource(R.string.scr_peq_band_n, band.index + 1)

    JadooSurface(shape = JadooTheme.shapes.card, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(dimens.lg), verticalArrangement = Arrangement.spacedBy(dimens.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(dimens.sm))
                Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Switch(
                    checked = band.isEnabled,
                    onCheckedChange = { haptics.toggle(it); onEnabledChanged(it) },
                    colors = jadooSwitchColors(),
                    modifier = Modifier.semantics { contentDescription = label }
                )
            }

            if (!on) {
                Text(stringResource(R.string.peq_band_off_hint), style = MaterialTheme.typography.bodyMedium,
                     color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Filter type: the three everyday shapes, the rest behind "More".
            Column(verticalArrangement = Arrangement.spacedBy(dimens.sm)) {
                Row(horizontalArrangement = Arrangement.spacedBy(dimens.sm)) {
                    primary.forEach { type ->
                        FilterTypeTile(
                            type = type,
                            selected = band.type == type,
                            color = color,
                            onClick = { if (band.type != type) { haptics.select(); onTypeChanged(type) } },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    MoreTypesTile(expanded = moreTypes, onClick = { haptics.select(); moreTypes = !moreTypes },
                                  modifier = Modifier.weight(1f))
                }
                AnimatedVisibility(moreTypes) {
                    Row(horizontalArrangement = Arrangement.spacedBy(dimens.sm)) {
                        FILTER_TYPES.drop(3).forEach { type ->
                            FilterTypeTile(
                                type = type,
                                selected = band.type == type,
                                color = color,
                                onClick = { if (band.type != type) { haptics.select(); onTypeChanged(type) } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            ParameterControl(
                label = stringResource(R.string.peq_frequency),
                valueText = formatFrequency(band.frequency),
                value = band.frequency,
                onValueChange = { onFrequencyChanged(niceFrequency(it)) },
                valueRange = F_MIN..F_MAX,
                accent = color,
                haptics = freqH,
                enabled = on,
                stepFn = { v, up -> niceFrequency(if (up) v * freqStep else v / freqStep) },
                valueToSlider = { logToUnit(it, F_MIN, F_MAX) },
                sliderToValue = { unitToLog(it, F_MIN, F_MAX) },
                onEdit = { editing = "f" },
                decreaseDescription = stringResource(R.string.peq_decrease, stringResource(R.string.peq_frequency)),
                increaseDescription = stringResource(R.string.peq_increase, stringResource(R.string.peq_frequency))
            )
            ParameterControl(
                label = stringResource(R.string.scr_peq_gain),
                valueText = if (band.type.usesGain()) String.format(Locale.US, "%+.1f dB", band.gain)
                            else stringResource(R.string.peq_gain_unused),
                value = band.gain,
                onValueChange = { onGainChanged((it * 10f).roundToInt() / 10f) },
                valueRange = G_MIN..G_MAX,
                origin = 0f,
                accent = color,
                haptics = gainH,
                step = 0.5f,
                enabled = on && band.type.usesGain(),
                onEdit = if (band.type.usesGain()) ({ editing = "g" }) else null,
                decreaseDescription = stringResource(R.string.peq_decrease, stringResource(R.string.scr_peq_gain)),
                increaseDescription = stringResource(R.string.peq_increase, stringResource(R.string.scr_peq_gain))
            )
            ParameterControl(
                label = stringResource(R.string.scr_peq_q),
                valueText = String.format(Locale.US, "%.2f", band.q),
                value = band.q,
                onValueChange = { onQChanged((it * 100f).roundToInt() / 100f) },
                valueRange = Q_MIN..Q_MAX,
                accent = color,
                haptics = qH,
                enabled = on,
                stepFn = { v, up -> ((if (up) v * qStep else v / qStep) * 100f).roundToInt() / 100f },
                valueToSlider = { logToUnit(it, Q_MIN, Q_MAX) },
                sliderToValue = { unitToLog(it, Q_MIN, Q_MAX) },
                onEdit = { editing = "q" },
                decreaseDescription = stringResource(R.string.peq_decrease, stringResource(R.string.scr_peq_q)),
                increaseDescription = stringResource(R.string.peq_increase, stringResource(R.string.scr_peq_q))
            )
            JadooButton(stringResource(R.string.peq_remove_band), onClick = onRemove,
                        style = JadooButtonStyle.Text, destructive = true, icon = Icons.Default.Delete)
        }
    }

    val bandName = stringResource(R.string.scr_peq_band_n, band.index + 1)
    when (editing) {
        "f" -> NumericEntryDialog("$bandName · ${stringResource(R.string.peq_frequency)}", band.frequency, true,
            stringResource(R.string.scr_peq_value_range, formatFrequency(F_MIN), formatFrequency(F_MAX)),
            F_MIN..F_MAX, { editing = null; onFrequencyChanged(it) }, { editing = null })
        "g" -> NumericEntryDialog("$bandName · ${stringResource(R.string.scr_peq_gain)}", band.gain, false,
            stringResource(R.string.scr_peq_value_range, "%+.1f dB".format(Locale.US, G_MIN), "%+.1f dB".format(Locale.US, G_MAX)),
            G_MIN..G_MAX, { editing = null; onGainChanged(it) }, { editing = null }, signed = true)
        "q" -> NumericEntryDialog("$bandName · ${stringResource(R.string.scr_peq_q)}", band.q, false,
            stringResource(R.string.scr_peq_value_range, "%.2f".format(Locale.US, Q_MIN), "%.2f".format(Locale.US, Q_MAX)),
            Q_MIN..Q_MAX, { editing = null; onQChanged(it) }, { editing = null })
    }
}

@Composable
private fun MoreTypesTile(expanded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = JadooTheme.shapes.control
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .heightIn(min = 60.dp)
            .clip(shape)
            .jadooControlBackground(scheme.surfaceContainerHigh, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
             Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
        Text(stringResource(if (expanded) R.string.peq_fewer_types else R.string.peq_more_types),
             style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun FilterTypeTile(
    type: DigitalFilterEngine.FilterType,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = JadooTheme.shapes.control
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        if (selected) color.copy(alpha = 0.22f) else scheme.surfaceContainerHigh,
        JadooTheme.motion.fastSpec(), label = "type_fill")
    Column(
        modifier
            .heightIn(min = 60.dp)
            .clip(shape)
            .jadooControlBackground(fill, shape)
            .border(1.5.dp, if (selected) color else Color.Transparent, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        FilterCurveIcon(type, if (selected) color else scheme.onSurfaceVariant, Modifier.size(width = 32.dp, height = 18.dp))
        Text(stringResource(peqFilterTypeRes(type)), style = MaterialTheme.typography.labelMedium,
             fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
             color = if (selected) scheme.onSurface else scheme.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * No band selected. Quick starts make one exact band in one tap; every label
 * states what it sets, so nothing is a black box.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyBandCard(
    onAdd: () -> Unit,
    onQuick: (DigitalFilterEngine.FilterType, Float, Float, Float) -> Unit
) {
    val haptics = LocalJadooHaptics.current
    JadooSurface(shape = JadooTheme.shapes.card, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(JadooTheme.dimens.lg), verticalArrangement = Arrangement.spacedBy(JadooTheme.dimens.md)) {
            Text(stringResource(R.string.peq_quick_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.peq_no_band_hint), style = MaterialTheme.typography.bodyMedium,
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
            val quick = listOf(
                Triple(R.string.peq_quick_bass, DigitalFilterEngine.FilterType.LowShelf, floatArrayOf(80f, 4f, 0.71f)),
                Triple(R.string.peq_quick_harsh, DigitalFilterEngine.FilterType.Peak, floatArrayOf(3200f, -3f, 4f)),
                Triple(R.string.peq_quick_air, DigitalFilterEngine.FilterType.HighShelf, floatArrayOf(10000f, 2f, 0.71f)),
                Triple(R.string.peq_quick_rumble, DigitalFilterEngine.FilterType.HighPass, floatArrayOf(30f, 0f, 0.71f))
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quick.forEach { (label, type, v) ->
                    val shape = JadooTheme.shapes.chip
                    Row(
                        Modifier.heightIn(min = 44.dp).clip(shape)
                            .jadooControlBackground(MaterialTheme.colorScheme.surfaceContainerHighest, shape)
                            .clickable(role = Role.Button) { haptics.confirm(); onQuick(type, v[0], v[1], v[2]) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterCurveIcon(type, MaterialTheme.colorScheme.primary, Modifier.size(width = 24.dp, height = 14.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                    }
                }
            }
            JadooButton(stringResource(R.string.peq_add_band), onAdd, icon = Icons.Default.Add,
                        style = JadooButtonStyle.Primary)
        }
    }
}

@Composable
private fun PreampCard(preampDb: Float, onPreampChanged: (Float) -> Unit) {
    val h = rememberValueHaptics(0.5f, PREAMP_MIN..PREAMP_MAX, floatArrayOf(0f))
    var editing by remember { mutableStateOf(false) }
    JadooSurface(shape = JadooTheme.shapes.card, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(JadooTheme.dimens.lg)) {
            ParameterControl(
                label = stringResource(R.string.scr_preamp),
                valueText = String.format(Locale.US, "%+.1f dB", preampDb),
                value = preampDb,
                onValueChange = { onPreampChanged((it * 10f).roundToInt() / 10f) },
                valueRange = PREAMP_MIN..PREAMP_MAX,
                origin = 0f,
                haptics = h,
                step = 0.5f,
                onEdit = { editing = true },
                decreaseDescription = stringResource(R.string.peq_decrease, stringResource(R.string.scr_preamp)),
                increaseDescription = stringResource(R.string.peq_increase, stringResource(R.string.scr_preamp))
            )
        }
    }
    if (editing) NumericEntryDialog(stringResource(R.string.scr_preamp), preampDb, false,
        stringResource(R.string.scr_peq_value_range, "%+.1f dB".format(Locale.US, PREAMP_MIN), "%+.1f dB".format(Locale.US, PREAMP_MAX)),
        PREAMP_MIN..PREAMP_MAX, { editing = false; onPreampChanged(it) }, { editing = false }, signed = true)
}

// ── List ────────────────────────────────────────────────────────────────

/** Every band in one card: tap a row to edit it, switch it on or off in place. */
@Composable
private fun BandTable(
    bandStates: List<DigitalFilterEngine.BiquadBandState>,
    bandColors: List<Color>,
    preampDb: Float,
    selectedBandIndex: Int,
    visible: (Int) -> Boolean,
    onOpenBand: (Int) -> Unit,
    onBandEnabledChanged: (Int, Boolean) -> Unit,
    onAdd: () -> Unit
) {
    val haptics = LocalJadooHaptics.current
    val scheme = MaterialTheme.colorScheme
    val num = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val head = MaterialTheme.typography.labelMedium
    JadooSurface(shape = JadooTheme.shapes.card, color = scheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.scr_preamp), style = MaterialTheme.typography.bodyLarge,
                     fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text(String.format(Locale.US, "%+.1f dB", preampDb), style = num, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("#", style = head, color = scheme.onSurfaceVariant, modifier = Modifier.width(28.dp))
                Text(stringResource(R.string.scr_peq_col_type), style = head, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1.3f))
                Text(stringResource(R.string.scr_peq_col_freq), style = head, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.scr_peq_col_gain), style = head, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text("Q", style = head, color = scheme.onSurfaceVariant, modifier = Modifier.weight(0.8f))
                Spacer(Modifier.width(52.dp))
            }
            bandStates.forEachIndexed { i, b ->
                if (!visible(i)) return@forEachIndexed
                val c = bandColors[i % bandColors.size]
                val bandLabel = stringResource(R.string.scr_peq_band_n, i + 1)
                val dim = if (b.isEnabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = JadooTheme.alpha.disabled)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (i == selectedBandIndex) c.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable { haptics.select(); onOpenBand(i) }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(Modifier.width(28.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (b.isEnabled) c else dim))
                        Spacer(Modifier.width(4.dp))
                        Text("${i + 1}", style = num, color = dim)
                    }
                    Text(if (b.isEnabled) stringResource(peqFilterTypeRes(b.type)) else stringResource(R.string.scr_off),
                         style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1, modifier = Modifier.weight(1.3f))
                    Text(if (b.isEnabled) shortFrequency(b.frequency) else "–", style = num, color = dim, modifier = Modifier.weight(1f))
                    Text(
                        if (b.isEnabled && b.type.usesGain()) String.format(Locale.US, "%+.1f", b.gain) else "–",
                        style = num,
                        fontWeight = if (b.isEnabled && b.gain != 0f) FontWeight.SemiBold else FontWeight.Normal,
                        color = when {
                            !b.isEnabled || !b.type.usesGain() -> dim
                            b.gain > 0f -> scheme.primary
                            b.gain < 0f -> scheme.tertiary
                            else -> dim
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Text(if (b.isEnabled) String.format(Locale.US, "%.2f", b.q) else "–", style = num, color = dim, modifier = Modifier.weight(0.8f))
                    Switch(
                        checked = b.isEnabled,
                        onCheckedChange = { haptics.toggle(it); onBandEnabledChanged(i, it) },
                        colors = jadooSwitchColors(),
                        modifier = Modifier.semantics { contentDescription = bandLabel }
                    )
                }
            }
            if (bandStates.any { !it.isEnabled }) {
                TextButton(onClick = onAdd, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.peq_add_band))
                }
            }
        }
    }
}

// ── Presets ─────────────────────────────────────────────────────────────

/**
 * Saved Parametric EQ presets plus the bank's text in and out. A preset holds
 * the whole bank and the preamp; the one matching the live bank shows as
 * selected. Tap loads, long-press deletes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetBar(
    presets: List<ParametricPreset>,
    activeBank: String,
    preampDb: Float,
    onSave: (String) -> Unit,
    onLoad: (ParametricPreset) -> Unit,
    onDelete: (String) -> Unit,
    onPaste: (() -> Unit)?
) {
    val haptics = LocalJadooHaptics.current
    var askName by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    val shape = JadooTheme.shapes.chip
    val scheme = MaterialTheme.colorScheme

    Column(verticalArrangement = Arrangement.spacedBy(JadooTheme.dimens.sm)) {
        GroupHeader(stringResource(R.string.scr_peq_presets))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(JadooTheme.dimens.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ActionChip(Icons.Default.Save, stringResource(R.string.dash_save_preset)) { askName = true }
            if (onPaste != null) ActionChip(Icons.Default.ContentPaste, stringResource(R.string.peq_paste), onPaste)
            presets.forEach { preset ->
                val active = preset.bands == activeBank && abs(preset.preampDb - preampDb) < 0.05f
                val fill by animateColorAsState(if (active) scheme.primary else scheme.surfaceContainerHigh,
                                                JadooTheme.motion.fastSpec(), label = "preset_fill")
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(shape)
                        .jadooControlBackground(fill, shape)
                        .combinedClickable(
                            onClick = { haptics.select(); onLoad(preset) },
                            onLongClick = { haptics.confirm(); pendingDelete = preset.name }
                        )
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(preset.name, maxLines = 1, style = MaterialTheme.typography.labelLarge,
                         fontWeight = FontWeight.SemiBold, color = if (active) scheme.onPrimary else scheme.onSurface)
                }
            }
        }
        Text(
            stringResource(if (presets.isEmpty()) R.string.scr_peq_presets_empty else R.string.peq_preset_hint),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = JadooTheme.dimens.sm)
        )
    }

    if (askName) {
        var name by remember { mutableStateOf("") }
        JadooAlertDialog(
            onDismissRequest = { askName = false },
            title = { Text(stringResource(R.string.dash_save_preset)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ParametricPresetPreferences.MAX_NAME) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.scr_peq_preset_name)) },
                    placeholder = { Text(ParametricPresetPreferences.DEFAULT_NAME) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { askName = false; haptics.confirm(); onSave(name) }) { Text(stringResource(R.string.dash_save)) }
            },
            dismissButton = { TextButton(onClick = { askName = false }) { Text(stringResource(R.string.dash_cancel)) } }
        )
    }

    pendingDelete?.let { presetName ->
        JadooAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.dash_delete)) },
            text = { Text(stringResource(R.string.scr_peq_delete_preset_text, presetName)) },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null; haptics.confirm(); onDelete(presetName) }) {
                    Text(stringResource(R.string.dash_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.dash_cancel)) } }
        )
    }
}

@Composable
private fun ActionChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val haptics = LocalJadooHaptics.current
    val shape = JadooTheme.shapes.chip
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .jadooControlBackground(MaterialTheme.colorScheme.secondaryContainer, shape)
            .clickable(role = Role.Button) { haptics.select(); onClick() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
             color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1)
    }
}

// ── Filter glyph ────────────────────────────────────────────────────────

@Composable
private fun FilterCurveIcon(
    type: DigitalFilterEngine.FilterType,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path()
        when (type) {
            DigitalFilterEngine.FilterType.Peak -> {
                path.moveTo(0f, h * 0.8f)
                path.cubicTo(w * 0.35f, h * 0.8f, w * 0.38f, h * 0.05f, w * 0.5f, h * 0.05f)
                path.cubicTo(w * 0.62f, h * 0.05f, w * 0.65f, h * 0.8f, w, h * 0.8f)
            }
            DigitalFilterEngine.FilterType.LowShelf -> {
                path.moveTo(0f, h * 0.15f)
                path.lineTo(w * 0.3f, h * 0.15f)
                path.cubicTo(w * 0.5f, h * 0.15f, w * 0.5f, h * 0.85f, w * 0.7f, h * 0.85f)
                path.lineTo(w, h * 0.85f)
            }
            DigitalFilterEngine.FilterType.HighShelf -> {
                path.moveTo(0f, h * 0.85f)
                path.lineTo(w * 0.3f, h * 0.85f)
                path.cubicTo(w * 0.5f, h * 0.85f, w * 0.5f, h * 0.15f, w * 0.7f, h * 0.15f)
                path.lineTo(w, h * 0.15f)
            }
            DigitalFilterEngine.FilterType.LowPass -> {
                path.moveTo(0f, h * 0.25f)
                path.lineTo(w * 0.5f, h * 0.25f)
                path.quadraticTo(w * 0.8f, h * 0.25f, w, h)
            }
            DigitalFilterEngine.FilterType.HighPass -> {
                path.moveTo(0f, h)
                path.quadraticTo(w * 0.2f, h * 0.25f, w * 0.5f, h * 0.25f)
                path.lineTo(w, h * 0.25f)
            }
            DigitalFilterEngine.FilterType.BandPass -> {
                path.moveTo(0f, h)
                path.quadraticTo(w * 0.5f, -h * 0.5f, w, h)
            }
            DigitalFilterEngine.FilterType.Notch -> {
                path.moveTo(0f, h * 0.2f)
                path.lineTo(w * 0.4f, h * 0.2f)
                path.lineTo(w * 0.5f, h)
                path.lineTo(w * 0.6f, h * 0.2f)
                path.lineTo(w, h * 0.2f)
            }
            DigitalFilterEngine.FilterType.AllPass -> {
                path.moveTo(0f, h * 0.5f)
                path.lineTo(w, h * 0.5f)
            }
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

// ── Helpers ─────────────────────────────────────────────────────────────

@StringRes
private fun peqFilterTypeRes(type: DigitalFilterEngine.FilterType): Int = when (type) {
    DigitalFilterEngine.FilterType.Peak -> R.string.scr_filter_peak
    DigitalFilterEngine.FilterType.LowShelf -> R.string.scr_filter_low_shelf
    DigitalFilterEngine.FilterType.HighShelf -> R.string.scr_filter_high_shelf
    DigitalFilterEngine.FilterType.LowPass -> R.string.scr_filter_low_pass
    DigitalFilterEngine.FilterType.HighPass -> R.string.scr_filter_high_pass
    DigitalFilterEngine.FilterType.BandPass -> R.string.scr_filter_band_pass
    DigitalFilterEngine.FilterType.Notch -> R.string.scr_filter_notch
    DigitalFilterEngine.FilterType.AllPass -> R.string.scr_filter_all_pass
}

private fun formatFrequency(freq: Float): String = when {
    freq < 1000f -> "${freq.roundToInt()} Hz"
    else -> String.format(Locale.US, "%.2f kHz", freq / 1000f).replace(Regex("\\.?0+ kHz$"), " kHz")
}

private fun shortFrequency(freq: Float): String = when {
    freq < 1000f -> "${freq.roundToInt()}"
    freq < 10000f -> String.format(Locale.US, "%.1fk", freq / 1000f).replace(".0k", "k")
    else -> "${(freq / 1000f).roundToInt()}k"
}

/**
 * The bank as AutoEQ "ParametricEQ.txt" text, which AutoEQ, Wavelet, Equalizer
 * APO and this app's own Paste all read. Gainless types are written with 0 dB.
 */
internal fun exportAutoEqText(bands: List<DigitalFilterEngine.BiquadBandState>, preampDb: Float): String =
    buildString {
        append(String.format(Locale.US, "Preamp: %.1f dB\n", preampDb))
        var n = 1
        bands.filter { it.isEnabled }.forEach { b ->
            val code = when (b.type) {
                DigitalFilterEngine.FilterType.Peak -> "PK"
                DigitalFilterEngine.FilterType.LowShelf -> "LSC"
                DigitalFilterEngine.FilterType.HighShelf -> "HSC"
                DigitalFilterEngine.FilterType.LowPass -> "LPQ"
                DigitalFilterEngine.FilterType.HighPass -> "HPQ"
                DigitalFilterEngine.FilterType.BandPass -> "BP"
                DigitalFilterEngine.FilterType.Notch -> "NO"
                DigitalFilterEngine.FilterType.AllPass -> return@forEach
            }
            val gain = if (b.type.usesGain()) b.gain else 0f
            append(String.format(Locale.US, "Filter %d: ON %s Fc %d Hz Gain %.1f dB Q %.2f\n",
                n++, code, b.frequency.roundToInt(), gain, b.q))
        }
    }.trimEnd()

/**
 * Reads a typed band value: "1.2k", "1200 Hz", "-3,5 dB", "0.7". Null when it
 * is not a finite number. [kiloHz] lets "k" and "kHz" scale to Hz.
 */
internal fun parseTypedValue(text: String, kiloHz: Boolean): Float? {
    val t = text.trim().lowercase(Locale.US).replace(',', '.')
    var number = t
    var scale = 1f
    if (kiloHz) {
        when {
            t.endsWith("khz") -> { number = t.dropLast(3); scale = 1000f }
            t.endsWith("k") -> { number = t.dropLast(1); scale = 1000f }
            t.endsWith("hz") -> number = t.dropLast(2)
        }
    } else {
        number = t.removeSuffix("db")
    }
    return number.trim().toFloatOrNull()?.takeIf { it.isFinite() }?.times(scale)
}

/**
 * Typed entry for one parametric value: titled with what it sets, keyboard up
 * and the old value selected so typing replaces it, Enter sets it. Frequency
 * has an Hz / kHz switch (a number pad has no "k"); signed values have a ±
 * key (some number pads have no minus). Out-of-range numbers are clamped.
 */
@Composable
private fun NumericEntryDialog(
    title: String,
    current: Float,
    kiloHz: Boolean,
    rangeText: String,
    valueRange: ClosedFloatingPointRange<Float>,
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit,
    signed: Boolean = false
) {
    val haptics = LocalJadooHaptics.current
    var inKhz by remember { mutableStateOf(kiloHz && current >= 1000f) }
    fun format(v: Float) = when {
        kiloHz && inKhz -> String.format(Locale.US, "%.3f", v / 1000f).trimEnd('0').trimEnd('.')
        kiloHz -> String.format(Locale.US, "%.0f", v)
        else -> String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }
    var field by remember { mutableStateOf(format(current).let { TextFieldValue(it, TextRange(0, it.length)) }) }
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun submit() {
        val parsed = parseTypedValue(field.text, kiloHz)?.let { if (kiloHz && inKhz && !field.text.contains('k', true)) it * 1000f else it }
        if (parsed == null) { failed = true; haptics.reject() }
        else { haptics.confirm(); onConfirm(parsed.coerceIn(valueRange)) }
    }

    JadooAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = field,
                    onValueChange = { field = it; failed = false },
                    singleLine = true,
                    isError = failed,
                    suffix = { Text(if (kiloHz) (if (inKhz) "kHz" else "Hz") else if (signed) "dB" else "") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    supportingText = { Text(if (failed) stringResource(R.string.scr_peq_value_invalid) else rangeText) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                )
                if (kiloHz || signed) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (kiloHz) {
                            listOf(false to "Hz", true to "kHz").forEach { (k, label) ->
                                FilterChip(selected = inKhz == k, onClick = {
                                    if (inKhz != k) {
                                        val v = parseTypedValue(field.text, true)?.let { if (inKhz) it * 1000f else it }
                                        inKhz = k
                                        if (v != null) format(v).let { field = TextFieldValue(it, TextRange(it.length)) }
                                    }
                                }, label = { Text(label) })
                            }
                        }
                        if (signed) {
                            FilterChip(selected = false, onClick = {
                                val t = field.text.trim()
                                val flipped = if (t.startsWith("-")) t.drop(1) else "-$t"
                                field = TextFieldValue(flipped, TextRange(flipped.length))
                            }, label = { Text("±") })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::submit) { Text(stringResource(R.string.peq_set)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.scr_cancel)) } }
    )
}

private data class ResponsePoint(val frequency: Float, val gain: Float)

private fun calculateFrequencyResponse(
    bandStates: List<DigitalFilterEngine.BiquadBandState>,
    sampleRateHz: Float = 48000f
): List<ResponsePoint> {
    val active = bandStates.filter { it.isEnabled }
    val frequencies = ArrayList<Float>(100)
    var freq = 20f
    while (freq <= 20000f) {
        frequencies.add(freq)
        freq *= 1.07f
    }
    frequencies.add(20000f)
    if (active.isEmpty()) return frequencies.map { ResponsePoint(it, 0f) }
    return frequencies.map { f ->
        ResponsePoint(
            f,
            DigitalFilterEngine.evaluateCombinedMagnitudeResponseDb(active, f, sampleRateHz)
                .coerceIn(G_MIN - 5f, G_MAX + 5f)
        )
    }
}

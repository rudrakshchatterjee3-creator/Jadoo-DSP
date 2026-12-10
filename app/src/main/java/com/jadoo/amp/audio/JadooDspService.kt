package com.jadoo.amp.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import com.jadoo.amp.widget.JadooWidgets
import android.app.Service
import android.content.Context
import com.jadoo.amp.AppLocale
import com.jadoo.amp.automation.PowerCommand
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.AudioEffect
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jadoo.amp.session.SessionController
import com.jadoo.amp.session.isSystemAudioId
import com.jadoo.amp.settings.SessionPreferences
import com.jadoo.amp.settings.SessionState
import com.jadoo.amp.update.ContentRepository
import com.jadoo.amp.update.RemoteContent
import com.jadoo.amp.update.RemoteTuning
import kotlin.math.abs
import kotlin.math.log10
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class JadooDspService : Service() {

    companion object {
        private const val TAG = "JadooDspService"
        private const val GLOBAL_AUDIO_SESSION_ID = 0
        /** A repeated audio-effect session broadcast from one app within this window is ignored. */
        private const val EFFECT_SESSION_REPEAT_MS = 2_000L

        /**
         * The running service in this process, or null. Set in onCreate and
         * cleared in onDestroy. Lets the Quick Settings tile and the Tasker
         * receiver (same process) call [requestPower] without binding.
         */
        @Volatile
        var current: JadooDspService? = null
            private set

        // How long to wait after a playback-stream change before re-attaching,
        // so the new output mix thread is fully up first. See
        // registerAudioPlaybackCallback.
        private const val PLAYBACK_REATTACH_DEBOUNCE_MS = 450L

        // Floor on the interval between playback-triggered re-attaches. A
        // single track transition can emit several config callbacks; rebuilding
        // the topology for each one would be audible.
        private const val PLAYBACK_REATTACH_MIN_INTERVAL_MS = 1_500L

        // Interval between dashboard curve read-backs while a band is dragged.
        private const val RESPONSE_REFRESH_INTERVAL_MS = 33L

        /** Notification / widget actions, delivered to onStartCommand. */
        const val ACTION_TOGGLE_POWER = "com.jadoo.amp.action.TOGGLE_POWER"
        const val ACTION_NEXT_PRESET = "com.jadoo.amp.action.NEXT_PRESET"
        const val ACTION_LOAD_PRESET = "com.jadoo.amp.action.LOAD_PRESET"
        const val EXTRA_PRESET_NAME = "preset_name"
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
        kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
            Log.e(TAG, "Uncaught exception in serviceScope coroutine", t)
        }
    )
    val dspEngine = DspEngine()
    private var mediaSessionManager: MediaSessionManager? = null
    private lateinit var sessionController: SessionController
    private lateinit var sessionPreferences: SessionPreferences
    private var mediaSessionListenerRegistered = false

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            handleActiveSessionsChanged(controllers.orEmpty())
        }

    // State for UI to observe
    private val _audioSessionId = MutableStateFlow<Int?>(null)
    val audioSessionId: StateFlow<Int?> = _audioSessionId.asStateFlow()

    private val _activePackageName = MutableStateFlow<String?>(null)
    val activePackageName: StateFlow<String?> = _activePackageName.asStateFlow()

    private val _activeAppLabel = MutableStateFlow<String?>(null)
    val activeAppLabel: StateFlow<String?> = _activeAppLabel.asStateFlow()

    // Human-readable label for the audio output device currently in use
    // (e.g. "Phone Speaker", "Wired Headphones", "Bluetooth: WH-1000XM4").
    // Each output device gets its own persisted DSP profile, switched
    // automatically when the route changes — see computeOutputDeviceKey().
    private val _currentOutputDevice = MutableStateFlow("Phone Speaker")
    val currentOutputDevice: StateFlow<String> = _currentOutputDevice.asStateFlow()

    private val _masterEnabled = MutableStateFlow(false)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    /** The output device key whose profile is in use (e.g. "speaker", "bt_Sony_WH"). */
    private val _currentDeviceKey = MutableStateFlow("speaker")
    val currentDeviceKeyFlow: StateFlow<String> = _currentDeviceKey.asStateFlow()

    // True when master power is on but every feature is at its neutral/flat
    // setting, so the DynamicsProcessing effect is fully released and audio
    // passes through completely untouched (true bypass).
    private val _dspBypassed = MutableStateFlow(true)
    val dspBypassed: StateFlow<Boolean> = _dspBypassed.asStateFlow()

    private val manualBandGains = FloatArray(EqBands.count)

    private val _bandGains = MutableStateFlow(FloatArray(EqBands.count))
    val bandGains: StateFlow<FloatArray> = _bandGains.asStateFlow()

    // ── Advanced Graphic EQ (27 bands, FineEqBands) ──────────────────
    // Only one graphic EQ plays: with [advancedEq] on, the PreEQ runs on the
    // 27-band layout and [fineBandGains] is the graphic curve; manualBandGains
    // is kept, silent, for when the user switches back. See PreEqResample.
    private val fineBandGains = FloatArray(FineEqBands.count)
    private val _fineBandGains = MutableStateFlow(FloatArray(FineEqBands.count))
    val fineBandGainsFlow: StateFlow<FloatArray> = _fineBandGains.asStateFlow()

    private val _advancedEq = MutableStateFlow(false)
    val advancedEq: StateFlow<Boolean> = _advancedEq.asStateFlow()

    /** The advanced curve while the Graphic EQ switch is off; null when on. */
    private val _fineEqStash = MutableStateFlow<FloatArray?>(null)
    val fineEqStash: StateFlow<FloatArray?> = _fineEqStash.asStateFlow()

    /**
     * True once this phone's DynamicsProcessing refused a 27-band PreEQ. The
     * advanced curve then plays folded onto the 15 bands (PreEqResample.
     * levelInCoarse) and the screen says so. Not saved: retried next launch.
     */
    private val _advancedEqUnavailable = MutableStateFlow(false)
    val advancedEqUnavailable: StateFlow<Boolean> = _advancedEqUnavailable.asStateFlow()

    private fun wantFineLayout() = _advancedEq.value && !_advancedEqUnavailable.value

    /** The live engine runs the 27-band PreEQ. Band writes follow this, not the setting. */
    private fun fineLayoutLive() = dspEngine.preEqBandCount == FineEqBands.count

    private fun preEqLayoutHz(fine: Boolean) =
        if (fine) FineEqBands.cutoffFrequencies else EqBands.cutoffFrequencies

    /** The playing graphic curve's level in 15-band slot [i] (trim, zone means, Bluetooth plan). */
    private fun graphicCoarse(i: Int): Float =
        if (_advancedEq.value) PreEqResample.levelInCoarse(fineBandGains, i) else manualBandGains[i]

    /** The playing graphic curve's highest boost touching 15-band slot [i] (gain budget). */
    private fun graphicCoarsePeak(i: Int): Float =
        if (_advancedEq.value) PreEqResample.peakInCoarse(fineBandGains, i) else manualBandGains[i]

    private fun graphicCoarseCurve() = FloatArray(EqBands.count) { graphicCoarse(it) }

    private val _preGainDb = MutableStateFlow(0f)
    val preGainDb: StateFlow<Float> = _preGainDb.asStateFlow()

    private val _postGainDb = MutableStateFlow(0f)
    val postGainDb: StateFlow<Float> = _postGainDb.asStateFlow()

    private val _hiResUpscalerEnabled = MutableStateFlow(false)
    val hiResUpscalerEnabled: StateFlow<Boolean> = _hiResUpscalerEnabled.asStateFlow()

    private val _dbfbMode = MutableStateFlow(DbfbMode.Off)
    val dbfbMode: StateFlow<DbfbMode> = _dbfbMode.asStateFlow()

    private val _hdrDynamicsEnabled = MutableStateFlow(false)
    val hdrDynamicsEnabled: StateFlow<Boolean> = _hdrDynamicsEnabled.asStateFlow()

    private val _hdrMode = MutableStateFlow(HdrMode.Restoration)
    val hdrMode: StateFlow<HdrMode> = _hdrMode.asStateFlow()

    private val _surroundMode = MutableStateFlow(SurroundMode.Off)
    val surroundMode: StateFlow<SurroundMode> = _surroundMode.asStateFlow()

    // ── Tube Warmth state ────────────────────────────────────────────
    private val _tubeWarmthEnabled = MutableStateFlow(false)
    val tubeWarmthEnabled: StateFlow<Boolean> = _tubeWarmthEnabled.asStateFlow()

    private val _tubeWarmthIntensity = MutableStateFlow(0.5f)
    val tubeWarmthIntensity: StateFlow<Float> = _tubeWarmthIntensity.asStateFlow()

    // ── JadOO Mobile Bass state ───────────────────────────────────────
    // Psychoacoustic bass restoration for phone speakers (see DspEngine's
    // BassBoost wrapper) — manual toggle + a single intensity slider, only
    // ever shown in the UI while output is routed to the phone speaker
    // (see currentOutputDevice), never auto-enabled.
    private val _mobileBassEnabled = MutableStateFlow(false)
    val mobileBassEnabled: StateFlow<Boolean> = _mobileBassEnabled.asStateFlow()

    private val _mobileBassIntensity = MutableStateFlow(0.5f)
    val mobileBassIntensity: StateFlow<Float> = _mobileBassIntensity.asStateFlow()

    // ── Harmonic Exciter state ────────────────────────────────────────
    // BBE/Aphex-style presence-band saturation (2-8kHz) for added
    // sparkle/clarity — works on every output device, unlike Mobile Bass.
    private val _harmonicExciterEnabled = MutableStateFlow(false)
    val harmonicExciterEnabled: StateFlow<Boolean> = _harmonicExciterEnabled.asStateFlow()

    private val _harmonicExciterIntensity = MutableStateFlow(0.5f)
    val harmonicExciterIntensity: StateFlow<Float> = _harmonicExciterIntensity.asStateFlow()

    // Physical output device type + budget-to-flagship quality tier (see DeviceType) —
    // scales how much bass/treble boost Analog Bass, DBFB, Mobile Bass, HiRes Upscaler,
    // and Harmonic Exciter are allowed to request. "General" = no scaling.
    private val _deviceType = MutableStateFlow(DeviceType.General)
    val deviceType: StateFlow<DeviceType> = _deviceType.asStateFlow()

    private val _deviceQualityTier = MutableStateFlow(0.5f)
    val deviceQualityTier: StateFlow<Float> = _deviceQualityTier.asStateFlow()

    private fun bassExtension(): Float = _deviceType.value.bassExtension(_deviceQualityTier.value)
    private fun trebleExtension(): Float = _deviceType.value.trebleExtension(_deviceQualityTier.value)

    /**
     * Bluetooth stack balance — see DspEngine.bluetoothStackScale. 1 on every
     * other route and whenever the active features don't stack past the
     * caps. Feeds the feature extensions below and Surround's smile.
     */
    private fun stackScale(): StackScale {
        if (!onBluetoothPlan()) return StackScale()
        val mode = _surroundMode.value
        return dspEngine.bluetoothStackScale(
            FloatArray(EqBands.count) { surroundBandProfile(mode, it) },
            _hiResUpscalerEnabled.value, _dbfbMode.value, _analogBassEnabled.value,
            analogBassVoicing(), bassExtension(), trebleExtension()
        )
    }

    /** The route takes DspEngine.planBluetoothMbc. */
    private fun onBluetoothPlan() = currentOutputDeviceApiType in BLUETOOTH_OUTPUT_TYPES && _preciseGainStaging.value

    private fun analogBassVoicing() = AnalogBassVoicing(
        _analogBassDrive.value, _analogBassWarmth.value, _analogBassDrift.value,
        _analogBassPultecBoost.value, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value
    )

    /**
     * After anything that can move the stack scale or the Bluetooth band
     * plan (DspEngine.planBluetoothMbc). All of it lands live: a rebuild
     * here would drop out on every step of a slider. On a wired route the
     * scale is always 1 and this is just a headroom refresh.
     */
    private fun refreshBluetoothPlan() {
        if (stackScale() != attachedStackScale) {
            attachedStackScale = stackScale()
            // Surround's smile is in the PreEQ, Analog Bass's shelf in the PostEQ.
            applyAllBands(manualBandGains.copyOf())
            if (_analogBassEnabled.value && !_mobileBassEnabled.value) {
                dspEngine.updateAnalogBassPostEq(
                    _analogBassPultecBoost.value, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value,
                    _analogBassWarmth.value, featureBassExtension()
                )
            }
        }
        refreshHeadroom()
    }

    /** The stack scale the engine last took. */
    private var attachedStackScale = StackScale()

    // Extensions as the boosting features receive them: the driver's, times
    // the Bluetooth stack balance. Loudness Contour keeps the plain driver value.
    private fun featureBassExtension(): Float = bassExtension() * stackScale().bass
    private fun featureTrebleExtension(): Float = trebleExtension() * stackScale().treble
    // Mobile Bass always runs on the phone's own built-in speaker, never on
    // whatever DeviceType the user has manually selected (that picker
    // describes the OUTPUT device on the current route, which for Mobile
    // Bass is irrelevant — it's gated to "Phone Speaker" regardless). Always
    // scale it as CompactSpeaker so it can't be over/under-driven by an
    // unrelated DeviceType choice like HomeSpeaker.
    private fun mobileBassExtension(): Float = DeviceType.CompactSpeaker.bassExtension(_deviceQualityTier.value)

    /**
     * Driver capability used to scale ONLY the Loudness Contour's sub-100 Hz
     * leg — see LoudnessContour.compensationDb for why that leg is scaled and
     * the rest is not.
     *
     * The phone's own speaker is always treated as a CompactSpeaker regardless
     * of the DeviceType picker (which is locked to General on that route and
     * doesn't describe it), for the same reason mobileBassExtension does.
     */
    private fun loudnessDriverExtension(): Float =
        if (currentDeviceKey == "speaker") {
            DeviceType.CompactSpeaker.bassExtension(_deviceQualityTier.value)
        } else {
            bassExtension()
        }

    // ── Loudness Contour (ISO 226) state ──────────────────────────────
    // Tracks the system media volume and re-tilts the PreEQ so the mix keeps
    // its perceived tonal balance as the level drops. See LoudnessContour for
    // the psychoacoustics and computeCurrentPhon() for how a volume index is
    // turned into an SPL estimate.
    private val _loudnessEnabled = MutableStateFlow(false)
    val loudnessEnabled: StateFlow<Boolean> = _loudnessEnabled.asStateFlow()

    private val _loudnessAmount = MutableStateFlow(0.7f)
    val loudnessAmount: StateFlow<Float> = _loudnessAmount.asStateFlow()

    /** Assumed SPL at maximum system volume for this output device. */
    private val _loudnessReferencePhon = MutableStateFlow(LoudnessContour.DEFAULT_REFERENCE_PHON)
    val loudnessReferencePhon: StateFlow<Float> = _loudnessReferencePhon.asStateFlow()

    /** Estimated current listening level, surfaced in the UI so the correction is legible. */
    private val _loudnessCurrentPhon = MutableStateFlow(LoudnessContour.DEFAULT_REFERENCE_PHON)
    val loudnessCurrentPhon: StateFlow<Float> = _loudnessCurrentPhon.asStateFlow()

    // ── Gain staging ──────────────────────────────────────────────────
    // See DspEngine.levelMatchTrimDb. ON is the corrected model; OFF restores
    // the pre-v1.6 behaviour of paying the entire budget on the limiter
    // threshold, kept only so the change is A/B-able by ear.
    private val _preciseGainStaging = MutableStateFlow(true)
    val preciseGainStaging: StateFlow<Boolean> = _preciseGainStaging.asStateFlow()

    // "Keep full loudness": wired, DAC and speaker routes skip the input trim
    // that lowers the whole mix when the phone volume is at or near max.
    // Bluetooth keeps its own plan and ignores this.
    private val _keepFullLoudness = MutableStateFlow(false)
    val keepFullLoudness: StateFlow<Boolean> = _keepFullLoudness.asStateFlow()

    // ── HearPrint ── personal curve per ear from the tone test; see HearPrint.
    private val _hearPrintEnabled = MutableStateFlow(false)
    val hearPrintEnabled: StateFlow<Boolean> = _hearPrintEnabled.asStateFlow()
    private val _hearPrintStrength = MutableStateFlow(HearPrint.DEFAULT_STRENGTH)
    val hearPrintStrength: StateFlow<Float> = _hearPrintStrength.asStateFlow()
    private val _hearPrintProfile = MutableStateFlow<HearPrint.Profile?>(null)
    val hearPrintProfile: StateFlow<HearPrint.Profile?> = _hearPrintProfile.asStateFlow()
    /** Live 15-band curve shared by both ears; all zero when off. Recomputed by [recomputeHearPrint]. */
    private var hearPrintCurve = FloatArray(EqBands.count)
    private val _hearPrintCurveFlow = MutableStateFlow(FloatArray(EqBands.count))
    val hearPrintCurveFlow: StateFlow<FloatArray> = _hearPrintCurveFlow.asStateFlow()
    /** HearPrint's left minus right per band: half goes up on the left, half down on the right. */
    private var hearPrintEarDiff = FloatArray(EqBands.count)
    private val _hearPrintEarDiffFlow = MutableStateFlow(FloatArray(EqBands.count))
    val hearPrintEarDiffFlow: StateFlow<FloatArray> = _hearPrintEarDiffFlow.asStateFlow()
    /** True while the tone test runs: the DP stays released so tones reach the ear unprocessed. */
    @Volatile private var hearPrintTestActive = false

    // ── Taste profile ── HearPrint's optional second half; see Taste.
    private val _tasteLibrary = MutableStateFlow(Taste.Library())
    /** This output's saved tastes and which one plays; see Taste.Library. */
    val tasteLibrary: StateFlow<Taste.Library> = _tasteLibrary.asStateFlow()
    /** Gains being auditioned during the taste A/B; overrides the saved taste while set. Never persisted. */
    @Volatile private var tastePreviewGains: FloatArray? = null
    private var tasteCurve = FloatArray(EqBands.count)
    private val _tasteCurveFlow = MutableStateFlow(FloatArray(EqBands.count))
    val tasteCurveFlow: StateFlow<FloatArray> = _tasteCurveFlow.asStateFlow()
    private var hearPrintFocusRequest: android.media.AudioFocusRequest? = null

    /** The Graphic EQ curve while its switch is off; null when on. See setGraphicEqEnabled. */
    private val _graphicEqStash = MutableStateFlow<FloatArray?>(null)
    val graphicEqStash: StateFlow<FloatArray?> = _graphicEqStash.asStateFlow()

    private val _autoEqProfileName = MutableStateFlow("")
    /** AutoEQ correction applied to this output's PEQ, "Model · lab", or "". */
    val autoEqProfileName: StateFlow<String> = _autoEqProfileName.asStateFlow()

    // The 15 PreEQ gains last written to DynamicsProcessing — every tonal
    // contributor summed (graphic EQ, PEQ, device tuning, loudness,
    // surround, tube warmth, HDR air, SBC). Drives the dashboard's
    // response curve, so it shows what the chain is really doing rather
    // than a UI-side reconstruction. Dynamics stages (MBC) aren't static EQ
    // and aren't in it.
    private val _responseCurveDb = MutableStateFlow(FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size))
    val responseCurveDb: StateFlow<FloatArray> = _responseCurveDb.asStateFlow()

    // Name of the EQ preset last explicitly selected, so the highlighted
    // chip / "Overwrite" target survives a relaunch. Pure UI metadata, not
    // DSP config — never passed to dspEngine.attach(), the actual band
    // gains it produced are what's real and those already persist via
    // manualBandGains/bandGains regardless of this field.
    private val _selectedPresetName = MutableStateFlow("")
    val selectedPresetName: StateFlow<String> = _selectedPresetName.asStateFlow()

    /** Total gain budget the active feature stack is asking for, dB. */
    private val _gainBudgetDb = MutableStateFlow(0f)
    val gainBudgetDb: StateFlow<Float> = _gainBudgetDb.asStateFlow()

    /** Automatic input trim currently applied, dB (0 or negative). */
    private val _autoTrimDb = MutableStateFlow(0f)
    val autoTrimDb: StateFlow<Float> = _autoTrimDb.asStateFlow()

    /**
     * True while a Bluetooth route is on absolute volume: the slider is below
     * max yet the phone attenuates nothing, so JadOO always sees full scale
     * and the boosts need the input trim. Drives the dashboard's tip to turn
     * absolute volume off. See measureVolumeHeadroom.
     */
    private val _bluetoothFullScale = MutableStateFlow(false)
    val bluetoothFullScale: StateFlow<Boolean> = _bluetoothFullScale.asStateFlow()

    /**
     * The live per-band correction, summed into every PreEQ band write by
     * writeCombinedBand(). All-zero whenever the feature is off, so the
     * summing path needs no special-casing.
     */
    @Volatile private var loudnessCompensation = FloatArray(EqBands.count)

    /**
     * Peak static PreEQ gain currently sitting in the bass/treble zones from
     * Graphic EQ, Parametric EQ, Loudness Contour, device correction and
     * SBC pre-emphasis combined — fed to DspEngine's gain-budget model (see
     * calculateGainBudget) so a manual EQ boost gets the same limiter-headroom
     * credit every other narrowband feature already gets.
     *
     * All contributors are summed per band before the peak is taken, matching
     * the live PreEQ write. This prevents an active narrow PEQ boost or the SBC
     * air curve from escaping the limiter-headroom model.
     */
    /**
     * The device-class tonal correction for one band — see
     * [DeviceType.correctionDb]. On the phone speaker only General (flat) or
     * PhoneSpeaker can be chosen; Mobile Bass stacks on top of it. Model-
     * specific correction is AutoEQ's job now, through the Parametric EQ.
     */
    private fun deviceCorrectionShape(index: Int): Float {
        // On the speaker only the PhoneSpeaker curve; anything else restored
        // there is General already (allowedOn), this is the belt and braces.
        if (currentDeviceKey == "speaker" && _deviceType.value != DeviceType.PhoneSpeaker) return 0f
        return _deviceType.value.correctionDb(index, _deviceQualityTier.value)
    }

    /** HearPrint is for headphones; never on the phone speaker. */
    private fun hearPrintActive(): Boolean =
        _hearPrintEnabled.value && currentDeviceKey != "speaker" && _hearPrintProfile.value?.complete == true

    /**
     * Recomputes HearPrint's band curves. AutoEQ (when this output has one)
     * already corrects the headphone part of what the test measured, so its
     * gain at the test tones is handed in and not corrected twice.
     */
    /**
     * True while the user holds "Compare": HearPrint is left out of the
     * sound for that moment only. Never saved; the switch stays on.
     */
    private var hearPrintCompareBypass = false

    fun setHearPrintCompare(holding: Boolean) {
        if (holding == hearPrintCompareBypass) return
        hearPrintCompareBypass = holding
        applyHearPrintChange(save = false)
    }

    private fun recomputeHearPrint() {
        val profile = _hearPrintProfile.value
        val curves = if (hearPrintActive() && !hearPrintCompareBypass) {
            val autoEq = if (_autoEqProfileName.value.isNotBlank() && digitalFilterEngine.enabled)
                FloatArray(HearPrint.TEST_FREQS_HZ.size) { i ->
                    val f = HearPrint.TEST_FREQS_HZ[i]
                    digitalFilterEngine.evaluateBandGainDb(f / 1.12f, f * 1.12f)
                } else null
            HearPrint.bandCurves(profile, _hearPrintStrength.value, autoEq)
        } else HearPrint.bandCurves(null, 0f)
        val curve = curves.mean
        val earDiff = curves.difference
        if ((!curve.contentEquals(hearPrintCurve) || !earDiff.contentEquals(hearPrintEarDiff)) &&
            (curve.any { it != 0f } || earDiff.any { it != 0f })) {
            fun text(c: FloatArray) = c.joinToString(",") { String.format(java.util.Locale.US, "%.1f", it) }
            Log.i(TAG, "HearPrint curve dB: L " + text(curves.left) + " | R " + text(curves.right))
        }
        hearPrintCurve = curve
        // The screen keeps showing the result while Compare is held.
        if (!hearPrintCompareBypass) _hearPrintCurveFlow.value = curve
        // Bluetooth only: the plan adds part of this on quiet passages.
        dspEngine.bluetoothSoftLiftDb = HearPrint.softLift(curve)
        hearPrintEarDiff = earDiff
        if (!hearPrintCompareBypass) _hearPrintEarDiffFlow.value = earDiff

        val preview = tastePreviewGains
        val taste = _tasteLibrary.value.current
        val t = when {
            currentDeviceKey == "speaker" -> FloatArray(EqBands.count)
            preview != null -> Taste.curve(preview)
            // Taste stands on its own: it plays with HearPrint off too (both buttons).
            taste != null && !taste.isNeutral -> Taste.curve(taste.gainsDb)
            else -> FloatArray(EqBands.count)
        }
        if (!t.contentEquals(tasteCurve) && t.any { it != 0f } && preview == null) {
            Log.i(TAG, "Taste curve dB: " + t.joinToString(",") { String.format(java.util.Locale.US, "%.1f", it) })
        }
        tasteCurve = t
        _tasteCurveFlow.value = t
    }

    /** The part of HearPrint's hearing curve both ears share, plus the taste curve. */
    private fun hearPrintCentered(index: Int): Float = hearPrintCurve[index] + tasteCurve[index]

    private fun tasteActive(): Boolean = currentDeviceKey != "speaker" &&
        (tastePreviewGains != null || _tasteLibrary.value.current?.isNeutral == false)

    private fun parametricEqShape(index: Int): Float {
        val loHz = if (index == 0) 20f else EqBands.cutoffFrequencies[index - 1]
        return digitalFilterEngine.evaluateBandGainDb(loHz, EqBands.cutoffFrequencies[index])
    }

    /** [parametricEqShape] over a 27-band span: PEQ and AutoEQ play finer in Advanced mode. */
    private fun parametricEqShapeFine(index: Int): Float {
        val loHz = if (index == 0) 20f else FineEqBands.cutoffFrequencies[index - 1]
        return digitalFilterEngine.evaluateBandGainDb(loHz, FineEqBands.cutoffFrequencies[index])
    }

    /**
     * True when SBC encoder-input conditioning should be running: the user
     * enabled it AND we are actually on a Bluetooth route. Single source of
     * truth for the tonal half (below), the dynamics half (DspEngine's crest
     * band) and hasActiveDspFeatures, so the three cannot disagree and leave
     * the curve written with no crest band behind it, or vice versa.
     */
    private val _sbcStyle = MutableStateFlow(SbcStyle.New)
    val sbcStyle: StateFlow<SbcStyle> = _sbcStyle.asStateFlow()

    /**
     * The dynamics half of SBC Enhancement (crest band + headroom trim) only
     * exists in [SbcStyle.New]; Classic was a pure tonal curve.
     */
    private fun sbcDynamicsActive(): Boolean = sbcConditioningActive() && _sbcStyle.value == SbcStyle.New

    private fun sbcConditioningActive(): Boolean =
        _sbcModeEnabled.value && currentDeviceKey.startsWith("bt")

    /**
     * The tonal half of SBC conditioning — see [SbcEngine] for why this curve
     * cuts the top octave instead of boosting it.
     */
    private fun sbcPreEmphasisShape(index: Int): Float {
        if (!sbcConditioningActive()) return 0f
        if (_sbcStyle.value == SbcStyle.Classic) return SbcEngine.classicCurveDb.getOrElse(index) { 0f }
        return remoteTuning.sbcPreEmphasis?.getOrNull(index)
            ?: SbcEngine.conditioningCurveDb.getOrElse(index) { 0f }
    }

    private fun staticPreEqShape(index: Int): Float =
        graphicCoarsePeak(index) + parametricEqShape(index) + loudnessCompensation[index] +
            deviceCorrectionShape(index) + sbcPreEmphasisShape(index) +
            hearPrintCurve[index] + kotlin.math.abs(hearPrintEarDiff[index]) / 2f + tasteCurve[index]

    private fun preEqBassPeakDb(): Float =
        LoudnessContour.BASS_BANDS.maxOf(::staticPreEqShape).coerceAtLeast(0f)

    private fun preEqTreblePeakDb(): Float =
        LoudnessContour.TREBLE_BANDS.maxOf(::staticPreEqShape).coerceAtLeast(0f)

    /**
     * The live PreEQ curve for one channel (0 = left, 1 = right): every tonal
     * contributor plus the L/R split (Surround, HearPrint), exactly what
     * writeCombinedBand sends. DspEngine weighs it for the level-match input trim.
     */
    private fun preEqCurve(channel: Int): FloatArray {
        val mode = _surroundMode.value
        return FloatArray(EqBands.count) { i ->
            val half = channelDifferential(mode, i) / 2f
            (combinedCenteredGain(i, graphicCoarse(i), mode) +
                if (channel == 0) half else -half).coerceIn(-15f, 15f)
        }
    }

    private var volumeObserver: ContentObserver? = null
    private var loudnessDebounceJob: Job? = null

    /** Volume-tracking poll for the Loudness Contour and the input trim — see updateVolumeTracking. */
    private var volumePollJob: Job? = null

    /**
     * AudioDeviceInfo.TYPE_* of the active output route, kept in sync by
     * computeOutputDeviceKey(). Needed because getStreamVolumeDb() reports a
     * DIFFERENT attenuation curve per device type — the same volume index is
     * not the same dB on speaker vs Bluetooth.
     */
    @Volatile private var currentOutputDeviceApiType: Int = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    // ── Analog Bass state ────────────────────────────────────────────
    val digitalFilterEngine = DigitalFilterEngine()

    private val _analogBassEnabled = MutableStateFlow(false)
    val analogBassEnabled: StateFlow<Boolean> = _analogBassEnabled.asStateFlow()

    private val _analogBassDrive = MutableStateFlow(0.4f)
    val analogBassDrive: StateFlow<Float> = _analogBassDrive.asStateFlow()

    private val _analogBassWarmth = MutableStateFlow(0.7f)
    val analogBassWarmth: StateFlow<Float> = _analogBassWarmth.asStateFlow()

    private val _analogBassDrift = MutableStateFlow(0.2f)
    val analogBassDrift: StateFlow<Float> = _analogBassDrift.asStateFlow()

    private val _analogBassPultecBoost = MutableStateFlow(0.5f)
    val analogBassPultecBoost: StateFlow<Float> = _analogBassPultecBoost.asStateFlow()

    private val _analogBassPultecCut = MutableStateFlow(0.3f)
    val analogBassPultecCut: StateFlow<Float> = _analogBassPultecCut.asStateFlow()

    private val _analogBassPultecFreqIndex = MutableStateFlow(2)
    val analogBassPultecFreqIndex: StateFlow<Int> = _analogBassPultecFreqIndex.asStateFlow()

    // ── SBC Enhancement state ─────────────────────────────────────────────
    // Pre-emphasis for Bluetooth SBC codec: boosts 10–16kHz to force SBC's
    // bit-allocator to spend more bits on treble, masking quantization
    // harshness. Must never auto-enable on LDAC/LHDC profiles.
    private val _sbcModeEnabled = MutableStateFlow(false)
    val sbcModeEnabled: StateFlow<Boolean> = _sbcModeEnabled.asStateFlow()

    // ── Digital Filter State ───────────────────────────────────────────
    val digitalFilterBandStates: StateFlow<List<DigitalFilterEngine.BiquadBandState>>
        get() = digitalFilterEngine.bandStates

    private val _digitalFilterEnabled = MutableStateFlow(false)
    val digitalFilterEnabled: StateFlow<Boolean> = _digitalFilterEnabled.asStateFlow()

    private var saveDebounceJob: Job? = null
    private var peqApplyJob: Job? = null
    private var peqApplyDirty = false
    // Generation counter guarding the delayed PreEQ "settle" re-apply after
    // HDR Dynamics is enabled (see setHdrDynamicsEnabled).
    private var hdrSettleToken = 0

    // Per-output-device profile switching (see computeOutputDeviceKey/switchToProfile)
    @Volatile private var currentDeviceKey: String = "speaker"

    /** Serializes profile switches — see [switchToProfileNow]. */
    private val profileSwitchMutex = Mutex()

    // ── Per-app profiles ──────────────────────────────────────────────────
    // Opt-in per package. When an app is opted in, its settings are stored
    // under "<deviceKey>@<package>" instead of plain "<deviceKey>", and the
    // service swaps profiles when playback moves between apps — the same
    // save-old/load-new dance already used for output-route changes.
    // currentProfileKey is the single source of truth for which key
    // saveSession()/switchToProfile() are actually operating on.
    @Volatile private var currentProfileKey: String = "speaker"

    /** Set by a route change, consumed by the profile switch it triggers. */
    @Volatile private var announceDeviceLabel: String? = null
    @Volatile private var perAppPackages: Set<String> = emptySet()

    /**
     * False until restoreSession() has finished applying persisted state.
     *
     * Guards the save half of switchToProfile: a route or app change arriving
     * in that window would otherwise persist the service's blank startup
     * defaults over a real, already-tuned profile. Loading is always safe;
     * only saving has to wait.
     */
    @Volatile private var sessionRestored = false

    /**
     * A tile or Tasker power command that arrived before [sessionRestored].
     * Applied right after the restore, so the restore can't undo it.
     */
    private var pendingPowerCommand: PowerCommand? = null

    private val _perAppProfilePackages = MutableStateFlow<Set<String>>(emptySet())
    val perAppProfilePackages: StateFlow<Set<String>> = _perAppProfilePackages.asStateFlow()

    /** True when the settings currently on screen belong to a per-app profile, not the device profile. */
    private val _perAppProfileActive = MutableStateFlow(false)
    val perAppProfileActive: StateFlow<Boolean> = _perAppProfileActive.asStateFlow()

    // ── Remotely updatable content (Lane A) ───────────────────────────────
    // Tuning constants and device profiles that can change without an APK.
    // See ContentRepository for the fetch/cache/fallback chain. Held as a
    // plain field (not a flow) on the audio side because every read is on the
    // hot PreEQ write path — see writeCombinedBand.
    lateinit var contentRepository: ContentRepository
        private set

    @Volatile private var remoteTuning: RemoteTuning = RemoteTuning()

    private val _remoteContent = MutableStateFlow(RemoteContent.EMPTY)
    val remoteContent: StateFlow<RemoteContent> = _remoteContent.asStateFlow()

    /**
     * Profile key for the current (device, app) pair: the per-app key when the
     * active package is opted in, otherwise the plain device key.
     */
    private fun resolveProfileKey(): String {
        val pkg = _activePackageName.value
        return if (pkg != null && pkg in perAppPackages) {
            sessionPreferences.perAppProfileKey(currentDeviceKey, pkg)
        } else currentDeviceKey
    }

    private var audioDeviceCallback: AudioDeviceCallback? = null
    // Background thread for AudioDeviceCallback so routing-change logic
    // (filter re-init, getDevices queries) never runs on the main looper.
    private var audioDeviceHandlerThread: HandlerThread? = null
    private var audioDeviceHandler: Handler? = null

    // ── Playback-stream watcher (see registerAudioPlaybackCallback) ───────
    private var audioPlaybackCallback: AudioManager.AudioPlaybackCallback? = null
    private var lastPlaybackFingerprint: String? = null
    private var playbackReattachJob: Job? = null
    private var lastPlaybackReattachAt = 0L

    inner class LocalBinder : Binder() {
        fun getService(): JadooDspService = this@JadooDspService
    }

    /** Notification text follows the in-app language on Android 9-12. See [AppLocale]. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        current = this
        // Detect actual device sample rate (fallback to 48000 if unavailable)
        val detectedRate = try {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toFloatOrNull() ?: 48000f
        } catch (_: Exception) { 48000f }
        digitalFilterEngine.initialize(detectedRate)
        mediaSessionManager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        sessionController = SessionController(this)
        sessionPreferences = SessionPreferences(this)
        contentRepository = ContentRepository(this)

        // Lane A content: resolves bundled → cached immediately, then refreshes
        // from the network if due. A newly adopted document can change the SBC
        // curve and the HDR expander shape, so the live topology is rebuilt
        // when one arrives (only when something is actually running).
        serviceScope.launch {
            contentRepository.content.collect { content ->
                val tuningChanged = content.tuning != remoteTuning
                remoteTuning = content.tuning
                _remoteContent.value = content
                if (tuningChanged && _masterEnabled.value && dspEngine.dynamicsProcessing != null) {
                    rebuildDspTopology()
                }
            }
        }
        serviceScope.launch { contentRepository.initialize() }

        val (initialDeviceKey, initialDeviceLabel) = computeOutputDeviceKey()
        currentDeviceKey = initialDeviceKey
        _currentDeviceKey.value = initialDeviceKey
        currentProfileKey = initialDeviceKey
        _currentOutputDevice.value = initialDeviceLabel
        serviceScope.launch(Dispatchers.IO) { sessionPreferences.setDeviceLabel(initialDeviceKey, initialDeviceLabel) }
        JadooWidgets.observe(this, serviceScope)
        serviceScope.launch {
            parametricPresetPreferences.presets.collect {
                val had = hasParametricPresets
                hasParametricPresets = it.isNotEmpty()
                if (had != hasParametricPresets) updateNotification()
            }
        }
        registerAudioDeviceCallback()
        registerAudioPlaybackCallback()
        registerVolumeObserver()

        // Load the per-app opt-in list before anything can resolve a profile
        // key from it, so the very first restoreSession() below already picks
        // the per-app profile when the active app has one.
        serviceScope.launch {
            sessionPreferences.perAppProfilePackages.collect { packages ->
                perAppPackages = packages
                _perAppProfilePackages.value = packages
                // The opt-in list changing can change which profile the
                // CURRENT app should be using (the user just toggled it).
                syncProfileForActiveApp()
            }
        }

        startForegroundService()
        registerMediaSessionListener()
        restoreSession()
    }

    /**
     * Watches system volume changes so the Loudness Contour can re-tilt the
     * PreEQ as the level moves.
     *
     * Android has no public broadcast for media-volume changes
     * (VOLUME_CHANGED_ACTION is hidden), so the supported route is a
     * ContentObserver on Settings.System — it fires for every volume-key
     * press and every slider drag. It also fires for unrelated system
     * settings, which is why recomputeLoudness() short-circuits when the
     * resulting level hasn't actually moved.
     */
    private fun registerVolumeObserver() {
        val handler = audioDeviceHandler ?: Handler(mainLooper)
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                recomputeLoudness()
            }
        }
        volumeObserver = observer
        try {
            contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register volume observer: ${e.message}")
        }
    }

    /**
     * Identify the ACTIVE audio output route so each device type can keep its
     * own persisted DSP profile. Priority: USB > Bluetooth > Wired > Speaker.
     *
     * IMPORTANT: AudioManager.getDevices(GET_DEVICES_OUTPUTS) returns all
     * *connected* output devices, NOT the currently active route — on most
     * phones the built-in speaker is always present in that list even while
     * headphones are plugged in. The correct APIs to detect the active route
     * are the AudioManager state flags (isWiredHeadsetOn, isBluetoothA2dpOn)
     * combined with getDevices() to look up the device name for BT.
     * On API 31+ we also check for BLE Audio (TYPE_BLE_HEADSET/SPEAKER/BROADCAST).
     */
    private fun computeOutputDeviceKey(): Pair<String, String> {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // ── USB: highest priority — check connected output list ──────────
        // USB DAC/headset is always the active route when plugged in (Android
        // forces routing to USB audio). getDevices() is correct here because
        // USB audio is exclusive — if it's in the list it IS the active route.
        val allOutputs = try { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
                         catch (_: Exception) { emptyArray() }
        val mediaOutputs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                am.getAudioDevicesForAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                ).toTypedArray().takeIf { it.isNotEmpty() } ?: allOutputs
            } catch (e: Exception) {
                Log.w(TAG, "Active media route query failed; using legacy detection: ${e.message}")
                allOutputs
            }
        } else allOutputs

        val usb = mediaOutputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        if (usb != null) {
            // Build a per-device profile key using the DAC's product name, the
            // same way Bluetooth headphone profiles are keyed. Two different USB
            // DACs (e.g. Topping D10s vs Fiio BTR5) have different frequency
            // responses and should each keep their own saved EQ profile.
            val rawUsbName = try { usb.productName?.toString()?.trim() } catch (_: Exception) { null }
            val (usbKey, usbLabel) = if (!rawUsbName.isNullOrBlank()) {
                val safeName = rawUsbName.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().take(40)
                if (safeName.isNotBlank()) "usb_${safeName.replace(' ', '_')}" to "USB: $safeName"
                else "usb" to "USB Audio"
            } else "usb" to "USB Audio"

            updateFilterSampleRate(am, usb, usbLabel)
            currentOutputDeviceApiType = usb.type
            return usbKey to usbLabel
        }

        // ── Bluetooth A2DP / BLE Audio ────────────────────────────────────
        // isBluetoothA2dpOn() is the authoritative flag for the active A2DP
        // route — true only when a BT device is both connected AND currently
        // the audio output. getDevices() alone can include paired-but-idle BT
        // devices which aren't actually playing.
        @Suppress("DEPRECATION")
        val btA2dpActive = try { am.isBluetoothA2dpOn } catch (_: Exception) { false }
        val bleActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            mediaOutputs.any {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
            }
        } else false

        val routedBtDevice = mediaOutputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                         it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        if (btA2dpActive || bleActive ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && routedBtDevice != null)) {
            val btDevice = routedBtDevice
            currentOutputDeviceApiType = btDevice?.type ?: AudioDeviceInfo.TYPE_BLUETOOTH_A2DP

            // Re-initialise the biquad engines at this route's rate, exactly as
            // the USB and speaker branches already do. Bluetooth was the one
            // route that never did, so switching from the 48kHz speaker to a
            // 44.1kHz A2DP sink left every coefficient still solved for 48kHz.
            // Both engines are bilinear-transform designs, whose frequency
            // warping is a function of the sample rate — so the Parametric EQ
            // magnitude response folded into the PreEQ, and Analog Bass's
            // shaping, both land slightly off their intended frequencies, with
            // the error growing towards Nyquist where it is most audible.
            updateFilterSampleRate(am, btDevice, "Bluetooth")

            val rawName = try { btDevice?.productName?.toString()?.trim() } catch (_: Exception) { null }
            return if (!rawName.isNullOrBlank()) {
                val safeName = rawName.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().take(40)
                if (safeName.isNotBlank()) "bt_${safeName.replace(' ', '_')}" to "Bluetooth: $safeName"
                else "bt" to "Bluetooth"
            } else "bt" to "Bluetooth"
        }

        // ── Wired headset / headphones ────────────────────────────────────
        // isWiredHeadsetOn() is the active-route flag; TYPE_WIRED_* in
        // getDevices() is the connected flag. Use the flag to confirm routing.
        @Suppress("DEPRECATION")
        val wiredActive = try { am.isWiredHeadsetOn } catch (_: Exception) { false }
        if (wiredActive) {
            val wiredDevice = mediaOutputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            }
            currentOutputDeviceApiType = wiredDevice?.type ?: AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            updateFilterSampleRate(am, wiredDevice, "Wired Headphones")
            return "wired" to "Wired Headphones"
        }

        // ── Phone speaker (default) ───────────────────────────────────────
        // Re-detect sample rate in case a USB DAC was just unplugged — the HAL
        // switches back to the phone's native rate. PROPERTY_OUTPUT_SAMPLE_RATE
        // can still briefly reflect the USB rate right after removal; the built-in
        // speaker's AudioDeviceInfo entry is more reliable for its supported rates.
        val speakerDevice = mediaOutputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: allOutputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        updateFilterSampleRate(am, speakerDevice, "Phone Speaker")
        currentOutputDeviceApiType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        return "speaker" to "Phone Speaker"
    }

    /**
     * AudioDeviceInfo.sampleRates is a capability list, not the active rate.
     * Android does not expose the exact live output-mix rate here. Prefer the
     * platform's native primary-output rate; if an OEM reports a value the
     * route cannot use, choose the closest capability instead of incorrectly
     * treating the highest advertised rate as active.
     */
    private fun updateFilterSampleRate(
        audioManager: AudioManager,
        device: AudioDeviceInfo?,
        routeLabel: String
    ) {
        val reportedRate = try {
            audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toFloatOrNull()
        } catch (_: Exception) { null }
        val safeReportedRate = reportedRate
            ?.takeIf { it.isFinite() && it in 8_000f..384_000f }
            ?: DigitalFilterEngine.DEFAULT_SAMPLE_RATE_HZ
        val supportedRates = (device?.sampleRates ?: intArrayOf()).filter { it in 8_000..384_000 }
        val resolvedRate = if (supportedRates.isEmpty()) safeReportedRate else {
            supportedRates.minByOrNull { abs(it - safeReportedRate) }?.toFloat() ?: safeReportedRate
        }
        if (resolvedRate != digitalFilterEngine.sampleRateHz) {
            digitalFilterEngine.initialize(resolvedRate)
            Log.d(TAG, "$routeLabel — filters re-initialized at ${resolvedRate}Hz " +
                "(supported: ${supportedRates.joinToString()}, platform reports: ${safeReportedRate}Hz)")
        }
    }

    // ── Loudness Contour ──────────────────────────────────────────────────

    /**
     * Estimates the current listening level in phon from the system media
     * volume.
     *
     * getStreamVolumeDb (API 28) is the key API here: unlike getStreamVolume,
     * which returns an opaque index whose relationship to loudness is
     * non-linear and device-specific, this returns the ACTUAL attenuation in
     * dB that the platform applies at that index on that output device. The
     * current level is therefore the reference level minus however far below
     * maximum the user currently is:
     *
     *   currentPhon = referencePhon - (maxVolumeDb - currentVolumeDb)
     *
     * The reference level itself can't be measured — it's the SPL the device
     * actually produces at full volume, which depends on the transducer, not
     * on anything Android exposes. It's a user-set per-device calibration
     * (see loudnessReferencePhon); everything else here is measured.
     */
    private fun computeCurrentPhon(): Float {
        val reference = _loudnessReferencePhon.value
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return reference
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val index = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxIndex = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maxIndex <= 0) return reference
            val currentDb = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, currentOutputDeviceApiType)
            val maxDb = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, maxIndex, currentOutputDeviceApiType)
            // At volume 0 the platform reports a huge negative (often
            // -Float.MAX_VALUE) for "muted". Nothing is audible there, so
            // pinning to the model's floor is both correct and keeps the
            // arithmetic finite.
            if (!currentDb.isFinite() || !maxDb.isFinite()) return LoudnessContour.MIN_PHON
            var attenuation = (maxDb - currentDb).coerceAtLeast(0f)
            // ── Bluetooth absolute-volume fallback ───────────────────────
            // On an A2DP route with absolute volume (the default on modern
            // Android), the phone does not attenuate the stream at all — it
            // forwards the level to the sink, which does its own scaling.
            // getStreamVolumeDb then reports the SAME dB at every index, so
            // the measurement above yields 0 dB of attenuation no matter
            // where the slider sits, the contour concludes it is already at
            // the reference level, and the whole feature silently does
            // nothing on Bluetooth. That is the reported behaviour.
            //
            // When the reading is degenerate (no attenuation reported even
            // though the user is demonstrably below maximum), fall back to
            // estimating from the index ratio as a plain amplitude ratio.
            // Deliberately conservative: Android's real curve is steeper at
            // the bottom than -20*log10(ratio), so this under-corrects
            // rather than over-corrects on a route where the true curve is
            // unknowable. Only engages in the degenerate case, so it cannot
            // disturb routes where the measurement works.
            if (attenuation <= 0.01f && index < maxIndex) {
                val ratio = (index.toFloat() / maxIndex.toFloat()).coerceIn(0.0001f, 1f)
                attenuation = (-20f * log10(ratio)).coerceAtLeast(0f)
            }
            (reference - attenuation).coerceIn(LoudnessContour.MIN_PHON, LoudnessContour.MAX_PHON)
        } catch (e: Exception) {
            Log.w(TAG, "getStreamVolumeDb unavailable: ${e.message}")
            reference
        }
    }

    /**
     * Digital attenuation (dB, 0 or positive) the system volume applies to
     * the stream before it reaches this effect: the room the boosts already
     * have before anything can clip. See DspEngine.levelMatchTrimDb.
     *
     * Deliberately NOT computeCurrentPhon's index-ratio fallback. On Bluetooth
     * with absolute volume the reading is flat because the phone really does
     * send full scale — the earbuds do the turning down — so 0 dB is the
     * true answer here, and it is exactly the case the trim exists for.
     */
    private fun measureVolumeHeadroom(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return 0f
        val headroom = try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val index = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxIndex = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val currentDb = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, currentOutputDeviceApiType)
            val maxDb = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, maxIndex, currentOutputDeviceApiType)
            val bluetooth = currentOutputDeviceApiType in BLUETOOTH_OUTPUT_TYPES
            // Only readable below max: at max every route reports 0 dB, so
            // keep the last verdict rather than flicker the tip.
            if (!bluetooth) _bluetoothFullScale.value = false
            else if (index in 1 until maxIndex && currentDb.isFinite() && maxDb.isFinite())
                _bluetoothFullScale.value = kotlin.math.abs(maxDb - currentDb) < 0.01f
            when {
                maxIndex <= 0 || !maxDb.isFinite() -> 0f
                // Muted: nothing can clip.
                !currentDb.isFinite() -> MAX_VOLUME_HEADROOM_DB
                else -> (maxDb - currentDb).coerceIn(0f, MAX_VOLUME_HEADROOM_DB)
            }
        } catch (e: Exception) {
            0f
        }
        lastVolumeHeadroomDb = headroom
        return headroom
    }

    @Volatile private var lastVolumeHeadroomDb = 0f

    private val BLUETOOTH_OUTPUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST
    )

    /**
     * Volume moved (or might have): re-tilt Loudness, and re-fit the input
     * trim to the new headroom. Turning a wired route up to full takes the
     * headroom away, so the trim has to follow or the boosts start clipping.
     */
    private fun onVolumeMaybeChanged() {
        if (_loudnessEnabled.value) applyLoudnessNow()
        if (!_masterEnabled.value || dspEngine.dynamicsProcessing == null) return
        val before = lastVolumeHeadroomDb
        if (kotlin.math.abs(measureVolumeHeadroom() - before) >= 0.5f) refreshHeadroom()
    }

    /**
     * Recomputes the loudness correction and pushes it into the live PreEQ.
     *
     * Debounced because the ContentObserver fires on every volume-key repeat
     * (and on unrelated Settings.System writes) — without it, holding
     * volume-down would trigger a 15-band PreEQ rewrite plus a limiter
     * headroom update per step. The comparison against the previous curve
     * then discards the remaining no-op wakeups entirely.
     */
    private fun recomputeLoudness() {
        loudnessDebounceJob?.cancel()
        loudnessDebounceJob = serviceScope.launch {
            delay(120)
            onVolumeMaybeChanged()
        }
    }

    /**
     * Starts/stops the volume-tracking poll that backs the Loudness Contour.
     *
     * The ContentObserver on Settings.System is NOT a dependable volume signal
     * on modern Android — media volume is increasingly not written there, and
     * on ROMs where it isn't, the observer never fires. The correction then
     * freezes at whatever level it was last computed for: turn the volume down
     * and no bass compensation arrives; turn it back up and a large stale
     * boost stays applied. The feature looks broken and unpredictable, which
     * matches the reported behaviour.
     *
     * A slow poll is the honest fix. One getStreamVolume plus two
     * getStreamVolumeDb reads per second, and [applyLoudnessNow] already
     * discards any change under 0.1 dB before it touches a single band — so in
     * the steady state this costs a few cheap AudioManager calls a second and
     * nothing else. Runs whenever the engine is on: the input trim tracks the
     * volume too (see measureVolumeHeadroom), not just the Loudness Contour.
     */
    private fun updateVolumeTracking() {
        val shouldTrack = _masterEnabled.value
        if (!shouldTrack) {
            volumePollJob?.cancel()
            volumePollJob = null
            return
        }
        if (volumePollJob?.isActive == true) return
        volumePollJob = serviceScope.launch {
            while (isActive && _masterEnabled.value) {
                delay(1000)
                onVolumeMaybeChanged()
            }
        }
    }

    /** Immediate (undebounced) recompute — for toggles and slider commits. */
    private fun applyLoudnessNow() {
        val enabled = _loudnessEnabled.value
        val phon = if (enabled) computeCurrentPhon() else _loudnessReferencePhon.value
        _loudnessCurrentPhon.value = phon
        val next = if (enabled) {
            LoudnessContour.compensationDb(
                referencePhon = _loudnessReferencePhon.value,
                currentPhon = phon,
                amount = _loudnessAmount.value,
                driverExtension = loudnessDriverExtension()
            )
        } else FloatArray(EqBands.count)

        // Sub-0.1dB moves are inaudible and not worth a full band rewrite —
        // this is what turns the ContentObserver's firehose of unrelated
        // Settings.System changes into near-zero work.
        val changed = next.indices.any { kotlin.math.abs(next[it] - loudnessCompensation[it]) > 0.1f }
        if (!changed) return
        loudnessCompensation = next

        if (!_masterEnabled.value) return
        if (dspEngine.dynamicsProcessing == null) {
            // Feature was just switched on while the engine was fully bypassed
            // (nothing else active) — attachSession now sees it as an active
            // feature and will build the topology.
            attachGlobalSession()
            return
        }
        applyAllBands(manualBandGains.copyOf())
        refreshHeadroom()
    }

    /**
     * Re-applies the limiter's gain-budget headroom from every current flow
     * value. Single entry point so a new boosting feature only has to be
     * added to DspEngine.calculateHeadroomOffset and here, rather than to
     * each of the half-dozen live-update call sites that all need the same
     * full picture.
     */
    private fun refreshHeadroom() {
        dspEngine.updateHeadroom(
            hiResEnabled = _hiResUpscalerEnabled.value,
            dbfbMode = _dbfbMode.value,
            analogBassEnabled = _analogBassEnabled.value,
            tubeWarmthEnabled = _tubeWarmthEnabled.value,
            tubeWarmthIntensity = _tubeWarmthIntensity.value,
            mobileBassEnabled = _mobileBassEnabled.value,
            mobileBassIntensity = _mobileBassIntensity.value,
            surroundMode = _surroundMode.value,
            harmonicExciterEnabled = _harmonicExciterEnabled.value,
            harmonicExciterIntensity = _harmonicExciterIntensity.value,
            bassExtension = featureBassExtension(),
            trebleExtension = featureTrebleExtension(),
            mobileBassExtension = mobileBassExtension(),
            preEqBassPeakDb = preEqBassPeakDb(),
            preEqTreblePeakDb = preEqTreblePeakDb(),
            preEqLeftDb = preEqCurve(0),
            preEqRightDb = preEqCurve(1),
            volumeHeadroomDb = measureVolumeHeadroom(),
            preciseGainStaging = _preciseGainStaging.value,
            keepFullLoudness = _keepFullLoudness.value
        )
        publishGainStagingReadout()
    }

    /** Mirror the engine's live gain-staging numbers into the UI flows. */
    private fun publishGainStagingReadout() {
        _gainBudgetDb.value = dspEngine.gainBudgetDb
        _autoTrimDb.value = dspEngine.autoTrimReadoutDb
        scheduleResponseRefresh()
    }

    /**
     * Toggle between the corrected gain-staging model and the pre-v1.6 one.
     * Needs a full rebuild rather than a headroom refresh: the two models
     * differ in the INPUT gain as well as the limiter threshold, and the
     * input stage is written during attach.
     */
    fun setPreciseGainStaging(enabled: Boolean) {
        _preciseGainStaging.value = enabled
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    /**
     * The trim is applied through the live input gain, so a headroom refresh
     * is enough: no topology rebuild.
     */
    fun setKeepFullLoudness(enabled: Boolean) {
        _keepFullLoudness.value = enabled
        if (_masterEnabled.value) refreshHeadroom()
        saveSession()
    }

    /**
     * Records which preset is "selected" (built-in or custom) so the
     * highlighted chip and Overwrite target survive a relaunch. Pure UI
     * bookkeeping — never touches the DSP chain, the band gains that preset
     * produced are already live and already persisted independently of this.
     */
    fun setSelectedPresetName(name: String?) {
        _selectedPresetName.value = name ?: ""
        saveSession()
    }

    fun setLoudnessEnabled(enabled: Boolean) {
        _loudnessEnabled.value = enabled
        if (!enabled) {
            // Zero the curve and re-flatten the PreEQ before anything else, so
            // turning the feature off can never leave a stale tilt behind.
            loudnessCompensation = FloatArray(EqBands.count)
            if (_masterEnabled.value) {
                applyAllBands(manualBandGains.copyOf())
                // May have been the only active feature — re-evaluate so the
                // engine can drop to true bypass.
                attachGlobalSession()
            }
        } else if (_masterEnabled.value) {
            applyLoudnessNow()
        }
        updateVolumeTracking()
        saveSession()
    }

    fun setLoudnessAmount(value: Float) {
        _loudnessAmount.value = value.coerceIn(0f, 1f)
        if (_loudnessEnabled.value && _masterEnabled.value) applyLoudnessNow()
        saveSession()
    }

    fun setLoudnessReferencePhon(value: Float) {
        _loudnessReferencePhon.value =
            value.coerceIn(LoudnessContour.MIN_PHON, LoudnessContour.MAX_PHON)
        if (_loudnessEnabled.value && _masterEnabled.value) applyLoudnessNow()
        saveSession()
    }

    private fun registerAudioDeviceCallback() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Run callbacks on a dedicated background thread — computeOutputDeviceKey()
        // re-initializes filter engines and queries AudioManager.getDevices(), both of
        // which should not block the main looper.
        val ht = HandlerThread("JadOO-AudioDevice").also { it.start() }
        audioDeviceHandlerThread = ht
        audioDeviceHandler = Handler(ht.looper)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                handleOutputRouteChange()
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                handleOutputRouteChange()
            }
        }
        audioDeviceCallback = callback
        am.registerAudioDeviceCallback(callback, audioDeviceHandler)
    }

    /**
     * Watches the set of live playback streams, and re-attaches the DSP when
     * it changes.
     *
     * This is what fixes "lossless sounds wrong until I toggle the app off and
     * on again, every single track". Apple Music and other lossless sources
     * switch output sample rate per track (44.1 / 48 / 96 / 192 kHz). Each
     * switch makes AudioFlinger tear down and rebuild the output mix thread.
     * Our DynamicsProcessing is attached to GLOBAL_AUDIO_SESSION_ID, so it is
     * left bound to the mix that no longer exists — processing silently stops
     * or half-applies, which is the "odd" sound. attachSession() already knows
     * this (see its forceReattach note); what was missing was anything that
     * NOTICED it happening mid-album.
     *
     * None of the three existing triggers fire on a track change inside one
     * app:
     *   - ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION: Apple Music never
     *     broadcasts them at all.
     *   - OnActiveSessionsChangedListener: the app keeps ONE MediaSession
     *     across its whole queue, so the active-session list is unchanged.
     *   - AudioDeviceCallback: the route did not change, only the format.
     *
     * A playback-configuration change does fire, because the old AudioTrack is
     * destroyed and a new one created for the new format.
     *
     * Two guards keep this from thrashing. The fingerprint ignores callbacks
     * that do not actually change the playback set (gapless playback at the
     * same rate never tears the track down, and correctly gets no re-attach).
     * The rate limit stops a burst of callbacks around one transition from
     * rebuilding the topology several times, which would be audible.
     *
     * AudioPlaybackConfiguration does not expose the stream's sample rate on
     * any public API level, so it serves as the TRIGGER only — the rate itself
     * still comes from handleOutputRouteChange()'s existing resolution, which
     * is as accurate as the platform's own reporting (see updateFilterSampleRate).
     */
    private fun registerAudioPlaybackCallback() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                handlePlaybackConfigChanged(configs)
            }
        }
        audioPlaybackCallback = callback
        try {
            // Same background handler as the device callback: the work this
            // schedules queries AudioManager.getDevices() and re-initialises
            // the filter engines, neither of which belongs on the main looper.
            am.registerAudioPlaybackCallback(callback, audioDeviceHandler)
        } catch (e: Exception) {
            Log.w(TAG, "Playback callback unavailable on this ROM: ${e.message}")
            audioPlaybackCallback = null
        }
    }

    /**
     * Collapses the live playback set into a string that changes only when the
     * set itself meaningfully changes. Restricted to media usages so that a
     * notification chime or a navigation prompt starting does not count as a
     * track change.
     *
     * Only public AudioPlaybackConfiguration surface is used here:
     * getAudioAttributes() is public, while the client uid/session accessors
     * that would let us attribute a stream to an app are @SystemApi and not
     * callable from a normal app.
     */
    private fun playbackFingerprint(configs: List<AudioPlaybackConfiguration>): String =
        configs.asSequence()
            .map { it.audioAttributes }
            .filter {
                it.usage == AudioAttributes.USAGE_MEDIA ||
                    it.usage == AudioAttributes.USAGE_UNKNOWN
            }
            .map { "${it.usage}:${it.contentType}:${it.flags}" }
            .sorted()
            .joinToString("|")

    private fun handlePlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
        val fingerprint = try {
            playbackFingerprint(configs)
        } catch (e: Exception) {
            Log.w(TAG, "Playback fingerprint failed: ${e.message}")
            return
        }
        if (fingerprint == lastPlaybackFingerprint) return
        val previous = lastPlaybackFingerprint
        lastPlaybackFingerprint = fingerprint
        // Nothing is playing — no mix to re-attach to. The next transition
        // back to a non-empty set is the one worth acting on.
        if (fingerprint.isEmpty()) return
        // First fingerprint after the service starts is not a track change;
        // restoreSession()/attachSession have already handled the initial attach.
        if (previous == null) return
        if (!_masterEnabled.value) return

        val now = System.currentTimeMillis()
        if (now - lastPlaybackReattachAt < PLAYBACK_REATTACH_MIN_INTERVAL_MS) return
        lastPlaybackReattachAt = now

        playbackReattachJob?.cancel()
        playbackReattachJob = serviceScope.launch {
            // Let the new output stream settle before we resolve its rate and
            // rebuild against it — re-attaching into a half-built mix thread
            // is how we would end up bound to a stale session all over again.
            delay(PLAYBACK_REATTACH_DEBOUNCE_MS)
            // Re-resolves the route AND re-reads the output sample rate, so a
            // 44.1 -> 96kHz track change also re-derives the parametric EQ
            // coefficients instead of leaving them on the old rate.
            audioDeviceHandler?.post { handleOutputRouteChange() }
            resolveAndAttachSession()
            Log.d(TAG, "Playback stream changed — re-attached DSP to the new output mix")
        }
    }

    /**
     * Called whenever the system's audio output routing changes (headphones
     * plugged/unplugged, Bluetooth connect/disconnect, etc). If the resolved
     * device key differs from the one currently in use, switches to that
     * device's saved DSP profile (or sensible defaults for a new device).
     */
    private fun handleOutputRouteChange() {
        try {
            val (newKey, newLabel) = computeOutputDeviceKey()
            _currentOutputDevice.value = newLabel
            if (newKey == currentDeviceKey) {
                recomputeLoudness()
                return
            }
            currentDeviceKey = newKey
            _currentDeviceKey.value = newKey
            announceDeviceLabel = newLabel
            serviceScope.launch(Dispatchers.IO) { sessionPreferences.setDeviceLabel(newKey, newLabel) }
            switchToProfile(resolveProfileKey(), "output device: $newLabel")
        } catch (e: Exception) {
            Log.e(TAG, "handleOutputRouteChange failed (OEM HAL issue?): ${e.message}", e)
        }
    }


    /**
     * Called whenever the active app or the per-app opt-in list changes: if
     * that means a different profile key now applies, switch to it. No-op in
     * the common case where the active app has no per-app profile and the
     * device profile was already loaded.
     */
    private fun syncProfileForActiveApp() {
        serviceScope.launch { syncProfileForActiveAppNow(rebuild = true) }
    }

    /**
     * Suspending form, so [resolveAndAttachSession] can WAIT for the profile
     * to be in place before it attaches.
     *
     * It used to fire-and-forget: the attach then ran against whatever profile
     * happened to still be loaded, and the correct one landed a few hundred ms
     * later via its own rebuild. That is the "sometimes I have to toggle the
     * app off and on again to make it sound normal" report — the DSP really was
     * configured from the previous app's profile, and toggling forced a
     * re-attach that happened to read the settled state.
     *
     * [rebuild] is false when the caller is going to attach itself right
     * afterwards, so the profile switch doesn't tear the chain down and
     * rebuild it only for the caller to do it again one line later.
     */
    private suspend fun syncProfileForActiveAppNow(rebuild: Boolean) {
        val target = resolveProfileKey()
        if (target == currentProfileKey) {
            _perAppProfileActive.value = target != currentDeviceKey
            return
        }
        switchToProfileNow(target, "app: ${_activePackageName.value ?: "unknown"}", rebuild)
    }

    /**
     * Persist the current settings under the OLD profile key, then load (or
     * fork) the profile for [newKey] and apply it live.
     *
     * Forking matters for per-app profiles: a brand-new one should start from
     * the device profile the user has already tuned, not from blank defaults
     * and not from the pre-per-device legacy keys that plain load() falls back
     * to (that fallback is right for a new output device, wrong here — see
     * SessionPreferences.hasProfile).
     *
     * Reuses rebuildDspTopology() — already proven to correctly re-attach the
     * DSP with every settings category (EQ gains, hiRes/dbfb/hdr/analogBass/
     * tubeWarmth topology, surround tilt, PEQ).
     */
    private fun switchToProfile(newKey: String, reason: String) {
        serviceScope.launch { switchToProfileNow(newKey, reason, rebuild = true) }
    }

    /**
     * Serialized by [profileSwitchMutex]. Two switches used to be able to
     * interleave — a route change and an app change arriving together each
     * launched their own coroutine, and the read-modify-write of "snapshot the
     * current settings, save them under the OLD key, load the NEW key, apply
     * it" is not atomic. The observed damage was one profile's settings being
     * written into another profile's key: switch A applied its state, switch B
     * (already in flight, holding a stale oldKey) then snapshotted A's
     * freshly-applied values and saved them over B's old profile. That is the
     * per-app profile corruption.
     *
     * Everything that reads or writes currentProfileKey now happens inside the
     * lock, and the state snapshot is taken inside it too, so a queued switch
     * always sees the settled result of the one before it.
     */
    private suspend fun switchToProfileNow(newKey: String, reason: String, rebuild: Boolean) {
        profileSwitchMutex.withLock {
            // Re-checked INSIDE the lock: while this call was queued, the
            // switch ahead of it may already have landed on the same key.
            if (newKey == currentProfileKey) return@withLock
            saveDebounceJob?.cancel()
            val oldKey = currentProfileKey
            val deviceKey = currentDeviceKey
            // Null only during the startup window before restoreSession() has
            // run — see sessionRestored. Writing here then would overwrite a
            // real profile with untouched defaults.
            val stateToSave = if (sessionRestored) buildSessionState() else null
            val announce = announceDeviceLabel
            announceDeviceLabel = null
            var existed = false
            val newState = withContext(Dispatchers.IO) {
                stateToSave?.let { sessionPreferences.save(it, oldKey) }
                existed = sessionPreferences.hasProfile(newKey)
                if (existed) {
                    sessionPreferences.load(newKey) ?: SessionState()
                } else {
                    // First time this profile is used — fork the device profile
                    // so the user starts from their existing tuning, then
                    // persist it immediately so the fork is a real profile from
                    // here on.
                    val forked = sessionPreferences.load(deviceKey) ?: SessionState()
                    sessionPreferences.save(forked, newKey)
                    forked
                }
            }
            withContext(Dispatchers.Main.immediate) {
                currentProfileKey = newKey
                _perAppProfileActive.value = newKey != deviceKey

                applyState(newState)
                if (rebuild && _masterEnabled.value) {
                    rebuildDspTopology()
                }
                Log.d(TAG, "Switched profile to $newKey ($reason, rebuild=$rebuild)")
                // A device the user has tuned before: say its settings are back.
                if (announce != null && existed) {
                    android.widget.Toast.makeText(
                        this@JadooDspService,
                        getString(com.jadoo.amp.R.string.dev_toast_loaded, announce
                            .removePrefix("Bluetooth: ").removePrefix("USB: ")),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    // ── Per-app profile controls ──────────────────────────────────────────

    /**
     * Opt [packageName] in or out of having its own profile. Turning it ON
     * forks the current device profile (see switchToProfile); turning it OFF
     * leaves the stored per-app values in place but stops consulting them, so
     * re-enabling later restores rather than resets.
     */
    fun setPerAppProfileEnabled(packageName: String, enabled: Boolean) {
        serviceScope.launch(Dispatchers.IO) {
            sessionPreferences.setPerAppProfileEnabled(packageName, enabled)
            // The collector registered in onCreate picks the change up and
            // calls syncProfileForActiveApp(), which does the actual switch.
        }
    }

    private fun restoreSession() {
        serviceScope.launch(Dispatchers.IO) {
            val state = sessionPreferences.load(currentProfileKey)
            // Restore on main thread so flows update correctly
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (state != null) {
                    applyState(state)

                    // applyState already sets _surroundMode.value and _masterEnabled is NOT
                    // set by applyState (it's set here). setMasterPower → resolveAndAttachSession
                    // → attach() reads all current flow values including _surroundMode, so the
                    // surround mode is already included in the topology — no need to call
                    // setSurroundMode again (that would race with the async attach coroutine).
                    if (state.masterEnabled) setMasterPower(true)
                }
                // Set even when there was nothing to restore (fresh install):
                // "no saved state" is still a settled starting point, and
                // leaving this false would permanently block profile switches
                // from persisting anything — see sessionRestored.
                sessionRestored = true
                pendingPowerCommand?.let { command ->
                    pendingPowerCommand = null
                    requestPower(command)
                }
            }
        }
    }

    /**
     * Apply every persisted setting from [state] to the in-memory flows and
     * engines, WITHOUT triggering any DSP rebuilds itself — callers
     * (restoreSession, switchToDeviceProfile) decide what to do afterwards.
     */
    private fun applyState(state: SessionState) {
        _preGainDb.value  = state.preGain
        _postGainDb.value = state.postGain
        _hiResUpscalerEnabled.value = state.hiResEnabled
        _dbfbMode.value = DbfbMode.entries
            .firstOrNull { it.name == state.dbfbMode } ?: DbfbMode.Off
        _hdrDynamicsEnabled.value = state.hdrEnabled
        _hdrMode.value = HdrMode.entries
            .firstOrNull { it.name == state.hdrMode } ?: HdrMode.Restoration
        _surroundMode.value = SurroundMode.entries
            .firstOrNull { it.name == state.surroundMode } ?: SurroundMode.Off
        for (i in state.bandGains.indices) manualBandGains[i] = state.bandGains[i]
        updateBandGains(manualBandGains.copyOf())
        val fine = decodeGains(state.fineBandGains, FineEqBands.count) ?: FloatArray(FineEqBands.count)
        fine.copyInto(fineBandGains)
        _fineBandGains.value = fineBandGains.copyOf()
        _advancedEq.value = state.advancedEq
        _fineEqStash.value = decodeGains(state.fineEqStash, FineEqBands.count)
        // Restore Analog Bass — Front Stage's own bass shaping conflicts with
        // it, so force off on restore if a stale/imported profile has both.
        val analogBassEnabledResolved = state.analogBassEnabled && _surroundMode.value != SurroundMode.Front
        _analogBassEnabled.value = analogBassEnabledResolved
        _analogBassDrive.value = state.analogBassDrive
        _analogBassWarmth.value = state.analogBassWarmth
        _analogBassDrift.value = state.analogBassDrift
        _analogBassPultecBoost.value = state.analogBassPultecBoost
        _analogBassPultecCut.value = state.analogBassPultecCut
        _analogBassPultecFreqIndex.value = state.analogBassPultecFreqIndex
        // Restore Tube Warmth
        _tubeWarmthEnabled.value = state.tubeWarmthEnabled
        _tubeWarmthIntensity.value = state.tubeWarmthIntensity
        // Restore Mobile Bass — speaker-only feature. Force off on any non-speaker
        // device regardless of what was saved, so it can never leak into a BT/wired/
        // USB profile via legacy-key fallback or an imported backup from a speaker session.
        _mobileBassEnabled.value = state.mobileBassEnabled && currentDeviceKey == "speaker"
        _mobileBassIntensity.value = state.mobileBassIntensity
        // Restore Harmonic Exciter
        _harmonicExciterEnabled.value = state.harmonicExciterEnabled
        _harmonicExciterIntensity.value = state.harmonicExciterIntensity
        // Restore Parametric EQ
        digitalFilterEngine.enabled = state.peqEnabled
        _digitalFilterEnabled.value = state.peqEnabled
        deserializePeqBands(state.peqBands)
        // SBC Enhancement — only meaningful on BT profiles
        _sbcModeEnabled.value = state.sbcModeEnabled && currentDeviceKey.startsWith("bt")
        _sbcStyle.value = SbcStyle.fromName(state.sbcStyle)
        // Restore device type + quality tier. The phone's own speaker takes
        // General or PhoneSpeaker only (the headphone/speaker categories
        // don't describe it), and PhoneSpeaker is only valid there. Mobile
        // Bass keeps its own CompactSpeaker extension either way.
        val restoredDeviceType = DeviceType.entries.firstOrNull { it.name == state.deviceType } ?: DeviceType.General
        _deviceType.value = restoredDeviceType.takeIf { it.allowedOn(currentDeviceKey == "speaker") } ?: DeviceType.General
        _deviceQualityTier.value = state.deviceQualityTier
        // Restore Loudness Contour. The compensation array is recomputed from
        // the restored reference/amount plus the CURRENT system volume rather
        // than persisted — a stored curve would be stale the moment the user
        // changed volume while the service was dead.
        _preciseGainStaging.value = state.preciseGainStaging
        _keepFullLoudness.value = state.keepFullLoudness
        _selectedPresetName.value = state.selectedPresetName
        _autoEqProfileName.value = state.autoEqProfileName
        _hearPrintEnabled.value = state.hearPrintEnabled
        _hearPrintStrength.value = state.hearPrintStrength.coerceIn(0f, 1f)
        _hearPrintProfile.value = HearPrint.decode(state.hearPrintProfile)
        _tasteLibrary.value = Taste.decodeLibrary(state.tasteProfile)
        // An audition belongs to the output it started on; never carry it over.
        tastePreviewGains = null
        recomputeHearPrint()
        // An AutoEQ preamp saved before Bluetooth stopped needing one (see
        // applyAutoEqProfile). Once per profile: this used to run on every
        // load, so a negative pre-gain the user set by hand on Bluetooth was
        // reset to 0 at every restart and route change.
        if (!state.btAutoEqPreampChecked && onBluetoothPlan() &&
            state.autoEqProfileName.isNotBlank() && _preGainDb.value < 0f) _preGainDb.value = 0f
        _graphicEqStash.value = decodeGains(state.graphicEqStash)
        _loudnessEnabled.value = state.loudnessEnabled
        _loudnessAmount.value = state.loudnessAmount.coerceIn(0f, 1f)
        _loudnessReferencePhon.value = state.loudnessReferencePhon
            .coerceIn(LoudnessContour.MIN_PHON, LoudnessContour.MAX_PHON)
        loudnessCompensation = if (state.loudnessEnabled) {
            val phon = computeCurrentPhon()
            _loudnessCurrentPhon.value = phon
            LoudnessContour.compensationDb(
                _loudnessReferencePhon.value, phon, _loudnessAmount.value,
                loudnessDriverExtension()
            )
        } else FloatArray(EqBands.count)
        // Job lifecycle only — no DSP work, so this does not violate the
        // "applyState triggers no rebuilds" contract above. A profile that
        // turns Loudness on or off has to start or stop the volume poll, or
        // the correction stops tracking after any profile switch.
        updateVolumeTracking()
    }

    /** Snapshot every current setting into a [SessionState] for persistence. */
    private fun buildSessionState(): SessionState = SessionState(
        masterEnabled = _masterEnabled.value,
        preGain       = _preGainDb.value,
        postGain      = _postGainDb.value,
        hiResEnabled  = _hiResUpscalerEnabled.value,
        dbfbMode      = _dbfbMode.value.name,
        hdrEnabled    = _hdrDynamicsEnabled.value,
        hdrMode       = _hdrMode.value.name,
        surroundMode  = _surroundMode.value.name,
        bandGains     = manualBandGains.copyOf(),
        analogBassEnabled       = _analogBassEnabled.value,
        analogBassDrive         = _analogBassDrive.value,
        analogBassWarmth        = _analogBassWarmth.value,
        analogBassDrift         = _analogBassDrift.value,
        analogBassPultecBoost   = _analogBassPultecBoost.value,
        analogBassPultecCut     = _analogBassPultecCut.value,
        analogBassPultecFreqIndex = _analogBassPultecFreqIndex.value,
        // Tube Warmth
        tubeWarmthEnabled   = _tubeWarmthEnabled.value,
        tubeWarmthIntensity = _tubeWarmthIntensity.value,
        // Mobile Bass
        mobileBassEnabled   = _mobileBassEnabled.value,
        mobileBassIntensity = _mobileBassIntensity.value,
        // Harmonic Exciter
        harmonicExciterEnabled   = _harmonicExciterEnabled.value,
        harmonicExciterIntensity = _harmonicExciterIntensity.value,
        // Parametric EQ
        peqEnabled = digitalFilterEngine.enabled,
        peqBands   = serializePeqBands(),
        // SBC Enhancement
        sbcModeEnabled = _sbcModeEnabled.value,
        sbcStyle = _sbcStyle.value.name,
        deviceType = _deviceType.value.name,
        deviceQualityTier = _deviceQualityTier.value,
        // Loudness Contour
        loudnessEnabled = _loudnessEnabled.value,
        loudnessAmount = _loudnessAmount.value,
        loudnessReferencePhon = _loudnessReferencePhon.value,
        preciseGainStaging = _preciseGainStaging.value,
        keepFullLoudness = _keepFullLoudness.value,
        selectedPresetName = _selectedPresetName.value,
        autoEqProfileName = _autoEqProfileName.value,
        hearPrintEnabled = _hearPrintEnabled.value,
        hearPrintStrength = _hearPrintStrength.value,
        hearPrintProfile = HearPrint.encode(_hearPrintProfile.value),
        tasteProfile = Taste.encodeLibrary(_tasteLibrary.value),
        btAutoEqPreampChecked = true,
        graphicEqStash = _graphicEqStash.value?.joinToString(",") ?: "",
        advancedEq = _advancedEq.value,
        fineBandGains = if (fineBandGains.all { it == 0f }) "" else fineBandGains.joinToString(","),
        fineEqStash = _fineEqStash.value?.joinToString(",") ?: ""
    )

    private fun decodeGains(s: String, count: Int = EqBands.count): FloatArray? =
        s.split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray().takeIf { it.size == count }
            ?.also { g -> for (i in g.indices) g[i] = g[i].coerceIn(-15f, 15f) }

    private fun saveSession() {
        saveDebounceJob?.cancel()
        saveDebounceJob = serviceScope.launch(Dispatchers.IO) {
            delay(800)
            // currentProfileKey, not currentDeviceKey: when a per-app profile
            // is active every edit must land in that profile, otherwise
            // tweaking settings while YouTube plays would silently overwrite
            // the shared device profile instead.
            sessionPreferences.save(buildSessionState(), currentProfileKey)
        }
    }

    /** Snapshot the active device profile's settings for export — see BackupCodec. */
    fun exportSessionState(): SessionState = buildSessionState()

    /**
     * Writes the live settings now instead of after the save debounce, so a
     * full backup taken right after an edit contains it.
     */
    suspend fun persistNow() {
        saveDebounceJob?.cancel()
        val state = withContext(Dispatchers.Main.immediate) { buildSessionState() }
        val key = currentProfileKey
        withContext(Dispatchers.IO) { sessionPreferences.save(state, key) }
    }

    /** Stops a pending save from writing old values over a restore in progress. */
    fun cancelPendingSave() {
        saveDebounceJob?.cancel()
    }

    /**
     * After a full restore rewrote every stored profile: load the active
     * profile from storage and apply it like an import.
     */
    fun reloadAfterRestore() {
        serviceScope.launch {
            val state = withContext(Dispatchers.IO) { sessionPreferences.load(currentProfileKey) }
                ?: return@launch
            withContext(Dispatchers.Main.immediate) { importSessionState(state) }
        }
    }

    /**
     * Apply an imported [SessionState] to the active device profile: updates
     * every in-memory flow/engine, rebuilds the live DSP topology if the
     * engine is running, and persists immediately (bypassing the normal
     * 800ms debounce so a backup is never lost to a quick app kill right
     * after import).
     */
    fun importSessionState(state: SessionState) {
        saveDebounceJob?.cancel()
        applyState(state)
        // Explicitly set master power to match the imported state — applyState does not
        // touch _masterEnabled, so without this the power toggle stays at its prior value.
        if (state.masterEnabled) {
            setMasterPower(true)
        } else {
            _masterEnabled.value = false
            detachSession()
            updateNotification()
        }
        serviceScope.launch(Dispatchers.IO) {
            sessionPreferences.save(buildSessionState(), currentProfileKey)
        }
    }

    // ── PEQ serialization helpers ────────────────────────────────────────
    // Format: "Type,freq,gain,q,enabled" per band, bands separated by "|".
    // PeqBandCodec keeps old 8-band profiles compatible with the 16-band bank.

    private fun serializePeqBands(): String =
        PeqBandCodec.encode(
            List(DigitalFilterEngine.MAX_BANDS) { digitalFilterEngine.getBand(it) }
        )

    private fun deserializePeqBands(serialized: String) {
        PeqBandCodec.decode(serialized).forEachIndexed { index, band ->
            digitalFilterEngine.setBand(index, band)
        }
    }

    private fun startForegroundService() {
        val channelId = "jadoo_dsp_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, getString(com.jadoo.amp.R.string.aud_notif_channel_name), NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
        startForeground(1, buildNotification(channelId, active = false))
    }

    fun updateNotification() {
        val channelId = "jadoo_dsp_channel"
        val isActive = _masterEnabled.value
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, buildNotification(channelId, isActive))
    }

    /** The playing app's name for the notification; "System audio" for shared system ids. */
    private fun notificationSourceName(): String {
        val pkg = _activePackageName.value
        if (isSystemAudioId(pkg)) return getString(com.jadoo.amp.R.string.aud_system_audio)
        return _activeAppLabel.value ?: pkg
            ?: getString(com.jadoo.amp.R.string.aud_notif_global_session)
    }

    private fun buildNotification(channelId: String, active: Boolean): Notification {
        val statusText = when {
            _audioSessionId.value != null && _masterEnabled.value && _dspBypassed.value ->
                getString(com.jadoo.amp.R.string.aud_notif_status_bypass, notificationSourceName())
            _audioSessionId.value != null && _masterEnabled.value ->
                getString(com.jadoo.amp.R.string.aud_notif_status_active, notificationSourceName())
            _masterEnabled.value -> getString(com.jadoo.amp.R.string.aud_notif_status_waiting)
            else -> getString(com.jadoo.amp.R.string.aud_notif_status_off)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("JadOO DSP")
            .setContentText(statusText)
            .setSubText(_currentOutputDevice.value.removePrefix("Bluetooth: ").removePrefix("USB: "))
            .addAction(
                0,
                getString(if (_masterEnabled.value) com.jadoo.amp.R.string.notif_turn_off else com.jadoo.amp.R.string.notif_turn_on),
                serviceAction(ACTION_TOGGLE_POWER, 1)
            )
            .apply {
                if (hasParametricPresets) addAction(0, getString(com.jadoo.amp.R.string.notif_next_preset),
                                                    serviceAction(ACTION_NEXT_PRESET, 2))
            }
            .setSmallIcon(com.jadoo.amp.R.drawable.ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            // Tapping the engine notification opens the app (MainActivity is
            // singleTask, so an existing instance is brought forward).
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, com.jadoo.amp.MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        registerMediaSessionListener()

        // Tasker's broadcast reaches the service only when it was not running
        // (see PowerBroadcastReceiver). Start-with-command path.
        intent?.takeIf { it.action == PowerCommand.ACTION_POWER }
            ?.let { PowerCommand.parse(it.getStringExtra(PowerCommand.EXTRA_STATE)) }
            ?.let { requestPower(it) }
        // Notification and home-screen widget buttons.
        when (intent?.action) {
            ACTION_TOGGLE_POWER -> requestPower(PowerCommand.TOGGLE)
            ACTION_NEXT_PRESET -> serviceScope.launch { stepParametricPreset(+1) }
            ACTION_LOAD_PRESET -> intent.getStringExtra(EXTRA_PRESET_NAME)?.let { name ->
                serviceScope.launch { loadParametricPresetByName(name) }
            }
        }

        // Sent by AudioEffectReceiver when a player broadcasts
        // ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION (the official mechanism
        // for "external audio effects" support) — gives us the package name for
        // the app that is opening/closing a playback session.
        //
        // IMPORTANT: We do NOT attach DynamicsProcessing to the per-app session ID
        // (even though it's provided here). DynamicsProcessing is always kept on
        // GLOBAL_AUDIO_SESSION_ID (0) which is the output mix. Attaching to a
        // per-app session causes two separate DynamicsProcessing effect chains to
        // coexist (one on 0, one on the app session), which doubles processing,
        // causes volume spikes on feature toggle, and glitches on many OEM ROMs.
        //
        // Android lets any app send these broadcasts (no permission exists that
        // players could hold), so check what one claims before acting on it:
        // it must name a real, installed app, and a repeat from the same app
        // inside EFFECT_SESSION_REPEAT_MS is ignored. Real players pass both.
        val sessionId = intent?.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1) ?: -1
        val claimedPkg = intent?.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
        if (sessionId > 0 && isGenuinePlayerPackage(claimedPkg)) {
            when (intent?.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    val pkg = claimedPkg
                    val now = android.os.SystemClock.elapsedRealtime()
                    val last = lastEffectSessionOpen
                    lastEffectSessionOpen = pkg to now
                    if (last != null && last.first == pkg && now - last.second < EFFECT_SESSION_REPEAT_MS) {
                        return START_STICKY
                    }
                    _activePackageName.value = pkg
                    _activeAppLabel.value = resolveAppLabel(pkg)
                    syncProfileForActiveApp()
                    // New player session = new audio stream on the global mix.
                    // Force re-attach to global session 0 so the DynamicsProcessing
                    // effect is fresh and bound to the current mix (not a stale one).
                    if (_masterEnabled.value) resolveAndAttachSession(pkg)
                }
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    val closingPkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
                    if (_activePackageName.value == closingPkg) {
                        _activePackageName.value = null
                        _activeAppLabel.value = null
                        syncProfileForActiveApp()
                        // Re-attach to global session so the effect is refreshed
                        // for whoever plays next.
                        if (_masterEnabled.value) resolveAndAttachSession(null)
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        return binder
    }

    override fun onDestroy() {
        endHearPrintTest()
        super.onDestroy()
        if (current === this) current = null
        peqApplyJob?.cancel()
        peqApplyJob = null
        unregisterMediaSessionListener()
        audioDeviceCallback?.let {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it)
        }
        audioDeviceCallback = null
        playbackReattachJob?.cancel()
        playbackReattachJob = null
        audioPlaybackCallback?.let {
            try {
                (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                    .unregisterAudioPlaybackCallback(it)
            } catch (e: Exception) {
                Log.w(TAG, "Playback callback unregister failed: ${e.message}")
            }
        }
        audioPlaybackCallback = null
        volumeObserver?.let {
            try { contentResolver.unregisterContentObserver(it) }
            catch (e: Exception) { Log.w(TAG, "Volume observer unregister failed: ${e.message}") }
        }
        volumeObserver = null
        audioDeviceHandlerThread?.quitSafely()
        audioDeviceHandlerThread = null
        audioDeviceHandler = null
        dspEngine.release()
        serviceScope.cancel()
    }

    private fun registerMediaSessionListener() {
        if (mediaSessionListenerRegistered) return
        val msm = mediaSessionManager ?: return

        try {
            msm.addOnActiveSessionsChangedListener(activeSessionsListener, null)
            mediaSessionListenerRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Media session listener unavailable; falling back to global session.", e)
            return
        }
        try {
            handleActiveSessionsChanged(msm.getActiveSessions(null))
        } catch (e: Exception) {
            Log.w(TAG, "getActiveSessions failed on this ROM; skipping initial session probe.", e)
        }
    }

    private fun unregisterMediaSessionListener() {
        if (!mediaSessionListenerRegistered) return
        val msm = mediaSessionManager ?: run {
            mediaSessionListenerRegistered = false
            return
        }
        msm.removeOnActiveSessionsChangedListener(activeSessionsListener)
        mediaSessionListenerRegistered = false
    }

    private fun handleActiveSessionsChanged(controllers: List<MediaController>) {
        val activeController = controllers.firstOrNull { controller ->
            controller.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()

        val pkg = activeController?.packageName
        _activePackageName.value = pkg
        _activeAppLabel.value = resolveAppLabel(pkg)
        // Playback moved to a different app — if either the old or the new one
        // has a per-app profile, swap profiles before touching the topology,
        // so the attach below is built from the right settings rather than
        // being immediately rebuilt with different ones.
        syncProfileForActiveApp()

        if (_masterEnabled.value && activeController != null) {
            resolveAndAttachSession(pkg)
        } else if (activeController == null) {
            _activePackageName.value = null
            _activeAppLabel.value = null
            syncProfileForActiveApp()
        }
    }

    /**
     * True if any user-facing DSP feature would actually change the audio.
     * When this is false (master on, but everything flat/off), the
     * DynamicsProcessing effect is released entirely for true bypass —
     * fixes "any effect enabled degrades quality no matter what" by ensuring
     * nothing is ever processed unless something is actually configured.
     */
    private fun hasActiveDspFeatures(): Boolean {
        if (_hiResUpscalerEnabled.value) return true
        if (_dbfbMode.value != DbfbMode.Off) return true
        if (_hdrDynamicsEnabled.value) return true
        if (_surroundMode.value != SurroundMode.Off) return true
        if (_analogBassEnabled.value) return true
        if (_tubeWarmthEnabled.value) return true
        if (_mobileBassEnabled.value) return true
        if (_harmonicExciterEnabled.value) return true
        // Loudness Contour only counts as active once it's actually producing
        // a non-zero tilt — enabled at full system volume is genuinely a
        // no-op (currentPhon == referencePhon), and claiming otherwise would
        // hold the DynamicsProcessing effect open for nothing.
        if (_loudnessEnabled.value && loudnessCompensation.any { it != 0f }) return true
        // SBC Enhancement writes a PreEQ pre-emphasis curve (up to +7dB at
        // 16kHz) via writeCombinedBand, which needs the DP attached —
        // enabled alone, it was otherwise inert. Gated on the
        // route for the same reason writeCombinedBand is — the curve is only
        // applied on Bluetooth, so off-BT it genuinely changes nothing.
        if (sbcConditioningActive()) return true
        // Device tuning — the DeviceType class curve is a PreEQ contributor
        // written by writeCombinedBand (see deviceCorrectionShape), so it
        // needs the DP attached for exactly the same reason SBC above does.
        // Missing here, selecting a device tuning with no other feature
        // enabled released the engine and the correction was never written —
        // audibly identical to not selecting one at all.
        if ((0 until EqBands.count).any { deviceCorrectionShape(it) != 0f }) return true
        if (hearPrintActive() || tasteActive()) return true
        if (digitalFilterEngine.hasActiveBand()) return true
        if (_preGainDb.value != 0f) return true
        if (_postGainDb.value != 0f) return true
        if ((if (_advancedEq.value) fineBandGains else manualBandGains).any { it != 0f }) return true
        return false
    }

    private fun resolveAndAttachSession(packageName: String? = _activePackageName.value, onComplete: () -> Unit = {}) {
        serviceScope.launch {
            // Effects are always attached to the GLOBAL output mix session so
            // the DSP processes whatever is currently playing, regardless of
            // which app owns it. dumpsys is only used to look up a friendly
            // package/app name for the notification and dashboard.
            val sessionInfo = sessionController.getActiveAudioSessionId()
            val resolvedPackageName = sessionInfo?.packageName ?: packageName
            if (sessionInfo?.packageName != null) {
                _activePackageName.value = sessionInfo.packageName
                _activeAppLabel.value = resolveAppLabel(sessionInfo.packageName)
                // AWAITED, and with rebuild=false: the attachSession call below
                // is the rebuild. Previously this was fire-and-forget, so the
                // attach ran against the outgoing app's profile and the correct
                // one only arrived later on its own rebuild.
                syncProfileForActiveAppNow(rebuild = false)
            }
            // Force re-attach: when a new media session is active, the global mix
            // session under the hood has changed even though sessionId stays 0.
            // Without forceReattach, the stale DynamicsProcessing instance stays
            // bound to the old (dead) mix and silently stops processing audio.
            attachSession(GLOBAL_AUDIO_SESSION_ID, resolvedPackageName, forceReattach = true)
            onComplete()
        }
    }
    
    private fun attachGlobalSession(packageName: String? = _activePackageName.value) {
        attachSession(_audioSessionId.value ?: GLOBAL_AUDIO_SESSION_ID, packageName)
    }

    private fun attachSession(sessionId: Int, packageName: String? = _activePackageName.value, forceReattach: Boolean = false) {
        if (hearPrintTestActive || !hasActiveDspFeatures()) {
            // Nothing to process — stay (or become) fully bypassed.
            if (dspEngine.dynamicsProcessing != null) {
                dspEngine.release()
            }
            _audioSessionId.value = sessionId
            _activePackageName.value = packageName
            _dspBypassed.value = true
            updateNotification()
            return
        }
        _dspBypassed.value = false
        // forceReattach: used when the media session changed (new app/track) — even
        // though the session ID is still 0 (global mix), the underlying AudioFlinger
        // mix session has been replaced and the existing DynamicsProcessing effect is
        // now stale/detached. Without forcing a re-attach here, the engine stays
        // bound to the dead old session and silently stops processing audio.
        if (forceReattach || dspEngine.dynamicsProcessing == null || _audioSessionId.value != sessionId) {
            val attached = attachWithBestLayout(sessionId)
            if (attached) {
                _audioSessionId.value = sessionId
                _activePackageName.value = packageName
                updateNotification()
                publishGainStagingReadout()
                applyDigitalFilterToPreEq()
            } else {
                // attach() failed for the NEW session (e.g. a malformed band
                // config from a feature combination, or a device band-count
                // limit) — any DynamicsProcessing instance that survived is
                // still bound to the OLD session, not this one, so the new
                // track/app would otherwise play with NO DSP at all while
                // the UI still shows every feature as on. Fall back to a
                // plain transparent passthrough on the new session so
                // processing keeps working (even if every custom feature is
                // briefly inert) instead of going silent until the user
                // happens to toggle something.
                Log.e(TAG, "attach() failed for session=$sessionId — falling back to a transparent passthrough")
                dspEngine.release()
                if (dspEngine.attach(sessionId = sessionId, initialGains = combinedInitialGains())) {
                    _audioSessionId.value = sessionId
                    _activePackageName.value = packageName
                    updateNotification()
                    // The fallback attach writes ONLY the raw manual EQ gains.
                    // Everything else that lives in the PreEQ sum — parametric
                    // EQ, HDR's air shelf, Tube Warmth's tonal shape, SBC
                    // pre-emphasis, Loudness Contour, Surround's tilt — is
                    // applied by applyAllBands, which was never called here.
                    // Without it the fallback silently dropped most of the
                    // signal chain until some unrelated setting changed.
                    applyDigitalFilterToPreEq()
                    applyAllBands(manualBandGains.copyOf())
                } else {
                    _dspBypassed.value = true
                }
            }
        }
    }

    /**
     * Attaches with the PreEQ layout the Graphic EQ mode asks for. If this
     * phone refuses the 27-band layout (Advanced EQ) and the 15-band one then
     * works, Advanced mode is marked unavailable and its curve plays folded
     * onto 15 bands. If both fail the cause was something else, so the flag
     * is left alone.
     */
    private fun attachWithBestLayout(sessionId: Int): Boolean {
        attachedStackScale = stackScale()
        val fine = wantFineLayout()
        if (attachEngine(sessionId, fine)) return true
        if (!fine) return false
        val coarseWorks = attachEngine(sessionId, fine = false)
        if (coarseWorks) {
            Log.e(TAG, "27-band PreEQ refused by this phone; Advanced EQ folds onto the 15-band layout")
            _advancedEqUnavailable.value = true
        }
        return coarseWorks
    }

    private fun attachEngine(sessionId: Int, fine: Boolean): Boolean {
        return dspEngine.attach(
            sessionId = sessionId,
            initialGains = combinedInitialGains(fine),
            initialPreGainDb = _preGainDb.value,
            initialPostGainDb = _postGainDb.value,
            hiResEnabled = _hiResUpscalerEnabled.value,
            dbfbMode = _dbfbMode.value,
            surroundMode = _surroundMode.value,
            hdrDynamicsEnabled = _hdrDynamicsEnabled.value,
            hdrMode = _hdrMode.value,
            analogBassEnabled = _analogBassEnabled.value,
            analogBassDrive = _analogBassDrive.value,
            analogBassWarmth = _analogBassWarmth.value,
            analogBassDrift = _analogBassDrift.value,
            analogBassPultecBoost = _analogBassPultecBoost.value,
            analogBassPultecCut = _analogBassPultecCut.value,
            analogBassPultecFreqIndex = _analogBassPultecFreqIndex.value,
            tubeWarmthEnabled = _tubeWarmthEnabled.value,
            tubeWarmthIntensity = _tubeWarmthIntensity.value,
            mobileBassEnabled = _mobileBassEnabled.value,
            mobileBassIntensity = _mobileBassIntensity.value,
            harmonicExciterEnabled = _harmonicExciterEnabled.value,
            harmonicExciterIntensity = _harmonicExciterIntensity.value,
            bassExtension = featureBassExtension(),
            trebleExtension = featureTrebleExtension(),
            mobileBassExtension = mobileBassExtension(),
            preEqBassPeakDb = preEqBassPeakDb(),
            preEqTreblePeakDb = preEqTreblePeakDb(),
            preEqLeftDb = preEqCurve(0),
            preEqRightDb = preEqCurve(1),
            volumeHeadroomDb = measureVolumeHeadroom(),
            bluetoothRoute = currentOutputDeviceApiType in BLUETOOTH_OUTPUT_TYPES,
            preciseGainStaging = _preciseGainStaging.value,
            keepFullLoudness = _keepFullLoudness.value,
            hdrRestorationThreshold = remoteTuning.hdrRestorationThreshold,
            hdrRestorationKnee = remoteTuning.hdrRestorationKnee,
            hdrRestorationExpanderRatio = remoteTuning.hdrRestorationExpanderRatio,
            sbcConditioningEnabled = sbcDynamicsActive(),
            sbcCrestCutoffHz = SbcEngine.crestBandCutoffHz(digitalFilterEngine.sampleRateHz),
            preEqCutoffsHz = preEqLayoutHz(fine)
        )
    }

    private fun detachSession() {
        dspEngine.release()
        scheduleResponseRefresh()
        _audioSessionId.value = null
        _dspBypassed.value = true
    }

    /**
     * Called when the user opens JadOO via a music player's "External EQ" /
     * "Audio effects" picker (ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL). The
     * player hands us the exact session ID for its own playback — attach to
     * it directly (skipping dumpsys/global-session resolution). The master
     * switch is the user's: if they turned JadOO off, opening it from a
     * player keeps it off and only shows the app.
     */
    fun attachExternalSession(sessionId: Int, packageName: String?) {
        if (!_masterEnabled.value) return
        if (packageName != null) {
            _activePackageName.value = packageName
            _activeAppLabel.value = resolveAppLabel(packageName)
        }
        // Always attach to global session 0 — never to a per-app session.
        resolveAndAttachSession(packageName)
        updateNotification()
        saveSession()
    }

    // -- HearPrint control --------------------------------------------------

    private fun applyHearPrintChange(save: Boolean = true) {
        recomputeHearPrint()
        if (_masterEnabled.value) {
            attachGlobalSession()
            applyAllBands(manualBandGains.copyOf())
        }
        scheduleResponseRefresh()
        if (save) saveSession()
    }

    fun setHearPrintEnabled(enabled: Boolean) {
        _hearPrintEnabled.value = enabled && _hearPrintProfile.value?.complete == true
        applyHearPrintChange()
    }

    fun setHearPrintStrength(value: Float) {
        _hearPrintStrength.value = value.coerceIn(0f, 1f)
        applyHearPrintChange()
    }

    /** Saves a finished test for this output and switches HearPrint on. */
    fun saveHearPrintProfile(profile: HearPrint.Profile) {
        _hearPrintProfile.value = profile
        _hearPrintEnabled.value = profile.complete
        applyHearPrintChange()
    }

    fun deleteHearPrintProfile() {
        _hearPrintProfile.value = null
        _hearPrintEnabled.value = false
        applyHearPrintChange()
    }

    /**
     * Auditions [gains] (a taste A/B side) live, or ends the audition with
     * null. The PreEQ crossfades over one FFT hop, so switching is click-free.
     * Not saved: leaving mid-way leaves the saved taste as it was.
     */
    fun setTastePreview(gains: FloatArray?) {
        tastePreviewGains = gains?.copyOf()
        applyHearPrintChange(save = false)
    }

    /**
     * Saves a finished taste for this output as [name], over entry [replace]
     * (a retake) or as a new one, and makes it the one that plays.
     */
    fun saveTaste(profile: Taste.Profile, name: String, replace: Int?) {
        tastePreviewGains = null
        _tasteLibrary.value = _tasteLibrary.value.save(profile, name.trim().take(Taste.MAX_NAME), replace)
        if (_hearPrintProfile.value?.complete == true) _hearPrintEnabled.value = true
        applyHearPrintChange()
    }

    /** Plays taste [index]; -1 = hearing only. */
    fun selectTaste(index: Int) {
        _tasteLibrary.value = _tasteLibrary.value.select(index)
        applyHearPrintChange()
    }

    fun renameTaste(index: Int, name: String) {
        _tasteLibrary.value = _tasteLibrary.value.rename(index, name)
        saveSession()
    }

    fun deleteTaste(index: Int) {
        _tasteLibrary.value = _tasteLibrary.value.delete(index)
        applyHearPrintChange()
    }

    /** True when something is playing, for the taste step's "play a song" hint. */
    fun isMusicPlaying(): Boolean =
        (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).isMusicActive

    /**
     * Test start: release the DP so the tones reach the ear exactly as
     * generated (no EQ, no trim, no limiter), and take transient exclusive
     * audio focus so the music app pauses. Nothing is persisted, so a crash
     * mid-test leaves nothing behind; [endHearPrintTest] re-attaches.
     */
    fun beginHearPrintTest() {
        hearPrintTestActive = true
        detachSession()
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .build()
        hearPrintFocusRequest = req
        try { am.requestAudioFocus(req) } catch (e: Exception) { Log.w(TAG, "HearPrint focus: ${e.message}") }
        Log.i(TAG, "HearPrint test started: DSP bypassed")
    }

    fun endHearPrintTest() {
        if (!hearPrintTestActive) return
        hearPrintTestActive = false
        hearPrintFocusRequest?.let {
            try { (getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) } catch (_: Exception) {}
        }
        hearPrintFocusRequest = null
        if (_masterEnabled.value) resolveAndAttachSession()
        Log.i(TAG, "HearPrint test ended: DSP restored")
    }

    fun setMasterPower(enabled: Boolean) {
        _masterEnabled.value = enabled
        if (enabled) {
            // Re-derive the loudness curve from the CURRENT system volume
            // before attaching: the user may have changed volume while the
            // engine was off, and the stored curve would be stale. Done first
            // so hasActiveDspFeatures() and the attach both see the real one.
            if (_loudnessEnabled.value) {
                val phon = computeCurrentPhon()
                _loudnessCurrentPhon.value = phon
                loudnessCompensation = LoudnessContour.compensationDb(
                    _loudnessReferencePhon.value, phon, _loudnessAmount.value,
                    loudnessDriverExtension()
                )
            }
            resolveAndAttachSession()
        } else {
            updateBandGains(manualBandGains.copyOf())
            detachSession()
        }
        updateVolumeTracking()
        updateNotification()
        saveSession()
        // Tasker can run a task on this ("Intent Received" event). Nothing else listens.
        sendBroadcast(
            Intent(PowerCommand.ACTION_POWER_CHANGED)
                .putExtra(PowerCommand.EXTRA_ENABLED, enabled)
        )
    }

    /**
     * Power from outside the Dashboard: the Quick Settings tile and Tasker.
     * Before the saved session is restored the command is held and applied
     * right after the restore, so the restore can't undo it.
     */
    fun requestPower(command: PowerCommand) {
        if (!sessionRestored) {
            pendingPowerCommand = command
            return
        }
        setMasterPower(command.resolve(_masterEnabled.value))
    }

    /**
     * The Graphic EQ switch. Off keeps the curve in [graphicEqStash] (saved
     * with the profile) and flattens the bands; on puts it back. The stash
     * used to live only in the dashboard's memory, so turning the EQ back on
     * after a restart gave a flat curve.
     */
    fun setGraphicEqEnabled(enabled: Boolean) {
        // Both curves go in and out of the stash together, so switching
        // Standard/Advanced while off can't bring a stale curve back.
        if (enabled) {
            val stash = _graphicEqStash.value ?: return
            _graphicEqStash.value = null
            _fineEqStash.value?.let { writeFineGains(it, apply = false) }
            _fineEqStash.value = null
            writeGraphicGains(stash)
        } else {
            if (_graphicEqStash.value != null) return
            _graphicEqStash.value = manualBandGains.copyOf()
            _fineEqStash.value = fineBandGains.copyOf()
            writeFineGains(FloatArray(FineEqBands.count), apply = false)
            writeGraphicGains(FloatArray(EqBands.count))
        }
    }

    /**
     * Standard (15) or Advanced (27) Graphic EQ; only one plays. The PreEQ
     * layout changes, so this rebuilds. Each mode keeps its own curve; an
     * empty Advanced curve starts from the Standard one, interpolated.
     */
    fun setAdvancedEq(enabled: Boolean) {
        if (_advancedEq.value == enabled) return
        if (enabled && fineBandGains.all { it == 0f } && _fineEqStash.value == null) {
            val seed = _graphicEqStash.value ?: manualBandGains
            val fine = PreEqResample.interpolateToFine(seed)
            if (_graphicEqStash.value != null) _fineEqStash.value = fine
            else writeFineGains(fine, apply = false)
        }
        _advancedEq.value = enabled
        if (_masterEnabled.value) {
            if (dspEngine.dynamicsProcessing == null) attachGlobalSession() else rebuildDspTopology()
        }
        saveSession()
    }

    fun setFineBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0 until FineEqBands.count) return
        _fineEqStash.value = null
        unstashStandardCurve()
        val clamped = gainDb.coerceIn(-15f, 15f)
        fineBandGains[bandIndex] = clamped
        _fineBandGains.value = fineBandGains.copyOf()
        if (_masterEnabled.value && _advancedEq.value) {
            val wasAttached = dspEngine.dynamicsProcessing != null
            attachGlobalSession()
            if (wasAttached) applySingleFineBand(bandIndex)
            refreshHeadroom()
        }
        saveSession()
    }

    /** A whole Advanced curve (preset, reset, undo). 15-band input is interpolated. */
    fun applyFinePreset(gains: FloatArray) {
        _fineEqStash.value = null
        unstashStandardCurve()
        val fine = if (gains.size == EqBands.count) PreEqResample.interpolateToFine(gains) else gains
        writeFineGains(fine, apply = true)
        saveSession()
    }

    // Editing one curve turns the Graphic EQ back on; the other mode's curve
    // comes back out of its stash silently instead of being dropped.
    private fun unstashFineCurve() {
        _fineEqStash.value?.let { writeFineGains(it, apply = false) }
        _fineEqStash.value = null
    }

    private fun unstashStandardCurve() {
        val stash = _graphicEqStash.value ?: return
        _graphicEqStash.value = null
        for (i in 0 until EqBands.count) manualBandGains[i] = stash.getOrElse(i) { 0f }
        updateBandGains(manualBandGains.copyOf())
    }

    private fun writeFineGains(gains: FloatArray, apply: Boolean) {
        for (i in 0 until FineEqBands.count) {
            fineBandGains[i] = gains.getOrNull(i)?.coerceIn(-15f, 15f) ?: 0f
        }
        _fineBandGains.value = fineBandGains.copyOf()
        if (apply && _masterEnabled.value && _advancedEq.value) {
            attachGlobalSession()
            applyAllBands(manualBandGains.copyOf())
            refreshHeadroom()
        }
    }

    fun setManualBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0 until EqBands.count) return
        _graphicEqStash.value = null
        unstashFineCurve()

        val clamped = gainDb.coerceIn(-15f, 15f)
        manualBandGains[bandIndex] = clamped
        updateBandGains(manualBandGains.copyOf())  // show raw gains without hi-res

        if (_masterEnabled.value) {
            val wasAttached = dspEngine.dynamicsProcessing != null
            attachGlobalSession()
            // If the DSP was already attached, take the fast single-band path.
            // If it was in bypass (wasAttached == false), attachGlobalSession() just
            // called attachSession() which already invoked applyDigitalFilterToPreEq()
            // → applyAllBands() on success — all 15 combined bands are already written,
            // so no extra call is needed here.
            if (wasAttached) {
                applySingleBand(bandIndex, clamped)
            }
            // Graphic EQ boosts are credited in the gain budget (see
            // preEqBassPeakDb/preEqTreblePeakDb) — without this the limiter
            // threshold and the Settings readout both stayed stale at
            // whatever they were before this band moved.
            refreshHeadroom()
        }
        saveSession()
    }

    fun updateBandGains(gains: FloatArray) {
        _bandGains.value = FloatArray(EqBands.count) { index ->
            gains.getOrNull(index)?.coerceIn(-15f, 15f) ?: 0f
        }
    }

    fun applyPreset(gains: FloatArray) {
        _graphicEqStash.value = null
        unstashFineCurve()
        writeGraphicGains(gains)
    }

    private fun writeGraphicGains(gains: FloatArray) {
        for (index in 0 until EqBands.count) {
            manualBandGains[index] = gains.getOrNull(index)?.coerceIn(-15f, 15f) ?: 0f
        }
        updateBandGains(manualBandGains.copyOf())
        if (_masterEnabled.value) {
            attachGlobalSession()
            applyAllBands(manualBandGains)
            refreshHeadroom()
        }
        saveSession()
    }

    fun setPreGain(gainDb: Float) {
        _preGainDb.value = gainDb.coerceIn(-12f, 12f)
        if (_masterEnabled.value) {
            attachGlobalSession()
            dspEngine.setPreGain(_preGainDb.value)
            scheduleResponseRefresh()
        }
        saveSession()
    }

    fun setPostGain(gainDb: Float) {
        _postGainDb.value = gainDb.coerceIn(-12f, 12f)
        if (_masterEnabled.value) {
            attachGlobalSession()
            dspEngine.setPostGain(_postGainDb.value)
            scheduleResponseRefresh()
        }
        saveSession()
    }

    fun setHiResUpscalerEnabled(enabled: Boolean) {
        _hiResUpscalerEnabled.value = enabled
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setDbfbMode(mode: DbfbMode) {
        _dbfbMode.value = mode
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setHdrDynamicsEnabled(enabled: Boolean) {
        val wasEnabled = _hdrDynamicsEnabled.value
        _hdrDynamicsEnabled.value = enabled
        if (_masterEnabled.value) {
            rebuildDspTopology()
            if (enabled && !wasEnabled) {
                // On a fresh attach, the new broadband HDR expander's envelope
                // detector starts cold and can make the air bands read as thin/
                // tinny for the first moment. Re-asserting the same PreEQ gains
                // shortly after gives it time to settle — mirroring the manual
                // "disable then re-enable" workaround that already fixes this.
                val token = ++hdrSettleToken
                val gainsSnapshot = manualBandGains.copyOf()
                serviceScope.launch {
                    kotlinx.coroutines.delay(200)
                    if (_hdrDynamicsEnabled.value && token == hdrSettleToken) applyAllBands(gainsSnapshot)
                }
            }
        }
        saveSession()
    }

    fun setHdrMode(mode: HdrMode) {
        _hdrMode.value = mode
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setSurroundMode(mode: SurroundMode) {
        val oldMode = _surroundMode.value
        _surroundMode.value = mode
        // Front Stage's own bass shaping conflicts with Analog Bass; enforced
        // here (not just in the UI callback) so every entry point that can
        // set surround mode — restore, device-profile switch, backup import —
        // converges on the same rule.
        if (mode == SurroundMode.Front && _analogBassEnabled.value) {
            _analogBassEnabled.value = false
        }
        if (oldMode != SurroundMode.Off && mode == SurroundMode.Off) {
            applySurroundShaping()
            // Re-evaluate: if surround was the only active feature, this
            // releases the engine entirely for true bypass.
            if (_masterEnabled.value) attachGlobalSession()
        } else if (mode != SurroundMode.Off) {
            val sessionId = _audioSessionId.value
            if (sessionId != null) {
                // Ensures the engine is attached (it may currently be
                // bypassed if surround is the first feature being enabled).
                if (_masterEnabled.value) attachGlobalSession()
                applySurroundShaping()
            } else if (_masterEnabled.value) {
                resolveAndAttachSession()
            }
        }
        // Surround mode's own bass/treble "smile" was never reflected in the
        // limiter's gain budget — keep it in sync live so e.g. Ultra Wide
        // stacked with Mobile Bass/DBFB/Analog Bass doesn't push past what
        // the limiter was set up to expect (see calculateHeadroomOffset).
        if (_masterEnabled.value) {
            refreshBluetoothPlan()
        }
        saveSession()
    }

    // ── Analog Bass Controls ─────────────────────────────────────────

    /** Front Stage's own bass shaping conflicts with Analog Bass; never allow both at once. */
    fun setAnalogBassEnabled(enabled: Boolean) {
        val resolved = enabled && _surroundMode.value != SurroundMode.Front
        _analogBassEnabled.value = resolved
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setAnalogBassDrive(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _analogBassDrive.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value) {
            dspEngine.updateAnalogBassMbc(clamped, _analogBassWarmth.value, _analogBassDrift.value, featureBassExtension())
            refreshBluetoothPlan()
        }
        saveSession()
    }

    fun setAnalogBassWarmth(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _analogBassWarmth.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value) {
            dspEngine.updateAnalogBassMbc(_analogBassDrive.value, clamped, _analogBassDrift.value, featureBassExtension())
            // Mobile Bass owns the PostEQ layout when both features are on — skip Analog Bass
            // PostEQ update to avoid writing Pultec frequencies onto Mobile Bass's band slots.
            if (!_mobileBassEnabled.value) {
                dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value, clamped, featureBassExtension())
            }
            refreshBluetoothPlan()
        }
        saveSession()
    }

    fun setAnalogBassDrift(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _analogBassDrift.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value) {
            dspEngine.updateAnalogBassMbc(_analogBassDrive.value, _analogBassWarmth.value, clamped, featureBassExtension())
            refreshBluetoothPlan()
        }
        saveSession()
    }

    fun setAnalogBassPultecBoost(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _analogBassPultecBoost.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value && !_mobileBassEnabled.value) {
            dspEngine.updateAnalogBassPostEq(clamped, _analogBassPultecCut.value, _analogBassPultecFreqIndex.value, _analogBassWarmth.value, featureBassExtension())
            refreshBluetoothPlan()
        }
        saveSession()
    }

    fun setAnalogBassPultecCut(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _analogBassPultecCut.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value && !_mobileBassEnabled.value) {
            dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, clamped, _analogBassPultecFreqIndex.value, _analogBassWarmth.value, featureBassExtension())
            refreshBluetoothPlan()
        }
        saveSession()
    }

    fun setAnalogBassPultecFreqIndex(index: Int) {
        val clamped = index.coerceIn(0, PULTEC_FREQUENCIES_HZ.size - 1)
        _analogBassPultecFreqIndex.value = clamped
        if (_analogBassEnabled.value && _masterEnabled.value && !_mobileBassEnabled.value) {
            dspEngine.updateAnalogBassPostEq(_analogBassPultecBoost.value, _analogBassPultecCut.value, clamped, _analogBassWarmth.value, featureBassExtension())
            refreshBluetoothPlan()
        }
        saveSession()
    }

    // ── Tube Warmth Controls ──────────────────────────────────────────

    fun setTubeWarmthEnabled(enabled: Boolean) {
        _tubeWarmthEnabled.value = enabled
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setTubeWarmthIntensity(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _tubeWarmthIntensity.value = clamped
        if (_tubeWarmthEnabled.value && _masterEnabled.value) {
            dspEngine.updateTubeWarmthIntensity(clamped)
            // Tube Warmth's broadband contribution to the gain budget changes
            // with intensity — keep the limiter's headroom in sync live.
            refreshHeadroom()
            applyAllBands(manualBandGains.copyOf())
        }
        saveSession()
    }

    // ── Mobile Bass Controls ──────────────────────────────────────────

    fun setMobileBassEnabled(enabled: Boolean) {
        // Speaker-only, enforced here rather than only in the UI — so every
        // entry point (restore, profile switch, backup import, external
        // caller) converges on the same rule, matching how Analog Bass vs
        // Surround Front Stage is handled in setAnalogBassEnabled.
        _mobileBassEnabled.value = enabled && currentDeviceKey == "speaker"
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setMobileBassIntensity(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _mobileBassIntensity.value = clamped
        if (_mobileBassEnabled.value && _masterEnabled.value) {
            dspEngine.updateMobileBassIntensity(clamped, _analogBassEnabled.value, _dbfbMode.value)
            refreshHeadroom()
        }
        saveSession()
    }

    // ── Harmonic Exciter Controls ──────────────────────────────────────

    fun setHarmonicExciterEnabled(enabled: Boolean) {
        _harmonicExciterEnabled.value = enabled
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    fun setHarmonicExciterIntensity(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _harmonicExciterIntensity.value = clamped
        if (_harmonicExciterEnabled.value && _masterEnabled.value) {
            dspEngine.updateHarmonicExciterIntensity(
                clamped,
                _analogBassEnabled.value,
                _dbfbMode.value,
                _mobileBassEnabled.value,
                _hdrDynamicsEnabled.value,
                featureTrebleExtension()
            )
            refreshHeadroom()
        }
        saveSession()
    }

    // ── Device Type Controls ───────────────────────────────────────────

    /**
     * Manually set the output device's physical type (see DeviceType). Saved per output
     * device profile like every other setting, so a Bluetooth speaker and a pair of
     * Bluetooth earbuds keep separate choices. A full topology rebuild is used here
     * since this is a rare settings change, not something dragged in real time.
     */
    fun setDeviceType(type: DeviceType) {
        // The phone speaker takes General or PhoneSpeaker only, and
        // PhoneSpeaker only there — see DeviceType.allowedOn.
        if (!type.allowedOn(currentDeviceKey == "speaker")) return
        _deviceType.value = type
        // No user-facing quality slider anymore (it fought the sound too
        // hard at its 0.5 midpoint default, cutting HiRes/Harmonic Exciter
        // treble roughly in half on IEM/headphone profiles and making them
        // sound noticeably duller than General). Fix the tier high instead
        // of exposing it — most real drivers, even budget ones, reproduce
        // treble far better than bass, so this stays close to the
        // uncompromised General sound while still respecting each type's
        // bass ceiling.
        _deviceQualityTier.value = 0.85f
        if (_masterEnabled.value) rebuildDspTopology()
        saveSession()
    }

    // ── Digital Filter Controls ───────────────────────────────────────────

    fun setDigitalFilterEnabled(enabled: Boolean) {
        digitalFilterEngine.enabled = enabled
        _digitalFilterEnabled.value = enabled
        scheduleDigitalFilterApply()
        saveSession()
    }

    /**
     * Coalesces dense slider/graph gestures into one frame-paced DSP update.
     *
     * One job runs at a time. A change that arrives while it waits or applies
     * marks it dirty, and it goes round again on the latest bank. The old
     * version cancelled and restarted the job on every change, so a drag that
     * sent events faster than the 16 ms delay never reached the DSP until the
     * finger stopped. The response curve, read back from the DSP, froze with it.
     */
    private fun scheduleDigitalFilterApply() {
        peqApplyDirty = true
        if (peqApplyJob?.isActive == true) return
        peqApplyJob = serviceScope.launch {
            while (peqApplyDirty) {
                peqApplyDirty = false
                delay(16L)
                if (!_masterEnabled.value) return@launch
                val wasAttached = dspEngine.dynamicsProcessing != null
                attachGlobalSession()
                if (wasAttached && dspEngine.dynamicsProcessing != null) applyDigitalFilterToPreEq()
                refreshHeadroom()
            }
        }
    }

    /** Applies a single PEQ band mutation, then frame-paces the DSP write and persistence. */
    private inline fun applyDigitalFilterChange(mutate: () -> Unit) {
        mutate()
        scheduleDigitalFilterApply()
        saveSession()
    }

    fun setDigitalFilterBandType(index: Int, type: DigitalFilterEngine.FilterType) =
        applyDigitalFilterChange { digitalFilterEngine.setBandType(index, type) }

    fun setDigitalFilterBandFrequency(index: Int, frequency: Float) =
        applyDigitalFilterChange { digitalFilterEngine.setBandFrequency(index, frequency) }

    fun setDigitalFilterBandGain(index: Int, gain: Float) =
        applyDigitalFilterChange { digitalFilterEngine.setBandGain(index, gain) }

    fun setDigitalFilterBandQ(index: Int, q: Float) =
        applyDigitalFilterChange { digitalFilterEngine.setBandQ(index, q) }

    fun setDigitalFilterBandEnabled(index: Int, enabled: Boolean) =
        applyDigitalFilterChange { digitalFilterEngine.setBandEnabled(index, enabled) }

    /** Reset the complete 16-band bank in one batch. */
    fun resetDigitalFilterBands() {
        _autoEqProfileName.value = ""
        for (i in 0 until DigitalFilterEngine.MAX_BANDS) {
            digitalFilterEngine.setBand(i, DigitalFilterEngine.defaultBand(i))
        }
        scheduleDigitalFilterApply()
        saveSession()
    }

    /**
     * Loads an AutoEQ headphone correction into the Parametric EQ bank in
     * one batch: its filters into the first bands, the rest cleared, its
     * preamp into pre-gain (the PEQ screen's preamp), and the PEQ switched
     * on. Lands in the current output device's profile like any manual edit,
     * so it stays bound to the headphone it was applied for.
     *
     * Not the preamp on Bluetooth. It exists to make room for the filters'
     * boosts, and DspEngine.planBluetoothMbc does that itself; there it would
     * only turn the whole song down, often by several dB.
     */
    fun applyAutoEqProfile(profile: AutoEq.Profile, name: String) {
        _autoEqProfileName.value = name
        for (i in 0 until DigitalFilterEngine.MAX_BANDS) {
            digitalFilterEngine.setBand(i, profile.bands.getOrNull(i) ?: DigitalFilterEngine.defaultBand(i))
        }
        digitalFilterEngine.enabled = true
        _digitalFilterEnabled.value = true
        setPreGain(if (onBluetoothPlan()) 0f else profile.preampDb)
        scheduleDigitalFilterApply()
        saveSession()
    }

    /**
     * Loads a saved Parametric EQ preset: its bank and preamp. Written like an
     * AutoEQ load, but it is the user's own bank, so the AutoEQ label clears.
     * The preamp goes through setPreGain, as the Parametric preamp slider does.
     */
    fun applyParametricPreset(bandsEncoded: String, preampDb: Float) {
        _autoEqProfileName.value = ""
        val bands = PeqBandCodec.decode(bandsEncoded)
        for (i in 0 until DigitalFilterEngine.MAX_BANDS) {
            digitalFilterEngine.setBand(i, bands.getOrNull(i) ?: DigitalFilterEngine.defaultBand(i))
        }
        digitalFilterEngine.enabled = true
        _digitalFilterEnabled.value = true
        setPreGain(preampDb)
        scheduleDigitalFilterApply()
        saveSession()
    }

    /** The current Parametric EQ bank, in the form [applyParametricPreset] reads. */
    fun parametricBandsSnapshot(): String = serializePeqBands()

    // ── Presets from outside the app (notification, widget) ─────────────

    @Volatile private var hasParametricPresets = false

    private val parametricPresetPreferences by lazy { com.jadoo.amp.settings.ParametricPresetPreferences(this) }

    /** The saved Parametric presets, for the widget. */
    val parametricPresets: kotlinx.coroutines.flow.Flow<List<com.jadoo.amp.settings.ParametricPreset>>
        get() = parametricPresetPreferences.presets

    /** Name of the saved preset that matches the live bank and preamp, or null. */
    fun activeParametricPresetName(presets: List<com.jadoo.amp.settings.ParametricPreset>): String? {
        if (!_digitalFilterEnabled.value) return null
        val bank = serializePeqBands()
        return presets.firstOrNull { it.bands == bank && kotlin.math.abs(it.preampDb - _preGainDb.value) < 0.05f }?.name
    }

    private suspend fun stepParametricPreset(direction: Int) {
        val presets = parametricPresetPreferences.presets.first()
        if (presets.isEmpty()) return
        val current = presets.indexOfFirst { it.name == activeParametricPresetName(presets) }
        val next = presets[Math.floorMod(current + direction, presets.size)]
        applyParametricPreset(next.bands, next.preampDb)
        updateNotification()
    }

    private suspend fun loadParametricPresetByName(name: String) {
        val preset = parametricPresetPreferences.presets.first().firstOrNull { it.name == name } ?: return
        applyParametricPreset(preset.bands, preset.preampDb)
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, JadooDspService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    // ── Compare (hold to hear it without JadOO) ──────────────────────────

    // ── Output device profiles ───────────────────────────────────────────

    /** Every output with a saved profile: key to last-seen label. */
    val deviceProfiles: kotlinx.coroutines.flow.Flow<List<Pair<String, String>>>
        get() = sessionPreferences.deviceProfiles

    /**
     * Puts [sourceKey]'s tuning on the output in use now. HearPrint, the
     * driver type and the power state stay this output's own: a hearing
     * profile and a driver type describe this device, not a taste.
     */
    fun copyDeviceProfileToCurrent(sourceKey: String) {
        if (sourceKey == currentDeviceKey) return
        serviceScope.launch {
            val source = withContext(Dispatchers.IO) { sessionPreferences.load(sourceKey) } ?: return@launch
            val here = buildSessionState()
            importSessionState(source.copy(
                masterEnabled = here.masterEnabled,
                hearPrintEnabled = here.hearPrintEnabled,
                hearPrintStrength = here.hearPrintStrength,
                hearPrintProfile = here.hearPrintProfile,
                deviceType = here.deviceType,
                deviceQualityTier = here.deviceQualityTier,
                btAutoEqPreampChecked = here.btAutoEqPreampChecked
            ))
        }
    }

    /** Deletes a saved output's profile. The output in use can't be forgotten. */
    fun forgetDevice(key: String) {
        if (key == currentDeviceKey) return
        serviceScope.launch(Dispatchers.IO) { sessionPreferences.forgetDevice(key) }
    }

    /** HearPrint and taste both off, in one write. The taste library stays; only the selection clears. */
    fun disableHearPrintAndTaste() {
        tastePreviewGains = null
        _tasteLibrary.value = _tasteLibrary.value.select(-1)
        _hearPrintEnabled.value = false
        applyHearPrintChange()
    }

    /** Switches Classic/New. Band count changes with it, so this rebuilds like the toggle does. */
    fun setSbcStyle(style: SbcStyle) {
        if (_sbcStyle.value == style) return
        _sbcStyle.value = style
        if (_masterEnabled.value && sbcConditioningActive()) {
            attachGlobalSession()
            rebuildDspTopology()
            applyAllBands(manualBandGains.copyOf())
            refreshHeadroom()
        }
        saveSession()
    }

    fun setSbcModeEnabled(enabled: Boolean) {
        _sbcModeEnabled.value = enabled
        if (_masterEnabled.value) {
            // attachGlobalSession() first: when SBC is the FIRST active
            // feature the engine is still released for true bypass, so
            // rebuildDspTopology() would bail on a null session and the
            // conditioning would silently never land. It also tears the
            // engine back down when SBC was the LAST thing on.
            attachGlobalSession()
            // Then a full topology rebuild, which attachGlobalSession() does
            // NOT do on its own once a DynamicsProcessing already exists for
            // this session. SBC conditioning adds an MBC band (see
            // SbcEngine's crest control), and band count is fixed at
            // construction — without this, toggling SBC on top of a live
            // engine would write the new PreEQ curve while the dynamics half
            // of the feature stayed missing.
            rebuildDspTopology()
            applyAllBands(manualBandGains.copyOf())
        }
        saveSession()
    }

    // ── Custom (imported) profile management ─────────────────────────────

    val customProfileNames: Flow<List<String>> get() = sessionPreferences.customProfileNames

    suspend fun profileExists(name: String): Boolean = sessionPreferences.profileExists(name)

    fun saveAsCustomProfile(name: String, state: SessionState) {
        serviceScope.launch(Dispatchers.IO) {
            sessionPreferences.saveAsCustomProfile(name, state)
        }
    }

    fun loadCustomProfile(name: String) {
        serviceScope.launch(Dispatchers.IO) {
            val state = sessionPreferences.loadCustomProfile(name) ?: return@launch
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                importSessionState(state)
            }
        }
    }

    fun deleteCustomProfile(name: String) {
        serviceScope.launch(Dispatchers.IO) {
            sessionPreferences.deleteCustomProfile(name)
        }
    }

    /**
     * Apply the parametric EQ (DigitalFilterEngine biquad response) to the DynamicsProcessing
     * PreEQ bands. Since JadOO intercepts audio at the OS session level (DynamicsProcessing API),
     * there is no raw PCM access — processSample() is never called. Instead, we evaluate the
     * combined biquad frequency response at each of the 15 PreEQ band center frequencies and
     * apply those as PreEQ gains, combined with the graphic EQ's manual band gains.
     */
    private fun applyDigitalFilterToPreEq() {
        // applyAllBands already evaluates the parametric EQ response, adds
        // HDR air boost, and applies the active surround mode's centered
        // tonal shape (see surroundBandProfile) — calling it here keeps all
        // of that from being wiped out by setPreEqBandAllChannelsTo inside DspEngine.
        applyAllBands(manualBandGains.copyOf())
        Log.d(TAG, "PEQ applied via applyAllBands (preserves surround shape + HDR air)")
    }

    /**
     * Re-applies the current EQ gains together with the active surround
     * mode's centered tonal shape (see [surroundBandProfile]). Always
     * identical on both channels — no L/R differential.
     */
    private fun applySurroundShaping() {
        applyAllBands(manualBandGains.copyOf())
    }

    private fun rebuildDspTopology() {
        val sessionId = _audioSessionId.value
        if (sessionId == null) {
            Log.d(TAG, "rebuildDspTopology skipped — no active session")
            return
        }
        // The HearPrint tone test needs the raw output. A profile switch (route
        // change) landing mid-test used to re-attach the DSP under the tones;
        // endHearPrintTest attaches with whatever state is current by then.
        if (hearPrintTestActive) {
            Log.d(TAG, "rebuildDspTopology skipped — HearPrint test running")
            return
        }

        if (!hasActiveDspFeatures()) {
            // The toggle that triggered this rebuild was the last active
            // feature being turned off — release for true bypass instead of
            // re-attaching a transparent-but-still-processing topology.
            dspEngine.release()
            _dspBypassed.value = true
            return
        }
        _dspBypassed.value = false

        val attached = attachWithBestLayout(sessionId)
        if (attached) {
            applyAllBands(manualBandGains.copyOf())
            // The trim and budget readouts (and the home curve) follow the new
            // topology; attachSession already did this, a rebuild did not.
            publishGainStagingReadout()
        }
    }

    /** Last accepted ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION: package and time. */
    private var lastEffectSessionOpen: Pair<String?, Long>? = null

    /** An installed app that is not JadOO itself or a shared system id. */
    private fun isGenuinePlayerPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == packageName || isSystemAudioId(pkg)) return false
        return try {
            packageManager.getApplicationInfo(pkg, 0)
            true
        } catch (_: Exception) {
            Log.w("JadooDspService", "Ignored audio-effect session broadcast for unknown package")
            false
        }
    }

    private fun resolveAppLabel(pkg: String?): String? {
        if (pkg == null) return null
        return try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        } catch (_: Exception) {
            // If we can't resolve the app label, don't show the package name
            // Return null so it falls back to "Session X" instead
            null
        }
    }

    /**
     * Per-band tonal "shape" for a surround mode, in dB, applied EQUALLY to
     * both channels — the centered loudness anchor for that band. Any
     * left/right width comes separately from [surroundChannelDifferential],
     * which is layered on top of this in [applyAllBands].
     *
     * Earlier versions tried to create "width" purely via a per-band L/R gain
     * difference applied across a whole region (e.g. "everything above
     * 1.5kHz is N dB louder in the left channel"). Above ~1.5kHz, ILD
     * (inter-aural level difference) is the brain's dominant localization
     * cue, so a *consistent* difference across a whole region reads as that
     * region being "thrown" toward one ear. The fix isn't to remove ILD
     * differences — it's to never let one channel lead consistently across a
     * contiguous region (see [surroundChannelDifferential]).
     *
     * This function is the centered "shape" each mode starts from: a bass +
     * treble "smile" curve — the gain ramps up toward the extremes (25Hz and
     * 16kHz) and tapers toward the center, the same kind of curve real
     * on-device "surround"/"3D"/spatial modes apply to stereo content (true
     * binaural/HRTF rendering needs raw PCM access this
     * DynamicsProcessing-based engine doesn't have).
     *
     * The first version of this redesign used a 0.6-2.0dB shape, which
     * turned out to be too subtle to notice — a clearly audible "wider,
     * bigger" sound needs a real loudness-contour-style curve, so the
     * extremes now go up to 4-6dB depending on mode:
     *  - Traditional: a broad smile peaking at +4dB at 25Hz/16kHz.
     *  - Front Stage: a smaller +2.5dB smile plus its forward
     *    vocal-presence lift (1k/1.6k/2.5k) — dialogue stays forward and
     *    centered. No left/right differential in this mode.
     *  - Wide: the biggest smile, peaking at +6dB at 25Hz/16kHz, for an
     *    enveloping, "bigger" sound.
     * In every mode, bands 4-10 (160Hz-2.5kHz, vocals/mids) get ZERO extra
     * gain — vocal/mid quality is never touched.
     */
    private fun surroundBandProfile(mode: SurroundMode, index: Int): Float = when (mode) {
        SurroundMode.Off -> 0f
        // The bass leg's 25Hz/40Hz contribution was pulled back from
        // 4.0/3.0 (Traditional) and 6.0/4.5 (Wide) — these are
        // DynamicsProcessing.Eq bands, which are sequential/contiguous, not
        // isolated peaking filters, so boosting 25/40/63/100Hz together
        // with a smoothly decreasing ramp produces one continuous broad
        // boost from ~0-200Hz rather than four separate "bumps". With no
        // dynamics control in PreEQ (it's pure static gain), that broad,
        // undifferentiated lift blurs sub-bass rumble into the punchier
        // 60-100Hz note content — exactly what reads as "smeared" bass.
        // Narrowing the low end so 63/100Hz (where actual bass note
        // definition lives) keep their lift while 25/40Hz taper off faster
        // keeps the "bigger" feel without washing out note definition.
        // Treble leg, vocal lift, and stereo differential are unchanged.
        SurroundMode.Traditional -> when (index) {
            0  ->  1.5f  // 25 Hz
            1  ->  2.2f  // 40 Hz
            2  ->  2.0f  // 63 Hz — bass definition
            3  ->  1.0f  // 100 Hz
            4  ->  0.3f  // 160 Hz — bridge; smooths 100Hz→mid step, fills 120-130Hz dip
            7  -> -0.3f  // 630 Hz — mild mud cut; -0.5f recessed mids enough to unbalance bass weight with Analog Bass active
            14 ->  3.6f  // 16 kHz — was 4.0f (sibilant) then 3.2f (too little air, bass felt heavy); 3.6f balances both
            13 ->  2.9f  // 10 kHz — slight taper from 3.0f
            12 ->  2.0f  // 6.3 kHz
            11 ->  1.0f  // 4 kHz
            else -> 0f
        }
        // Front Stage: tonal crossfeed approximation — same technique as PowerAmp EQ's
        // crossfeed mode. Real crossfeed (Bauer/Meier) mixes a low-passed, attenuated
        // copy of each channel into the opposite ear. Since we can't do cross-channel
        // routing via AudioEffect API, we simulate the NET tonal result of that process:
        //
        // - The crosstalk bleed is low-passed (~700Hz), so it adds energy to the
        //   low-mid region on both channels → slight lift 100–400Hz.
        // - The stereo DIFFERENCE signal (L−R) is attenuated above 700Hz by the
        //   crossfeed matrix. Net result on a summed signal: highs appear slightly
        //   reduced, image narrows and moves forward → gentle cut above 4kHz.
        // - Sub-bass stays neutral (crossfeed doesn't touch it).
        // - Vocal presence (1–2.5kHz) pinned centered and forward — the phantom center
        //   collapses to the front in a real crossfeed setup.
        //
        // The net curve: low-mid warmth + forward vocal lock + soft high rolloff.
        // This is what crossfeed *sounds like* without actual channel mixing.
        SurroundMode.Front -> when (index) {
            3  ->  1.5f  // 100 Hz: crosstalk low-mid energy addition
            4  ->  1.8f  // 160 Hz: peak of crossfeed low-mid bloom
            5  ->  1.2f  // 250 Hz: taper
            6  ->  0.6f  // 400 Hz: taper end
            8  ->  1.0f  // 1 kHz: phantom center forward lock
            9  ->  1.2f  // 1.6 kHz: vocal presence, centered
            10 ->  0.8f  // 2.5 kHz: taper
            11 -> -0.8f  // 4 kHz: high-freq difference signal attenuation begins
            12 -> -1.5f  // 6.3 kHz: crossfeed high rolloff
            13 -> -2.0f  // 10 kHz: crossfeed high rolloff
            14 -> -2.5f  // 16 kHz: maximum rolloff — stereo difference fully collapsed
            else -> 0f
        }
        SurroundMode.Wide -> when (index) {
            0  ->  2.0f  // 25 Hz
            1  ->  3.2f  // 40 Hz
            2  ->  3.0f  // 63 Hz — bass definition
            3  ->  1.5f  // 100 Hz
            4  ->  0.5f  // 160 Hz — transition bridge; fills 120-140Hz dip between 100Hz lift and flat mids
            7  -> -0.5f  // 630 Hz — mud cut; classic width trick, makes image feel wider without scooping vocals
            14 ->  4.5f  // 16 kHz — reduced from 6.0f; was causing ear fatigue/pain especially combined with ILD differential
            13 ->  3.8f  // 10 kHz — reduced from 4.5f
            12 ->  3.0f  // 6.3 kHz
            11 ->  1.5f  // 4 kHz
            else -> 0f
        }
    }

    /**
     * Per-band LEFT-minus-RIGHT gain differential (dB) for a surround mode —
     * the actual stereo-WIDTH component, layered on top of
     * [surroundBandProfile]'s centered "shape". Only the treble/air bands
     * (11-14, 4kHz-16kHz) ever get a differential; bass (0-3) and
     * vocals/mids (4-10) are always 0 here, same as in [surroundBandProfile].
     *
     * This is deliberately NOT a single-direction tilt. A positive value
     * means the LEFT channel leads at that band (and right trails by the same
     * amount); a negative value means right leads. The sign ALTERNATES
     * band-to-band, and across all four treble bands the values sum to
     * exactly zero — so there is no contiguous frequency region where one
     * channel is consistently louder, and no overall left/right bias at all.
     * What's left is a frequency-dependent ILD "comb" across the air band:
     * left leads at 4kHz/10kHz, right leads at 6.3kHz/16kHz (Wide). Because
     * ILD is the brain's dominant localization cue up here, this comb is read
     * as "wide"/"enveloping" rather than "panned to one side" — unlike the
     * earlier single-direction approach that caused exactly that complaint.
     *
     * [applyAllBands] splits this evenly: +diff/2 to the leading channel,
     * -diff/2 to the other, around the centered total from
     * [surroundBandProfile] — so the centered loudness for that band is
     * unchanged and only the width around it changes.
     *
     *  - Off / Front Stage: no differential — Front Stage's "speaker-like
     *    imaging" comes entirely from its centered vocal-presence lift, and
     *    dialogue must stay perfectly centered.
     *  - Traditional ("a little more stereo widening"): a small +/-1.5dB
     *    swap at 10kHz/16kHz.
     *  - Wide ("180 degree" widest image): a stronger +/-2.5 to +/-3.5dB
     *    swap across all four treble bands (4k/6.3k/10k/16k) for a
     *    noticeably wider, more enveloping image.
     */
    private fun surroundChannelDifferential(mode: SurroundMode, index: Int): Float = when (mode) {
        SurroundMode.Off -> 0f
        // Front Stage: zero differential — real bookshelf speakers produce a phantom
        // center at the listener's midpoint; the "in front" cue is entirely tonal
        // (presence peak, sub-bass rolloff, room reinforcement), not a stereo width effect.
        // Any L/R differential here reads as compression/comb, not speaker imaging.
        SurroundMode.Front -> 0f
        SurroundMode.Traditional -> when (index) {
            11 ->  1.0f  // 4 kHz: left leads — anchors width in audible range; previous 10/16kHz-only diff was inaudible on rolled-off drivers
            12 -> -1.0f  // 6.3 kHz: right leads
            13 ->  1.5f  // 10 kHz: left leads
            14 -> -1.5f  // 16 kHz: right leads
            else -> 0f
        }
        SurroundMode.Wide -> when (index) {
            11 ->  1.0f  // 4 kHz: left leads
            12 -> -2.0f  // 6.3 kHz: right leads — reduced from 2.5f
            13 ->  2.5f  // 10 kHz: left leads — reduced from 3.5f
            14 -> -2.5f  // 16 kHz: right leads — reduced from 3.5f; combined with centered gain was causing ear pain
            else -> 0f
        }
    }

    /**
     * Combines the manual graphic-EQ gain for [index] with every other
     * tonal-shape contributor that also lands on that band (Parametric EQ,
     * HDR's air-shelf, Tube Warmth's bloom/rolloff, Surround+'s smile) and
     * writes the result to the live DSP. Shared by [applyAllBands] (full
     * 15-band recombination, needed whenever something that affects every
     * band's shape changes — a preset, PEQ, HDR, Tube Warmth, or Surround
     * mode) and [applySingleBand] (the fast path for a manual-EQ slider/drag
     * touching exactly one band).
     */
    /** Sum of every tonal contributor for one PreEQ band, before the L/R surround split. */
    private fun combinedCenteredGain(
        index: Int, graphicGain: Float, mode: SurroundMode, includePeq: Boolean = true
    ): Float {
        // Gain across this PreEQ band's real cutoff span, not sampled at one
        // point — see DigitalFilterEngine.evaluateBandGainDb for why a
        // single-point sample silently swallowed narrow (high-Q) PEQ filters
        // that didn't happen to land on one of the 15 fixed centres.
        val peqGain = if (includePeq) parametricEqShape(index) else 0f
        val hdrAirBoost = when {
            !_hdrDynamicsEnabled.value -> 0f
            _hdrMode.value != HdrMode.Restoration -> 0f
            index == 13 -> 0.6f
            index == 14 -> 1.0f
            else -> 0f
        }
        // Tube Warmth tonal shape: a low-end "bloom" around 60-100Hz from
        // transformer-coupled output stages, plus a gentle high-frequency
        // roll-off above ~10kHz — the two tonal traits that, together with
        // the LoudnessEnhancer saturation stage, give the "tube" character.
        val tubeWarmthShape = if (_tubeWarmthEnabled.value) {
            val intensity = _tubeWarmthIntensity.value
            when (index) {
                2 -> 1.2f * intensity   // 63 Hz bloom
                3 -> 0.8f * intensity   // 100 Hz bloom
                13 -> -1.2f * intensity // 10 kHz roll-off
                14 -> -2.5f * intensity // 16 kHz roll-off
                else -> 0f
            }
        } else 0f
        // SBC pre-emphasis: biases the PreEQ signal that the codec encodes so
        // SBC's subband bit-allocator invests more bits in the treble bands —
        // audible result is cleaner highs with less quantization grunge.
        // Applied only when the user has explicitly enabled SBC Enhancement for
        // this BT device; zero on all non-BT routes and LDAC/LHDC profiles.
        // SBC pre-emphasis: a carefully shaped curve tuned to SBC's specific failure modes.
        // SBC uses only 8 subbands — its bit-allocator starves the top 2 subbands (roughly
        // 10-22kHz) because they have less energy than the bass-heavy subbands. Boosting
        // those bands forces the allocator to invest more bits there, reducing quantisation
        // grunge. Simultaneously, SBC's subband boundaries at ~4kHz and ~8kHz introduce
        // mild quantisation noise — a small cut there removes the harshness without dulling
        // the sound. A gentle sub-bass lift (63-100Hz) restores the low-end "body" that
        // SBC's wide subbands tend to spread and thin out. The result sounds like a better
        // codec, not like an EQ was applied.
        //
        // The curve can be replaced over the content channel (see RemoteTuning)
        // without shipping an APK — it's exactly the kind of by-ear tuning that
        // gets revised between releases. The remote array is already clamped to
        // ±10dB by RemoteContent.parseTuning; absent or malformed, the built-in
        // curve below is used unchanged.
        val sbcPreEmphasis = sbcPreEmphasisShape(index)
        // Loudness Contour (ISO 226): re-tilts the balance to match how the
        // ear actually behaves at the current listening level. Summed in here
        // like every other tonal shape rather than applied as its own stage,
        // so it shares the same single PreEQ write per band and the same
        // ±15dB clamp below. Exactly 0dB at 1kHz by construction, and
        // all-zero whenever the feature is off — see LoudnessContour.
        val loudnessShape = loudnessCompensation.getOrElse(index) { 0f }
        // Device-class tonal correction — see DeviceType.correctionDb. Applies
        // whenever a DeviceType other than General is selected, independent of
        // which features are on, which is what finally gives the Device Type
        // selector a sound of its own rather than only scaling other features.
        val deviceCorrection = deviceCorrectionShape(index)

        // HearPrint's shared part; the ear difference goes through channelDifferential.
        val baseGain = graphicGain + peqGain + hdrAirBoost + tubeWarmthShape +
            sbcPreEmphasis + loudnessShape + deviceCorrection + hearPrintCentered(index)

        val stack = stackScale()
        val surroundScale = if (EqBands.frequencies[index] <= DspEngine.BT_BASS_ZONE_TOP_HZ) stack.bass else stack.treble
        return baseGain + surroundBandProfile(mode, index) * surroundScale
    }

    /**
     * The full combined PreEQ curve (centred part), for seeding a freshly
     * built DynamicsProcessing. Seeding with the graphic EQ alone — as attach
     * used to be — left every other tonal feature to glide in over 60 ms
     * after each rebuild: an audible tonal sweep on every feature toggle.
     */
    private fun combinedInitialGains(fine: Boolean = false): FloatArray {
        recomputeHearPrint()
        val mode = _surroundMode.value
        if (fine) return FloatArray(FineEqBands.count) { i -> fineCenteredGain(i, mode).coerceIn(-15f, 15f) }
        return FloatArray(EqBands.count) { i ->
            combinedCenteredGain(i, graphicCoarse(i), mode).coerceIn(-15f, 15f)
        }
    }

    /**
     * One band of the 27-band PreEQ (Advanced Graphic EQ), centred part: the
     * advanced curve, the parametric EQ over this band's own span, and every
     * other contributor (still defined on 15 bands) resampled onto it.
     */
    private fun fineCenteredGain(i: Int, mode: SurroundMode): Float {
        val w = PreEqResample.fineFromCoarse[i]
        var others = 0f
        for (j in w.indices) {
            if (w[j] > 0f) others += w[j] * combinedCenteredGain(j, 0f, mode, includePeq = false)
        }
        return others + fineBandGains[i] + parametricEqShapeFine(i)
    }

    /** [channelDifferential] resampled onto 27-band slot [i]. */
    private fun fineChannelDifferential(mode: SurroundMode, i: Int): Float {
        val w = PreEqResample.fineFromCoarse[i]
        var diff = 0f
        for (j in w.indices) if (w[j] > 0f) diff += w[j] * channelDifferential(mode, j)
        return diff
    }

    private fun writeFineBand(i: Int, mode: SurroundMode) {
        val centered = fineCenteredGain(i, mode)
        scheduleResponseRefresh()
        writePreEqBand(i, centered, fineChannelDifferential(mode, i))
    }

    private fun writePreEqBand(index: Int, centered: Float, diff: Float) {
        if (diff == 0f) {
            dspEngine.setPreEqBandGainAllChannels(index, centered.coerceIn(-15f, 15f))
        } else {
            dspEngine.setPreEqBandGainByChannel(0, index, (centered + diff / 2f).coerceIn(-15f, 15f))
            dspEngine.setPreEqBandGainByChannel(1, index, (centered - diff / 2f).coerceIn(-15f, 15f))
        }
    }

    private var responseJob: Job? = null
    private var responseDirty = false

    /**
     * Re-reads the engine's real response for the dashboard curve. Runs at most
     * every [RESPONSE_REFRESH_INTERVAL_MS] while changes keep coming, and once
     * more after the last one, so the curve follows a drag and always ends on
     * the final state. See DspEngine.staticResponseDb.
     */
    private fun scheduleResponseRefresh() {
        // Same coalescing as scheduleDigitalFilterApply, but on a short interval:
        // a drag refreshes the curve about 30 times a second instead of only
        // after it stops. The old trailing 150 ms debounce never fired mid-drag.
        responseDirty = true
        if (responseJob?.isActive == true) return
        responseJob = serviceScope.launch {
            while (responseDirty) {
                responseDirty = false
                delay(RESPONSE_REFRESH_INTERVAL_MS)
                val rate = digitalFilterEngine.sampleRateHz.toInt().takeIf { it > 0 } ?: 48_000
                val curve = withContext(Dispatchers.Default) {
                    dspEngine.staticResponseDb(DpResponse.DISPLAY_FREQUENCIES_HZ, rate)
                }
                _responseCurveDb.value = curve ?: FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size)
            }
        }
    }

    /** Left minus right for one band: Surround's split plus HearPrint's ear difference. */
    private fun channelDifferential(mode: SurroundMode, index: Int): Float =
        surroundChannelDifferential(mode, index) + hearPrintEarDiff[index]

    private fun writeCombinedBand(index: Int, graphicGain: Float, mode: SurroundMode) {
        val centered = combinedCenteredGain(index, graphicGain, mode)
        scheduleResponseRefresh()
        writePreEqBand(index, centered, channelDifferential(mode, index))
    }

    /**
     * Fast path for a single manual-EQ band changing (slider/drag) — writes
     * just that one band instead of [applyAllBands]'s full 15-band
     * recombination. The drag handler in InteractiveEqGraph now calls this
     * on every pointer-move (not just at gesture end), so this needed to be
     * cheap: applyAllBands was doing up to 15 synchronized DynamicsProcessing
     * band writes per call, which at "every move event during a drag"
     * frequency was the actual cause of the laggy, multi-second-delayed feel
     * — visually the dot tracked the finger instantly (that's local Compose
     * state), but the audio was stuck re-running a 15-band combine+write on
     * every single pixel of movement.
     */
    private fun applySingleBand(index: Int, gainDb: Float) {
        try {
            if (dspEngine.dynamicsProcessing == null) return
            if (_advancedEq.value) return  // the 15-band curve is silent in Advanced mode
            writeCombinedBand(index, gainDb, _surroundMode.value)
        } catch (e: Exception) {
            Log.w(TAG, "applySingleBand skipped: ${e.message}")
        }
    }

    /**
     * Fast path for one Advanced EQ band. On the 27-band layout only band
     * [index] changes; folded onto 15 bands (layout refused) the one or two
     * coarse bands it overlaps are rewritten.
     */
    private fun applySingleFineBand(index: Int) {
        try {
            if (dspEngine.dynamicsProcessing == null) return
            val mode = _surroundMode.value
            if (fineLayoutLive()) {
                writeFineBand(index, mode)
            } else {
                val w = PreEqResample.coarseFromFine
                for (j in 0 until EqBands.count) {
                    if (w[j][index] > 0f) writeCombinedBand(j, graphicCoarse(j), mode)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "applySingleFineBand skipped: ${e.message}")
        }
    }

    private fun applyAllBands(gains: FloatArray) {
        // Defensive: a topology rebuild can release/swap the DynamicsProcessing
        // instance on the main thread between calls. Guard the whole body so a
        // transient "effect not initialized" race never crashes a caller
        // (several call sites invoke this directly from UI callbacks without
        // their own try/catch).
        try {
            recomputeHearPrint()
            if (dspEngine.dynamicsProcessing == null) return
            val mode = _surroundMode.value
            dspEngine.setPreGain(_preGainDb.value)
            if (fineLayoutLive()) {
                for (index in 0 until FineEqBands.count) writeFineBand(index, mode)
            } else {
                // Advanced curve folded onto 15 bands when the 27-band layout
                // isn't live (refused by the phone, or mid-switch).
                val coarse = if (_advancedEq.value) graphicCoarseCurve() else gains
                for (index in 0 until EqBands.count) {
                    writeCombinedBand(index, coarse.getOrNull(index) ?: 0f, mode)
                }
            }
            // Any full rewrite can move the curve's level (loudness tracking,
            // PEQ, AutoEQ, Surround, presets), so the level-match trim follows.
            refreshHeadroom()
        } catch (e: Exception) {
            Log.w(TAG, "applyAllBands skipped: ${e.message}")
        }
    }
}

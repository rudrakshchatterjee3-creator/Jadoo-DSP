package com.jadoo.amp

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.jadoo.amp.audio.DbfbMode
import com.jadoo.amp.audio.HdrMode
import com.jadoo.amp.audio.DpResponse
import com.jadoo.amp.audio.EqBands
import com.jadoo.amp.audio.JadooDspService
import com.jadoo.amp.audio.SurroundMode
import com.jadoo.amp.settings.BackupCodec
import com.jadoo.amp.settings.EqPresetPreferences
import com.jadoo.amp.settings.FullBackup
import com.jadoo.amp.settings.ParametricPresetPreferences
import com.jadoo.amp.settings.SavedEqPreset
import com.jadoo.amp.settings.SessionState
import com.jadoo.amp.settings.OnboardingPreferences
import com.jadoo.amp.settings.ThemePreferences
import com.jadoo.amp.settings.ThemeSettings
import com.jadoo.amp.settings.toSpec
import com.jadoo.amp.ui.DashboardScreen
import com.jadoo.amp.ui.OnboardingScreen
import com.jadoo.amp.ui.theme.JadOOampTheme
import com.jadoo.amp.ui.theme.buildColorScheme
import com.jadoo.amp.ui.theme.rememberMotionEnabled
import com.jadoo.amp.ui.components.ThemeTransitionHost
import com.jadoo.amp.ui.components.JadooAlertDialog
import com.jadoo.amp.ui.components.JadooCard
import com.jadoo.amp.ui.components.rememberThemeTransitionState
import com.jadoo.amp.ui.components.play
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.isSystemInDarkTheme
import com.jadoo.amp.update.UpdateLaunchCheck
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val POST_NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"

class MainActivity : ComponentActivity() {

    private var audioService: JadooDspService? by mutableStateOf(null)
    private var isBound = false
    // Reactive DUMP permission state — refreshed every onResume so it updates when
    // the user grants it via ADB while the app is in the background.
    private var dumpPermissionEnabled by mutableStateOf(false)
    // Set when launched via a music app's "External EQ" picker
    // (ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL). Consumed once audioService is bound.
    private var pendingExternalSession by mutableStateOf<Pair<Int, String?>?>(null)
    // Set when launched via "Share to JadOO DSP" or tapping a .json file
    // directly (see handleIncomingBackupIntent). Consumed once audioService is bound.
    private var pendingBackupUri by mutableStateOf<Uri?>(null)
    // A screen asked for from outside — widget, launcher shortcut. Consumed by the dashboard.
    private var pendingOpenScreen by mutableStateOf<String?>(null)
    // The launcher's power shortcut: toggled once the service is bound.
    private var pendingPowerToggle by mutableStateOf(false)
    // Decoded import waiting for user to name it before saving as a custom profile
    private var pendingImportData by mutableStateOf<BackupCodec.DecodedBackup?>(null)
    private lateinit var themePreferences: ThemePreferences
    private lateinit var eqPresetPreferences: EqPresetPreferences
    private lateinit var parametricPresetPreferences: ParametricPresetPreferences
    private lateinit var onboardingPreferences: OnboardingPreferences

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val binder = service as JadooDspService.LocalBinder
            audioService = binder.getService()
            isBound = true
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            audioService = null
            isBound = false
        }
    }

    /** Per-app language on Android 9-12; a no-op on 13+. See [AppLocale]. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        requestHighestRefreshRate()
        themePreferences = ThemePreferences(this)
        eqPresetPreferences = EqPresetPreferences(this)
        parametricPresetPreferences = ParametricPresetPreferences(this)
        onboardingPreferences = OnboardingPreferences(this)
        // One-time, read-once-before-Compose-starts check for whether this
        // install already has a completed onboarding — see
        // ThemePreferences.settings for why this decides the theme default
        // for a user with no saved appearance choice at all. A single local
        // DataStore read; blocking onCreate for it is negligible next to the
        // rest of this method's own synchronous setup, and it must resolve
        // before setContent so the very first frame already has the right
        // default (no flash of the wrong theme to correct later).
        val wasExistingUserAtLaunch = kotlinx.coroutines.runBlocking {
            onboardingPreferences.hasCompletedOnboarding.first()
        }
        refreshDumpPermission()
        handleExternalEqIntent(intent)
        handleIncomingBackupIntent(intent)
        handleOpenScreenIntent(intent)

        ContextCompat.startForegroundService(
            this,
            Intent(this, JadooDspService::class.java)
        )
        
        Intent(this, JadooDspService::class.java).also { intent ->
            bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }

        setContent {
            // initial = null, NOT ThemeSettings() — a non-null default here
            // fires SYNCHRONOUSLY on first composition, before DataStore's
            // real (async) read completes. The guard below used to be
            // `if (appliedSettings == null) appliedSettings = themeSettings`,
            // which fired immediately on that fake first value (Brand,
            // ThemeSettings()'s own default), latched appliedSettings to it,
            // and then silently ignored the REAL persisted value when it
            // arrived a moment later — appliedSettings was already non-null,
            // so the "first resolution" branch never ran again. The user's
            // actual saved theme was read correctly; it just never reached
            // the screen. Every relaunch looked like "always resets to
            // Brand" because that's exactly what was happening — a race, not
            // a persistence bug.
            val persistedThemeSettings by themePreferences.settings(wasExistingUserAtLaunch).collectAsState(initial = null)
            // null = loading (DataStore not yet read), true/false = resolved
            val onboardingDone by onboardingPreferences.hasCompletedOnboarding
                .collectAsState(initial = null)

            // ── Theme changes are deferred, not applied on the spot ───────
            // `themeSettings` is the persisted truth. `appliedSettings` is
            // what is on screen. An appearance change writes the former and
            // then plays the eclipse, which commits the latter mid-animation
            // — so the whole-subtree invalidation happens under an opaque
            // curtain instead of in front of the user. See ThemeTransition.
            var appliedSettings by remember { mutableStateOf<ThemeSettings?>(null) }
            val themeSettings = persistedThemeSettings ?: ThemeSettings()
            val effectiveSettings = appliedSettings ?: themeSettings
            // Low-power mode, resolved once from the live switch (not the latched
            // appearance), battery saver and battery level. The eclipse follows it too.
            val lowPower = com.jadoo.amp.ui.theme.rememberLowPowerActive(themeSettings.lowPower)
            val motionEnabled = rememberMotionEnabled() && !lowPower
            val transition = rememberThemeTransitionState(motionEnabled)

            // First REAL resolution (persistedThemeSettings != null, i.e. an
            // actual DataStore emission, not the loading placeholder), and
            // any change that arrives while a transition is already running,
            // applies without ceremony.
            LaunchedEffect(persistedThemeSettings) {
                if (appliedSettings == null && persistedThemeSettings != null) {
                    appliedSettings = persistedThemeSettings
                }
            }

            val themeSpec = remember(effectiveSettings) { effectiveSettings.toSpec() }
            val systemDark = isSystemInDarkTheme()
            val scope = rememberCoroutineScope()

            /** Commit an appearance change behind the eclipse. */
            val applyThemeAnimated: (Offset, ThemeSettings) -> Unit = { origin, next ->
                scope.launch {
                    val incoming = buildColorScheme(next.toSpec(), systemDark, this@MainActivity)
                    transition.play(
                        from = origin,
                        incomingBackground = incoming.background
                    ) { appliedSettings = next }
                }
            }

            JadOOampTheme(spec = themeSpec, lowPower = lowPower) {
                com.jadoo.amp.ui.haptics.ProvideJadooHaptics(enabled = themeSettings.haptics) {
                ThemeTransitionHost(state = transition) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // Wait for DataStore to resolve before showing anything, so we never
                    // flash the dashboard for a single frame on first launch.
                    when (onboardingDone) {
                        null  -> { /* Still loading — render nothing (splash is already shown) */ }
                        false -> {
                            // First launch: full-screen onboarding
                            OnboardingScreen(
                                onFinished = {
                                    lifecycleScope.launch {
                                        onboardingPreferences.markCompleted()
                                    }
                                }
                            )
                        }
                        true  -> {
                    // ── Normal app flow ──────────────────────────────────────────────
                    var hasPermissions by remember { mutableStateOf(checkPermissions()) }
                    var showBatteryDialog by remember {
                        mutableStateOf(shouldRequestBatteryOptimizationExemption())
                    }
                    // Non-null exactly once, right after a launch that follows a
                    // crash — see CrashHandler. Most people who hit an OEM-specific
                    // startup crash have no idea what logcat is; this turns "please
                    // send me a crash log" into a single Share tap.
                    var crashReportText by remember {
                        mutableStateOf(
                            CrashHandler.reportFile(this@MainActivity).takeIf { it.exists() }?.readText()
                        )
                    }

                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { permissions ->
                        val notifGranted = permissions[POST_NOTIFICATIONS_PERMISSION] ?: true
                        hasPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifGranted else true
                    }

                    LaunchedEffect(Unit) {
                        val perms = mutableListOf<String>()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            if (ContextCompat.checkSelfPermission(
                                    this@MainActivity, POST_NOTIFICATIONS_PERMISSION
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                perms.add(POST_NOTIFICATIONS_PERMISSION)
                            }
                        }
                        if (perms.isNotEmpty()) {
                            permissionLauncher.launch(perms.toTypedArray())
                        }
                    }

                    if (hasPermissions) {
                        MainContent(
                            onAppearanceChanged = applyThemeAnimated,
                            currentAppearance = effectiveSettings,
                            themeSettings = themeSettings
                        )
                    } else {
                        PermissionsErrorCard()
                    }

                    if (showBatteryDialog) {
                        JadooAlertDialog(
                            onDismissRequest = { showBatteryDialog = false; markBatteryPromptAnswered() },
                            title = { Text(stringResource(R.string.shr_battery_title)) },
                            text = {
                                Text(
                                    if (canRequestBatteryExemptionDirectly())
                                        stringResource(R.string.shr_battery_body_direct)
                                    else
                                        stringResource(R.string.shr_battery_body_settings)
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        showBatteryDialog = false
                                        markBatteryPromptAnswered()
                                        requestBatteryOptimizationExemption()
                                    }
                                ) {
                                    Text(stringResource(R.string.shr_allow))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showBatteryDialog = false; markBatteryPromptAnswered() }) {
                                    Text(stringResource(R.string.shr_later))
                                }
                            }
                        )
                    }

                    crashReportText?.let { report ->
                        JadooAlertDialog(
                            onDismissRequest = {
                                CrashHandler.reportFile(this@MainActivity).delete()
                                crashReportText = null
                            },
                            title = { Text(stringResource(R.string.shr_crash_title)) },
                            text = { Text(stringResource(R.string.shr_crash_body)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, report)
                                    }
                                    startActivity(Intent.createChooser(sendIntent, getString(R.string.shr_crash_share)))
                                    CrashHandler.reportFile(this@MainActivity).delete()
                                    crashReportText = null
                                }) { Text(stringResource(R.string.shr_crash_share)) }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    CrashHandler.reportFile(this@MainActivity).delete()
                                    crashReportText = null
                                }) { Text(stringResource(R.string.shr_crash_dismiss)) }
                            }
                        )
                    }

                    // Release check + What's New dialog.
                    UpdateLaunchCheck()
                                            } // end true -> branch
                    }   // end when(onboardingDone)
                }
                }   // end ThemeTransitionHost
                }   // end ProvideJadooHaptics
            }
        }
    }

    /** Shared by the in-app file picker and the share-target/file-tap entry points.
     *  Decodes the backup and shows the naming dialog — the profile is saved only
     *  after the user confirms a unique name, so the current device profile is
     *  never overwritten by an import. */
    private fun importBackupFrom(uri: Uri) {
        lifecycleScope.launch {
            val raw = runCatching {
                contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
            }.getOrNull()
            val decoded = raw?.let { BackupCodec.decode(it) } ?: return@launch
            pendingImportData = decoded
        }
    }

    @Composable
    private fun MainContent(
        themeSettings: ThemeSettings,
        currentAppearance: ThemeSettings,
        /**
         * Appearance changes go through here rather than writing DataStore
         * directly, so the eclipse can cover the recomposition. The [Offset]
         * is where the user tapped — the curtain wipes out from that exact
         * point, which is what makes the transition feel caused rather than
         * merely triggered.
         */
        onAppearanceChanged: (Offset, ThemeSettings) -> Unit
    ) {
        // Forward an "External EQ" launch to the service once it's bound.
        LaunchedEffect(audioService, pendingExternalSession) {
            val pending = pendingExternalSession
            val service = audioService
            if (pending != null && service != null) {
                service.attachExternalSession(pending.first, pending.second)
                pendingExternalSession = null
            }
        }
        val sessionId by audioService?.audioSessionId?.collectAsState(initial = null) ?: remember { mutableStateOf(null) }
        val activePackageName by audioService?.activeAppLabel?.collectAsState(initial = null) ?: remember { mutableStateOf(null) }
        val currentOutputDevice by audioService?.currentOutputDevice?.collectAsState(initial = "Phone Speaker") ?: remember { mutableStateOf("Phone Speaker") }
        val graphicEqStashed by (audioService?.graphicEqStash?.collectAsState(initial = null) ?: remember { mutableStateOf<FloatArray?>(null) })
        val masterEnabled by audioService?.masterEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val dspBypassed by audioService?.dspBypassed?.collectAsState(initial = true) ?: remember { mutableStateOf(true) }
        val preGainDb by audioService?.preGainDb?.collectAsState(initial = 0f) ?: remember { mutableFloatStateOf(0f) }
        val postGainDb by audioService?.postGainDb?.collectAsState(initial = 0f) ?: remember { mutableFloatStateOf(0f) }
        val hiResUpscalerEnabled by audioService?.hiResUpscalerEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val hdrDynamicsEnabled by audioService?.hdrDynamicsEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val hdrMode = audioService?.hdrMode?.collectAsState(initial = HdrMode.Restoration)?.value ?: HdrMode.Restoration
        val dbfbMode by audioService?.dbfbMode?.collectAsState(initial = DbfbMode.Off) ?: remember { mutableStateOf(DbfbMode.Off) }
        val surroundMode by audioService?.surroundMode?.collectAsState(initial = SurroundMode.Off) ?: remember { mutableStateOf(SurroundMode.Off) }
        val bandGains by audioService?.bandGains?.collectAsState(initial = FloatArray(EqBands.count)) ?: remember { mutableStateOf(FloatArray(EqBands.count)) }
        val fineBandGains by audioService?.fineBandGainsFlow?.collectAsState(initial = FloatArray(com.jadoo.amp.audio.FineEqBands.count))
            ?: remember { mutableStateOf(FloatArray(com.jadoo.amp.audio.FineEqBands.count)) }
        val advancedEq by audioService?.advancedEq?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val advancedEqUnavailable by audioService?.advancedEqUnavailable?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val userPresets by eqPresetPreferences.presets.collectAsState(initial = emptyList())
        val parametricPresets by parametricPresetPreferences.presets.collectAsState(initial = emptyList())
        // Analog Bass
        val analogBassEnabled by audioService?.analogBassEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val analogBassDrive by audioService?.analogBassDrive?.collectAsState(initial = 0.4f) ?: remember { mutableFloatStateOf(0.4f) }
        val analogBassWarmth by audioService?.analogBassWarmth?.collectAsState(initial = 0.7f) ?: remember { mutableFloatStateOf(0.7f) }
        val analogBassDrift by audioService?.analogBassDrift?.collectAsState(initial = 0.2f) ?: remember { mutableFloatStateOf(0.2f) }
        val analogBassPultecBoost by audioService?.analogBassPultecBoost?.collectAsState(initial = 0.5f) ?: remember { mutableFloatStateOf(0.5f) }
        val analogBassPultecCut by audioService?.analogBassPultecCut?.collectAsState(initial = 0.3f) ?: remember { mutableFloatStateOf(0.3f) }
        val analogBassPultecFreqIndex by audioService?.analogBassPultecFreqIndex?.collectAsState(initial = 2) ?: remember { mutableIntStateOf(2) }

        // Tube Warmth
        val tubeWarmthEnabled by audioService?.tubeWarmthEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val tubeWarmthIntensity by audioService?.tubeWarmthIntensity?.collectAsState(initial = 0.5f) ?: remember { mutableFloatStateOf(0.5f) }

        // Mobile Bass
        val mobileBassEnabled by audioService?.mobileBassEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val mobileBassIntensity by audioService?.mobileBassIntensity?.collectAsState(initial = 0.5f) ?: remember { mutableFloatStateOf(0.5f) }

        // Harmonic Exciter
        val harmonicExciterEnabled by audioService?.harmonicExciterEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val harmonicExciterIntensity by audioService?.harmonicExciterIntensity?.collectAsState(initial = 0.5f) ?: remember { mutableFloatStateOf(0.5f) }

        // Device Type
        val deviceType by audioService?.deviceType?.collectAsState(initial = com.jadoo.amp.audio.DeviceType.General) ?: remember { mutableStateOf(com.jadoo.amp.audio.DeviceType.General) }

        // Loudness Contour (ISO 226)
        val loudnessEnabled by audioService?.loudnessEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val loudnessAmount by audioService?.loudnessAmount?.collectAsState(initial = 0.7f) ?: remember { mutableFloatStateOf(0.7f) }
        val loudnessReferencePhon by audioService?.loudnessReferencePhon?.collectAsState(initial = 80f) ?: remember { mutableFloatStateOf(80f) }
        val loudnessCurrentPhon by audioService?.loudnessCurrentPhon?.collectAsState(initial = 80f) ?: remember { mutableFloatStateOf(80f) }

        // Gain staging
        val preciseGainStaging by audioService?.preciseGainStaging?.collectAsState(initial = true) ?: remember { mutableStateOf(true) }
        val keepFullLoudness by audioService?.keepFullLoudness?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val gainBudgetDb by audioService?.gainBudgetDb?.collectAsState(initial = 0f) ?: remember { mutableFloatStateOf(0f) }
        val autoTrimDb by audioService?.autoTrimDb?.collectAsState(initial = 0f) ?: remember { mutableFloatStateOf(0f) }
        val bluetoothFullScale by audioService?.bluetoothFullScale?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val btTipDismissed by onboardingPreferences.btHeadroomTipDismissed.collectAsState(initial = true)
        val selectedPresetName by audioService?.selectedPresetName?.collectAsState(initial = "") ?: remember { mutableStateOf("") }
        val responseCurveDb by audioService?.responseCurveDb?.collectAsState(initial = FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size)) ?: remember { mutableStateOf(FloatArray(DpResponse.DISPLAY_FREQUENCIES_HZ.size)) }
        val autoEqProfileName by audioService?.autoEqProfileName?.collectAsState(initial = "") ?: remember { mutableStateOf("") }
        val hearPrintEnabled by audioService?.hearPrintEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val hearPrintStrength by audioService?.hearPrintStrength?.collectAsState(initial = 0.5f) ?: remember { mutableFloatStateOf(0.5f) }
        val hearPrintProfile by audioService?.hearPrintProfile?.collectAsState(initial = null) ?: remember { mutableStateOf(null) }
        val hearPrintCurve by audioService?.hearPrintCurveFlow?.collectAsState(initial = FloatArray(EqBands.count))
            ?: remember { mutableStateOf(FloatArray(EqBands.count)) }
        val hearPrintEarDiff by audioService?.hearPrintEarDiffFlow?.collectAsState(initial = FloatArray(EqBands.count))
            ?: remember { mutableStateOf(FloatArray(EqBands.count)) }
        val tasteLibrary by audioService?.tasteLibrary?.collectAsState(initial = com.jadoo.amp.audio.Taste.Library())
            ?: remember { mutableStateOf(com.jadoo.amp.audio.Taste.Library()) }
        val tasteCurve by audioService?.tasteCurveFlow?.collectAsState(initial = FloatArray(EqBands.count))
            ?: remember { mutableStateOf(FloatArray(EqBands.count)) }

        // Per-app profiles — activePackageName above is the human-readable
        // label; the raw package is what keys a profile, so it's collected
        // separately rather than reverse-resolved from the label.
        val activeAppPackage by audioService?.activePackageName?.collectAsState(initial = null) ?: remember { mutableStateOf(null) }
        val perAppProfileActive by audioService?.perAppProfileActive?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val perAppProfilePackages by audioService?.perAppProfilePackages?.collectAsState(initial = emptySet()) ?: remember { mutableStateOf(emptySet<String>()) }

        // Remotely updatable content (Lane A)
        val remoteContent by audioService?.remoteContent?.collectAsState(initial = com.jadoo.amp.update.RemoteContent.EMPTY) ?: remember { mutableStateOf(com.jadoo.amp.update.RemoteContent.EMPTY) }

        // Digital Filters
        val digitalFilterBandStates by audioService?.digitalFilterBandStates?.collectAsState(initial = emptyList()) ?: remember { mutableStateOf(emptyList()) }
        val digitalFilterEnabled by audioService?.digitalFilterEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }

        // SBC Enhancement + custom profiles
        val sbcModeEnabled by audioService?.sbcModeEnabled?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
        val sbcStyle by audioService?.sbcStyle?.collectAsState(initial = com.jadoo.amp.audio.SbcStyle.New) ?: remember { mutableStateOf(com.jadoo.amp.audio.SbcStyle.New) }
        val customProfileNames by (audioService?.customProfileNames?.collectAsState(initial = emptyList()) ?: remember { mutableStateOf(emptyList<String>()) })

        // Preset packs delivered over the content channel (Lane A) appear
        // alongside the user's own saved presets. A user preset with the same
        // name always wins — someone who saved "Late Night" themselves must
        // not have it silently replaced by a remote curve of the same name.
        val savedPresets = remember(userPresets, remoteContent) {
            val userNames = userPresets.map { it.name }.toSet()
            userPresets + remoteContent.presets
                .filter { it.name !in userNames }
                .map { SavedEqPreset(it.name, it.gains) }
        }

        // Import profile naming dialog
        val pendingImport = pendingImportData
        if (pendingImport != null) {
            var profileName by remember(pendingImport) { mutableStateOf("") }
            var nameError by remember(pendingImport) { mutableStateOf<String?>(null) }
            JadooAlertDialog(
                onDismissRequest = { pendingImportData = null },
                title = {
                    Text(stringResource(
                        if (pendingImport.allSettings != null) R.string.shr_restore_title else R.string.shr_import_title
                    ))
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val allSettings = pendingImport.allSettings
                        if (allSettings != null) {
                            Text(stringResource(R.string.shr_restore_all_body))
                            FilledTonalButton(
                                onClick = {
                                    lifecycleScope.launch {
                                        val service = audioService
                                        service?.cancelPendingSave()
                                        FullBackup.restore(applicationContext, allSettings)
                                        pendingImport.eqPresets.forEach { eqPresetPreferences.savePreset(it.name, it.gains) }
                                        pendingImport.parametricPresets.forEach {
                                            parametricPresetPreferences.savePreset(it.name, it.preampDb, it.bands)
                                        }
                                        service?.reloadAfterRestore()
                                        pendingImportData = null
                                        android.widget.Toast.makeText(
                                            this@MainActivity, R.string.shr_restore_done, android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        val language = pendingImport.language
                                        if (language != AppLocale.selectedTag(this@MainActivity)) {
                                            AppLocale.select(this@MainActivity, language)
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(stringResource(R.string.shr_restore_all)) }
                            Text(stringResource(R.string.shr_restore_or_save))
                        } else {
                            Text(stringResource(R.string.shr_import_body))
                        }
                        OutlinedTextField(
                            value = profileName,
                            onValueChange = { profileName = it; nameError = null },
                            label = { Text(stringResource(R.string.shr_import_name_label)) },
                            isError = nameError != null,
                            supportingText = nameError?.let { { Text(it) } },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val name = profileName.trim()
                        if (name.isBlank()) { nameError = this@MainActivity.getString(R.string.shr_import_name_empty); return@TextButton }
                        lifecycleScope.launch {
                            val exists = audioService?.profileExists(name) ?: false
                            if (exists) {
                                nameError = this@MainActivity.getString(R.string.shr_import_name_exists)
                            } else {
                                audioService?.saveAsCustomProfile(name, pendingImport.sessionState)
                                pendingImport.eqPresets.forEach { preset ->
                                    eqPresetPreferences.savePreset(preset.name, preset.gains)
                                }
                                pendingImport.parametricPresets.forEach { preset ->
                                    parametricPresetPreferences.savePreset(preset.name, preset.preampDb, preset.bands)
                                }
                                pendingImportData = null
                            }
                        }
                    }) { Text(stringResource(R.string.shr_save)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingImportData = null }) { Text(stringResource(R.string.shr_cancel)) }
                }
            )
        }

        // Export/import: SAF pickers write/read a single JSON backup file
        // holding every setting: all output devices, per-app and custom
        // profiles, both preset lists, appearance and language — see
        // BackupCodec and FullBackup.
        val exportLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            val service = audioService ?: return@rememberLauncherForActivityResult
            if (uri == null) return@rememberLauncherForActivityResult
            lifecycleScope.launch {
                service.persistNow()
                val json = BackupCodec.encode(
                    state = service.exportSessionState(),
                    presets = eqPresetPreferences.presets.first(),
                    parametricPresets = parametricPresetPreferences.presets.first(),
                    allSettings = FullBackup.snapshot(applicationContext),
                    language = AppLocale.selectedTag(this@MainActivity)
                )
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                }
            }
        }
        val importLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) importBackupFrom(uri) }

        // Consumes a .json backup shared via "Share to JadOO DSP" or tapped
        // directly in a file manager (see handleIncomingBackupIntent) — runs
        // it through the same import path as the in-app picker above, once
        // audioService is actually bound.
        LaunchedEffect(audioService, pendingPowerToggle) {
            val service = audioService ?: return@LaunchedEffect
            if (pendingPowerToggle) {
                pendingPowerToggle = false
                service.setMasterPower(!service.masterEnabled.value)
            }
        }
        val currentDeviceKey by audioService?.currentDeviceKeyFlow?.collectAsState() ?: remember { mutableStateOf("speaker") }
        val deviceProfiles by audioService?.deviceProfiles?.collectAsState(initial = emptyList()) ?: remember { mutableStateOf(emptyList<Pair<String, String>>()) }

        LaunchedEffect(audioService, pendingBackupUri) {
            val uri = pendingBackupUri
            if (uri != null && audioService != null) {
                importBackupFrom(uri)
                pendingBackupUri = null
            }
        }

        DashboardScreen(
            sessionId = sessionId,
            isAttached = sessionId != null,
            activePackageName = activePackageName,
            currentOutputDevice = currentOutputDevice,
            masterEnabled = masterEnabled,
            dspBypassed = dspBypassed,
            preGainDb = preGainDb,
            postGainDb = postGainDb,
            hiResUpscalerEnabled = hiResUpscalerEnabled,
            hdrDynamicsEnabled = hdrDynamicsEnabled,
            hdrMode = hdrMode,
            dbfbMode = dbfbMode,
            surroundMode = surroundMode,
            bandGains = bandGains,
            // Analog Bass
            analogBassEnabled = analogBassEnabled,
            analogBassDrive = analogBassDrive,
            analogBassWarmth = analogBassWarmth,
            analogBassDrift = analogBassDrift,
            analogBassPultecBoost = analogBassPultecBoost,
            analogBassPultecCut = analogBassPultecCut,
            analogBassPultecFreqIndex = analogBassPultecFreqIndex,
            // Tube Warmth
            tubeWarmthEnabled = tubeWarmthEnabled,
            tubeWarmthIntensity = tubeWarmthIntensity,
            // Mobile Bass
            mobileBassEnabled = mobileBassEnabled,
            mobileBassIntensity = mobileBassIntensity,
            // Harmonic Exciter
            harmonicExciterEnabled = harmonicExciterEnabled,
            harmonicExciterIntensity = harmonicExciterIntensity,
            deviceType = deviceType,
            // Loudness Contour
            loudnessEnabled = loudnessEnabled,
            loudnessAmount = loudnessAmount,
            loudnessReferencePhon = loudnessReferencePhon,
            loudnessCurrentPhon = loudnessCurrentPhon,
            // Gain staging
            preciseGainStaging = preciseGainStaging,
            keepFullLoudness = keepFullLoudness,
            gainBudgetDb = gainBudgetDb,
            autoTrimDb = autoTrimDb,
            showBluetoothHeadroomTip = bluetoothFullScale && !btTipDismissed,
            onDismissBluetoothHeadroomTip = {
                lifecycleScope.launch { onboardingPreferences.dismissBtHeadroomTip() }
            },
            selectedPresetName = selectedPresetName,
            responseCurveDb = responseCurveDb,
            autoEqProfileName = autoEqProfileName,
            // Per-app profiles
            activeAppPackage = activeAppPackage,
            perAppProfileActive = perAppProfileActive,
            perAppProfilePackages = perAppProfilePackages,
            // Content channel
            // Digital Filters
            digitalFilterEnabled = digitalFilterEnabled,
            digitalFilterBandStates = digitalFilterBandStates,
            savedPresets = savedPresets,
            defaultEqPresets = remember(remoteContent) { remoteContent.presets.map { SavedEqPreset(it.name, it.gains) } },
            hearPrint = audioService?.let { service ->
                com.jadoo.amp.ui.HearPrintUi(
                    enabled = hearPrintEnabled,
                    strength = hearPrintStrength,
                    profile = hearPrintProfile,
                    curve = hearPrintCurve,
                    earDiff = hearPrintEarDiff,
                    onSpeaker = currentOutputDevice == "Phone Speaker",
                    onEnabledChange = service::setHearPrintEnabled,
                    onStrengthChange = service::setHearPrintStrength,
                    onCompare = service::setHearPrintCompare,
                    onSave = service::saveHearPrintProfile,
                    onDelete = service::deleteHearPrintProfile,
                    beginTest = service::beginHearPrintTest,
                    endTest = service::endHearPrintTest,
                    tasteLibrary = tasteLibrary,
                    tasteCurve = tasteCurve,
                    onTastePreview = service::setTastePreview,
                    onSaveTaste = service::saveTaste,
                    onSelectTaste = service::selectTaste,
                    onRenameTaste = service::renameTaste,
                    onDeleteTaste = service::deleteTaste,
                    isMusicPlaying = service::isMusicPlaying,
                    outputKey = currentOutputDevice,
                    onDisableBoth = service::disableHearPrintAndTaste
                )
            },
            // currentAppearance, NOT themeSettings — themeSettings is the raw
            // DataStore-collected value, which only catches up to a toggle
            // once the async write's Flow re-emits. Reading it here made the
            // Appearance switches (Pure Black in particular) render one beat
            // behind the tap: a toggle's visual effect (via applyThemeAnimated)
            // landed immediately, but the switch's own `checked` prop stayed on
            // the stale value and snapped back on the next recomposition,
            // reading as "didn't take" until a second toggle happened to land
            // after the DataStore flow had caught up. currentAppearance is
            // exactly what onThemeModeChanged/onAmoledChanged/etc already use
            // as their write-side base below — using it here too makes reads
            // and writes agree.
            themeSettings = currentAppearance,
            dumpPermissionEnabled = dumpPermissionEnabled,
            onMasterPowerToggled = { enabled ->
                audioService?.setMasterPower(enabled)
            },
            onPreGainChanged = { gain ->
                audioService?.setPreGain(gain)
            },
            onPostGainChanged = { gain ->
                audioService?.setPostGain(gain)
            },
            onHiResUpscalerToggled = { enabled ->
                audioService?.setHiResUpscalerEnabled(enabled)
            },
            onHdrDynamicsToggled = { enabled ->
                audioService?.setHdrDynamicsEnabled(enabled)
            },
            onHdrModeChanged = { mode ->
                audioService?.setHdrMode(mode)
            },
            onDbfbModeChanged = { mode ->
                audioService?.setDbfbMode(mode)
            },
            onSurroundModeChanged = { mode ->
                audioService?.setSurroundMode(mode)
                if (mode == com.jadoo.amp.audio.SurroundMode.Front) {
                    audioService?.setAnalogBassEnabled(false)
                }
            },
            onBandLevelChanged = { band, level ->
                audioService?.setManualBandGain(band, level)
            },
            onPresetSelected = { gains ->
                audioService?.applyPreset(gains)
            },
            graphicEqOff = graphicEqStashed != null,
            onGraphicEqEnabledChanged = { on -> audioService?.setGraphicEqEnabled(on) },
            advancedEq = advancedEq,
            advancedEqUnavailable = advancedEqUnavailable,
            fineBandGains = fineBandGains,
            onAdvancedEqChanged = { on -> audioService?.setAdvancedEq(on) },
            onFineBandLevelChanged = { band, level -> audioService?.setFineBandGain(band, level) },
            onFinePresetSelected = { gains -> audioService?.applyFinePreset(gains) },
            onSavePreset = { name, gains ->
                lifecycleScope.launch {
                    eqPresetPreferences.savePreset(name, gains)
                }
            },
            onDeletePreset = { name ->
                lifecycleScope.launch {
                    eqPresetPreferences.deletePreset(name)
                }
            },
            parametricPresets = parametricPresets,
            onSaveParametricPreset = { name, preamp ->
                // The bank is read from the service at save time, not from the screen.
                audioService?.let { service ->
                    val bands = service.parametricBandsSnapshot()
                    lifecycleScope.launch { parametricPresetPreferences.savePreset(name, preamp, bands) }
                }
            },
            onLoadParametricPreset = { preset ->
                audioService?.applyParametricPreset(preset.bands, preset.preampDb)
            },
            onDeleteParametricPreset = { name ->
                lifecycleScope.launch { parametricPresetPreferences.deletePreset(name) }
            },
            // Analog Bass callbacks
            onAnalogBassEnabledChanged = { enabled ->
                audioService?.setAnalogBassEnabled(enabled)
            },
            onAnalogBassDriveChanged = { value ->
                audioService?.setAnalogBassDrive(value)
            },
            onAnalogBassWarmthChanged = { value ->
                audioService?.setAnalogBassWarmth(value)
            },
            onAnalogBassDriftChanged = { value ->
                audioService?.setAnalogBassDrift(value)
            },
            onAnalogBassPultecBoostChanged = { value ->
                audioService?.setAnalogBassPultecBoost(value)
            },
            onAnalogBassPultecCutChanged = { value ->
                audioService?.setAnalogBassPultecCut(value)
            },
            onAnalogBassPultecFreqIndexChanged = { index ->
                audioService?.setAnalogBassPultecFreqIndex(index)
            },
            onTubeWarmthEnabledChanged = { enabled ->
                audioService?.setTubeWarmthEnabled(enabled)
            },
            onTubeWarmthIntensityChanged = { value ->
                audioService?.setTubeWarmthIntensity(value)
            },
            onMobileBassEnabledChanged = { enabled ->
                audioService?.setMobileBassEnabled(enabled)
            },
            onMobileBassIntensityChanged = { value ->
                audioService?.setMobileBassIntensity(value)
            },
            onHarmonicExciterEnabledChanged = { enabled ->
                audioService?.setHarmonicExciterEnabled(enabled)
            },
            onHarmonicExciterIntensityChanged = { value ->
                audioService?.setHarmonicExciterIntensity(value)
            },
            onDeviceTypeChanged = { type ->
                audioService?.setDeviceType(type)
            },
            onDigitalFilterEnabledChanged = { enabled ->
                audioService?.setDigitalFilterEnabled(enabled)
            },
            onDigitalFilterBandEnabledChanged = { index, enabled ->
                audioService?.setDigitalFilterBandEnabled(index, enabled)
            },
            onDigitalFilterBandTypeChanged = { index, type ->
                audioService?.setDigitalFilterBandType(index, type)
            },
            onDigitalFilterBandFrequencyChanged = { index, freq ->
                audioService?.setDigitalFilterBandFrequency(index, freq)
            },
            onDigitalFilterBandGainChanged = { index, gain ->
                audioService?.setDigitalFilterBandGain(index, gain)
            },
            onDigitalFilterBandQChanged = { index, q ->
                audioService?.setDigitalFilterBandQ(index, q)
            },
            // Each of these persists the change AND plays the eclipse. The
            // persist is fire-and-forget; what the user sees is driven by
            // onAppearanceChanged committing the new settings mid-animation.
            onThemeModeChanged = { origin, mode ->
                lifecycleScope.launch { themePreferences.setMode(mode) }
                onAppearanceChanged(origin, currentAppearance.copy(mode = mode))
            },
            onToneModeChanged = { origin, tone ->
                lifecycleScope.launch { themePreferences.setTone(tone) }
                onAppearanceChanged(origin, currentAppearance.copy(tone = tone))
            },
            onBackdropChanged = { origin, backdrop ->
                lifecycleScope.launch { themePreferences.setBackdrop(backdrop) }
                onAppearanceChanged(origin, currentAppearance.copy(backdrop = backdrop))
            },
            onUiStyleChanged = { origin, style ->
                lifecycleScope.launch { themePreferences.setUiStyle(style) }
                onAppearanceChanged(origin, currentAppearance.copy(uiStyle = style))
            },
            hapticsEnabled = themeSettings.haptics,
            onHapticsChanged = { on -> lifecycleScope.launch { themePreferences.setHaptics(on) } },
            lowPowerEnabled = themeSettings.lowPower,
            onLowPowerChanged = { on -> lifecycleScope.launch { themePreferences.setLowPower(on) } },
            devicesUi = audioService?.let { service ->
                com.jadoo.amp.ui.DevicesUi(
                    profiles = deviceProfiles,
                    currentKey = currentDeviceKey,
                    onUseHere = service::copyDeviceProfileToCurrent,
                    onForget = service::forgetDevice
                )
            },
            openScreenRequest = pendingOpenScreen,
            onOpenScreenHandled = { pendingOpenScreen = null },
            onSeedColorChanged = { origin, color ->
                lifecycleScope.launch { themePreferences.setSeedColor(color.toArgb()) }
                onAppearanceChanged(origin, currentAppearance.copy(seedColor = color.toArgb()))
            },
            onResetDigitalFilterBands = {
                audioService?.resetDigitalFilterBands()
            },
            onApplyAutoEq = { profile, name ->
                audioService?.applyAutoEqProfile(profile, name)
            },
            onExportSettings = {
                val timestamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                exportLauncher.launch("jadoo-dsp-backup-$timestamp.json")
            },
            onImportSettings = {
                importLauncher.launch(arrayOf("application/json"))
            },
            buildDiagnostics = {
                DiagnosticsReport.build(this@MainActivity, audioService?.exportSessionState())
            },
            // SBC Enhancement
            sbcModeEnabled = sbcModeEnabled,
            onSbcModeEnabledChanged = { audioService?.setSbcModeEnabled(it) },
            sbcStyle = sbcStyle,
            onSbcStyleChanged = { audioService?.setSbcStyle(it) },
            // Custom profiles
            savedProfileNames = customProfileNames,
            onLoadProfile = { name -> audioService?.loadCustomProfile(name) },
            onDeleteProfile = { name -> audioService?.deleteCustomProfile(name) },
            // Loudness Contour
            onLoudnessEnabledChanged = { audioService?.setLoudnessEnabled(it) },
            onLoudnessAmountChanged = { audioService?.setLoudnessAmount(it) },
            onLoudnessReferencePhonChanged = { audioService?.setLoudnessReferencePhon(it) },
            // Gain staging
            onPreciseGainStagingChanged = { audioService?.setPreciseGainStaging(it) },
            onKeepFullLoudnessChanged = { audioService?.setKeepFullLoudness(it) },
            onSelectedPresetNameChanged = { audioService?.setSelectedPresetName(it) },
            // Per-app profiles
            onPerAppProfileToggled = { pkg, enabled ->
                audioService?.setPerAppProfileEnabled(pkg, enabled)
            },
            // Content channel
        )
    }

    @Composable
    private fun PermissionsErrorCard() {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            JadooCard(
                modifier = Modifier.padding(32.dp),
                containerColor = MaterialTheme.colorScheme.errorContainer
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.shr_perm_title),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.shr_perm_body),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }

    private fun checkPermissions(): Boolean {
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, POST_NOTIFICATIONS_PERMISSION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return notifGranted
    }

    /**
     * Asked once. Some ROMs (vivo, and others) have their own "allow background
     * activity" switch that never adds the app to Android's exemption list, so
     * isIgnoringBatteryOptimizations stays false even after the user allowed
     * it there. Asking on every launch then nagged forever; one answer, either
     * way, is enough.
     */
    private fun shouldRequestBatteryOptimizationExemption(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) return false
        return !getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BATTERY_ASKED, false)
    }

    private fun markBatteryPromptAnswered() {
        getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BATTERY_ASKED, true).apply()
    }

    /**
     * The one-tap exemption prompt needs REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
     * which the github flavor declares. Without it (it can be revoked), the
     * system's battery-optimization list opens and the user picks "Don't
     * optimize" there.
     */
    private fun canRequestBatteryExemptionDirectly(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        ) == PackageManager.PERMISSION_GRANTED

    private fun requestBatteryOptimizationExemption() {
        val intent = if (canRequestBatteryExemptionDirectly()) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
        } else {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // A few OEM ROMs strip the battery-optimization screens entirely.
            Log.w("MainActivity", "No battery optimization settings screen: ${e.message}")
        }
    }

    private fun refreshDumpPermission() {
        dumpPermissionEnabled = ContextCompat.checkSelfPermission(
            this, "android.permission.DUMP"
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalEqIntent(intent)
        handleIncomingBackupIntent(intent)
        handleOpenScreenIntent(intent)
    }

    /** Widget taps and launcher shortcuts: open a screen, or toggle power. */
    private fun handleOpenScreenIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_OPEN_SCREEN -> pendingOpenScreen = intent.getStringExtra(EXTRA_SCREEN)
            ACTION_SHORTCUT_POWER -> pendingPowerToggle = true
        }
    }

    /**
     * Handles ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL — sent by music apps'
     * "External EQ" / "Audio effects" picker. Stashes the session info so the
     * MainContent LaunchedEffect can forward it once audioService is bound.
     */
    private fun handleExternalEqIntent(intent: Intent?) {
        if (intent?.action != AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL) return
        val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)
        val packageName = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
        pendingExternalSession = sessionId to packageName
    }

    /**
     * Handles a .json backup shared via "Share to JadOO DSP" (ACTION_SEND)
     * or tapped directly in a file manager (ACTION_VIEW). Stashes the URI so
     * the MainContent LaunchedEffect can run it through the same
     * BackupCodec import path as the in-app picker once audioService is bound.
     */
    private fun handleIncomingBackupIntent(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            Intent.ACTION_VIEW -> intent.data
            else -> null
        } ?: return
        pendingBackupUri = uri
    }


    override fun onResume() {
        super.onResume()
        // Re-check every time the user returns so DUMP status updates after ADB grant
        refreshDumpPermission()
        // Battery saver / a display-mode change while backgrounded can drop
        // the window off its preferred mode; cheap to re-assert on resume.
        requestHighestRefreshRate()
    }

    /**
     * Opts this window into the display's highest available refresh rate at
     * the current resolution.
     *
     * Android caps a window to 60Hz by default unless it explicitly asks for
     * more — on a 90/120Hz-capable phone, that alone makes every scroll and
     * animation look less smooth than the hardware can actually do,
     * regardless of how cheap the Compose work driving them is. This is a
     * one-time window attribute, not a per-frame cost.
     *
     * `Display.getSupportedModes()` returns every resolution/refresh-rate
     * combination the panel supports; filtering to modes matching the
     * CURRENT resolution (rather than just the highest refresh rate overall)
     * avoids requesting a mode that would also silently change resolution.
     * `Context.getDisplay()` is the correct accessor from API 30 on;
     * `windowManager.defaultDisplay` (deprecated, but still the only route)
     * is needed below that — this app's minSdk is 28.
     */
    private fun requestHighestRefreshRate() {
        try {
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val currentMode = display.mode ?: return
            val bestMode = display.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return
            if (bestMode.refreshRate <= currentMode.refreshRate) return
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = bestMode.modeId
            }
        } catch (_: Exception) {
            // Best-effort — worst case the window stays at its current mode.
        }
    }

    companion object {
        const val ACTION_OPEN_SCREEN = "com.jadoo.amp.action.OPEN_SCREEN"
        const val ACTION_SHORTCUT_POWER = "com.jadoo.amp.action.SHORTCUT_POWER"
        const val EXTRA_SCREEN = "screen"
        const val SCREEN_PEQ = "peq"
        const val SCREEN_DEVICES = "devices"
        const val SCREEN_CHAIN = "chain"
        private const val UI_PREFS = "jadoo_ui"
        private const val KEY_BATTERY_ASKED = "battery_prompt_answered"
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
    }
}

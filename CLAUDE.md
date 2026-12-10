# JadOO DSP — working rules

@HARD_RULES.md

**Read `HARD_RULES.md` first. It overrides everything below and everything else.**

Android audio app (Kotlin, Jetpack Compose) that processes all audio through
Android's built-in DynamicsProcessing and LoudnessEnhancer on the output mix
(session 0). Non-root. One build flavor, `github` (self-updater, AutoEQ),
distributed as a signed APK through GitHub Releases. There is no Play Store build.

**Before changing anything that affects sound, read `docs/DSP_SOP.md`.** It
has the engine facts, the feature reference and the checklists. The rules
below are the non-negotiable part.

## Engine rules

1. **Verify engine behaviour in AOSP source** (`frameworks/av/media/libeffects/dynamicsproc/dsp/DPFrequency.cpp`, `.../loudness/dsp/core/dynamic_range_compression.cpp`), not in code comments. Several comments here were wrong.
2. **DP works in FFT bins.** Frame is `DpResponse.FRAME_DURATION_MS` (2048 block, ~21 Hz bins). A band covers bins up to `round(cutoff × block / rate)`; a band whose cutoff lands on an already-taken bin does nothing; a lower cutoff after a higher one re-processes bins. **Cutoffs strictly ascending, every band ≥ 1 bin** — `MbcPlanTest` and `DpResponseTest` must pass.
3. **Limiter and MBC detect block RMS, not peaks.** The limiter cannot prevent clipping. MBC `preGain` only changes detection. Nothing makes harmonics, saturation or cross-channel mixing — never claim or fake those.
4. **Clipping is handled per route.** Wired/speaker: the input trim `DspEngine.levelMatchTrimDb` (level-matched to bypass, minus the volume headroom); every new boost goes into `stageBoostDb` and `calculateGainBudget`. Bluetooth: `planBluetoothMbc` fades every boost out at its zone's hot level and only vocal-band EQ is trimmed; a new boost must land in the PreEQ or `bluetoothFeatureGainDb`, and the voice must never end up below bypass. **Never add gain after the limiter.**
5. **Bluetooth with absolute volume = full scale into JadOO.** Thresholds voiced on a wired route sit far below program level there, and a trim is heard as the feature lowering the volume. Always reason about and test that case.
6. **A band's gain starts where the previous band stopped.** Make sure a boosting band starts where intended (Hi-Res needs its 5.2 kHz safety band).
7. **The home-screen curve is read back from the engine** (`DspEngine.staticResponseDb`). A change that doesn't show there isn't reaching the engine.
8. **Text must match the DSP** — help sheets, subtitles, README.
9. **Voicing changes need the user's ears.** Moving bins, cutoffs, band order or frame size re-voices features: say so, list what to A/B, never claim "sounds better" untested.
10. **Known layout, accepted by ear (wired and speaker only; Bluetooth's plan has no such layout):** Analog Bass + DBFB together produce an out-of-order MBC layout (see `planMbc` header and the SOP). The user approved how it sounds on 2026-12-09; an earlier merged-layout fix sounded worse. Don't "fix" it; change it only if the user asks, and re-voice it with them.

## Workflow rules

- Never commit or push unless asked. On `master`, branch first if asked to commit.
- Build: `./gradlew -Dorg.gradle.java.home=<JDK 17> :app:testGithubDebugUnitTest :app:assembleGithubRelease`. The JDK path in `gradle.properties` may be stale — use a JDK 17.
- Finish by installing the release-signed APK with `adb install -r app/build/outputs/apk/github/release/JadOO-DSP-github-release.apk` and checking logcat (`DspEngine Attached … budget= trim=`) for crashes.
- Phone: never send taps/swipes unless JadOO is confirmed in the foreground; start the service/app with `am start` / `am start-foreground-service`, never `monkey` (it flips auto-rotate).
- Release process (GitHub release format, `versionCode: N` line, signer SHA-256 check): see the auto-memory `release-process` note; signer must be `ddb8508b…36e7`.
- Distribution is GitHub Releases only. There is no Play flavor, no Play policy to design around.

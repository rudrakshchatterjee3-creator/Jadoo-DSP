package com.jadoo.amp.audio

import android.content.Context
import androidx.annotation.StringRes
import com.jadoo.amp.R

/**
 * Physical output device type. Scales how much bass/treble boost every
 * device-aware feature (Analog Bass, DBFB, Mobile Bass, HiRes Upscaler,
 * Harmonic Exciter) is allowed to request, so the DSP never asks a driver for
 * more than it can actually reproduce.
 *
 * The two axes that matter are what a driver can physically move, not its
 * price tag directly: diaphragm size/type and enclosure/seal. Magnet material
 * (ferrite vs neodymium) is deliberately NOT modeled here, it affects motor
 * efficiency and weight, not frequency response. Surround-sound channel
 * counts (2.1/5.1/7.1) are also not modeled: this effect chain processes the
 * app's stereo session before it ever reaches a receiver's channel splitter,
 * so it has no visibility into downstream LFE/surround channels, a "7.1"
 * category here would be a label with no real effect behind it.
 *
 * Each type carries a bass and treble RANGE (worst realistic unit at that
 * type to best realistic unit), picked from measured driver behavior in the
 * literature:
 *  - Olive & Welti, "The Relationship Between Perception and Measurement of
 *    Headphone Sound Quality" (AES, 2012) and their follow-up in-ear target
 *    curve work: sealed in-ears get MORE low-end reinforcement from the ear
 *    canal seal than open/on-ear designs, and budget single-dynamic-driver
 *    IEMs are usually treble-limited while multi-driver (BA/planar tweeter)
 *    designs extend cleanly to 20kHz.
 *  - Toole, "Sound Reproduction: Loudspeakers, Rooms, and the Listening
 *    Experience", Ch. 4 & 13: small-cabinet loudspeakers are bass-extension-
 *    limited by enclosure volume regardless of price; real low-end extension
 *    needs cabinet volume a "compact" speaker doesn't have.
 *  - Eargle, "Loudspeaker Handbook": driver diaphragm size and enclosure
 *    design, not motor magnet material, set the achievable frequency range.
 *
 * A per-type "quality" slider (0=budget, 1=flagship) picks where inside that
 * range a specific unit sits, rather than needing one named tier per price
 * point.
 */
enum class DeviceType(
    val displayName: String,
    val bassRange: ClosedFloatingPointRange<Float>,
    val trebleRange: ClosedFloatingPointRange<Float>
) {
    // No device-specific scaling: every feature behaves exactly as it did
    // before this system existed. The escape hatch for anyone who doesn't
    // want device-aware tuning at all.
    General("General", 1f..1f, 1f..1f),

    // Sealed in-ear: ear-canal seal reinforces bass even on budget dynamic
    // drivers (Olive & Welti); treble varies hugely, single-driver budget
    // units roll off early, multi-driver/planar flagships extend cleanly.
    Iem("In-Ear Monitor", 0.6f..0.95f, 0.35f..0.9f),

    // Small pad, light seal, modest driver, the least forgiving type on both axes.
    OnEar("On-Ear Headphones", 0.4f..0.7f, 0.4f..0.75f),

    // Larger driver and better seal (closed) or genuine open-back extension (flagship planar).
    OverEar("Over-Ear Headphones", 0.5f..0.9f, 0.45f..0.9f),

    // No cabinet volume to speak of; bass is the weak axis by physics, not price.
    CompactSpeaker("Compact Speaker", 0.2f..0.55f, 0.5f..0.8f),

    // Real cabinet volume, often ported, benefits from Toole's boundary/room bass reinforcement.
    HomeSpeaker("Home Speaker", 0.6f..1f, 0.6f..0.95f),

    // The phone's own loudspeaker: a ~11x15 to 12x16 mm micro-driver in a
    // sealed box of about 1 cm3, resonance around 700-1000 Hz (Knowles
    // 11x15 datasheets: 800 Hz in a 1 cm3 box). Nothing useful below about
    // 150 Hz; bass boosts there only spend excursion the smart amplifier
    // then limits. Same bass ceiling as Mobile Bass uses (CompactSpeaker);
    // treble is the strong axis of a micro-driver. Only selectable on the
    // phone speaker route, and the only non-General type allowed there.
    PhoneSpeaker("Phone Speaker", 0.2f..0.55f, 0.85f..1f);

    /** Whether this type can be chosen on the phone speaker ([speaker]) or on any other output. */
    fun allowedOn(speaker: Boolean): Boolean =
        if (speaker) this == General || this == PhoneSpeaker else this != PhoneSpeaker

    /** Localized label; [displayName] stays English for logs and tests. */
    @get:StringRes
    val displayNameRes: Int
        get() = when (this) {
            General        -> R.string.aud_device_general
            Iem            -> R.string.aud_device_iem
            OnEar          -> R.string.aud_device_on_ear
            OverEar        -> R.string.aud_device_over_ear
            CompactSpeaker -> R.string.aud_device_compact_speaker
            HomeSpeaker    -> R.string.aud_device_home_speaker
            PhoneSpeaker   -> R.string.aud_device_phone_speaker
        }
}

/**
 * Display text for the output-device label produced by JadooDspService
 * (computeOutputDeviceKey): "Phone Speaker", "Wired Headphones", "USB Audio",
 * "USB: <name>", "Bluetooth", "Bluetooth: <name>". The raw English label is
 * also what the UI compares against and what prefixes get stripped from, so
 * keep using the raw label for logic and pass it through here only to show it.
 * Unknown labels come back unchanged.
 */
fun localizedOutputLabel(context: Context, label: String): String = when {
    label == "Phone Speaker" -> context.getString(R.string.aud_out_phone_speaker)
    label == "Wired Headphones" -> context.getString(R.string.aud_out_wired)
    label == "USB Audio" -> context.getString(R.string.aud_out_usb)
    label == "Bluetooth" -> context.getString(R.string.aud_out_bluetooth)
    label.startsWith("USB: ") -> context.getString(R.string.aud_out_usb_named, label.removePrefix("USB: "))
    label.startsWith("Bluetooth: ") ->
        context.getString(R.string.aud_out_bluetooth_named, label.removePrefix("Bluetooth: "))
    else -> label
}

private fun ClosedFloatingPointRange<Float>.lerp(t: Float): Float =
    start + (endInclusive - start) * t.coerceIn(0f, 1f)

/** Where a specific unit of [this] type sits, given a 0=budget..1=flagship quality tier. */
fun DeviceType.bassExtension(qualityTier: Float): Float = bassRange.lerp(qualityTier)
fun DeviceType.trebleExtension(qualityTier: Float): Float = trebleRange.lerp(qualityTier)

/**
 * Average tonal correction for a device class, in dB per [EqBands] band.
 *
 * Until now DeviceType had no sound of its own: it only scaled OTHER
 * features' boosts down (see bassExtension/trebleExtension), so with no bass
 * or treble feature enabled, choosing your actual device changed nothing at
 * all — and when it did do something, it only ever made things quieter than
 * leaving it on General. That is a restraint mechanism, not a device profile.
 *
 * These curves are the missing half: a correction toward neutral for what the
 * AVERAGE device of each class measurably does wrong. Summed into the PreEQ
 * alongside every other tonal shape, so it applies on its own, independent of
 * which features are on.
 *
 * What each curve corrects, and why:
 *
 *  - **IEM** — the canal seal already delivers low bass, so it needs no sub
 *    lift beyond a touch of extension; what budget single-dynamic units share
 *    is a mid-bass bloat around 160-250 Hz, the canal resonance near 2.5-4 kHz,
 *    a glare peak around 6.3 kHz, and an early top-octave rolloff.
 *  - **On-Ear** — the weakest seal of any type, so bass leaks out; the
 *    classic complaint is thin lows plus a 2.5 kHz honk from the small pad.
 *  - **Over-Ear** — closest to neutral already. Open-back designs give up
 *    sub-bass for their soundstage, which is the main thing worth restoring.
 *  - **Compact Speaker** — no sub-bass to ask for at all (see bassRange), a
 *    boxy 250-400 Hz cabinet signature, and it benefits from a little
 *    presence for intelligibility at low level.
 *  - **Home Speaker** — real cabinet plus room boundary reinforcement piles
 *    up around 63-160 Hz (Toole ch. 13); trimming that is what actually
 *    cleans up a room-placed speaker.
 *  - **General** — flat, by definition. The escape hatch for anyone who
 *    wants no device-aware behaviour of any kind stays exactly that.
 *
 * Deliberately modest — nothing here exceeds ±1.8 dB. This is a correction
 * for a class average, not a measured profile of one specific model (that is
 * what the headphone tuning in the content channel is for), and the spread
 * inside every class is wide enough that a bolder curve would be wrong more
 * often than right.
 *
 * [qualityTier] tapers the correction: a flagship unit is closer to neutral
 * out of the box AND more likely to be deliberately voiced, so it gets 60% of
 * the budget unit's correction rather than the full amount.
 */
fun DeviceType.correctionDb(bandIndex: Int, qualityTier: Float): Float {
    val curve = when (this) {
        DeviceType.General -> return 0f
        //                 25    40    63   100   160   250   400   630    1k  1.6k  2.5k    4k  6.3k   10k   16k
        DeviceType.Iem -> floatArrayOf(
            1.0f, 0.8f, 0.3f, 0.0f, -0.5f, -0.5f, -0.3f, 0.0f, 0.0f, 0.0f, -0.5f, -0.8f, -1.0f, 0.5f, 1.0f
        )
        DeviceType.OnEar -> floatArrayOf(
            1.5f, 1.8f, 1.5f, 1.0f, 0.5f, 0.0f, -0.5f, -0.5f, 0.0f, -0.5f, -1.0f, -0.5f, 0.0f, 0.5f, 1.0f
        )
        DeviceType.OverEar -> floatArrayOf(
            1.2f, 1.0f, 0.6f, 0.2f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -0.5f, -0.5f, -0.3f, 0.3f, 0.8f
        )
        DeviceType.CompactSpeaker -> floatArrayOf(
            0.0f, 0.0f, 0.5f, 1.0f, 0.5f, -1.0f, -1.5f, -0.5f, 0.0f, 0.5f, 0.5f, 0.0f, -0.5f, 0.0f, 0.0f
        )
        DeviceType.HomeSpeaker -> floatArrayOf(
            0.0f, -0.3f, -0.8f, -1.0f, -0.5f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.3f, 0.5f
        )
        // Not tapered by quality tier: it describes one class of driver.
        DeviceType.PhoneSpeaker -> return PHONE_SPEAKER_CURVE_DB.getOrElse(bandIndex) { 0f }
    }
    val raw = curve.getOrElse(bandIndex) { 0f }
    return raw * (1f - 0.4f * qualityTier.coerceIn(0f, 1f))
}

/**
 * The phone speaker's class curve, per [EqBands] band (25 Hz .. 16 kHz).
 *
 * Why each part, from what the hardware does:
 *  - **Below 125 Hz, cut (-12/-10/-7/-3 dB).** A micro-speaker in a ~1 cm3
 *    box plays almost nothing there, but the cone still moves for it: below
 *    resonance, excursion per volt is flat while output falls 12 dB/octave.
 *    That travel is what the phone's smart amplifier (TFA98xx, CS35L41,
 *    TAS2563, Awinic, or the SoC's own speaker protection) watches and
 *    limits, and the limiting is the pumping and "compressed bass" DXOMARK
 *    reports at high volume. Cutting it is inaudible and frees that room.
 *  - **200-500 Hz, +2 dB; 500-800 Hz, +1 dB.** The lowest region the
 *    driver still reproduces: body and the felt part of bass lines. It is
 *    paid for by the excursion freed above.
 *  - **800 Hz-3 kHz, 0.** The voice stays exactly at bypass level.
 *  - **4-6 kHz, -0.5 dB.** The front-chamber/port resonance region, where
 *    phone speakers turn harsh at top volume (DXOMARK S23/S24 Ultra,
 *    Zenfone 10 reviews).
 *  - **10 kHz +1.5, 16 kHz +1 dB.** Air, cheap for a micro-driver (tiny
 *    excursion) and what makes the change easy to hear.
 *
 * On the level-match weights the curve sums to -1.0 dB, so it never makes
 * the wired-style input trim fire; at less than full volume the lifts are
 * a real, audible gain. OEM speaker processing (vivo Super Audio, Dolby,
 * Dirac, MediaTek BesLoudness) runs as well and is not visible from here.
 *
 * Not voiced by ear yet: needs an A/B on the phone speaker.
 */
//                                              25     40    63    100  160  250  400  630   1k 1.6k 2.5k    4k  6.3k  10k  16k
internal val PHONE_SPEAKER_CURVE_DB = floatArrayOf(-12f, -10f, -7f, -3f, 0f, 2f, 2f, 1f, 0f, 0f, 0f, -0.5f, -0.5f, 1.5f, 1f)

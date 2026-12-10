package com.jadoo.amp.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * HearPrint: a personal PreEQ curve for each ear, from a short tone test.
 *
 * What it measures, honestly: the quietest level of each test tone the user
 * still hears, in dBFS, through THEIR phone, volume and headphones. Nothing
 * is calibrated, so this is not a hearing test and never reports dB HL. What
 * it can do is compare frequencies with each other: after the
 * normal-hearing threshold shape (ISO 226:2003 Tf) is taken out, what is left
 * is how this listener, with these headphones, hears each region relative to
 * their own midrange. Left and right are tested one at a time. Each ear is
 * anchored on its own midrange, so a difference in overall level between the
 * ears is never "corrected" (it would pull the image to one side); only the
 * shape differs, and by at most [MAX_EAR_DIFF_DB] at any pitch. That combined
 * "ear + headphone" picture is why a HearPrint is saved per output device,
 * like AutoEQ.
 *
 * The curve lifts what is heard less by a fraction of the difference (the
 * hearing-aid rule of thumb: about half; full compensation sounds harsh
 * because loudness grows faster above threshold), allows small cuts where
 * this ear/headphone pair is unusually sensitive, and is capped. It feeds
 * the PreEQ sum like every other tonal contributor, so gain staging (wired
 * trim, Bluetooth plan, limiter budget) and the home-screen curve cover it.
 *
 * The test itself (what plays next, mis-tap checks) is in [HearTestSession].
 *
 * Pure Kotlin, no Android types: unit tested in HearPrintTest.
 */
object HearPrint {

    /**
     * The grid results are stored on. 250 Hz – 12 kHz: below that an earbud's
     * seal dominates, above it no driver is consistent. Denser from 4 kHz up
     * (5 and 10 kHz), where the ear canal's resonance with an earbud in it sits
     * and differs most between people: its first peak can move by up to an
     * octave from ear to ear.
     */
    val TEST_FREQS_HZ = floatArrayOf(250f, 500f, 1000f, 2000f, 3000f, 4000f, 5000f, 6000f, 8000f, 10000f, 12000f)

    /**
     * Normal threshold of hearing at [TEST_FREQS_HZ], dB SPL — ISO 226:2003
     * Table 1 (Tf), log-frequency interpolated at 3, 6 and 12 kHz (the same
     * table LoudnessContour uses). Subtracted so normal ears get a flat curve.
     */
    val NORMAL_THRESHOLD_DB = floatArrayOf(11.4f, 4.4f, 2.4f, -1.3f, -5.6f, -5.4f, -1.5f, 4.4f, 12.6f, 13.9f, 12.6f)

    /**
     * The pitches actually played, in test order: 1 kHz first (easy, sets the
     * pace), up, then down. 3, 5 and 12 kHz are filled in from their
     * neighbours ([fillGaps]) to keep two ears within a few minutes.
     */
    val ORDER = intArrayOf(2, 3, 5, 7, 8, 9, 1, 0)

    /** The 1 kHz point, always measured twice. */
    const val CHECK_POINT = 2

    /**
     * Largest lift per test point. 250 and 500 Hz only 2 dB: at threshold
     * they mostly measure the earbud's seal, and lifting them makes the
     * sound thick and dark. 12 kHz 4 dB, since drivers and fit vary most there.
     */
    val MAX_BOOST_DB = floatArrayOf(2f, 2f, 6f, 6f, 6f, 6f, 6f, 6f, 6f, 5f, 4f)

    /**
     * Soft-detail lift (Bluetooth): on quiet passages a zone gets this much
     * more than HearPrint's static lift, fading back to the static lift well
     * before the loud moments (DspEngine.planBluetoothMbc). The hearing-aid
     * idea behind it: soft sounds need the most help, loud ones the least.
     * A share of the static curve, never a cut, capped.
     */
    const val SOFT_LIFT_SHARE = 0.5f
    const val SOFT_LIFT_MAX_DB = 4f

    fun softLift(curve: FloatArray): FloatArray =
        FloatArray(curve.size) { (curve[it] * SOFT_LIFT_SHARE).coerceIn(0f, SOFT_LIFT_MAX_DB) }

    /** Under this lift everywhere, the result is close to typical hearing: the screen says so. */
    const val SMALL_RESULT_DB = 1.5f

    /** Largest cut, for regions this ear/headphone pair hears unusually well. Below [NO_CUT_FROM_HZ] only. */
    const val MAX_CUT_DB = 3f

    /** From here up the curve never cuts: presence and air are never taken away. */
    const val NO_CUT_FROM_HZ = 1000f

    /** The low test points (below this) may never be lifted more than the treble (from [TREBLE_FROM_HZ]) on average. */
    const val LOW_BELOW_HZ = 1000f
    const val TREBLE_FROM_HZ = 2000f

    /** Default strength: the half-gain rule. */
    const val DEFAULT_STRENGTH = 0.5f

    /** 1 kHz retest further than this from the first run: the result is shaky. */
    const val RETEST_TOLERANCE_DB = 8f

    /** Tone level limits (dBFS). */
    const val MIN_LEVEL_DB = -100f
    const val MAX_LEVEL_DB = -6f

    /** Where the very first tone starts rising from, before anything is known. */
    const val FIRST_START_DB = -85f

    /** How far below the predicted threshold a tone starts: silent to the listener, without a long wait. */
    const val START_MARGIN_DB = 18f

    /** Rise of a test tone. Reaction time adds about the same few dB to every tone, which the anchor removes. */
    const val RAMP_DB_PER_SEC = 5f

    /** A tap this soon after the start (in dB of rise) is suspicious: the tone restarts from lower, once. */
    const val EARLY_DB = 4f

    /** How much lower a tone restarts after a suspiciously early tap. */
    const val EARLY_RESTART_DB = 15f

    /** Two readings of one tone further apart than this need a third. */
    const val AGREE_DB = 7f

    /** A reading this far from what its neighbours predict is measured again (end points get [END_OUTLIER_DB]). */
    const val OUTLIER_DB = 15f
    const val END_OUTLIER_DB = 20f

    /** A right-ear reading this far from the same pitch in the left ear is measured again. */
    const val EAR_GAP_DB = 20f

    /** At most this many odd-looking tones are re-checked per ear (the 1 kHz repeat is extra). */
    const val MAX_RECHECKS = 3

    /** Largest difference between the two ears' lift at one test pitch. */
    const val MAX_EAR_DIFF_DB = 4f

    /** Level of the volume-setting tone: set "soft but clear" there, thresholds land near -60 dBFS. */
    const val VOLUME_TONE_DB = -20f

    /** Raw result: the threshold per test frequency (dBFS) for each ear, NaN where not known. */
    data class Profile(
        val left: FloatArray,
        val right: FloatArray,
        /** |first 1 kHz - retest| per ear, NaN when there was no retest. */
        val retestLeftDb: Float = Float.NaN,
        val retestRightDb: Float = Float.NaN,
        val takenAtMillis: Long = 0L
    ) {
        /** Both 1 kHz repeats landed within tolerance. */
        val reliable: Boolean
            get() = listOf(retestLeftDb, retestRightDb).all { !it.isNaN() && it <= RETEST_TOLERANCE_DB }

        val complete: Boolean
            get() = listOf(left, right).all { ear -> ear.size == TEST_FREQS_HZ.size && ear.none { it.isNaN() } }

        override fun equals(other: Any?) = other is Profile && left.contentEquals(other.left) &&
            right.contentEquals(other.right) && retestLeftDb.equals(other.retestLeftDb) &&
            retestRightDb.equals(other.retestRightDb) && takenAtMillis == other.takenAtMillis
        override fun hashCode() = 31 * left.contentHashCode() + right.contentHashCode()
    }

    /**
     * Fills the NaN points of one ear from its measured ones: the loss
     * (threshold minus normal) is interpolated in log frequency, held beyond
     * the outermost measured point, and the point's own normal added back.
     */
    fun fillGaps(t: FloatArray): FloatArray {
        val known = t.indices.filter { !t[it].isNaN() }
        if (known.isEmpty()) return t.copyOf()
        fun loss(i: Int) = t[i] - NORMAL_THRESHOLD_DB[i]
        return FloatArray(t.size) { i ->
            if (!t[i].isNaN()) t[i] else {
                val lo = known.lastOrNull { it < i }
                val hi = known.firstOrNull { it > i }
                val filled = when {
                    lo == null -> loss(hi!!)
                    hi == null -> loss(lo)
                    else -> loss(lo) + (loss(hi) - loss(lo)) *
                        ((ln(TEST_FREQS_HZ[i]) - ln(TEST_FREQS_HZ[lo])) / (ln(TEST_FREQS_HZ[hi]) - ln(TEST_FREQS_HZ[lo])))
                }
                filled + NORMAL_THRESHOLD_DB[i]
            }
        }
    }

    /**
     * The rule before smoothing, per test point (dB). [strength] 0..1 is the
     * fraction of the measured difference that is made up (0.5 = half gain).
     * [preEqAtTestDb] is any headphone correction already in the chain at the
     * test points (AutoEQ): the test ran without it, so its share of the
     * measured shape is taken back out instead of corrected twice.
     */
    internal fun rawCompensation(thresholds: FloatArray, strength: Float, preEqAtTestDb: FloatArray? = null): FloatArray {
        val n = TEST_FREQS_HZ.size
        // A correction that lifts a region by g would have let the user hear
        // it g dB quieter: the threshold through it is t - g.
        val loss = FloatArray(n) { i ->
            thresholds[i] - NORMAL_THRESHOLD_DB[i] - (preEqAtTestDb?.getOrNull(i) ?: 0f)
        }
        // Anchor: the median at 500 Hz, 1 kHz and 2 kHz, where hearing is
        // usually best preserved and every headphone is most neutral.
        // Everything is lifted or cut relative to that.
        val anchor = median(floatArrayOf(loss[1], loss[2], loss[3]))
        val s = strength.coerceIn(0f, 1f)
        return FloatArray(n) { i ->
            if (loss[i].isNaN()) 0f else (s * (loss[i] - anchor)).coerceIn(-MAX_CUT_DB, MAX_BOOST_DB[i])
        }
    }

    /**
     * Compensation at each test point (dB) for one ear.
     *
     * The raw rule is smoothed lightly (0.2 / 0.6 / 0.2 across neighbouring
     * test points) so one noisy tone cannot carve a spike into the music,
     * then clamped to the caps again. Then the "never darker" guard:
     *  - no cut from [NO_CUT_FROM_HZ] up, so presence and air are never
     *    reduced (on Bluetooth a treble lift fades out on loud passages while
     *    a cut would stay, which is darker than bypass);
     *  - the points below [LOW_BELOW_HZ] are lifted no more than the treble
     *    from [TREBLE_FROM_HZ] up is on average, so the tilt can only stay
     *    level or lean brighter.
     */
    fun compensationAtTestPoints(thresholds: FloatArray, strength: Float, preEqAtTestDb: FloatArray? = null): FloatArray {
        val raw = rawCompensation(thresholds, strength, preEqAtTestDb)
        val n = raw.size
        val c = FloatArray(n) { i ->
            val prev = raw[(i - 1).coerceAtLeast(0)]
            val next = raw[(i + 1).coerceAtMost(n - 1)]
            val v = (SMOOTH_SIDE * prev + (1f - 2f * SMOOTH_SIDE) * raw[i] + SMOOTH_SIDE * next)
                .coerceIn(-MAX_CUT_DB, MAX_BOOST_DB[i])
            if (TEST_FREQS_HZ[i] >= NO_CUT_FROM_HZ) v.coerceAtLeast(0f) else v
        }
        val treble = TEST_FREQS_HZ.indices.filter { TEST_FREQS_HZ[it] >= TREBLE_FROM_HZ }.map { c[it] }.average().toFloat()
        val lowCeiling = treble.coerceAtLeast(0f)
        for (i in 0 until n) if (TEST_FREQS_HZ[i] < LOW_BELOW_HZ) c[i] = c[i].coerceAtMost(lowCeiling)
        return c
    }

    private const val SMOOTH_SIDE = 0.2f

    /**
     * Maps test-point gains onto the 15 PreEQ band centres: linear in log
     * frequency between test points; below 250 Hz it fades to nothing at
     * 100 Hz (bass at threshold through earbuds is mostly seal), above 12 kHz
     * it holds the 12 kHz value.
     */
    fun toBands(atTestDb: FloatArray, centresHz: FloatArray = EqBands.frequencies): FloatArray {
        val lf = TEST_FREQS_HZ.map { ln(it) }
        return FloatArray(centresHz.size) { b ->
            val f = centresHz[b]
            when {
                f <= 100f -> 0f
                f < TEST_FREQS_HZ[0] -> atTestDb[0] * ((ln(f) - ln(100f)) / (lf[0] - ln(100f)))
                f >= TEST_FREQS_HZ.last() -> atTestDb.last()
                else -> {
                    val x = ln(f)
                    val i = (0 until lf.size - 1).first { x < lf[it + 1] }
                    val t = (x - lf[i]) / (lf[i + 1] - lf[i])
                    atTestDb[i] + (atTestDb[i + 1] - atTestDb[i]) * t
                }
            }
        }
    }

    /** The 15-band curves for the live chain. */
    class Curves(val left: FloatArray, val right: FloatArray) {
        /** What both ears share: goes in with every other centred tonal curve. */
        val mean: FloatArray get() = FloatArray(left.size) { (left[it] + right[it]) / 2f }
        /** Left minus right: goes in with the per-channel differential. */
        val difference: FloatArray get() = FloatArray(left.size) { left[it] - right[it] }
    }

    /** Both ears' curves, kept within [MAX_EAR_DIFF_DB] of each other. Zeros when there is no usable profile. */
    fun bandCurves(profile: Profile?, strength: Float, preEqAtTestDb: FloatArray? = null): Curves {
        if (profile == null || !profile.complete) return Curves(FloatArray(EqBands.count), FloatArray(EqBands.count))
        val l = compensationAtTestPoints(profile.left, strength, preEqAtTestDb)
        val r = compensationAtTestPoints(profile.right, strength, preEqAtTestDb)
        for (i in l.indices) {
            val excess = abs(l[i] - r[i]) - MAX_EAR_DIFF_DB
            if (excess > 0f) {
                val pull = if (l[i] > r[i]) excess / 2f else -excess / 2f
                l[i] -= pull
                r[i] += pull
            }
        }
        return Curves(toBands(l), toBands(r))
    }

    private fun median(v: FloatArray): Float {
        val s = v.filter { !it.isNaN() }.sorted()
        if (s.isEmpty()) return 0f
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2f
    }

    // ── Storage ───────────────────────────────────────────────────────
    // "v4|takenAt|retestL|retestR|l0,…|r0,…" (11 tones per ear), tenths of a
    // dB. "" = none. v2 (9 tones) and v3 (11) measured both ears together:
    // they are read back as the same result for each ear.

    private val V2_FREQS_HZ = floatArrayOf(250f, 500f, 1000f, 2000f, 3000f, 4000f, 6000f, 8000f, 12000f)

    fun encode(p: Profile?): String {
        if (p == null) return ""
        fun one(v: Float) = if (v.isNaN()) "x" else (v * 10f).roundToInt().toString()
        fun ear(e: FloatArray) = e.joinToString(",") { one(it) }
        return "v4|${p.takenAtMillis}|${one(p.retestLeftDb)}|${one(p.retestRightDb)}|${ear(p.left)}|${ear(p.right)}"
    }

    fun decode(s: String): Profile? = runCatching {
        if (s.isBlank()) return null
        val f = s.split('|')
        fun one(v: String) = if (v == "x") Float.NaN else v.toInt() / 10f
        fun list(v: String, size: Int) = v.split(',').map(::one).toFloatArray().also { require(it.size == size) }
        val n = TEST_FREQS_HZ.size
        when {
            f[0] == "v4" && f.size == 6 ->
                Profile(list(f[4], n), list(f[5], n), one(f[2]), one(f[3]), f[1].toLong())
            (f[0] == "v3" || f[0] == "v2") && f.size == 4 -> {
                val both = if (f[0] == "v3") list(f[3], n) else {
                    val old = list(f[3], V2_FREQS_HZ.size)
                    fillGaps(FloatArray(n) { i ->
                        val at = V2_FREQS_HZ.indexOfFirst { it == TEST_FREQS_HZ[i] }
                        if (at >= 0) old[at] else Float.NaN
                    })
                }
                Profile(both, both.copyOf(), one(f[2]), one(f[2]), f[1].toLong())
            }
            else -> null
        }
    }.getOrNull()
}

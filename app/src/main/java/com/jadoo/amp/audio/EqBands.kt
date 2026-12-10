package com.jadoo.amp.audio

object EqBands {
    // Centre frequencies shown in the UI
    val frequencies = floatArrayOf(
        25f, 40f, 63f, 100f, 160f, 250f, 400f, 630f,
        1000f, 1600f, 2500f, 4000f, 6300f, 10000f, 16000f
    )

    // Upper-edge (cutoff) frequencies fed to DynamicsProcessing.Eq bands.
    // Each band is centred on the corresponding centre frequency; the cutoff is
    // the geometric mean of this centre and the next, so the gain applies at
    // exactly the right frequency rather than being offset by half an octave.
    val cutoffFrequencies = floatArrayOf(
        31.6f, 50.2f, 79.4f, 126.5f, 200f, 316.2f,
        502f, 794f, 1265f, 2000f, 3162f, 5020f, 7937f, 12649f, 20000f
    )

    val labels = listOf(
        "25", "40", "63", "100", "160", "250", "400", "630",
        "1k", "1.6k", "2.5k", "4k", "6.3k", "10k", "16k"
    )

    const val count = 15
}

/**
 * Advanced Graphic EQ: 27 bands. When it is on, the whole PreEQ runs on
 * this layout instead of [EqBands] (only one of the two ever plays).
 *
 * DP works in FFT bins of about 21.5 Hz (44.1 kHz) / 23.4 Hz (48 kHz) at the
 * 2048 block (docs/DSP_SOP.md 1.1). A 1/3-octave layout below ~100 Hz puts
 * several bands on one bin, and those bands do nothing. So the five lowest
 * bands here get exactly one bin each (the first also takes DC), with
 * cutoffs picked to stay clear of a rounding edge at both rates; from 125 Hz
 * up it is 1/3 octave with geometric-mean cutoffs. Each label lies inside its
 * band's span, the same rule [EqBands] follows. FineEqBandsTest checks every
 * band owns at least one bin at 44.1 and 48 kHz.
 */
object FineEqBands {
    val frequencies = floatArrayOf(
        20f, 40f, 63f, 80f, 100f,
        125f, 160f, 200f, 250f, 315f, 400f, 500f, 630f, 800f,
        1000f, 1250f, 1600f, 2000f, 2500f, 3150f, 4000f, 5000f, 6300f, 8000f,
        10000f, 12500f, 16000f
    )

    val cutoffFrequencies = floatArrayOf(
        30f, 51f, 72f, 93f, 115f,
        136f, 178.9f, 223.6f, 280.6f, 355f, 447.2f, 561.2f, 709.9f, 894.4f,
        1118f, 1414f, 1789f, 2236f, 2806f, 3550f, 4472f, 5612f, 7099f, 8944f,
        11180f, 14142f, 20000f
    )

    val labels = listOf(
        "20", "40", "63", "80", "100",
        "125", "160", "200", "250", "315", "400", "500", "630", "800",
        "1k", "1.25k", "1.6k", "2k", "2.5k", "3.15k", "4k", "5k", "6.3k", "8k",
        "10k", "12.5k", "16k"
    )

    const val count = 27
}

/**
 * Moves curves between the 15-band and 27-band PreEQ layouts.
 *
 * Every tonal feature except the graphic EQ and the parametric EQ is still
 * defined on the 15 [EqBands], and the safety models (input trim, gain budget,
 * Bluetooth plan) read 15-band curves. With the advanced EQ on:
 *  - a 15-band curve is played on the 27 bands as the mean, over each fine
 *    band's bins, of the coarse gain those bins had ([coarseToFine]). Bins are
 *    linear in Hz, so the overlap is measured in Hz. Inside a coarse band the
 *    result is exactly the coarse gain; only a fine band that straddles a
 *    coarse edge gets a blend.
 *  - the 27-band graphic curve is reported to the 15-band models as its power
 *    mean over each coarse band ([levelInCoarse], for level and zone means)
 *    and as its highest band touching it ([peakInCoarse], for the budget).
 */
object PreEqResample {
    private fun spans(cutoffs: FloatArray) = Array(cutoffs.size) { i ->
        (if (i == 0) 0f else cutoffs[i - 1]) to cutoffs[i]
    }

    private fun overlap(a: Pair<Float, Float>, b: Pair<Float, Float>): Float =
        (minOf(a.second, b.second) - maxOf(a.first, b.first)).coerceAtLeast(0f)

    private val coarseSpans = spans(EqBands.cutoffFrequencies)
    private val fineSpans = spans(FineEqBands.cutoffFrequencies)

    /** [i][j]: share of fine band i's Hz span lying in coarse band j. Rows sum to 1. */
    internal val fineFromCoarse: Array<FloatArray> = Array(FineEqBands.count) { i ->
        val width = fineSpans[i].second - fineSpans[i].first
        FloatArray(EqBands.count) { j -> overlap(fineSpans[i], coarseSpans[j]) / width }
    }

    /** [j][i]: share of coarse band j's Hz span lying in fine band i. Rows sum to 1. */
    internal val coarseFromFine: Array<FloatArray> = Array(EqBands.count) { j ->
        val width = coarseSpans[j].second - coarseSpans[j].first
        FloatArray(FineEqBands.count) { i -> overlap(fineSpans[i], coarseSpans[j]) / width }
    }

    /** A 15-band curve as fine band [i] plays it. */
    fun coarseToFine(coarse: FloatArray, i: Int): Float {
        val w = fineFromCoarse[i]
        var sum = 0f
        for (j in w.indices) if (w[j] > 0f) sum += w[j] * coarse.getOrElse(j) { 0f }
        return sum
    }

    /** Power mean of a 27-band curve over coarse band [j]'s span, dB. */
    fun levelInCoarse(fine: FloatArray, j: Int): Float {
        val w = coarseFromFine[j]
        var power = 0.0
        for (i in w.indices) if (w[i] > 0f) power += w[i] * Math.pow(10.0, fine.getOrElse(i) { 0f } / 10.0)
        return if (power <= 0.0) 0f else (10.0 * kotlin.math.log10(power)).toFloat()
    }

    /** Highest fine band that covers at least 1% of coarse band [j], dB. */
    fun peakInCoarse(fine: FloatArray, j: Int): Float {
        val w = coarseFromFine[j]
        var peak = Float.NEGATIVE_INFINITY
        for (i in w.indices) if (w[i] >= 0.01f) peak = maxOf(peak, fine.getOrElse(i) { 0f })
        return if (peak == Float.NEGATIVE_INFINITY) 0f else peak
    }

    /** A 15-band curve (a preset) as a 27-band one: linear in log frequency between the centres. */
    fun interpolateToFine(coarse: FloatArray): FloatArray = FloatArray(FineEqBands.count) { i ->
        val f = FineEqBands.frequencies[i]
        val c = EqBands.frequencies
        when {
            f <= c.first() -> coarse.getOrElse(0) { 0f }
            f >= c.last() -> coarse.getOrElse(c.lastIndex) { 0f }
            else -> {
                val k = c.indexOfFirst { it >= f }
                val lo = c[k - 1]; val hi = c[k]
                val t = (kotlin.math.ln(f / lo) / kotlin.math.ln(hi / lo))
                val a = coarse.getOrElse(k - 1) { 0f }; val b = coarse.getOrElse(k) { 0f }
                ((a + (b - a) * t) * 10f).let { kotlin.math.round(it) / 10f }
            }
        }
    }

    /** A 27-band curve as a 15-band one (saving it as a Standard preset): power mean per band. */
    fun reduceToCoarse(fine: FloatArray): FloatArray = FloatArray(EqBands.count) { j ->
        (levelInCoarse(fine, j) * 10f).let { kotlin.math.round(it) / 10f }
    }
}

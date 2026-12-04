package com.jadoo.amp.audio

import kotlin.math.abs
import kotlin.math.ln

/**
 * One rising test tone. It climbs from [startDb] until the listener taps, then
 * holds at that level so they can confirm it before moving on.
 *
 * Pure and time-stepped, so it is unit tested without audio.
 */
class ToneRamp(val startDb: Float) {
    var levelDb: Float = startDb
        private set
    var held: Boolean = false
        private set
    private var secondsAtTop = 0f

    /** Reached the loudest level and stayed there with no tap. */
    val notHeard: Boolean get() = !held && secondsAtTop >= TOP_WAIT_SEC

    /** Held so soon after starting that it was probably not this tone being heard. */
    val early: Boolean get() = held && levelDb - startDb < HearPrint.EARLY_DB && startDb > HearPrint.MIN_LEVEL_DB

    fun step(dtSec: Float) {
        if (held || dtSec <= 0f) return
        if (levelDb >= HearPrint.MAX_LEVEL_DB) secondsAtTop += dtSec
        levelDb = (levelDb + HearPrint.RAMP_DB_PER_SEC * dtSec).coerceAtMost(HearPrint.MAX_LEVEL_DB)
    }

    fun hold() { held = true }

    private companion object {
        const val TOP_WAIT_SEC = 3f
    }
}

/**
 * Which tone comes next, and what each tone's readings add up to.
 *
 * Each ear in turn: the pitches in [HearPrint.ORDER], 1 kHz again, then
 * whatever needs another look. A tone is read again when it sits far from its
 * neighbours (or, in the right ear, from the left), which is what a mis-tap or
 * a moment of distraction looks like. Two readings that disagree get a third
 * and the median wins, so one bad tap is thrown out; a real dip that repeats is
 * kept. Any tone can also be cleared and redone by hand.
 */
class HearTestSession {

    enum class Ear { Left, Right }

    data class Tone(val ear: Ear, val point: Int)

    private val readings = Array(2) { Array(HearPrint.TEST_FREQS_HZ.size) { ArrayList<Float>(3) } }
    private var redoing: Tone? = null
    private val skipped = BooleanArray(2)

    fun isSkipped(ear: Ear): Boolean = skipped[ear.ordinal]

    /**
     * Leaves [ear] out (one earbud, or an ear that can't take part): its
     * readings are dropped and it gets the other ear's result.
     */
    fun skip(ear: Ear) {
        skipped[ear.ordinal] = true
        readings[ear.ordinal].forEach { it.clear() }
        if (redoing?.ear == ear) redoing = null
    }

    fun readingCount(tone: Tone): Int = readings[tone.ear.ordinal][tone.point].size

    /** The threshold this tone's readings add up to; NaN with none. */
    fun value(tone: Tone): Float {
        val r = readings[tone.ear.ordinal][tone.point]
        return when (r.size) {
            0 -> Float.NaN
            1 -> r[0]
            2 -> (r[0] + r[1]) / 2f
            else -> r.sorted()[r.size / 2]
        }
    }

    /** The next tone to play, or null when the test is finished. */
    fun next(): Tone? {
        redoing?.let { return it }
        for (ear in Ear.values()) {
            if (skipped[ear.ordinal]) continue
            val tones = HearPrint.ORDER.map { Tone(ear, it) }
            tones.firstOrNull { readingCount(it) == 0 }?.let { return it }
            val check = Tone(ear, HearPrint.CHECK_POINT)
            if (readingCount(check) < 2) return check
            tones.firstOrNull { disagrees(it) }?.let { return it }
            val rechecked = tones.count { it.point != HearPrint.CHECK_POINT && readingCount(it) > 1 }
            if (rechecked < HearPrint.MAX_RECHECKS) {
                tones.firstOrNull { readingCount(it) == 1 && looksOdd(it) }?.let { return it }
            }
        }
        return null
    }

    private fun disagrees(tone: Tone): Boolean {
        val r = readings[tone.ear.ordinal][tone.point]
        return r.size == 2 && abs(r[0] - r[1]) > HearPrint.AGREE_DB
    }

    /** Far from what the neighbouring pitches, or the other ear, predict. */
    private fun looksOdd(tone: Tone): Boolean {
        fun loss(t: Tone) = value(t) - HearPrint.NORMAL_THRESHOLD_DB[t.point]
        val sorted = HearPrint.ORDER.sorted()
        val at = sorted.indexOf(tone.point)
        val below = sorted.getOrNull(at - 1)?.let { Tone(tone.ear, it) }
        val above = sorted.getOrNull(at + 1)?.let { Tone(tone.ear, it) }
        val neighbours = listOfNotNull(below, above).filter { readingCount(it) > 0 }
        if (neighbours.isNotEmpty()) {
            val expected = neighbours.map { loss(it) }.average().toFloat()
            val limit = if (below == null || above == null) HearPrint.END_OUTLIER_DB else HearPrint.OUTLIER_DB
            if (abs(loss(tone) - expected) > limit) return true
        }
        if (tone.ear == Ear.Right) {
            val other = Tone(Ear.Left, tone.point)
            if (readingCount(other) > 0 && abs(value(tone) - value(other)) > HearPrint.EAR_GAP_DB) return true
        }
        return false
    }

    /**
     * Where [tone] starts rising: [HearPrint.START_MARGIN_DB] below a
     * prediction from the same pitch in the other ear, else from the nearest
     * pitch already measured in this one.
     */
    fun startLevelDb(tone: Tone): Float {
        val other = Tone(if (tone.ear == Ear.Left) Ear.Right else Ear.Left, tone.point)
        val predicted: Float? = if (readingCount(other) > 0) value(other) else {
            val f = ln(HearPrint.TEST_FREQS_HZ[tone.point])
            HearPrint.TEST_FREQS_HZ.indices
                .filter { it != tone.point && readingCount(Tone(tone.ear, it)) > 0 }
                .minByOrNull { abs(ln(HearPrint.TEST_FREQS_HZ[it]) - f) }
                ?.let {
                    value(Tone(tone.ear, it)) + HearPrint.NORMAL_THRESHOLD_DB[tone.point] - HearPrint.NORMAL_THRESHOLD_DB[it]
                }
        }
        if (predicted == null) return HearPrint.FIRST_START_DB
        return (predicted - HearPrint.START_MARGIN_DB)
            .coerceIn(HearPrint.MIN_LEVEL_DB, HearPrint.MAX_LEVEL_DB - HearPrint.START_MARGIN_DB)
    }

    fun submit(tone: Tone, levelDb: Float) {
        readings[tone.ear.ordinal][tone.point].add(levelDb)
        if (redoing == tone) redoing = null
    }

    /**
     * Forgets [tone] and plays it next. A tone still waiting to be redone has no
     * readings, so the normal order picks it up again if another is chosen.
     */
    fun redo(tone: Tone) {
        readings[tone.ear.ordinal][tone.point].clear()
        redoing = tone
    }

    /** First-pass tones finished, out of [total]: re-checks don't move the progress. */
    val done: Int get() = Ear.values().filter { !skipped[it.ordinal] }
        .sumOf { ear -> HearPrint.ORDER.count { readingCount(Tone(ear, it)) > 0 } }
    val total: Int get() = Ear.values().count { !skipped[it.ordinal] } * HearPrint.ORDER.size

    private fun retest(ear: Ear): Float {
        val r = readings[ear.ordinal][HearPrint.CHECK_POINT]
        return if (r.size < 2) Float.NaN else abs(r[0] - r[1])
    }

    fun profile(takenAtMillis: Long): HearPrint.Profile {
        fun thresholds(ear: Ear): FloatArray {
            val t = FloatArray(HearPrint.TEST_FREQS_HZ.size) { value(Tone(ear, it)) }
            // Never invent a result for a tone that was meant to be played.
            return if (HearPrint.ORDER.any { t[it].isNaN() }) t else HearPrint.fillGaps(t)
        }
        var left = thresholds(Ear.Left)
        var right = thresholds(Ear.Right)
        var retestLeft = retest(Ear.Left)
        var retestRight = retest(Ear.Right)
        // A skipped ear takes the other one's result, so it gets the same curve.
        if (isSkipped(Ear.Left) && !isSkipped(Ear.Right)) { left = right.copyOf(); retestLeft = retestRight }
        if (isSkipped(Ear.Right) && !isSkipped(Ear.Left)) { right = left.copyOf(); retestRight = retestLeft }
        return HearPrint.Profile(left, right, retestLeft, retestRight, takenAtMillis)
    }
}

package com.cameratrack.core.tracking

import kotlin.math.abs

/**
 * Maps timestamps of one data stream (IMU events, ARCore camera frames) onto the common
 * monotonic clock (SystemClock.elapsedRealtimeNanos on Android).
 *
 * On almost all modern devices SensorEvent.timestamp and ARCore Frame.getTimestamp() already
 * use elapsedRealtimeNanos, but this is not guaranteed by the platform. The manager observes
 * (arrival time − event time). If the minimum of that delta is a plausible latency
 * (−5 ms … 1 s) the stream is considered to share the clock and no offset is applied.
 * Otherwise a constant offset equal to the minimum observed delta is applied (assumes the
 * fastest delivery has ~0 latency — documented approximation).
 */
class SensorTimestampManager(private val name: String, private val windowSize: Int = 200) {

    private val deltas = LongArray(windowSize)
    private var count = 0
    private var idx = 0

    @Volatile
    var offsetNs: Long = 0
        private set

    @Volatile
    var sameClock: Boolean = true
        private set

    @Volatile
    var observedMinLatencyNs: Long = 0
        private set

    /** Records one observation and returns the event timestamp converted to the common clock. */
    fun convert(eventTimestampNs: Long, arrivalNs: Long): Long {
        val d = arrivalNs - eventTimestampNs
        deltas[idx] = d
        idx = (idx + 1) % windowSize
        if (count < windowSize) count++
        if (count == 1 || idx % 16 == 0) recompute()
        return eventTimestampNs + offsetNs
    }

    fun peekConvert(eventTimestampNs: Long) = eventTimestampNs + offsetNs

    private fun recompute() {
        var min = Long.MAX_VALUE
        for (i in 0 until count) if (deltas[i] < min) min = deltas[i]
        observedMinLatencyNs = min
        if (min >= -5_000_000L && min <= 1_000_000_000L) {
            sameClock = true
            offsetNs = 0
        } else {
            sameClock = false
            // Only move the offset if it changed significantly, to keep the stream monotonic.
            if (abs(min - offsetNs) > 2_000_000L) offsetNs = min
        }
    }

    override fun toString() = "$name: sameClock=$sameClock offset=${offsetNs}ns minLatency=${observedMinLatencyNs / 1e6}ms"
}

/**
 * Monitors the regularity of a timestamped stream: actual rate, gaps (missing samples),
 * duplicates and non-monotonic timestamps. Never assumes nominal intervals.
 */
class StreamMonitor(val name: String) {
    var lastTimestampNs = Long.MIN_VALUE
        private set
    var samples = 0L
        private set
    var duplicates = 0L
        private set
    var nonMonotonic = 0L
        private set
    var gaps = 0L
        private set
    var maxGapNs = 0L
        private set

    /** Exponential moving average of the sample interval. */
    var meanIntervalNs = 0.0
        private set

    val rateHz: Double get() = if (meanIntervalNs > 0) 1e9 / meanIntervalNs else 0.0

    /** Result codes of [onSample]. */
    enum class Result { OK, FIRST, DUPLICATE, NON_MONOTONIC, GAP }

    /** @param gapFactor an interval greater than gapFactor * mean interval counts as a gap. */
    fun onSample(timestampNs: Long, gapFactor: Double = 4.0): Result {
        samples++
        if (lastTimestampNs == Long.MIN_VALUE) {
            lastTimestampNs = timestampNs
            return Result.FIRST
        }
        val dt = timestampNs - lastTimestampNs
        if (dt == 0L) {
            duplicates++
            return Result.DUPLICATE
        }
        if (dt < 0) {
            nonMonotonic++
            return Result.NON_MONOTONIC
        }
        lastTimestampNs = timestampNs
        val isGap = meanIntervalNs > 0 && dt > gapFactor * meanIntervalNs && samples > 20
        if (isGap) {
            gaps++
            if (dt > maxGapNs) maxGapNs = dt
            return Result.GAP
        }
        meanIntervalNs = if (meanIntervalNs == 0.0) dt.toDouble() else meanIntervalNs * 0.98 + dt * 0.02
        return Result.OK
    }

    fun reset() {
        lastTimestampNs = Long.MIN_VALUE; samples = 0; duplicates = 0; nonMonotonic = 0; gaps = 0; maxGapNs = 0; meanIntervalNs = 0.0
    }

    fun summary() = "%s: %.1f Hz, n=%d, gaps=%d (max %.1f ms), dup=%d, nonMono=%d".format(
        name, rateHz, samples, gaps, maxGapNs / 1e6, duplicates, nonMonotonic
    )
}

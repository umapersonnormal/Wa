package com.cameratrack.core.playback

/**
 * Playback transport and timeline state (pure logic, clocked externally).
 * All times are timeline times in nanoseconds.
 */
class TimelineController(startNs: Long, endNs: Long) {

    enum class State { STOPPED, PLAYING, PAUSED }

    companion object {
        val SPEEDS = doubleArrayOf(0.25, 0.5, 1.0, 2.0, 4.0)
    }

    val trackStartNs = startNs
    val trackEndNs = endNs.coerceAtLeast(startNs)

    var state = State.STOPPED
        private set
    var playheadNs = startNs
        private set
    var speed = 1.0
        set(value) {
            require(value > 0) { "Speed must be positive" }
            field = value
        }
    var loop = false

    /** In/out markers (start and end markers). */
    var inMarkerNs = startNs
        private set
    var outMarkerNs = trackEndNs
        private set

    fun setMarkers(inNs: Long, outNs: Long) {
        val a = inNs.coerceIn(trackStartNs, trackEndNs)
        val b = outNs.coerceIn(trackStartNs, trackEndNs)
        inMarkerNs = minOf(a, b)
        outMarkerNs = maxOf(a, b)
        playheadNs = playheadNs.coerceIn(inMarkerNs, outMarkerNs)
    }

    fun setInMarkerAtPlayhead() = setMarkers(playheadNs, outMarkerNs)
    fun setOutMarkerAtPlayhead() = setMarkers(inMarkerNs, playheadNs)
    fun clearMarkers() = setMarkers(trackStartNs, trackEndNs)

    fun play() {
        if (playheadNs >= outMarkerNs) playheadNs = inMarkerNs
        state = State.PLAYING
    }

    fun pause() {
        if (state == State.PLAYING) state = State.PAUSED
    }

    fun stop() {
        state = State.STOPPED
        playheadNs = inMarkerNs
    }

    fun seek(t: Long) {
        playheadNs = t.coerceIn(inMarkerNs, outMarkerNs)
    }

    /** Steps to the next/previous recorded sample (frame stepping on real data). */
    fun stepSample(track: MotionTrack, direction: Int) {
        if (track.isEmpty) return
        if (state == State.PLAYING) state = State.PAUSED
        val i = track.indexAtOrBefore(playheadNs)
        val target = if (direction > 0) {
            if (track.timeNs[i] > playheadNs) i else (i + 1).coerceAtMost(track.size - 1)
        } else {
            if (track.timeNs[i] < playheadNs) i else (i - 1).coerceAtLeast(0)
        }
        seek(track.timeNs[target])
    }

    /** Steps by one frame of a given frame rate. */
    fun stepFrame(fps: Double, direction: Int) {
        if (state == State.PLAYING) state = State.PAUSED
        seek(playheadNs + (direction * 1e9 / fps).toLong())
    }

    /**
     * Advances the playhead by real elapsed time × speed. Returns true if the playhead moved.
     */
    fun advance(realElapsedNs: Long): Boolean {
        if (state != State.PLAYING) return false
        var next = playheadNs + (realElapsedNs * speed).toLong()
        if (next >= outMarkerNs) {
            if (loop && outMarkerNs > inMarkerNs) {
                val len = outMarkerNs - inMarkerNs
                next = inMarkerNs + (next - outMarkerNs) % len
            } else {
                next = outMarkerNs
                state = State.PAUSED
            }
        }
        val moved = next != playheadNs
        playheadNs = next
        return moved
    }

    val progress: Double
        get() = if (trackEndNs == trackStartNs) 0.0 else (playheadNs - trackStartNs).toDouble() / (trackEndNs - trackStartNs)
}

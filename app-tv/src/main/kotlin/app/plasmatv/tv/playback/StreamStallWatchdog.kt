package app.plasmatv.tv.playback

internal enum class StallRecovery { REOPEN, EXHAUSTED }

/**
 * Session-level, monotonic liveness check. The controller samples its existing 1 Hz ticker,
 * not torrent-wide download speed (other files/peers may be active while this reader is stuck).
 * A slow reader that still supplies video bytes or extends the playable buffer is not stuck.
 *
 * A new player, a pause, a seek or a missed sample clears observation, never the retry budget.
 * A second confirmed stall is terminal until an explicit retry or a minute of actual playback.
 */
internal class StreamStallWatchdog {
    private var lastSampleAt: Long? = null
    private var maxPositionMs = 0L
    private var maxBufferedMs = 0L
    private var bytesRead = 0L
    private var lastPositionAt = 0L
    private var lastPlayableAt = 0L
    private var lastBytesAt = 0L
    private var readySince: Long? = null
    private var healthyMs = 0L
    private var reopened = false

    /** Discontinuities (including background and player recreation) are not elapsed stall time. */
    fun resetObservation() {
        lastSampleAt = null
        readySince = null
        healthyMs = 0
    }

    fun resetOnUserRetry() {
        reopened = false
        resetObservation()
    }

    /** Share this budget with an exhausted transport retry; never stack reconnect loops. */
    fun recover(): StallRecovery {
        resetObservation()
        if (reopened) return StallRecovery.EXHAUSTED
        reopened = true
        return StallRecovery.REOPEN
    }

    fun sample(
        nowMs: Long,
        active: Boolean,
        buffering: Boolean,
        playing: Boolean,
        positionMs: Long,
        bufferedMs: Long,
        readBytes: Long,
        speed: Float = 1f,
    ): StallRecovery? {
        if (!active || speed <= 0f) {
            resetObservation()
            return null
        }
        val elapsed = lastSampleAt?.let { nowMs - it }
        // Suspend, long main-thread GC, clock reset and unreported jumps must not manufacture a stall.
        if (elapsed == null || elapsed !in 1..MAX_SAMPLE_GAP_MS ||
            positionMs < maxPositionMs - 250 || positionMs - maxPositionMs > elapsed * speed + 2_000 ||
            readBytes < bytesRead) {
            anchor(nowMs, positionMs, bufferedMs, readBytes)
            return null
        }
        lastSampleAt = nowMs
        val positionDelta = positionMs - maxPositionMs
        val advanced = positionDelta > 0
        if (advanced) {
            maxPositionMs = positionMs
            lastPositionAt = nowMs
        }
        if (advanced || bufferedMs > maxBufferedMs) lastPlayableAt = nowMs
        maxBufferedMs = maxOf(maxBufferedMs, bufferedMs)
        if (readBytes > bytesRead) lastBytesAt = nowMs
        bytesRead = readBytes

        if (!buffering && playing && positionDelta >= maxOf(1L, (elapsed * speed * 0.25f).toLong())) {
            healthyMs += elapsed
            if (healthyMs >= HEALTHY_PLAYBACK_MS) reopened = false
        } else healthyMs = 0

        // READY with playable data but no position movement: loading more bytes cannot fix a
        // stopped decoder/playback thread. Require a long continuous READY interval, not a seek.
        if (!buffering && playing && bufferedMs - positionMs >= READY_BUFFER_MS) {
            val since = readySince ?: nowMs.also { readySince = it }
            if (nowMs - maxOf(since, lastPositionAt) >= READY_STALL_MS) return recover()
        } else readySince = null

        // Both evidence channels have stopped. The byte silence window outlasts an HTTP read
        // timeout; the playable window also covers an ordinary 30 s network interruption.
        // Do not call recover while a slow video transfer or buffer refill is making progress.
        if (nowMs - lastPlayableAt >= PLAYABLE_STALL_MS && nowMs - lastBytesAt >= READ_SILENCE_MS)
            return recover()
        return null
    }

    private fun anchor(nowMs: Long, positionMs: Long, bufferedMs: Long, readBytes: Long) {
        lastSampleAt = nowMs
        maxPositionMs = positionMs
        maxBufferedMs = bufferedMs
        bytesRead = readBytes
        lastPositionAt = nowMs
        lastPlayableAt = nowMs
        lastBytesAt = nowMs
        readySince = null
        healthyMs = 0
    }

    companion object {
        const val PLAYABLE_STALL_MS = 75_000L
        const val READ_SILENCE_MS = 35_000L
        const val READY_STALL_MS = 20_000L
        const val HEALTHY_PLAYBACK_MS = 60_000L
        private const val READY_BUFFER_MS = 1_000L
        private const val MAX_SAMPLE_GAP_MS = 5_000L
    }
}

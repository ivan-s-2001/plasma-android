package app.plasmatv.tv.playback

internal const val MIB = 1024 * 1024

/** Reserve space for artwork, codecs and heap fluctuations, even during a staged switch. */
internal fun autoPlayerMiB(maxHeapMiB: Long, freeHeapMiB: Long, lowRam: Boolean): Int {
    val limit = if (lowRam) 32L else 96L
    return minOf(maxHeapMiB / 3, freeHeapMiB - 48, limit).coerceAtLeast(16).toInt() / 8 * 8
}

internal fun depletionSeconds(aheadMs: Long, ratio: Double): Double? =
    if (ratio >= 0.0 && ratio < 1.0) aheadMs.coerceAtLeast(0) / 1000.0 / (1.0 - ratio) else null

/** Main-thread samples. Torrent-wide speed alone is not evidence this file can play. */
internal class PlaybackHealth {
    var speed: Double? = null
        private set
    var bitrate: Double? = null
        private set
    var runway: Double? = null
        private set
    var surplus = false
        private set
    private var lastEnd = -1L
    private var lastPosition = -1L
    private var lastAt = 0L
    private var usefulRatio: Double? = null
    private var safeSamples = 0

    fun sample(now: Long, position: Long, end: Long, duration: Long, bytes: Long, rate: Float,
               download: Double?, playing: Boolean, contiguous: Long?) {
        val elapsed = now - lastAt
        val advanced = position - lastPosition
        val ahead = (end - position).coerceAtLeast(0)
        val jumped = lastPosition < 0 || elapsed !in 250..5000 || advanced < 0 ||
            advanced > elapsed * rate + 1500 || end < lastEnd
        val gain = end - lastEnd
        lastPosition = position
        lastEnd = end
        lastAt = now
        bitrate = if (duration > 0 && bytes > 0) bytes * 1000.0 / duration else null
        speed = download?.takeIf { it.isFinite() && it >= 0 }?.let {
            if (jumped) it else (speed ?: it) * .7 + it * .3
        }
        if (!playing || jumped || rate <= 0) {
            usefulRatio = null
            safeSamples = 0
            surplus = false
            runway = null
            return
        }
        // Low-pass filter the growth of Media3's continuous playable range. Clamp seek-like bursts.
        val supplied = (gain / (elapsed * rate.toDouble())).coerceIn(0.0, 3.0)
        val useful = (usefulRatio ?: supplied) * .75 + supplied * .25
        usefulRatio = useful
        val ratio = speed?.let { s -> bitrate?.let { s / (it * rate) } }
        runway = depletionSeconds((ahead / rate).toLong(), useful)
        val safe = ahead >= 24000 * rate && (ratio ?: 0.0) >= 1.5 && (download ?: 0.0) > 0 &&
            useful >= .95 && (contiguous == null || contiguous > 0)
        safeSamples = if (safe) (safeSamples + 1).coerceAtMost(5) else 0
        surplus = safeSamples >= 5
    }
}

/** Called only by Media3's playback thread. Repeated polls in one stall count once. */
internal class RefillPolicy {
    private var lastStall: Long? = null
    private var waiting = false
    @Volatile private var since = 0L
    @Volatile private var total = 0L
    @Volatile var lastMs = 0L
        private set
    fun stalledMs(now: Long): Long {
        val start = since
        return total + if (start > 0) (now - start).coerceAtLeast(0) else 0
    }
    @Volatile var goalMs = 8000
        private set
    @Volatile var stalls = 0
        private set
    fun update(rebuffering: Boolean, now: Long) {
        if (rebuffering && !waiting) {
            goalMs = if (lastStall?.let { now - it in 0..90000 } == true) minOf(20000, goalMs + 6000) else 8000
            since = now
            lastStall = now
            stalls++
        }
        if (waiting && !rebuffering) {
            lastMs = (now - since).coerceAtLeast(0)
            total += lastMs
            since = 0
        }
        waiting = rebuffering
    }
}

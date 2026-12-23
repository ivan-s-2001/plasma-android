package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.TorrentState
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.tv.data.NetworkKind
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Result of one completed torrent playback session that collected enough healthy-swarm samples.
 */
data class SessionSpeedMeasurement(
    val mbps: Double,
    val network: NetworkKind,
    val windowCount: Int,
)

/**
 * Passive per-session speed sampler fed by the single [SessionStats] poll loop (A60-3).
 *
 * Implements `docs/research/autopick-balance-2026-12.md` §4.1:
 * - Collects `downloadSpeedBytesPerSecond` only during active download phases
 *   ([TorrentState.PRELOADING] / [TorrentState.WORKING] with throughput >= [MIN_ACTIVE_DOWNLOAD_BYTES_PER_SEC],
 *   excluding paused/idle/full-cache protocol trickle) and only on healthy swarms
 *   (`connectedSeeders >= 10` or `activePeers >= 10`).
 * - Aggregates samples into [WINDOW_MS] (5 s) time windows using the arithmetic mean per window,
 *   which smooths short cache spikes and prevents fast 1 s preload polling from overweighting
 *   10 s playback heartbeat polling.
 * - Finalizes the session result as the [PERCENTILE] (p85) across all non-empty windows,
 *   requiring at least [MIN_SESSION_WINDOWS] windows so brief previews and TCP/uTP slow-start
 *   ramp-up are excluded and p85 trims top outliers.
 * - If the active network type changes mid-session (e.g. Ethernet -> Wi-Fi), accumulated windows
 *   are reset so Wi-Fi and Ethernet measurements are never mixed.
 */
internal class SessionSpeedSampler(
    private val windowMs: Long = WINDOW_MS,
    private val minWindows: Int = MIN_SESSION_WINDOWS,
    private val maxWindows: Int = MAX_SESSION_WINDOWS,
) {
    private val windows = ArrayDeque<Double>()
    private var activeNetwork: NetworkKind? = null
    private var originMs: Long? = null
    private var currentBucket: Long = -1L
    private var bucketSumMbps: Double = 0.0
    private var bucketCount: Int = 0
    private var finalized = false

    @Synchronized
    fun record(stats: TorrentStats, timestampMs: Long, network: NetworkKind?) {
        if (finalized || network == null) return
        if (!isQualifyingSample(stats)) return

        val speedBytes = stats.downloadSpeedBytesPerSecond ?: return
        val mbps = speedBytes * 8.0 / 1_000_000.0

        if (activeNetwork != null && activeNetwork != network) {
            resetFor(network)
        } else if (activeNetwork == null) {
            activeNetwork = network
        }

        val start = originMs ?: timestampMs.also { originMs = it }
        val bucket = (timestampMs - start).coerceAtLeast(0L) / windowMs
        if (bucket != currentBucket) {
            flushBucket()
            currentBucket = bucket
            bucketSumMbps = mbps
            bucketCount = 1
        } else {
            bucketSumMbps += mbps
            bucketCount++
        }
    }

    /** Finalizes at most once; subsequent calls return null. */
    @Synchronized
    fun finish(): SessionSpeedMeasurement? {
        if (finalized) return null
        finalized = true
        flushBucket()
        val network = activeNetwork ?: return null
        if (windows.size < minWindows) return null
        val p85 = percentile(windows, PERCENTILE)
        return SessionSpeedMeasurement(mbps = p85, network = network, windowCount = windows.size)
    }

    private fun resetFor(network: NetworkKind) {
        windows.clear()
        activeNetwork = network
        originMs = null
        currentBucket = -1L
        bucketSumMbps = 0.0
        bucketCount = 0
    }

    private fun flushBucket() {
        if (bucketCount <= 0) return
        if (windows.size >= maxWindows) windows.removeFirst()
        windows.addLast(bucketSumMbps / bucketCount)
        bucketSumMbps = 0.0
        bucketCount = 0
    }

    companion object {
        /** §4.1: 5-second aggregation windows smooth short bursts and balance 1 s vs 10 s poll rates. */
        const val WINDOW_MS = 5_000L

        /** Healthy-swarm thresholds: at least 10 connected seeders OR 10 active peers. */
        const val MIN_HEALTHY_SEEDERS = 10
        const val MIN_HEALTHY_PEERS = 10

        /**
         * Minimum throughput (~0.512 Mbit/s) to count as active download rather than paused,
         * full-buffer, or background BitTorrent protocol trickle.
         */
        const val MIN_ACTIVE_DOWNLOAD_BYTES_PER_SEC = 64_000.0

        /**
         * Minimum number of 5 s windows required to accept a session:
         * ~30 s during 1 s/2 s polling or ~50-60 s during 10 s playback heartbeat.
         * Filters out quick previews and slow-start ramp-up, and ensures p85 trims top spikes.
         */
        const val MIN_SESSION_WINDOWS = 6

        /** Upper bound on retained windows per session (~1-2 h of viewing) to keep memory O(1). */
        const val MAX_SESSION_WINDOWS = 720

        /** §4.1: 85th percentile across session windows. */
        const val PERCENTILE = 0.85

        internal fun isQualifyingSample(stats: TorrentStats): Boolean {
            if (stats.state != TorrentState.PRELOADING && stats.state != TorrentState.WORKING) return false
            val speed = stats.downloadSpeedBytesPerSecond ?: return false
            if (!speed.isFinite() || speed < MIN_ACTIVE_DOWNLOAD_BYTES_PER_SEC) return false
            val seeders = stats.connectedSeeders ?: 0
            val peers = stats.activePeers ?: 0
            return seeders >= MIN_HEALTHY_SEEDERS || peers >= MIN_HEALTHY_PEERS
        }

        internal fun percentile(values: Collection<Double>, p: Double): Double {
            require(values.isNotEmpty())
            val sorted = values.sorted()
            if (sorted.size == 1) return sorted[0]
            val idx = p.coerceIn(0.0, 1.0) * (sorted.size - 1)
            val lo = floor(idx).toInt()
            val hi = ceil(idx).toInt()
            val frac = idx - lo
            return sorted[lo] + frac * (sorted[hi] - sorted[lo])
        }
    }
}

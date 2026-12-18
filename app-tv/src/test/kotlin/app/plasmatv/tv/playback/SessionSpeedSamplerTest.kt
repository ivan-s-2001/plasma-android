package app.plasmatv.tv.playback

import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentEngine
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.core.model.torrent.TorrentState
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.tv.data.NetworkKind
import app.plasmatv.tv.ui.files.TorrentSelection
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionSpeedSamplerTest {
    private fun stats(
        speedMbps: Double?,
        state: TorrentState = TorrentState.WORKING,
        seeders: Int? = 15,
        peers: Int? = 5,
    ) = TorrentStats(
        state = state,
        totalPeers = 50,
        activePeers = peers,
        connectedSeeders = seeders,
        downloadSpeedBytesPerSecond = speedMbps?.let { it * 1_000_000.0 / 8.0 },
        preloadedBytes = 1024L,
    )

    @Test fun computesP85Over5SecondWindowsAndSmoothsMultiSampleWindows() {
        val sampler = SessionSpeedSampler()
        // Window 0 (0..4999 ms): 10, 20, 30 -> mean 20 Mbps
        sampler.record(stats(10.0), 0L, NetworkKind.WIFI)
        sampler.record(stats(20.0), 1_000L, NetworkKind.WIFI)
        sampler.record(stats(30.0), 2_000L, NetworkKind.WIFI)
        // Windows 1..5 (one sample per 5s window): 30, 40, 50, 60, 100 Mbps
        sampler.record(stats(30.0), 5_000L, NetworkKind.WIFI)
        sampler.record(stats(40.0), 10_000L, NetworkKind.WIFI)
        sampler.record(stats(50.0), 15_000L, NetworkKind.WIFI)
        sampler.record(stats(60.0), 20_000L, NetworkKind.WIFI)
        sampler.record(stats(100.0), 25_000L, NetworkKind.WIFI)

        val result = sampler.finish()
        assertNotNull(result)
        // Sorted 6 windows: [20, 30, 40, 50, 60, 100]; index = 0.85 * 5 = 4.25 -> 60 + 0.25 * (100 - 60) = 70.0
        assertEquals(70.0, result!!.mbps, 0.001)
        assertEquals(NetworkKind.WIFI, result.network)
        assertEquals(6, result.windowCount)
        // Second finish is idempotent and returns null.
        assertNull(sampler.finish())
    }

    @Test fun rejectsSessionBelowMinimumWindowThreshold() {
        val sampler = SessionSpeedSampler()
        repeat(SessionSpeedSampler.MIN_SESSION_WINDOWS - 1) { i ->
            sampler.record(stats(50.0), i * SessionSpeedSampler.WINDOW_MS, NetworkKind.ETHERNET)
        }
        assertNull(sampler.finish())
    }

    @Test fun acceptsSessionAtExactMinimumWindowThreshold() {
        val sampler = SessionSpeedSampler()
        repeat(SessionSpeedSampler.MIN_SESSION_WINDOWS) { i ->
            sampler.record(stats(42.0), i * SessionSpeedSampler.WINDOW_MS, NetworkKind.ETHERNET)
        }
        val result = sampler.finish()
        assertNotNull(result)
        assertEquals(42.0, result!!.mbps, 0.001)
        assertEquals(SessionSpeedSampler.MIN_SESSION_WINDOWS, result.windowCount)
    }

    @Test fun rejectsUnhealthySwarmAndAcceptsAtExactBoundary10() {
        // Unhealthy: 9 seeders AND 9 active peers -> rejected.
        val unhealthy = SessionSpeedSampler()
        repeat(8) { i ->
            unhealthy.record(stats(50.0, seeders = 9, peers = 9), i * 5_000L, NetworkKind.WIFI)
        }
        assertNull(unhealthy.finish())

        // Healthy by seeders == 10 (even with peers == 0).
        val bySeeders = SessionSpeedSampler()
        repeat(6) { i ->
            bySeeders.record(stats(35.0, seeders = 10, peers = 0), i * 5_000L, NetworkKind.WIFI)
        }
        assertEquals(35.0, bySeeders.finish()!!.mbps, 0.001)

        // Healthy by activePeers == 10 (even with seeders == 0).
        val byPeers = SessionSpeedSampler()
        repeat(6) { i ->
            byPeers.record(stats(28.0, seeders = 0, peers = 10), i * 5_000L, NetworkKind.WIFI)
        }
        assertEquals(28.0, byPeers.finish()!!.mbps, 0.001)
    }

    @Test fun rejectsNonActiveStatesAndIdleSpeedsButAcceptsPreloadingAndWorking() {
        val sampler = SessionSpeedSampler()
        var t = 0L
        // Rejected states & speeds:
        for (badState in listOf(TorrentState.ADDED, TorrentState.GETTING_METADATA, TorrentState.CLOSED, TorrentState.UNKNOWN)) {
            sampler.record(stats(80.0, state = badState), t, NetworkKind.WIFI)
            t += 5_000L
        }
        // Null, NaN, zero, and sub-threshold trickle (63_999 B/s < 64_000 B/s):
        sampler.record(stats(null), t, NetworkKind.WIFI); t += 5_000L
        sampler.record(stats(Double.NaN), t, NetworkKind.WIFI); t += 5_000L
        sampler.record(stats(0.0), t, NetworkKind.WIFI); t += 5_000L
        sampler.record(
            TorrentStats(TorrentState.WORKING, 20, 15, 15, SessionSpeedSampler.MIN_ACTIVE_DOWNLOAD_BYTES_PER_SEC - 1.0, 0L),
            t,
            NetworkKind.WIFI,
        ); t += 5_000L
        assertNull(sampler.finish())

        // Accepted: PRELOADING (TorrServer) + WORKING (embedded) at >= 64_000 B/s.
        val valid = SessionSpeedSampler()
        repeat(3) { i ->
            valid.record(stats(24.0, state = TorrentState.PRELOADING), i * 5_000L, NetworkKind.ETHERNET)
        }
        repeat(3) { i ->
            valid.record(stats(24.0, state = TorrentState.WORKING), (i + 3) * 5_000L, NetworkKind.ETHERNET)
        }
        assertEquals(24.0, valid.finish()!!.mbps, 0.001)
    }

    @Test fun resetsAccumulatedWindowsWhenNetworkChangesMidSession() {
        val sampler = SessionSpeedSampler()
        // 5 windows on Ethernet, then switch to Wi-Fi for 6 windows -> only Wi-Fi is counted.
        repeat(5) { i ->
            sampler.record(stats(90.0), i * 5_000L, NetworkKind.ETHERNET)
        }
        repeat(6) { i ->
            sampler.record(stats(22.0), (5 + i) * 5_000L, NetworkKind.WIFI)
        }
        val result = sampler.finish()
        assertNotNull(result)
        assertEquals(NetworkKind.WIFI, result!!.network)
        assertEquals(22.0, result.mbps, 0.001)
    }

    @Test fun torrentSelectionFeedsSingleSessionStatsLoopIntoSpeedCallbackOnce() = runTest {
        var polls = 0
        val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
        val file = TorrentFile(TorrentFileId(1), "movie.mkv", 2_000_000_000L)
        val session = object : TorrentSession {
            override val infoHash = hash
            override suspend fun awaitMetadata(timeout: Duration) = TorrentMetadata(hash, "Movie", listOf(file))
            override suspend fun prepare(fileId: TorrentFileId) = StreamHandle("http://127.0.0.1/stream", file.sizeBytes, "video/x-matroska")
            override suspend fun stats(): TorrentStats {
                polls++
                return stats(speedMbps = 40.0, state = TorrentState.WORKING, seeders = 25, peers = 12)
            }
            override suspend fun close() {}
        }
        val engine = object : TorrentEngine {
            override suspend fun probe() = "test"
            override suspend fun open(locator: TorrentLocator) = session
        }

        val recorded = mutableListOf<SessionSpeedMeasurement>()
        val holder = TorrentSessionHolder(backgroundScope)
        val selection = TorrentSelection(
            scope = backgroundScope,
            holder = holder,
            parsingDispatcher = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime },
            networkKind = { NetworkKind.ETHERNET },
            onSessionSpeed = { recorded += it },
            engineProvider = { engine },
        )

        val candidate = SourceCandidate(
            ProviderId("test"),
            hash.hex,
            "Movie 1080p",
            listOf("rutracker"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
            null,
            2_000_000_000L,
            25,
            12,
            Instant.EPOCH,
            null,
            Detected(VideoResolution.FULL_HD, AttributeSource.TITLE),
            emptySet(),
            null,
            null,
            emptyList(),
            emptyList(),
            emptySet(),
            emptySet(),
            null,
        )
        selection.select(candidate)
        runCurrent()

        // 6 heartbeat ticks (every 10 s -> 6 distinct 5 s windows) with NO extra poll loop.
        advanceTimeBy(SessionStats.HEARTBEAT_MS * 6 + 100L)
        runCurrent()
        assertEquals("Exactly one poll per heartbeat, no duplicate polling", 6, polls)

        selection.clear()
        runCurrent()

        assertEquals(1, recorded.size)
        assertEquals(40.0, recorded.single().mbps, 0.001)
        assertEquals(NetworkKind.ETHERNET, recorded.single().network)
        assertEquals(6, recorded.single().windowCount)

        // Calling clear again never double-records.
        selection.clear()
        runCurrent()
        assertEquals(1, recorded.size)
    }
}

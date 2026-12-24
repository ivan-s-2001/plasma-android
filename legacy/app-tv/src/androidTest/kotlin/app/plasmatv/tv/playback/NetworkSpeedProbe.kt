package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.core.sync.DEVICE_SPEED_SECTION
import app.plasmatv.core.sync.isDeviceSpeedKey
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentEngine
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.DeviceSpeedFingerprint
import app.plasmatv.tv.data.readAndroidNetworkLink
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Emulator probe for AUTOPICK-SPEED on `tv34`:
 * verifies real Android ConnectivityManager link info, hashed device fingerprint, native embedded
 * engine probe, single SessionStats -> SessionSpeedSampler -> NetworkSpeedStore -> Room sync
 * register persistence, and effectiveSpeedMbps() update.
 */
class NetworkSpeedProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var activity: Activity? = null
        try {
            activity = startActivitySync(
                Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            runBlocking {
                val app = targetContext.applicationContext as PlasmaApp
                val container = app.container

                // 1. Fingerprint must be 32 lowercase hex chars without plaintext device/model name.
                val fingerprint = DeviceSpeedFingerprint.forAndroid(targetContext)
                check(isDeviceSpeedKey(fingerprint)) { "Invalid fingerprint format" }
                result.putInt("fingerprintLen", fingerprint.length)

                // 2. Real ConnectivityManager link info on emulator.
                val link = checkNotNull(readAndroidNetworkLink(targetContext)) { "No active Wi-Fi/Ethernet network" }
                result.putString("networkKind", link.kind.wire)
                result.putInt("linkDownstreamKbps", link.linkDownstreamKbps ?: -1)

                // 3. Probe the real embedded native engine (nuvio-engine service).
                val embedded = EmbeddedTorrentEngine(targetContext, TorrentFileFetcher { error("unused") }) { EmbeddedEngineOptions(5689, false) }
                val engineVersion = embedded.probe()
                check(engineVersion.isNotBlank()) { "Embedded engine probe returned blank version" }
                result.putString("embeddedEngine", engineVersion)

                // 4. Run TorrentSelection with real SessionStats + SessionSpeedSampler -> container.networkSpeed.
                // Uses a synthetic clock stepped across 6 windows (5s each) while feeding realistic WORKING
                // stats from a healthy swarm so the test finishes in <2s while exercising the full app stack.
                val beforeCount = container.networkSpeed.currentSummary().samples.size
                val tick = AtomicInteger(0)
                val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
                val file = TorrentFile(TorrentFileId(1), "probe.mkv", 4_000_000_000L)
                val speeds = doubleArrayOf(30.0, 34.0, 38.0, 42.0, 46.0, 50.0)
                val probeSession = object : TorrentSession {
                    override val infoHash = hash
                    override suspend fun awaitMetadata(timeout: Duration) = TorrentMetadata(hash, "Probe", listOf(file))
                    override suspend fun prepare(fileId: TorrentFileId) =
                        StreamHandle("http://127.0.0.1:1/probe.mkv", file.sizeBytes, "video/x-matroska")
                    override suspend fun stats(): TorrentStats {
                        delay(55L)
                        val idx = tick.getAndIncrement().coerceAtMost(speeds.lastIndex)
                        return TorrentStats(
                            state = TorrentState.WORKING,
                            totalPeers = 60,
                            activePeers = 18,
                            connectedSeeders = 24,
                            downloadSpeedBytesPerSecond = speeds[idx] * 1_000_000.0 / 8.0,
                            preloadedBytes = 1024L * 1024L,
                        )
                    }
                    override suspend fun close() {}
                }
                val probeEngine = object : TorrentEngine {
                    override suspend fun probe() = engineVersion
                    override suspend fun open(locator: TorrentLocator) = probeSession
                }

                // Drive 2 sessions so V_measured (>= 2 sessions) becomes active in effectiveSpeedMbps().
                // 100x monotonic clock lets 6 x 5s windows finish in ~300ms while exercising the real
                // SessionStats -> SessionSpeedSampler -> NetworkSpeedStore -> Room sync stack.
                val startNano = System.nanoTime()
                val fastClock: () -> Long = { ((System.nanoTime() - startNano) / 1_000_000L) * 100L }
                repeat(2) { runIdx ->
                    tick.set(0)
                    val selection = TorrentSelection(
                        scope = scope,
                        holder = container.torrentSessions,
                        nowMs = fastClock,
                        networkKind = container.networkSpeed::currentNetworkKind,
                        onSessionSpeed = container.networkSpeed::recordSession,
                        engineProvider = { probeEngine },
                    )
                    val candidate = SourceCandidate(
                        ProviderId("probe"), hash.hex, "Probe 1080p", listOf("probe"),
                        TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
                        null, file.sizeBytes, 24, 18, Instant.EPOCH, null,
                        Detected(VideoResolution.FULL_HD, AttributeSource.TITLE),
                        emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
                    )
                    selection.select(candidate)
                    withTimeout(10_000L) {
                        selection.state.first { it is TorrentSelectionState.Ready }
                    }
                    // Subscribe at 50ms real (= 5_000ms virtual under 100x clock) until 6 healthy windows are sampled.
                    withTimeout(10_000L) {
                        selection.statsAt(50L).first {
                            it != null && tick.get() >= SessionSpeedSampler.MIN_SESSION_WINDOWS
                        }
                    }
                    selection.clear()

                    // Wait for async persistence on appScope into Room sync register.
                    val expectedMin = (beforeCount + runIdx + 1).coerceAtMost(10)
                    withTimeout(10_000L) {
                        while (container.networkSpeed.currentSummary().samples.size < expectedMin) {
                            delay(50L)
                        }
                    }
                }

                val afterSummary = container.networkSpeed.currentSummary()
                val effective = checkNotNull(container.networkSpeed.effectiveSpeedMbps()) { "effectiveSpeedMbps was null" }
                val syncRecord = container.sync.core.nonProgressRecords()
                    .firstOrNull { it.address.section == DEVICE_SPEED_SECTION && it.address.entity == fingerprint }
                check(syncRecord != null) { "device-speed sync register not found in SyncCore" }

                result.putInt("samplesBefore", beforeCount)
                result.putInt("samplesAfter", afterSummary.samples.size)
                result.putDouble("effectiveSpeedMbps", effective)
                result.putString("syncRegisterSection", syncRecord.address.section)
            }
            activity?.let { act -> runOnMainSync { act.finish() } }
            finish(Activity.RESULT_OK, result)
        } catch (t: Throwable) {
            result.putString("error", "${t.javaClass.simpleName}: ${t.message}")
            activity?.let { act -> runOnMainSync { act.finish() } }
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            scope.cancel()
        }
    }
}

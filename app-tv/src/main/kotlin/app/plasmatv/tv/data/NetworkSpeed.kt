package app.plasmatv.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.sync.DEVICE_SPEED_SECTION
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.isDeviceSpeedKey
import app.plasmatv.tv.playback.SessionSpeedMeasurement
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.round

/** Transport type for separating Wi-Fi and Ethernet speed summaries (no SSID / location permission). */
enum class NetworkKind(val wire: String) {
    WIFI("wifi"),
    ETHERNET("ethernet");

    companion object {
        fun fromWire(value: String?): NetworkKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Current active network transport and PHY downstream bandwidth reported by Android ConnectivityManager. */
data class NetworkLinkInfo(
    val kind: NetworkKind,
    /** Downstream PHY link bandwidth in kbit/s; null when unknown or <= 0. */
    val linkDownstreamKbps: Int?,
)

/** One completed session's p85 speed result stored in the ring summary. */
data class SpeedSample(
    val mbps: Double,
    val network: NetworkKind,
)

/**
 * Compact ring summary of the last [DEFAULT_MAX_SAMPLES] completed sessions for one TV.
 *
 * Implements `docs/research/autopick-balance-2026-12.md` §4.1–4.3 (owner decision 2026-12-16):
 * - Stores a bounded ring of session outcomes (oldest evicted beyond N=10), never a growing log.
 * - `V_measured` = median of samples matching the current [NetworkKind], requiring >= 2 samples.
 * - `V_link_cap` = PHY downstream bandwidth × 0.5 (Wi-Fi) or × 0.85 (Ethernet).
 * - `V_user` = `min(V_measured, V_link_cap)`, or on cold start `min(DEFAULT_USER_SPEED_MBPS, V_link_cap)`.
 */
data class NetworkSpeedSummary(
    val samples: List<SpeedSample> = emptyList(),
) {
    fun append(
        mbps: Double,
        network: NetworkKind,
        maxSamples: Int = DEFAULT_MAX_SAMPLES,
    ): NetworkSpeedSummary {
        if (!mbps.isFinite() || mbps <= 0.0) return this
        val rounded = round(mbps * 10.0) / 10.0
        if (rounded <= 0.0) return this
        val updated = (samples + SpeedSample(rounded, network)).takeLast(maxSamples.coerceAtLeast(1))
        return NetworkSpeedSummary(updated)
    }

    /** Median of recorded session results for [network], or null if fewer than [MIN_SESSIONS_FOR_MEASURED]. */
    fun measuredMbps(network: NetworkKind): Double? {
        val matching = samples.asSequence()
            .filter { it.network == network && it.mbps.isFinite() && it.mbps > 0.0 }
            .map { it.mbps }
            .sorted()
            .toList()
        if (matching.size < MIN_SESSIONS_FOR_MEASURED) return null
        val mid = matching.size / 2
        return if (matching.size % 2 == 1) matching[mid]
        else (matching[mid - 1] + matching[mid]) / 2.0
    }

    /**
     * Effective network speed `V_user` in Mbit/s for [AutoPickContext.measuredSpeedMbps].
     * Returns null when the active network is unknown (offline / non-Wi-Fi/Ethernet), letting
     * [AutoPick] fall back to [AutoPick.DEFAULT_USER_SPEED_MBPS].
     */
    fun effectiveSpeedMbps(link: NetworkLinkInfo?): Double? {
        if (link == null) return null
        val cap = linkCapMbps(link)
        val measured = measuredMbps(link.kind)
        val base = measured ?: AutoPick.DEFAULT_USER_SPEED_MBPS
        return if (cap != null) minOf(base, cap) else base
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("v", SCHEMA_VERSION)
        putJsonArray("samples") {
            for (s in samples) {
                addJsonObject {
                    put("mbps", s.mbps)
                    put("net", s.network.wire)
                }
            }
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_MAX_SAMPLES = 10
        const val MIN_SESSIONS_FOR_MEASURED = 2
        const val WIFI_LINK_FACTOR = 0.5
        const val ETHERNET_LINK_FACTOR = 0.85

        fun linkCapMbps(link: NetworkLinkInfo): Double? {
            val kbps = link.linkDownstreamKbps?.takeIf { it > 0 } ?: return null
            val factor = when (link.kind) {
                NetworkKind.WIFI -> WIFI_LINK_FACTOR
                NetworkKind.ETHERNET -> ETHERNET_LINK_FACTOR
            }
            return (kbps / 1_000.0) * factor
        }

        /** Tolerant decoder: ignores unknown fields/networks and invalid entries without crashing. */
        fun fromJson(element: JsonElement?, maxSamples: Int = DEFAULT_MAX_SAMPLES): NetworkSpeedSummary {
            val obj = element as? JsonObject ?: return NetworkSpeedSummary()
            val arr = obj["samples"] as? JsonArray ?: return NetworkSpeedSummary()
            val parsed = arr.mapNotNull { item ->
                val entry = item as? JsonObject ?: return@mapNotNull null
                val mbps = (entry["mbps"] as? JsonPrimitive)?.doubleOrNull
                    ?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
                val net = NetworkKind.fromWire((entry["net"] as? JsonPrimitive)?.contentOrNull)
                    ?: return@mapNotNull null
                SpeedSample(mbps, net)
            }.takeLast(maxSamples.coerceAtLeast(1))
            return NetworkSpeedSummary(parsed)
        }
    }
}

/**
 * Stable per-TV fingerprint surviving factory reset (owner decision 2026-12-16).
 *
 * Hashes manufacturer + model + `Settings.Global.DEVICE_NAME` with SHA-256 (128-bit lowercase hex)
 * so no plaintext device name or personal data ever enters the sync register key or payload.
 * Two identical TVs with the same device name share one summary (accepted trade-off).
 */
internal object DeviceSpeedFingerprint {
    fun compute(manufacturer: String?, model: String?, deviceName: String?): String {
        fun norm(s: String?) = s.orEmpty().trim().lowercase(Locale.ROOT)
        val canonical = "v1\u0000${norm(manufacturer)}\u0000${norm(model)}\u0000${norm(deviceName)}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (i in 0 until 16) {
                val b = digest[i].toInt() and 0xFF
                append(HEX[b ushr 4])
                append(HEX[b and 0x0F])
            }
        }
    }

    fun forAndroid(context: Context): String {
        val name = runCatching {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        return compute(Build.MANUFACTURER, Build.MODEL, name)
    }

    private const val HEX = "0123456789abcdef"
}

/** Reads active Wi-Fi/Ethernet transport and PHY downstream bandwidth without SSID or location permissions. */
internal fun readAndroidNetworkLink(context: Context): NetworkLinkInfo? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = cm.activeNetwork ?: return null
    val caps = cm.getNetworkCapabilities(active) ?: return null
    val kind = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.ETHERNET
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WIFI
        else -> return null
    }
    val kbps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }
    return NetworkLinkInfo(kind, kbps)
}

/**
 * Single owner of this TV's measured network speed summary, synced via `:core:sync` under
 * `device-speed:<fingerprint>`.
 *
 * - Reads only this TV's own register (`address.entity == deviceKey`); other TVs' summaries are ignored.
 * - Survives factory reset: after reset and sync restore, the TV computes the same fingerprint and
 *   picks up its synced summary automatically.
 * - All writes run off the main thread on [scope] so ViewModel cancellation never aborts persistence.
 */
class NetworkSpeedStore(
    private val readRecords: suspend () -> List<Event>,
    private val observeRecords: () -> Flow<List<Event>>,
    private val writeRecord: suspend (String, JsonElement?) -> Unit,
    private val deviceKeyProvider: () -> String,
    private val scope: CoroutineScope,
    private val linkInfo: () -> NetworkLinkInfo?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxSamples: Int = NetworkSpeedSummary.DEFAULT_MAX_SAMPLES,
    private val logInfo: (String) -> Unit = { android.util.Log.i("NetworkSpeed", it) },
    private val logWarn: (String, Throwable) -> Unit = { msg, e -> android.util.Log.w("NetworkSpeed", msg, e) },
) {
    constructor(
        shared: SharedData,
        deviceKeyProvider: () -> String,
        scope: CoroutineScope,
        linkInfo: () -> NetworkLinkInfo?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        maxSamples: Int = NetworkSpeedSummary.DEFAULT_MAX_SAMPLES,
    ) : this(
        readRecords = { shared.core.nonProgressRecords() },
        observeRecords = { shared.observe(DEVICE_SPEED_SECTION) },
        writeRecord = { entity, value -> shared.set(DEVICE_SPEED_SECTION, entity, value) },
        deviceKeyProvider = deviceKeyProvider,
        scope = scope,
        linkInfo = linkInfo,
        ioDispatcher = ioDispatcher,
        maxSamples = maxSamples,
    )

    private val writeMutex = Mutex()
    @Volatile private var cachedKey: String? = null
    private val _summary = MutableStateFlow<NetworkSpeedSummary?>(null)
    val summary: StateFlow<NetworkSpeedSummary?> = _summary.asStateFlow()

    init {
        scope.launch(ioDispatcher) {
            try {
                val key = resolveDeviceKey()
                observeRecords().collect { records ->
                    _summary.value = extractOwnSummary(records, key)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("Failed to observe speed summary", e)
            }
        }
    }

    fun currentNetworkKind(): NetworkKind? = linkInfo()?.kind

    suspend fun currentSummary(): NetworkSpeedSummary {
        _summary.value?.let { return it }
        return withContext(ioDispatcher) {
            val key = resolveDeviceKey()
            val loaded = extractOwnSummary(readRecords(), key)
            _summary.value = loaded
            loaded
        }
    }

    /** Single access point for all `AutoPick.choose` / `AutoPick.rankForSelection` calls. */
    suspend fun effectiveSpeedMbps(): Double? {
        val current = try {
            currentSummary()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("Failed to read speed summary", e)
            NetworkSpeedSummary()
        }
        return current.effectiveSpeedMbps(linkInfo())
    }

    /** Non-blocking entry point invoked when a torrent playback session stops. */
    fun recordSession(measurement: SessionSpeedMeasurement) {
        scope.launch(ioDispatcher) {
            try {
                recordSessionSuspend(measurement)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("Failed to persist session speed", e)
            }
        }
    }

    /** Persists one completed session result into this TV's synced ring summary. */
    suspend fun recordSessionSuspend(measurement: SessionSpeedMeasurement): NetworkSpeedSummary =
        writeMutex.withLock {
            withContext(ioDispatcher) {
                val key = resolveDeviceKey()
                val latest = extractOwnSummary(readRecords(), key)
                val updated = latest.append(measurement.mbps, measurement.network, maxSamples)
                if (updated != latest) {
                    writeRecord(key, updated.toJson())
                    _summary.value = updated
                    logInfo(
                        String.format(
                            Locale.US,
                            "Recorded session speed: %.1f Mbps (%s, %d windows, total=%d)",
                            measurement.mbps,
                            measurement.network.wire,
                            measurement.windowCount,
                            updated.samples.size,
                        ),
                    )
                }
                updated
            }
        }

    private fun resolveDeviceKey(): String {
        cachedKey?.let { return it }
        val computed = deviceKeyProvider()
        require(isDeviceSpeedKey(computed)) { "Invalid device speed fingerprint" }
        cachedKey = computed
        return computed
    }

    private fun extractOwnSummary(records: List<Event>, key: String): NetworkSpeedSummary {
        val own = records.asSequence()
            .filter { it.address.section == DEVICE_SPEED_SECTION && it.address.entity == key && it.action == "put" }
            .maxByOrNull { it.changed }
        return NetworkSpeedSummary.fromJson(own?.value, maxSamples)
    }
}

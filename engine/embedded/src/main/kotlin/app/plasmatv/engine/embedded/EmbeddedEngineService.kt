package app.plasmatv.engine.embedded

import android.app.*
import android.content.Intent
import android.os.*
import android.util.Log
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.*
import com.nuvio.engine.*
import java.io.File
import kotlinx.coroutines.*
import kotlin.time.Duration.Companion.milliseconds

/** All JNI handles live here. The AIDL boundary remains valid with android:process=":torrent". */
class EmbeddedEngineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Wi-Fi stays awake while any session is active (preparation included); null-safe when the
    // device has no Wi-Fi service. Mode choice and API-level notes: EmbeddedWifiLock.kt.
    // Resolved in onCreate: the service context is attached only after the constructor runs.
    private lateinit var wifiLock: EmbeddedWifiLock
    private lateinit var sessions: EmbeddedServiceSessions
    private val binder = object : IEngine.Stub() {
        override fun call(operation: String, arguments: Bundle, torrent: ParcelFileDescriptor?): Bundle = runBlocking(Dispatchers.IO) {
            try {
                guarded { dispatch(operation, arguments, torrent) }
            } catch (e: TorrentEngineException) {
                Bundle().apply { putString("error", EmbeddedRpcErrors.encode(e.error)) }
            }
        }
    }
    override fun onBind(intent: Intent) = binder

    override fun onCreate() {
        super.onCreate()
        wifiLock = systemEmbeddedWifiLock(this)
        sessions = EmbeddedServiceSessions(scope, ::foreground, wifiLock)
    }

    private suspend fun dispatch(op: String, a: Bundle, torrent: ParcelFileDescriptor?): Bundle {
        val result = Bundle()
        if (op == "probe") { result.putString("version", NuvioEngine.version); return result }
        if (op == "open") {
            val hash = InfoHash.parse(requireNotNull(a.getString("hash")))
                ?: throw TorrentEngineException(TorrentEngineError.UnsupportedLocator)
            val bytes = torrent?.let { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= 4 * 1024 * 1024) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray() }
                    .also { require(it.size <= 4 * 1024 * 1024) }
            }
            val token = sessions.open(hash, a.getString("magnet"), bytes) {
                val options = a.engineOptions()
                // The user explicitly selected USB. A missing, ambiguous or full drive must
                // never redirect gigabytes of payload writes to internal flash.
                val usb = openUsbCacheDirectory(this@EmbeddedEngineService, options.usbCacheGiB)?.takeIf { dir ->
                    runCatching { EmbeddedPayloadCache(dir).clear() }.isSuccess
                }
                val manager = getSystemService(android.app.ActivityManager::class.java)
                val ram = android.app.ActivityManager.MemoryInfo()
                manager?.getMemoryInfo(ram)
                // Never raise an explicit cap. Recalculate only on native engine creation.
                val freeMiB = (ram.availMem - ram.threshold).coerceAtLeast(0L) / (1024 * 1024)
                val ceiling = when {
                    manager == null -> options.memoryCacheMiB
                    constrainedPlaybackMemory(ram.totalMem, manager.isLowRamDevice) || ram.lowMemory || freeMiB < 512 -> 128
                    freeMiB < 1024 -> 256
                    else -> 512
                }
                val bounded = options.copy(memoryCacheMiB = minOf(options.memoryCacheMiB, ceiling))
                fun createNative(usbDirectory: File?): NuvioNative {
                    val disk = usbDirectory != null
                    val data = File(filesDir, if (disk) "torrent-engine-usb" else "torrent-engine").apply { mkdirs() }
                    // The disk payload is transient, so don't restore states referring to old pieces.
                    val resume = File(data, "nuvio-engine-state/resume")
                    if (disk && resume.exists()) check(resume.deleteRecursively())
                    val cache = usbDirectory ?: File(cacheDir, "torrent-engine").apply { mkdirs() }
                    val payload = EmbeddedPayloadCache(cache)
                    if (!disk) payload.clear()
                    val config = embeddedEngineConfig(data, cache, bounded, usbCacheActive = disk)
                    Log.i("PlasmaEngine", "create storage=${config.storageMode} memory=${config.memoryStorageCapacityBytes} " +
                        "disk=${config.diskCacheCapacityBytes} profile=${config.torrentProfile} upload=${config.uploadMode} " +
                        "mapping=${config.enablePortMapping}")
                    return NuvioNative(NuvioEngine.create(config), payload, if (disk) options.usbCacheGiB else 0)
                }
                if (usb == null) createNative(null) else try {
                    createNative(usb)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Unmount/unsupported filesystem: don't write to the TV flash, and keep RAM playback usable.
                    Log.w("PlasmaEngine", "USB cache unavailable; using RAM")
                    createNative(null)
                }
            }
            result.putString("session", token)
            return result
        }
        val token = a.getString("session")
        if (op == "close") {
            sessions.close(token)
            return result
        }
        val session = sessions.get(token)
        when (op) {
            "files" -> {
                val metadata = session.awaitMetadata(a.getLong("timeout").coerceIn(1, 120_000).milliseconds)
                // Keep Binder transactions below 1 MiB even for very large torrents.
                val page = metadata.files.drop(a.getInt("offset")).take(FILE_PAGE_SIZE)
                result.putIntArray("ids", page.map { it.id.value }.toIntArray())
                result.putStringArray("paths", page.map { it.path }.toTypedArray())
                result.putLongArray("sizes", page.map { it.sizeBytes }.toLongArray())
            }
            "prepare" -> {
                val stream = session.prepare(TorrentFileId(a.getInt("file")))
                result.putString("uri", stream.uri); result.putLong("size", stream.sizeBytes)
                result.putInt("usbCacheGiB", stream.usbCacheGiB)
            }
            "stats" -> {
                val stats = session.stats()
                result.putString("state", stats.state.name)
                stats.totalPeers?.let { result.putInt("totalPeers", it) }
                stats.activePeers?.let { result.putInt("activePeers", it) }
                stats.connectedSeeders?.let { result.putInt("seeders", it) }
                stats.downloadSpeedBytesPerSecond?.let { result.putDouble("speed", it) }
                stats.preloadedBytes?.let { result.putLong("preloaded", it) }
            }
            "stop" -> session.stopPrepared(requireNotNull(a.getString("uri")))
            else -> error("Unknown engine operation")
        }
        return result
    }

    private suspend fun foreground(active: Boolean) = withContext(Dispatchers.Main) {
        if (!active) { stopForeground(STOP_FOREGROUND_REMOVE); return@withContext }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("torrent-engine", getString(R.string.engine_notification), NotificationManager.IMPORTANCE_LOW))
        startForeground(1601, Notification.Builder(this@EmbeddedEngineService, "torrent-engine")
            .setContentTitle(getString(R.string.engine_notification))
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build())
    }
    override fun onDestroy() {
        scope.cancel()
        CoroutineScope(Dispatchers.IO).launch { sessions.destroy() }
        super.onDestroy()
    }
}

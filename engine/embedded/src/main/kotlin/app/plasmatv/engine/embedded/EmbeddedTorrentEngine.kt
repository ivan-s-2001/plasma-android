package app.plasmatv.engine.embedded

import android.content.*
import android.os.*
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/** Application-scoped service client. No JNI state or native object crosses Binder. */
class EmbeddedTorrentEngine(
    context: Context,
    fetcher: TorrentFileFetcher,
    configuration: suspend () -> EmbeddedEngineOptions,
) : TorrentEngine by EmbeddedEngineClient(BinderEmbeddedRpc(context), fetcher, configuration)

private class BinderEmbeddedRpc(context: Context) : EmbeddedRpc {
    private val context = context.applicationContext
    private val binding = Mutex()
    // Binder is synchronous. Read-only waits may be cancelled without waiting for its IO thread;
    // mutating calls are awaited in NonCancellable below so their resources can be recovered.
    private val rpcScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var remote: IEngine? = null
    private var connection: ServiceConnection? = null

    private suspend fun service(): IEngine = binding.withLock {
        remote?.takeIf { it.asBinder().isBinderAlive }?.let { return@withLock it }
        connection?.let { context.unbindService(it) }; connection = null
        val ready = CompletableDeferred<IEngine>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { ready.complete(IEngine.Stub.asInterface(binder)) }
            override fun onServiceDisconnected(name: ComponentName) { remote = null }
            override fun onNullBinding(name: ComponentName) { ready.completeExceptionally(TorrentEngineException(TorrentEngineError.Unreachable)) }
        }
        check(context.bindService(Intent(context, EmbeddedEngineService::class.java), conn, Context.BIND_AUTO_CREATE))
        connection = conn
        try { engineTimeout(15_000) { ready.await() }.also { remote = it } }
        catch (e: Throwable) { context.unbindService(conn); connection = null; throw e }
    }
    private suspend fun call(op: String, args: Bundle = Bundle(), torrent: ParcelFileDescriptor? = null): Bundle =
        rpcScope.async {
            val result = service().call(op, args, torrent)
            result.getString("error")?.let { code ->
                throw TorrentEngineException(EmbeddedRpcErrors.decode(code, TorrentFileId(args.getInt("file"))))
            }
            result
        }.await()

    override suspend fun probe() = requireNotNull(call("probe").getString("version"))

    override suspend fun open(hash: InfoHash, magnet: String?, bytes: ByteArray?, options: EmbeddedEngineOptions): String =
        withContext(Dispatchers.IO) {
            val args = Bundle().apply {
                putString("hash", hash.hex)
                putString("magnet", magnet)
                putEngineOptions(options)
            }
            val temporary = bytes?.let { File.createTempFile("metainfo-", ".torrent", context.cacheDir) }
            try {
                val result = if (temporary == null) call("open", args) else {
                    temporary.writeBytes(requireNotNull(bytes))
                    ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_READ_ONLY).use {
                        call("open", args, it)
                    }
                }
                requireNotNull(result.getString("session"))
            } finally {
                temporary?.delete()
            }
        }

    override suspend fun files(token: String, offset: Int, timeout: Duration): List<TorrentFile> {
        val page = call("files", args(token).apply {
            putInt("offset", offset)
            putLong("timeout", timeout.inWholeMilliseconds)
        })
        val ids = requireNotNull(page.getIntArray("ids"))
        val paths = requireNotNull(page.getStringArray("paths"))
        val sizes = requireNotNull(page.getLongArray("sizes"))
        return ids.indices.map { TorrentFile(TorrentFileId(ids[it]), paths[it], sizes[it]) }
    }

    override suspend fun prepare(token: String, fileId: TorrentFileId): StreamHandle {
        val result = call("prepare", args(token).apply { putInt("file", fileId.value) })
        return StreamHandle(requireNotNull(result.getString("uri")), result.getLong("size"), null, embedded = true,
            usbCacheGiB = result.getInt("usbCacheGiB", 0))
    }

    override suspend fun stats(token: String): TorrentStats {
        val result = call("stats", args(token))
        return TorrentStats(
            state = TorrentState.valueOf(requireNotNull(result.getString("state"))),
            totalPeers = if (result.containsKey("totalPeers")) result.getInt("totalPeers") else null,
            activePeers = if (result.containsKey("activePeers")) result.getInt("activePeers") else null,
            connectedSeeders = if (result.containsKey("seeders")) result.getInt("seeders") else null,
            downloadSpeedBytesPerSecond = if (result.containsKey("speed")) result.getDouble("speed") else null,
            preloadedBytes = if (result.containsKey("preloaded")) result.getLong("preloaded") else null,
        )
    }

    override suspend fun stop(token: String, uri: String) {
        call("stop", args(token).apply { putString("uri", uri) })
    }

    override suspend fun close(token: String) {
        call("close", args(token))
    }

    private fun args(token: String) = Bundle().apply { putString("session", token) }
}

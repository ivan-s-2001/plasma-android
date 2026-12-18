package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns service session tokens and serializes startup and shutdown of their engine. */
internal class EmbeddedServiceSessions(
    private val scope: CoroutineScope,
    private val foreground: suspend (Boolean) -> Unit,
) {
    private class Engine(val native: NativeEngine, val backend: EmbeddedBackend)

    private val lock = Mutex()
    private val sessions = mutableMapOf<String, EmbeddedBackendSession>()
    private var engine: Engine? = null
    private var destroyed = false

    suspend fun open(hash: InfoHash, magnet: String?, bytes: ByteArray?, create: () -> NativeEngine): String =
        lock.withLock {
            check(!destroyed)
            try {
                val active = engine ?: run {
                    foreground(true)
                    val native = create()
                    Engine(native, EmbeddedBackend(native, scope)).also { engine = it }
                }
                val session = active.backend.open(hash, magnet, bytes)
                UUID.randomUUID().toString().also { sessions[it] = session }
            } catch (e: Throwable) {
                if (sessions.isEmpty()) withContext(NonCancellable) { shutdown() }
                throw e
            }
        }

    suspend fun get(token: String?): EmbeddedBackendSession = lock.withLock { requireSession(token) }

    suspend fun close(token: String?) = lock.withLock {
        withContext(NonCancellable) {
            requireSession(token).close()
            if (sessions.size == 1) shutdown()
            sessions.remove(token)
        }
    }

    suspend fun destroy() = lock.withLock {
        destroyed = true
        sessions.clear()
        engine?.native?.shutdown()
        engine = null
    }

    private fun requireSession(token: String?) =
        sessions[token] ?: throw TorrentEngineException(TorrentEngineError.SessionClosed)

    private suspend fun shutdown() {
        engine?.native?.shutdown()
        engine = null
        foreground(false)
    }
}

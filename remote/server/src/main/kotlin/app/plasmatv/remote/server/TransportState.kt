package app.plasmatv.remote.server

import app.plasmatv.remote.protocol.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes publication and snapshot cursors. Bounded subscriber queues isolate slow peers. */
class TransportState(private val backend: RemoteBackend, private val scope: CoroutineScope) {
    val epoch: String = UUID.randomUUID().toString()
    private var sequence = 0L
    private val lock = Mutex()
    private val subscribers = mutableMapOf<Channel<String>, () -> Unit>()
    @OptIn(FlowPreview::class)
    private val collector = scope.launch {
        backend.events.shareIn(this, SharingStarted.Lazily).let { events ->
            launch { events.filter { it.type != "playback.position" }.collect { publish(it) } }
            launch { events.filter { it.type == "playback.position" }.sample(1000).collect { publish(it) } }
        }
    }
    suspend fun snapshot(): StateSnapshot = lock.withLock {
        val s = backend.snapshot()
        StateSnapshot(s.profile, s.playback, s.connections, s.revisions, epoch, sequence, s.tvName, s.preparationOperation)
    }
    private suspend fun publish(event: BackendEvent) = lock.withLock {
        val text = ProtocolCodec.encodeEvent(RemoteEvent(epoch, ++sequence, event.type, event.data)).toString()
        val slow = subscribers.filterKeys { it.trySend(text).isFailure }
        slow.forEach { (channel, close) -> subscribers.remove(channel); channel.close(); close() }
    }
    suspend fun subscribe(close: () -> Unit): Channel<String> = lock.withLock {
        Channel<String>(32).also { subscribers[it] = close }
    }
    suspend fun unsubscribe(channel: Channel<String>) = lock.withLock { subscribers.remove(channel); channel.close() }
    suspend fun stop() { collector.cancelAndJoin(); lock.withLock { subscribers.forEach { (c, close) -> c.close(); close() }; subscribers.clear() } }
}

/** A retry waits on the original execution, even if its first HTTP caller disconnected. */
class CommandDeduplicator(private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    private data class Entry(val result: Deferred<CommandOutcome>, var completedAt: Long? = null)
    private val entries = mutableMapOf<Pair<String, String>, Entry>()
    private val lock = Mutex()
    suspend fun execute(command: Command, client: ClientInfo, backend: RemoteBackend): CommandOutcome {
        val key = client.clientId to command.id
        val result = lock.withLock {
            entries.entries.removeAll { it.value.completedAt?.let { at -> now() - at >= RemoteLimits.DEDUP_TTL } == true }
            entries[key]?.result ?: run {
                if (entries.count { it.key.first == client.clientId } >= 1024)
                    return CommandOutcome.Failure(command.id, RemoteError(ErrorCode.RATE_LIMITED, "Command limit"))
                val entry = Entry(scope.async(start = CoroutineStart.LAZY) {
                    try { backend.execute(command, client) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { CommandOutcome.Failure(command.id, RemoteError(ErrorCode.INTERNAL, "Command failed")) }
                    finally { lock.withLock { entries[key]?.completedAt = now() } }
                })
                entries[key] = entry
                entry.result.also { it.start() }
            }
        }
        return result.await()
    }
}

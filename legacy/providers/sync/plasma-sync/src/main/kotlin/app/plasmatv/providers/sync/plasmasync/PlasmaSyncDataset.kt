package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class PacketCursor(val generation: String, val seq: Long)
/** DEVICE storage; a missing cursor safely replays packets. Save only after the whole page is received. */
interface PacketCursorStore {
    suspend fun load(serverId: String): PacketCursor?
    suspend fun save(serverId: String, cursor: PacketCursor)
}
class MemoryPacketCursorStore : PacketCursorStore {
    private val values = java.util.concurrent.ConcurrentHashMap<String, PacketCursor>()
    override suspend fun load(serverId: String) = values[serverId]
    override suspend fun save(serverId: String, cursor: PacketCursor) { values[serverId] = cursor }
}

class PlasmaSyncDataset(private val client: PlasmaSyncClient, private val serverId: String,
    private val cursors: PacketCursorStore,
    private val identityChanged: suspend () -> Unit = {},
) : SyncDestination {
    private var emptyRevision = 0L
    private suspend fun checked(value: JsonElement): JsonElement {
        if (value.text("serverId") != serverId) {
            identityChanged()
            throw SyncFailure(SyncError.AUTHORIZATION)
        }
        return value
    }
    override suspend fun inspect(): RemoteCut? {
        val response = checked(client.json("dataset"))
        val version = response.field("revision").nonNegativeLong()
        val head = response.field("head")
        if (head == JsonNull) { emptyRevision = version; return null }
        val count = head.field("blockCount").nonNegativeLong().takeIf { it in 1..MAX_SNAPSHOT_BLOCKS }
            ?: throw SyncFailure(SyncError.INVALID_DATA)
        val parent = head.field("parent").takeUnless { it == JsonNull }?.string()
        val ancestors = head.field("ancestors").array().map { it.string() }.toSet()
        return RemoteCut(head.text("group"), head.text("generation"), parent,
            count.toInt(), ancestors, version.toString(), descriptor(head.text("staging"), count.toInt()))
    }
    override suspend fun block(cut: RemoteCut, index: Int): ByteArray {
        if (index !in 0 until cut.blockCount) throw SyncFailure(SyncError.INVALID_DATA)
        val stage = PlasmaSyncClient.decode(cut.publication.toByteArray()).text("staging")
        return client.request("stagings/${segment(stage)}/blocks/$index").also {
            if (it.size > 256 * 1024) throw SyncFailure(SyncError.INVALID_DATA)
        }
    }
    private suspend fun page(cut: RemoteCut, after: Long, excludeOwn: Boolean): JsonElement = checked(client.json(
        "generations/${segment(cut.generation)}/packets?after=$after&upTo=${cut.version}&excludeOwn=$excludeOwn"))

    private suspend fun receivePage(cut: RemoteCut, after: Long, excludeOwn: Boolean,
        receive: suspend (ByteArray) -> Unit): Pair<Long, Boolean> {
        val page = page(cut, after, excludeOwn)
        var last = after
        for (item in page.field("items").array()) {
            val seq = item.field("seq").nonNegativeLong()
            if (seq <= last || seq > cut.version.toLong()) throw SyncFailure(SyncError.INVALID_DATA)
            val bytes = item.field("packet").record().toString().toByteArray()
            // Packet JSON formatting can differ from the originally stored bytes; the server's object
            // ID hashes those original bytes. Core validates the decoded packet and deduplicates events.
            receive(bytes)
            last = seq
        }
        val next = page.record()["next"]?.takeUnless { it == JsonNull }?.nonNegativeLong()
        if (next != null && (next <= after || next != last)) throw SyncFailure(SyncError.INVALID_DATA)
        return (next ?: cut.version.toLong()) to (next != null)
    }
    override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit,
        receive: suspend (ByteArray) -> Unit) {
        var after = 0L
        var received = 0
        do {
            val result = receivePage(cut, after, false) { receive(it); received++ }
            after = result.first
            progress(received, null)
        } while (result.second)
    }
    override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
        val stage = checked(client.json("stagings", "POST", obj("group" to JsonPrimitive(publication.group),
            "generation" to JsonPrimitive(publication.generation), "parent" to (publication.parent?.let(::JsonPrimitive) ?: JsonNull)))).text("staging")
        var count = 0
        publication.writeBlocks { bytes ->
            if (count >= client.maxSnapshotBlocks) throw SyncFailure(SyncError.INVALID_DATA)
            client.request("stagings/${segment(stage)}/blocks/${count++}", "PUT", bytes, binary = true)
            progress(count, null)
        }
        return descriptor(stage, count)
    }
    override suspend fun commit(expectedVersion: String?, staged: String) {
        val value = PlasmaSyncClient.decode(staged.toByteArray())
        checked(client.json("dataset/head", "POST", obj("staging" to JsonPrimitive(value.text("staging")),
            "blockCount" to JsonPrimitive(value.field("blocks").nonNegativeLong()),
            "expectedRevision" to JsonPrimitive(expectedVersion?.toLong() ?: emptyRevision))))
    }
    /** Foreground owner calls this in its coroutine and cancels it on leaving foreground. */
    suspend fun watchChanges(wake: () -> Unit) {
        var revision = inspect()?.version?.toLong() ?: 0
        while (true) {
            val bytes = client.request("dataset/changes?since=$revision&timeout=${client.pollTimeout}")
            if (bytes.isEmpty()) continue
            val value = checked(PlasmaSyncClient.decode(bytes))
            revision = value.field("revision").nonNegativeLong()
            wake()
        }
    }
    override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
        override val id = routeId
        override suspend fun watchChanges(wake: () -> Unit) = this@PlasmaSyncDataset.watchChanges(wake)
        // App's network gate means validated Internet. A LAN server can work without it;
        // let the HTTP attempt determine reachability and use the normal OFFLINE backoff.
        override val requiresNetwork = false
        override suspend fun exchange(): ExchangeResult {
            var uploaded = 0; var downloaded = 0
            return try {
                val cut = inspect() ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
                port.reconcile(cut)
                val old = cursors.load(serverId)
                val after = old?.takeIf { it.generation == cut.generation && it.seq <= cut.version.toLong() }?.seq ?: 0
                val result = receivePage(cut, after, true) { port.receive(it); downloaded++ }
                cursors.save(serverId, PacketCursor(cut.generation, result.first))
                val batch = port.nextBatch(cut.generation)
                if (batch != null) {
                    checked(client.jsonPacket(cut.generation, batch.bytes))
                    port.confirmStored(batch.receipt)
                    uploaded++
                }
                ExchangeResult(id, deliveryScope, uploaded, downloaded, morePending = result.second || batch != null)
            } catch (e: Exception) { ExchangeResult(id, deliveryScope, uploaded, downloaded, exchangeError(e)) }
        }
    }
    private suspend fun PlasmaSyncClient.jsonPacket(generation: String, bytes: ByteArray) = PlasmaSyncClient.decode(
        request("generations/${segment(generation)}/packets/${PlasmaSyncClient.hex(bytes)}", "PUT", bytes))
    private fun descriptor(stage: String, blocks: Int) = obj("staging" to JsonPrimitive(stage), "blocks" to JsonPrimitive(blocks)).toString()
    private fun segment(id: String): String {
        if (!id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) throw SyncFailure(SyncError.INVALID_DATA)
        return id
    }
}

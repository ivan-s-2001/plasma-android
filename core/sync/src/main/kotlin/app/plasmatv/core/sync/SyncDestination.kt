package app.plasmatv.core.sync

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable

/** A provider-owned stable view. version covers BOTH the snapshot and subsequent packets.
 * publication is the exact immutable commit descriptor returned by stage().
 * packetCount is the listed journal of the active generation — the receiver's workload estimate;
 * null when the storage pages without knowing the total in advance. packedAtMs and cloudHasUserData
 * are the manifest's cheap summary for the data-choice question: content is downloaded only after
 * the user answers (owner decision 2026-12-08, no double load). */
@Serializable
data class RemoteCut(val group: String, val generation: String, val parent: String?,
    val blockCount: Int, val ancestors: Set<String>, val version: String, val publication: String,
    val packetCount: Int? = null, val packedAtMs: Long = 0, val cloudHasUserData: Boolean = true)

/** Counted work of one enrollment, visible to the UI; total is null while it cannot be known. */
data class TransferProgress(val done: Int, val total: Int?)

class Publication internal constructor(private val snapshot: Snapshot) {
    val group get() = snapshot.group
    val generation get() = snapshot.generation
    val parent get() = snapshot.parent
    val packedAtMs get() = snapshot.packedAtMs
    /** Device-imported defaults (settings) alone do not make a set worth asking about. */
    val hasUserData get() = snapshot.records.any { it.action == "put" && it.address.section != "settings" &&
        splitProfileSection(it.address.section)?.second != "settings" } || snapshot.unapplied.isNotEmpty()
    suspend fun <T> writeBlocks(put: suspend (ByteArray) -> T) = SnapshotBlocks.write(snapshot, put)
    fun registers() = cloudRegisters(snapshot.sections, snapshot.records, snapshot.unapplied)
}

/** Application registers an instance per destination. All I/O is cancellable.
 * Replaying commit with the same staged descriptor must verify the exact visible publication. */
interface SyncDestination {
    val apiVersion: Int get() = 1
    val fileGroups: Boolean get() = false
    suspend fun readRegisters(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit): List<CloudRegister>? = null
    suspend fun inspect(): RemoteCut?
    suspend fun block(cut: RemoteCut, index: Int): ByteArray
    /** Progress receives the running count of received packets; its total is null when the storage
     * pages without knowing the whole journal in advance. One method on purpose: delegation wrappers
     * must not be able to bypass an override by forwarding to another overload. */
    suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit = { _, _ -> }, receive: suspend (ByteArray) -> Unit)
    /** Progress receives the running count of uploaded snapshot blocks. */
    suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit = { _, _ -> }): String
    suspend fun commit(expectedVersion: String?, staged: String)
    /** Notification that [cut] is the newly active head after THIS device compacted the dataset into a
     * new generation: the storage may remove the objects of superseded generations. Best effort. */
    suspend fun compacted(cut: RemoteCut) {}
    /** Owner decision 2026-12-10 (variant C): the parent generation of a dataset-SWITCH publication
      *  (confirm useRemote=false on a non-empty cloud moves the dataset to a NEW GROUP). Descendant
      *  storages accept a new group as a child of the current head; B2 publishes a new group
      *  with a null parent and links the heads by publication ID. The snapshot and the head record must carry the SAME parent
      *  ([loadCut] checks), so the choice is made BEFORE serialization. The difference lives in the
      *  provider, never in the runtime. */
    suspend fun switchParent(currentHead: RemoteCut?): String? = currentHead?.generation
    /** Removes the blocks of a staging that never committed; the descriptor is the exact string stage()
     * returned. Best effort — an abandoned staging only wastes space until the next compaction. */
    suspend fun discardStaged(staged: String) {}
    fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider
}

class StoredReceipt internal constructor(internal val issuer: SyncRoutePort, internal val generation: String,
    internal val events: Set<String>)
data class OutgoingBatch(val bytes: ByteArray, val receipt: StoredReceipt)
data class DatasetIdentity(val group: String, val generation: String, val format: Int = 1)
data class ReceiveResult(val received: Int, val applied: Int)

/** The capability supplied to a transport. Every database call validates its binding in the transaction. */
class SyncRoutePort internal constructor(private val core: SyncCore, private val route: String,
    private val destination: SyncDestination) {
    suspend fun identity() = core.datasetIdentity().let { DatasetIdentity(it.first, it.second) }
    suspend fun cloudDevice() = core.cloudDevice()
    fun cloudRegisters(folder: String? = null) = core.cloudPort(route, folder)
    suspend fun nextBatch(expectedGeneration: String? = null): OutgoingBatch? {
        val packet = core.packet(route)
        if (expectedGeneration != null && expectedGeneration != packet.generation) throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        if (packet.events.isEmpty()) return null
        return OutgoingBatch(syncJson.encodeToString(Packet.serializer(), packet).toByteArray(),
            StoredReceipt(this, packet.generation, packet.events.map { it.id }.toSet()))
    }
    suspend fun confirmStored(receipt: StoredReceipt) {
        if (receipt.issuer !== this) throw SyncFailure(SyncError.STALE_CHOICE)
        core.acknowledge(route, receipt.generation, Receipt(receipt.events))
    }
    suspend fun receive(bytes: ByteArray): ReceiveResult {
        val receipt = core.receive(decodePacket(bytes), route)
        return ReceiveResult(receipt.received.size, receipt.applied.size)
    }

    /** The application has already authorized this group. Only a proven descendant may replace it. */
    suspend fun reconcile(cut: RemoteCut) {
        val identity = identity()
        if (cut.group != identity.group) throw SyncFailure(SyncError.INITIAL_CHOICE_REQUIRED)
        if (cut.generation == identity.generation) return
        val before = core.snapshot()
        if (before.generation !in cut.ancestors) throw SyncFailure(SyncError.GENERATION_CONFLICT)
        val remote = loadCut(destination, cut)
        if (destination.inspect() != cut) throw SyncFailure(SyncError.STALE_CHOICE)
        core.acceptReplacement(remote, before, route)
    }
}

/** Packets are plain JSON. Access is governed by the provider account (owner decision 2026-11-23). */
private fun decodePacket(bytes: ByteArray): Packet {
    if (bytes.size > MAX_PACKET_BYTES) throw SyncFailure(SyncError.INVALID_DATA)
    return try { syncJson.decodeFromString(Packet.serializer(), bytes.decodeToString()) }
    catch (_: IllegalArgumentException) { throw SyncFailure(SyncError.INVALID_DATA) }
}

internal suspend fun loadSnapshot(destination: SyncDestination, cut: RemoteCut): Snapshot =
    loadSnapshot(destination, cut) { _, _ -> }

/** Fetches the snapshot blocks with bounded parallelism; [progress] reports (done, blockCount) as
 * blocks arrive. Fetching runs ahead, validation stays sequential and digest-checked. */
internal suspend fun loadSnapshot(destination: SyncDestination, cut: RemoteCut,
    progress: suspend (Int, Int) -> Unit): Snapshot {
    if (cut.blockCount !in 1..MAX_SNAPSHOT_BLOCKS) throw SyncFailure(SyncError.INVALID_DATA)
    val fetched = arrayOfNulls<ByteArray>(cut.blockCount)
    coroutineScope {
        for (window in (0 until cut.blockCount).chunked(TRANSFER_PARALLELISM)) {
            window.map { index -> async { destination.block(cut, index) } }.forEachIndexed { i, job ->
                val index = window[i]
                fetched[index] = job.await()
                progress(index + 1, cut.blockCount)
            }
        }
    }
    return SnapshotBlocks.preview(cut.blockCount) { requireNotNull(fetched[it]) { "block $it was not fetched" } }
}

internal suspend fun loadCut(destination: SyncDestination, cut: RemoteCut): Snapshot =
    loadCut(destination, cut) { _, _ -> }

    /** Rebuilds the whole remote state (snapshot blocks + journal packets); [progress] receives the
     * phase-local done count and its total (null when the storage cannot know it in advance). */
internal suspend fun loadCut(destination: SyncDestination, cut: RemoteCut,
    progress: suspend (Int, Int?) -> Unit): Snapshot {
    val registers = destination.readRegisters(cut, progress)
    if (registers != null) {
        val preview = SyncState(cut.group, "preview", cut.generation)
        val isolated = SyncCore(object : SyncStore {
            override suspend fun <T> transaction(block: (SyncState) -> T) = block(preview)
        })
        isolated.mergeCloudRegisters(registers)
        return isolated.snapshot().copy(packedAtMs = cut.packedAtMs)
    }
    val snapshot = loadSnapshot(destination, cut) { done, total -> progress(done, total) }
    if (snapshot.group != cut.group || snapshot.generation != cut.generation || snapshot.parent != cut.parent)
        throw SyncFailure(SyncError.INVALID_DATA)
    val preview = SyncState(cut.group, "preview", cut.generation)
    val isolated = SyncCore(object : SyncStore {
        override suspend fun <T> transaction(block: (SyncState) -> T) = block(preview)
    })
    isolated.replaceLocal(snapshot, isolated.snapshot())
    destination.readPackets(cut, progress) { isolated.receive(decodePacket(it)) }
    return isolated.snapshot().copy(packedAtMs = snapshot.packedAtMs)
}

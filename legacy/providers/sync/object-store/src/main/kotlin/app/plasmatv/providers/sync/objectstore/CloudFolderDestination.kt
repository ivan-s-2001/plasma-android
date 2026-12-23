package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/** The active-group pointer changes only on enrollment or an explicit dataset switch. */
class CloudFolderDestination(
    private val objects: (String) -> ObjectStorage,
    private val prepare: suspend () -> Unit,
    private val cache: B2ObjectCache = B2ObjectCache.Disabled,
) : SyncDestination {
    @Serializable
    private data class Head(val format: Int = 1, val id: String, val previous: String?,
        val group: String, val generation: String, val parent: String?, val seedDevice: String,
        val seedId: String, val blocks: List<String>, val packedAtMs: Long, val hasUserData: Boolean) {
        fun cut() = RemoteCut(group, generation, parent, blocks.size, emptySet(), id,
            syncJson.encodeToString(this), packedAtMs = packedAtMs, cloudHasUserData = hasUserData)

        fun seed() = StoredObject(seedId, "tv-$seedDevice-1-full")
    }

    override val fileGroups = true
    private val heads = objects("b2-heads")
    private val stagedBlocks = objects("b2-staged")
    private val lock = Mutex()
    private val decoded = mutableMapOf<String, Head>()
    private var lastHead: Head? = null

    override suspend fun inspect(): RemoteCut? {
        val head = active() ?: return null
        val cut = head.cut()
        // A visible head can already have publications hidden in LIST. Its seed cannot prove emptiness.
        return cut.copy(cloudHasUserData = true)
    }

    private suspend fun active(): Head? = lock.withLock {
        val ids = heads.list().distinct()
        val idSet = ids.toSet()
        decoded.keys.retainAll(idSet)
        cache.retain(HEADS_NAMESPACE, idSet)
        val missing = ids.filter { it !in decoded }
        if (missing.isNotEmpty()) {
            val gate = Semaphore(TRANSFER_PARALLELISM)
            val loaded = coroutineScope {
                missing.map { id -> async { id to readHead(id, gate) } }.awaitAll()
            }
            for ((id, head) in loaded) decoded[id] = head
        }
        val all = ids.map { decoded.getValue(it) }.distinct()
        if (all.groupBy { it.id }.values.any { it.size > 1 }) throw SyncFailure(SyncError.INVALID_DATA)
        val children = all.groupBy { it.previous }
        var head = children[null]?.firstOrNull()
        if (head == null && all.isNotEmpty()) throw SyncFailure(SyncError.TEMPORARY_FAILURE)
        val visited = mutableSetOf<String>()
        while (head != null) {
            if (!visited.add(head.id)) throw SyncFailure(SyncError.INVALID_DATA)
            head = children[head.id]?.firstOrNull() ?: break
        }
        val last = lastHead
        if (last != null && last.id !in visited) {
            val byId = all.associateBy { it.id }
            val seen = mutableSetOf<String>()
            var previous: String? = last.id
            while (previous != null) {
                val candidate = byId[previous] ?: throw SyncFailure(SyncError.TEMPORARY_FAILURE)
                if (!seen.add(previous)) throw SyncFailure(SyncError.INVALID_DATA)
                previous = candidate.previous
            }
        }
        lastHead = head
        head
    }

    override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
        prepare()
        val previous = active()
        val id = UUID.randomUUID().toString()
        val seed = CloudPublication(publication.group, "seed-$id", 1, false, publication.registers())
        val seedId = CloudFileWire.write(group(publication.group), seed)
        progress(1, null)
        var index = 1
        val blockIds = publication.writeBlocks { bytes ->
            CloudFileWire.putChecked(stagedBlocks, "b2-stage", bytes).also { progress(++index, null) }
        }
        return syncJson.encodeToString(Head(id = id, previous = previous?.id, group = publication.group,
            generation = publication.generation, parent = publication.parent, seedDevice = seed.device,
            seedId = seedId, blocks = blockIds, packedAtMs = publication.packedAtMs,
            hasUserData = publication.hasUserData))
    }

    override suspend fun commit(expectedVersion: String?, staged: String) {
        val selected = decode(staged)
        val visible = inspect()
        if (visible?.publication == staged) {
            completeSwitch(selected)
            return
        }
        val previous = visible?.let { decode(it.publication) }
        if (visible?.version != expectedVersion || previous?.id != selected.previous)
            throw SyncFailure(SyncError.STALE_CHOICE)
        // A reader of the old folder can discover a possible switch in its ordinary LIST.
        // Write the hint before the authoritative head so an interrupted switch cannot hide a commit.
        val hintId = previous?.let {
            CloudFileWire.putChecked(group(it.group), switchHint(it), byteArrayOf(1))
        }
        CloudFileWire.putChecked(heads, "b2-head", staged.encodeToByteArray())
        val accepted = active()
        if (accepted?.id != selected.id) throw SyncFailure(
            if (accepted?.id == selected.previous) SyncError.TEMPORARY_FAILURE else SyncError.GENERATION_CONFLICT,
        )
        completeSwitch(selected, hintId)
    }

    /** Preserve discovery by readers still bound to the old folder, then remove the preparation hint.
     * The completed marker must be visible to LIST before the preparation hint can disappear. */
    private suspend fun completeSwitch(selected: Head, hintId: String? = null) {
        val previous = selected.previous ?: return
        val old = lock.withLock { decoded.values.firstOrNull { it.id == previous } }
            ?: throw SyncFailure(SyncError.TEMPORARY_FAILURE)
        val storage = group(old.group)
        val listed = storage.listNamed()
        val completed = switchCompleted(old)
        if (listed.none { ObjectFiles.logicalName(it.name) == completed }) {
            CloudFileWire.putChecked(storage, completed, byteArrayOf(1))
            if (storage.listNamed().none { ObjectFiles.logicalName(it.name) == completed })
                throw SyncFailure(SyncError.TEMPORARY_FAILURE)
        }
        val hints = listed.filter { ObjectFiles.logicalName(it.name) == switchHint(old) }.map { it.id }
        // GET can confirm the new hint while LIST still hides it.
        (hints + listOfNotNull(hintId)).distinct().forEach { storage.delete(it) }
    }

    override suspend fun block(cut: RemoteCut, index: Int): ByteArray {
        val head = decode(cut.publication)
        return stagedBlocks.get(head.blocks[index])
    }

    override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit,
        receive: suspend (ByteArray) -> Unit) = Unit

    override suspend fun readRegisters(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit): List<CloudRegister> {
        val head = decode(cut.publication)
        var received = emptyList<CloudRegister>()
        val reader = object : CloudRegisterPort {
            override suspend fun merge(records: Collection<CloudRegister>) { received = records.toList() }
            override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>) = emptyList<CloudRegister>()
            override suspend fun writer() = error("read-only")
            override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long) = error("read-only")
            override suspend fun verify(expectedNumber: Long, state: CloudWriterState) = error("read-only")
        }
        val result = CloudPublications(cut.group, "reader", group(cut.group), reader, seed = head.seed(),
            diskCache = cache, cacheNamespace = groupNamespace(cut.group))
            .exchange(readOnly = true, progress = progress)
        if (result.incomplete.isNotEmpty()) throw SyncFailure(SyncError.TEMPORARY_FAILURE)
        return received
    }

    override suspend fun switchParent(currentHead: RemoteCut?): String? = null

    override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider =
        object : SyncProvider {
            override val id = routeId
            private var exchange: GroupExchange? = null
            private var checkedHints = emptySet<String>()
            private var checkedAt = 0L
            override suspend fun exchange(): ExchangeResult = try {
                val identity = port.identity()
                val head = lock.withLock { lastHead } ?: active() ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
                if (identity.group != head.group) throw SyncFailure(SyncError.INITIAL_CHOICE_REQUIRED)
                val worker = exchange?.takeIf { it.head == head.id } ?: run {
                    val storage = group(head.group)
                    GroupExchange(head.id, storage, CloudPublications(head.group, port.cloudDevice(),
                        storage, port.cloudRegisters(head.id), seed = head.seed(),
                        diskCache = cache, cacheNamespace = groupNamespace(head.group))).also { exchange = it }
                }
                val listed = worker.storage.listNamed()
                val completed = listed.any { ObjectFiles.logicalName(it.name) == switchCompleted(head) }
                val hints = listed.filter { ObjectFiles.logicalName(it.name) == switchHint(head) }.map { it.id }.toSet()
                val now = System.nanoTime()
                if (completed || (hints.isNotEmpty() &&
                        (hints != checkedHints || now - checkedAt >= SWITCH_RECHECK_NANOS))) {
                    if (active()?.id != head.id) throw SyncFailure(SyncError.INITIAL_CHOICE_REQUIRED)
                    if (completed) throw SyncFailure(SyncError.TEMPORARY_FAILURE)
                    checkedHints = hints
                    checkedAt = now
                }
                val result = worker.publications.exchange(listing = listed)
                ExchangeResult(id, deliveryScope, result.uploaded, result.downloaded,
                    error = SyncError.TEMPORARY_FAILURE.takeIf { result.incomplete.isNotEmpty() })
            } catch (failure: Exception) {
                ExchangeResult(id, deliveryScope, 0, 0, exchangeError(failure))
            }
        }

    private data class GroupExchange(val head: String, val storage: ObjectStorage, val publications: CloudPublications)

    private fun switchHint(head: Head) = "b2-switch-${head.id}"

    private fun switchCompleted(head: Head) = "b2-moved-${head.id}"

    private fun group(id: String): ObjectStorage = objects(groupNamespace(id))

    private fun groupNamespace(id: String) = "b2-$id"

    private suspend fun readHead(id: String, gate: Semaphore): Head {
        cache.get(HEADS_NAMESPACE, id)?.let { cachedBytes ->
            val decodedHead = try {
                decode(cachedBytes.decodeToString())
            } catch (failure: SyncFailure) {
                if (failure.reason == SyncError.INVALID_DATA) null else throw failure
            } catch (_: IllegalArgumentException) {
                null
            }
            if (decodedHead != null) return decodedHead
            cache.remove(HEADS_NAMESPACE, id)
        }
        val bytes = gate.withPermit { heads.get(id) }
        val head = decode(bytes.decodeToString())
        cache.put(HEADS_NAMESPACE, id, bytes)
        return head
    }

    private fun decode(json: String): Head {
        if (json.length > 128 * 1024) throw SyncFailure(SyncError.INVALID_DATA)
        val head = syncJson.decodeFromString<Head>(json)
        if (head.format != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        if (!head.id.matches(ID) || head.previous?.matches(ID) == false || !head.group.matches(GROUP) ||
            !head.generation.matches(ID) || head.parent?.matches(ID) == false ||
            head.seedDevice != "seed-${head.id}" || !head.seedId.matches(OBJECT_ID) ||
            head.blocks.size !in 1..MAX_SNAPSHOT_BLOCKS || head.blocks.any { !it.matches(OBJECT_ID) })
            throw SyncFailure(SyncError.INVALID_DATA)
        return head
    }

    private companion object {
        const val HEADS_NAMESPACE = "b2-heads"
        val SWITCH_RECHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(PROGRESS_PUBLICATION_MS)
        val ID = Regex("[A-Za-z0-9_-]{1,100}")
        val GROUP = Regex("[A-Za-z0-9_-]{1,90}")
    }
}

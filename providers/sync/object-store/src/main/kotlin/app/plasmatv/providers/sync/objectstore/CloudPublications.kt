package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

@Serializable
data class CloudPublication(val group: String, val device: String, val number: Long,
    val delta: Boolean, val records: List<CloudRegister>) {
    val name get() = "tv-$device-$number-${if (delta) "delta" else "full"}"
}

/** Group-local B2 exchange. The caller serializes exchanges for each device/cloud/group. */
class CloudPublications(
    private val group: String,
    private val device: String,
    private val storage: ObjectStorage,
    private val port: CloudRegisterPort,
    private val maxDeltas: Int = 16,
    private val seed: StoredObject? = null,
    private val diskCache: B2ObjectCache = B2ObjectCache.Disabled,
    private val cacheNamespace: String = "b2-$group",
) {
    data class Result(val uploaded: Int, val downloaded: Int, val incomplete: Set<String>)

    private data class Candidate(val file: StoredObject, val number: Long, val delta: Boolean)
    private data class Chain(
        val files: List<Candidate>,
        val contents: List<CloudPublication>,
        val selectedIds: Map<String, String>,
        val complete: Boolean,
    )
    private val cache = ConcurrentHashMap<String, CloudPublication>()

    suspend fun exchange(readOnly: Boolean = false, listing: List<StoredObject>? = null,
        progress: suspend (Int, Int?) -> Unit = { _, _ -> }): Result {
        val progressLock = Mutex()
        var checked = 0
        val onChecked: suspend () -> Unit = {
            progressLock.withLock { progress(++checked, null) }
        }
        return try {
            exchangeOnce(readOnly, listing, onChecked)
        } catch (conflict: ObjectWriteConflict) {
            if (readOnly) throw conflict
            // The previous number stays reserved. Re-read before publishing: reserved > verified
            // already forces a full snapshot (canAppend false), so no extra flag is needed.
            exchangeOnce(false, null, onChecked)
        }
    }

    private suspend fun exchangeOnce(readOnly: Boolean, listing: List<StoredObject>?, checked: suspend () -> Unit): Result {
        val listed = listing ?: storage.listNamed()
        val visible = (listed + listOfNotNull(seed)).distinctBy { it.id }
        val visibleIds = visible.mapTo(hashSetOf()) { it.id }
        cache.keys.retainAll(visibleIds)
        diskCache.retain(cacheNamespace, visibleIds)
        val candidates = visible.mapNotNull { file ->
            val match = PUBLICATION_NAME.matchEntire(ObjectFiles.logicalName(file.name)) ?: return@mapNotNull null
            val (owner, sequence, type) = match.destructured
            val number = sequence.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            owner to Candidate(file, number, type == "delta")
        }.groupBy({ it.first }, { it.second })

        val order = compareByDescending<Candidate> { it.number }.thenBy { it.file.id }
        val readGate = Semaphore(TRANSFER_PARALLELISM)
        val orderedOwners = candidates.entries.toList()
        val chains = coroutineScope {
            orderedOwners.map { (owner, files) ->
                async { owner to readChain(files.sortedWith(order), readGate, checked) }
            }.awaitAll().toMap(LinkedHashMap())
        }

        val coverage = linkedMapOf<CloudRegisterKey, CloudRegister>()
        val incomplete = mutableSetOf<String>()
        for ((owner, chain) in chains) {
            if (!chain.complete) incomplete += owner
            chain.contents.forEach { contents ->
                contents.records.forEach { candidate ->
                    val previous = coverage[candidate.key]
                    if (previous == null || candidate.version > previous.version) coverage[candidate.key] = candidate
                    else if (candidate.version == previous.version && candidate != previous)
                        throw SyncFailure(SyncError.INVALID_DATA)
                }
            }
        }
        val downloaded = chains.values.sumOf { it.contents.size }
        port.merge(coverage.values)
        if (readOnly) return Result(0, downloaded, incomplete)

        val local = port.records(coverage)
        val uncovered = local.filter { record -> coverage[record.key]?.version?.let { it >= record.version } != true }
        val writer = port.writer()
        val own = chains[device]
        var uploaded = 0
        val checkpoint = port.needsSnapshot(local)
        if (uncovered.isNotEmpty() || checkpoint) {
            val ownVersions = writer.coverage.associate { it.key to it.version }
            val visibleTip = own?.contents?.lastOrNull()?.number
            val canAppend = !checkpoint && own?.complete == true && visibleTip == writer.verified &&
                writer.reserved == writer.verified && writer.full > 0 && writer.reserved - writer.full < maxDeltas &&
                uncovered.none { record -> ownVersions[record.key]?.let { it >= record.version } == true }
            val sequence = port.reserve(writer, own?.files?.firstOrNull()?.number ?: 0)
            val publication = CloudPublication(group, device, sequence, canAppend, if (canAppend) uncovered else local)
            val (id, zipped) = CloudFileWire.writeWithBytes(storage, publication)
            val versions = if (canAppend) ownVersions.toMutableMap() else mutableMapOf()
            publication.records.forEach { versions[it.key] = it.version }
            val confirmed = versions.map { CloudRegisterCoverage(it.key, it.value) }
            val verified = CloudWriterState(sequence, sequence, if (canAppend) writer.full else sequence,
                if (canAppend) writer.fullId else id, confirmed,
                if (canAppend) writer.snapshotCoverage() else emptyList())
            port.verify(sequence, verified)
            cache[id] = publication
            diskCache.put(cacheNamespace, id, zipped)
            uploaded = 1

            // Only a validated base that was visible before the PUT can protect a delayed LIST.
            val fallback = own?.contents?.firstOrNull()?.takeUnless { it.delta }
            if (!canAppend && fallback != null) {
                val listedIds = listed.mapTo(hashSetOf()) { it.id }
                val retired = listed.filter { file ->
                    val name = ObjectFiles.logicalName(file.name)
                    val match = PUBLICATION_NAME.matchEntire(name.removeSuffix("-part")) ?: return@filter false
                    val (owner, number) = match.destructured
                    val selected = own.selectedIds[name]
                    val duplicate = selected != null && selected != file.id && selected in listedIds
                    owner == device && (duplicate || (number.toLongOrNull() ?: Long.MAX_VALUE) < fallback.number)
                }
                // Remove manifests before their parts. All copies of a retired number are obsolete.
                retired.sortedBy { ObjectFiles.logicalName(it.name).endsWith("-part") }.forEach {
                    storage.delete(it.id)
                }
            }
        }
        return Result(uploaded, downloaded, incomplete)
    }

    private suspend fun readChain(files: List<Candidate>, readGate: Semaphore, checked: suspend () -> Unit): Chain {
        val base = files.firstNotNullOfOrNull { file ->
            if (file.delta) null else {
                val pub = read(file, readGate)
                checked()
                pub?.let { file to it }
            }
        }
        val previousStart = base?.first?.number ?: 0L
        val suffixEntries = files.filter { it.number > previousStart }.groupBy { it.number }.entries.reversed()
        val resolvedDeltas = coroutineScope {
            suffixEntries.map { (number, copies) ->
                async {
                    val delta = copies.firstNotNullOfOrNull { copy ->
                        if (!copy.delta) null else {
                            val pub = read(copy, readGate)
                            checked()
                            pub?.let { copy to it }
                        }
                    }
                    number to delta
                }
            }.awaitAll()
        }
        val selectedIds = mutableMapOf<String, String>()
        val contents = mutableListOf<CloudPublication>()
        base?.let { (candidate, pub) ->
            selectedIds[pub.name] = candidate.file.id
            contents += pub
        }
        var previous = previousStart
        var complete = base != null
        for ((number, deltaPair) in resolvedDeltas) {
            if (deltaPair == null || number != previous + 1) complete = false
            if (deltaPair != null) {
                selectedIds[deltaPair.second.name] = deltaPair.first.file.id
                contents += deltaPair.second
            }
            previous = number
        }
        return Chain(files, contents, selectedIds, complete)
    }

    private suspend fun read(candidate: Candidate, readGate: Semaphore): CloudPublication? {
        val file = candidate.file
        val expectedName = ObjectFiles.logicalName(file.name)
        cache[file.id]?.takeIf { expectedName == it.name }?.let { return it }
        diskCache.get(cacheNamespace, file.id)?.let { cachedBytes ->
            val decoded = try {
                CloudFileWire.decodeGzipped(cachedBytes)
            } catch (failure: SyncFailure) {
                if (failure.reason == SyncError.INVALID_DATA) null else throw failure
            }
            if (decoded != null && decoded.group == group && expectedName == decoded.name) {
                cache[file.id] = decoded
                return decoded
            }
            diskCache.remove(cacheNamespace, file.id)
        }
        val (publication, zipped) = try {
            CloudFileWire.readWithBytes(storage, file.id, readGate)
        } catch (failure: SyncFailure) {
            if (failure.reason in setOf(SyncError.BOOTSTRAP_REQUIRED, SyncError.INVALID_DATA)) return null
            throw failure
        }
        if (publication.group != group || expectedName != publication.name) return null
        cache[file.id] = publication
        diskCache.put(cacheNamespace, file.id, zipped)
        return publication
    }

    companion object {
        private val PUBLICATION_NAME = Regex("tv-([A-Za-z0-9_-]{1,60})-([0-9]{1,19})-(full|delta)")
    }
}

/** Immutable envelope. Parts are written and checked before the envelope is discoverable. */
object CloudFileWire {
    @Serializable
    private data class Envelope(val format: Int = 1, val digest: String, val body: String? = null,
        val parts: List<String> = emptyList())

    private const val PART_BYTES = MAX_PACKET_BYTES
    private const val MAX_PARTS = MAX_SNAPSHOT_BYTES / PART_BYTES + 1

    suspend fun write(storage: ObjectStorage, publication: CloudPublication): String =
        writeWithBytes(storage, publication).first

    internal suspend fun writeWithBytes(storage: ObjectStorage, publication: CloudPublication): Pair<String, ByteArray> {
        val plain = syncJson.encodeToString(publication).encodeToByteArray()
        if (plain.size > MAX_SNAPSHOT_BYTES) throw SyncFailure(SyncError.QUOTA)
        val zipped = ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { it.write(plain) }
            output.toByteArray()
        }
        if (zipped.size <= PART_BYTES) return putChecked(storage, publication.name, zipped) to zipped
        val parts = zipped.indices.step(PART_BYTES).map { start ->
            putChecked(storage, partName(publication.name),
                zipped.copyOfRange(start, minOf(start + PART_BYTES, zipped.size)))
        }
        val envelope = Envelope(digest = digest(zipped), parts = parts)
        return putChecked(storage, publication.name, syncJson.encodeToString(envelope).encodeToByteArray()) to zipped
    }

    suspend fun read(storage: ObjectStorage, id: String): CloudPublication =
        readWithBytes(storage, id).first

    internal suspend fun readWithBytes(
        storage: ObjectStorage,
        id: String,
        gate: Semaphore? = null,
    ): Pair<CloudPublication, ByteArray> {
        val bytes = fetch(storage, id, gate)
        val zipped = if (isGzip(bytes)) {
            if (bytes.size > PART_BYTES) invalid()
            bytes
        } else readEnvelope(storage, envelope(bytes), gate)
        return decodeGzipped(zipped) to zipped
    }

    internal suspend fun decodeGzipped(zipped: ByteArray): CloudPublication {
        if (!isGzip(zipped) || zipped.size > MAX_SNAPSHOT_BYTES) invalid()
        val plain = inflate(zipped)
        try {
            val result = syncJson.decodeFromString<CloudPublication>(plain.decodeToString())
            if (result.number <= 0 || !result.device.matches(DEVICE) || !result.group.matches(GROUP) ||
                result.records.any { !it.valid() } || result.records.distinctBy { it.key }.size != result.records.size) invalid()
            return result
        } catch (_: IllegalArgumentException) {
            invalid()
        }
    }

    private fun isGzip(bytes: ByteArray) =
        bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    private suspend fun fetch(storage: ObjectStorage, id: String, gate: Semaphore?): ByteArray =
        if (gate != null) gate.withPermit { storage.get(id) } else storage.get(id)

    private suspend fun readEnvelope(storage: ObjectStorage, envelope: Envelope, gate: Semaphore?): ByteArray {
        val zipped = if (envelope.body != null) {
            val decoded = try { Base64.getDecoder().decode(envelope.body) }
            catch (_: IllegalArgumentException) { invalid() }
            if (decoded.size > PART_BYTES) invalid()
            decoded
        } else {
            val partGate = gate ?: Semaphore(TRANSFER_PARALLELISM)
            val partBytes = coroutineScope {
                envelope.parts.map { part ->
                    async {
                        val bytes = partGate.withPermit { storage.get(part) }
                        if (bytes.isEmpty() || bytes.size > PART_BYTES) invalid()
                        bytes
                    }
                }.awaitAll()
            }
            ByteArrayOutputStream().use { output ->
                for (bytes in partBytes) output.write(bytes)
                output.toByteArray()
            }
        }
        if (digest(zipped) != envelope.digest) invalid()
        return zipped
    }

    private suspend fun inflate(zipped: ByteArray): ByteArray = try {
        GZIPInputStream(zipped.inputStream()).use { input ->
            val buffer = ByteArray(8192)
            ByteArrayOutputStream().use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_SNAPSHOT_BYTES) invalid()
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
    } catch (_: IOException) {
        invalid()
    }

    suspend fun putChecked(storage: ObjectStorage, name: String, bytes: ByteArray): String =
        storage.putChecked(name, bytes)

    private fun envelope(bytes: ByteArray): Envelope = try {
        if (bytes.size > MAX_PACKET_BYTES * 2) invalid()
        val map = syncJson.parseToJsonElement(bytes.decodeToString()) as? kotlinx.serialization.json.JsonObject ?: invalid()
        val format = map["format"]?.toString()?.toIntOrNull() ?: invalid()
        if (format != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        val envelope = syncJson.decodeFromString<Envelope>(bytes.decodeToString())
        if ((envelope.body == null) == envelope.parts.isEmpty() ||
            envelope.parts.size > MAX_PARTS || envelope.parts.distinct().size != envelope.parts.size ||
            envelope.parts.any { !it.matches(OBJECT_ID) }) invalid()
        envelope
    } catch (_: IllegalArgumentException) {
        invalid()
    }

    private fun partName(name: String) = "$name-part"

    private fun digest(bytes: ByteArray) = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(bytes),
    )

    private val DEVICE = Regex("[A-Za-z0-9_-]{1,60}")
    private val GROUP = Regex("[A-Za-z0-9_-]{1,90}")
    private fun invalid(): Nothing = throw SyncFailure(SyncError.INVALID_DATA)
}

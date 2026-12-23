package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.core.sync.syncJson
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class Register(val key: String, val value: JsonElement?, val version: Version)

@Serializable
internal data class DeviceSnapshot(
    val device: String,
    val number: Long,
    val records: List<Register>,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val delta: Boolean = false,
) {
    val name get() = if (delta) "tv-$device-$number.delta.json" else "tv-$device-$number.json"
}

@Serializable
private data class SnapshotFile(val format: Int, val sha256: String, val snapshot: DeviceSnapshot)

internal class SnapshotWire(private val gzip: Boolean = false) {
    fun encode(snapshot: DeviceSnapshot): ByteArray {
        val bytes = syncJson.encodeToString(SnapshotFile(1, digest(snapshot), snapshot)).encodeToByteArray()
        return if (gzip) gzip(bytes) else bytes
    }

    fun decode(bytes: ByteArray): DeviceSnapshot? {
        val plain = try {
            if (gzip) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes
        } catch (_: java.io.IOException) {
            return null
        }
        val file = try {
            syncJson.decodeFromString<SnapshotFile>(plain.decodeToString())
        } catch (_: SerializationException) {
            return null
        }
        val snapshot = file.snapshot
        if (file.format != 1 || snapshot.number <= 0 || file.sha256 != digest(snapshot)) return null
        if (snapshot.records.any { it.key.isEmpty() || it.version.counter <= 0 || it.version.device.isEmpty() } ||
            snapshot.records.map { it.key }.toSet().size != snapshot.records.size) return null
        return snapshot
    }

    private fun digest(snapshot: DeviceSnapshot): String = java.util.HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(syncJson.encodeToString(snapshot).encodeToByteArray()),
    )

    fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(bytes) }
        output.toByteArray()
    }
}

internal class SnapshotDevice(
    val id: String,
    private val disk: Disk = Disk(),
    private val wire: SnapshotWire = SnapshotWire(),
    private val checkpoint: suspend () -> Unit = {},
    private val localSave: (Register) -> Unit = {},
    private val b2: Boolean = false,
    private val maxDeltas: Int = 16,
) {
    internal data class Publication(val revision: Long, val number: Long, val fileId: String)

    internal class DeltaRoute {
        var number = 0L
        var lastVerified = 0L
        var full: Publication? = null
        val records = mutableMapOf<String, Register>()
    }

    internal class Disk {
        var clock = 0L
        var number = 0L
        var revision = 0L
        val records = mutableMapOf<String, Register>()
        val sent = mutableMapOf<String, Publication>()
        val deltaRoutes = mutableMapOf<String, DeltaRoute>()
    }

    private data class Candidate(val file: FakeCloud.ListedFile, val number: Long, val delta: Boolean = false)
    private data class Received(
        val candidates: Map<String, List<Candidate>>,
        val coverage: Map<String, Register>,
        val incomplete: Set<String>,
    )
    private val cache = mutableMapOf<String, MutableMap<String, DeviceSnapshot?>>()
    private val filename = Regex("""tv-([A-Za-z0-9-]+)-(\d+)(\.delta)?\.json""")

    fun records() = disk.records.toMap()

    suspend fun edit(edit: Edit) = edit(edit.key, edit.value?.let(::JsonPrimitive))

    suspend fun edit(key: String, value: JsonElement?) {
        checkpoint()
        val record = Register(key, value, Version(++disk.clock, id))
        disk.records[key] = record
        disk.revision++
        localSave(record)
        checkpoint()
    }

    private fun merge(incoming: List<Register>) {
        var changed = false
        for (record in incoming) {
            disk.clock = maxOf(disk.clock, record.version.counter)
            val previous = disk.records[record.key]
            if (previous == null || record.version > previous.version) {
                disk.records[record.key] = record
                changed = true
            }
        }
        if (changed) disk.revision++
    }

    private suspend fun read(candidate: Candidate, cloud: FakeCloud, remembered: MutableMap<String, DeviceSnapshot?>): DeviceSnapshot? {
        val file = candidate.file
        if (remembered.containsKey(file.id)) return remembered[file.id]
        val bytes = try {
            cloud.get(file.id)
        } catch (failure: SyncFailure) {
            if (failure.reason != SyncError.BOOTSTRAP_REQUIRED) throw failure
            // A writer pruned a file after list. The next list may offer a replacement.
            return null
        }
        return wire.decode(bytes)?.takeIf { it.name == file.name }.also { remembered[file.id] = it }
    }

    private fun candidates(list: List<FakeCloud.ListedFile>): Map<String, List<Candidate>> =
        list.mapNotNull { file ->
            val match = filename.matchEntire(file.name) ?: return@mapNotNull null
            val number = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            val delta = match.groups[3] != null
            if (delta && !b2) return@mapNotNull null
            match.groupValues[1] to Candidate(file, number, delta)
        }.groupBy({ it.first }, { it.second }).mapValues { (_, files) -> files.sortedByDescending { it.number } }

    private suspend fun receive(cloudId: String, cloud: FakeCloud): Received {
        val listed = cloud.listFiles()
        val remembered = cache.getOrPut(cloudId) { mutableMapOf() }
        remembered.keys.retainAll(listed.map { it.id }.toSet())
        val candidates = candidates(listed)
        val coverage = mutableMapOf<String, Register>()
        val incomplete = mutableSetOf<String>()
        fun apply(decoded: DeviceSnapshot) {
            merge(decoded.records)
            if (b2) for (record in decoded.records) {
                if (!coverage.covers(record)) coverage[record.key] = record
            }
        }
        for ((owner, files) in candidates) {
            val base = firstValidFull(files, cloud, remembered)
            if (base != null) apply(base.second)
            if (!b2) continue

            var previous = base?.first?.number ?: 0
            var complete = base != null
            // Newer valid registers remain useful even if we cannot prove a complete chain.
            val suffix = files.filter { it.number > previous }.groupBy { it.number }
            for ((number, copies) in suffix.entries.reversed()) {
                val delta = copies.firstNotNullOfOrNull { file ->
                    if (file.delta) read(file, cloud, remembered) else null
                }
                if (number != previous + 1 || delta == null) complete = false
                if (delta != null) apply(delta)
                previous = number
            }
            if (!complete) incomplete += owner
        }
        checkpoint()
        return Received(candidates, coverage, incomplete)
    }

    private suspend fun firstValidFull(
        files: List<Candidate>,
        cloud: FakeCloud,
        remembered: MutableMap<String, DeviceSnapshot?>,
    ): Pair<Candidate, DeviceSnapshot>? = files.firstNotNullOfOrNull { file ->
        if (file.delta) null else read(file, cloud, remembered)?.let { file to it }
    }

    suspend fun readOnly(cloudId: String, cloud: FakeCloud): Set<String> = receive(cloudId, cloud).incomplete

    suspend fun exchange(cloudId: String, cloud: FakeCloud) {
        val received = receive(cloudId, cloud)
        val remembered = cache.getValue(cloudId)
        if (b2) {
            exchangeDeltas(cloudId, cloud, received, remembered)
            return
        }
        var verified = disk.sent[cloudId]
        if (disk.records.isNotEmpty() && verified?.revision != disk.revision) {
            val snapshot = DeviceSnapshot(id, ++disk.number, disk.records.values.sortedBy { it.key })
            verified = publish(snapshot, cloud, remembered)
            disk.sent[cloudId] = verified
            checkpoint()
        }

        if (verified != null) {
            val older = received.candidates[id].orEmpty().filter { it.number <= verified.number && it.file.id != verified.fileId }
            // Keep the preceding visible, valid file for fallback. Equal-number duplicates are expendable.
            val fallback = older.firstOrNull { it.number < verified.number && read(it, cloud, remembered) != null }
            for (file in older) if (file != fallback) cloud.delete(file.file.id)
        }
    }

    private suspend fun exchangeDeltas(
        cloudId: String,
        cloud: FakeCloud,
        received: Received,
        remembered: MutableMap<String, DeviceSnapshot?>,
    ) {
        val route = disk.deltaRoutes.getOrPut(cloudId) { DeltaRoute() }
        val uncovered = disk.records.values.filterNot(received.coverage::covers)
        if (uncovered.isNotEmpty()) {
            val full = route.full
            // An interrupted allocation can leave a gap. The next publication starts a new chain.
            val canAppend = full != null && route.number == route.lastVerified &&
                route.number - full.number < maxDeltas && id !in received.incomplete &&
                uncovered.none(route.records::covers)
            val records = if (canAppend) uncovered else disk.records.values
            val file = DeviceSnapshot(id, ++route.number, records.sortedBy { it.key }, delta = canAppend)
            val verified = publish(file, cloud, remembered)
            if (!canAppend) {
                route.full = verified
                route.records.clear()
            }
            file.records.associateByTo(route.records) { it.key }
            route.lastVerified = file.number
            checkpoint()
        }

        val full = route.full ?: return
        val own = received.candidates[id].orEmpty()
        val fallback = firstValidFull(own.filter { it.number < full.number }, cloud, remembered)?.first
        // Keep the fallback full and its suffix, including while the new full is hidden in LIST.
        for (file in own) {
            if (file.number < (fallback?.number ?: full.number) ||
                file.number == fallback?.number && file != fallback ||
                file.number == full.number && file.file.id != full.fileId) {
                cloud.delete(file.file.id)
            }
        }
    }

    private suspend fun publish(
        snapshot: DeviceSnapshot,
        cloud: FakeCloud,
        remembered: MutableMap<String, DeviceSnapshot?>,
    ): Publication {
        checkpoint() // The number is durable even if upload never starts.
        val bytes = wire.encode(snapshot)
        val receipt = if (snapshot.delta) cloud.putWithReceipt(snapshot.name, bytes)
            else FakeCloud.PutReceipt(cloud.put(snapshot.name, bytes), null)
        val verified = if (receipt.integrity != null) receipt.integrity == FakeCloud.Integrity.of(bytes)
            else cloud.get(receipt.id).contentEquals(bytes)
        if (!verified) throw SyncFailure(SyncError.INVALID_DATA)
        val fileId = receipt.id
        remembered[fileId] = snapshot
        return Publication(disk.revision, snapshot.number, fileId)
    }

    /**
     * The caller provides explicit, irreversible retirement after the old writer is fenced.
     * A single maintenance authority coordinates retirements. A witness must belong to a live
     * writer, whose normal supersession preserves the full merged state on this same cloud.
     */
    suspend fun collectRetired(cloudId: String, cloud: FakeCloud, retired: Set<String>): Int {
        if (id in retired || retired.isEmpty()) return 0
        val myPublication = (if (b2) disk.deltaRoutes[cloudId]?.full else disk.sent[cloudId]) ?: return 0
        val files = cloud.listFiles()
        val remembered = cache.getOrPut(cloudId) { mutableMapOf() }
        val myFile = files.firstOrNull { it.id == myPublication.fileId } ?: return 0
        val witness = read(Candidate(myFile, myPublication.number), cloud, mutableMapOf()) ?: return 0
        val coverage = witness.records.associateBy { it.key }
        var removed = 0
        for ((device, candidates) in candidates(files)) {
            if (device !in retired) continue
            for (file in candidates) {
                val orphan = read(file, cloud, remembered) ?: continue
                if (orphan.records.all { record ->
                        coverage[record.key]?.let { it == record || it.version > record.version } == true
                    }) {
                    cloud.delete(file.file.id)
                    removed++
                }
            }
        }
        return removed
    }
}

private fun Map<String, Register>.covers(record: Register): Boolean =
    this[record.key]?.version?.let { it >= record.version } == true

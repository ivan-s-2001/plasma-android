package app.plasmatv.core.sync

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

const val MAX_SNAPSHOT_BYTES = 32 * 1024 * 1024
const val SNAPSHOT_BLOCK_BYTES = 128 * 1024
const val MAX_SNAPSHOT_BLOCKS = MAX_SNAPSHOT_BYTES / SNAPSHOT_BLOCK_BYTES
private const val MAX_STORED_BLOCK_BYTES = 256 * 1024

/** Bounded parallelism of connect-side reads: one slow storage must not turn into a connection storm. */
const val TRANSFER_PARALLELISM = 8

/** Core-owned snapshot codec: plain JSON blocks with a whole-snapshot digest. Access to the stored blocks is
 * governed by the provider account (owner decision 2026-11-23); the digest only detects truncation and mixing. */
object SnapshotBlocks {
    @Serializable private data class Block(val transfer: String, val index: Int, val count: Int, val digest: String, val content: String)

    suspend fun <T> write(snapshot: Snapshot, storeBlock: suspend (ByteArray) -> T): List<T> {
        val raw = syncJson.encodeToString(Snapshot.serializer(), snapshot).toByteArray()
        if (raw.size > MAX_SNAPSHOT_BYTES) throw SyncFailure(SyncError.QUOTA)
        val id = UUID.randomUUID().toString()
        val digest = digest(raw, raw.size)
        val count = (raw.size + SNAPSHOT_BLOCK_BYTES - 1) / SNAPSHOT_BLOCK_BYTES
        return (0 until count).map { i ->
            currentCoroutineContext().ensureActive()
            val chunk = raw.copyOfRange(i * SNAPSHOT_BLOCK_BYTES, minOf(raw.size, (i + 1) * SNAPSHOT_BLOCK_BYTES))
            val block = Block(id, i, count, digest, Base64.getEncoder().encodeToString(chunk))
            storeBlock(syncJson.encodeToString(Block.serializer(), block).toByteArray())
        }
    }

    /** Verify completeness and integrity before returning a snapshot to the caller. */
    suspend fun preview(count: Int, loadBlock: suspend (Int) -> ByteArray): Snapshot {
        if (count !in 1..MAX_SNAPSHOT_BLOCKS) throw SyncFailure(SyncError.INVALID_DATA)
        try {
            val raw = ByteArray(count * SNAPSHOT_BLOCK_BYTES)
            var size = 0
            var transfer = ""
            var expectedDigest = ""
            repeat(count) { index ->
                currentCoroutineContext().ensureActive()
                val stored = loadBlock(index)
                if (stored.size > MAX_STORED_BLOCK_BYTES) throw SyncFailure(SyncError.INVALID_DATA)
                val block = syncJson.decodeFromString(Block.serializer(), stored.toString(Charsets.UTF_8))
                if (index == 0) {
                    transfer = block.transfer
                    expectedDigest = block.digest
                }
                if (block.transfer != transfer || block.count != count || block.index != index || block.digest != expectedDigest)
                    throw SyncFailure(SyncError.INVALID_DATA)
                val bytes = Base64.getDecoder().decode(block.content)
                if (bytes.isEmpty() || bytes.size > SNAPSHOT_BLOCK_BYTES) throw SyncFailure(SyncError.INVALID_DATA)
                bytes.copyInto(raw, size)
                size += bytes.size
            }
            if (digest(raw, size) != expectedDigest) throw SyncFailure(SyncError.INVALID_DATA)
            val snapshot = syncJson.decodeFromString(Snapshot.serializer(), String(raw, 0, size, Charsets.UTF_8))
            if (snapshot.format != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
            return snapshot
        } catch (_: IllegalArgumentException) { throw SyncFailure(SyncError.INVALID_DATA) }
    }

    private fun digest(bytes: ByteArray, size: Int) = MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, size) }
        .digest().joinToString("") { "%02x".format(it) }
}

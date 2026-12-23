package app.plasmatv.tv.data.history

import androidx.room.Entity
import androidx.room.PrimaryKey
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.syncJson
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream

internal const val SYNC_STATE_CHUNK_BYTES = 256 * 1024
internal const val PROGRESS_REVISION = "sync.progressRevision"
internal const val SIGNIFICANT_REVISION = "sync.significantRevision"

internal data class SyncRevisions(val progress: Long, val significant: Long)

/** One position awaiting capture by the sync engine. It has never been visible to a provider. */
@Entity(tableName = "sync_progress_drafts", primaryKeys = ["profileId", "entityKey", "sourceKey"])
internal data class ProgressDraft(
    val profileId: String,
    val entityKey: String,
    val sourceKey: String,
    val opId: String,
    val payload: String,
    val deviceId: String,
    val changedAt: Long,
)

@Entity(tableName = "sync_state_chunks")
internal data class SyncStateChunk(@PrimaryKey val chunkIndex: Int, val bytes: ByteArray)

internal suspend fun HistoryDao.readSyncState(): String? = syncStateChunks().joinSyncState()

@OptIn(ExperimentalSerializationApi::class)
internal fun List<ByteArray>.decodeSyncState(): SyncState? {
    if (isEmpty()) return null
    return SequenceInputStream(Collections.enumeration(map(::ByteArrayInputStream))).use {
        syncJson.decodeFromStream(SyncState.serializer(), it)
    }
}

/** Called inside the transaction that changes the sync state and its materialized history. */
internal suspend fun HistoryDao.writeSyncState(json: String, previous: List<ByteArray>? = null) {
    val bytes = json.encodeToByteArray()
    val chunks = bytes.indices.step(SYNC_STATE_CHUNK_BYTES).map { start ->
        SyncStateChunk(start / SYNC_STATE_CHUNK_BYTES, bytes.copyOfRange(start, minOf(start + SYNC_STATE_CHUNK_BYTES, bytes.size)))
    }
    val changed = chunks.filterNot { it.bytes.contentEquals(previous?.getOrNull(it.chunkIndex)) }
    if (changed.isNotEmpty()) insertSyncStateChunks(changed)
    if (previous == null || previous.size > chunks.size) trimSyncStateChunks(chunks.size)
}

private fun List<ByteArray>.joinSyncState(): String? {
    if (isEmpty()) return null
    if (size == 1) return first().decodeToString()
    val bytes = ByteArray(sumOf(ByteArray::size))
    var offset = 0
    for (chunk in this) {
        chunk.copyInto(bytes, offset)
        offset += chunk.size
    }
    return bytes.decodeToString()
}

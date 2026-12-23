package app.plasmatv.tv.data.sync

import androidx.room.withTransaction
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.HistorySyncStore
import app.plasmatv.tv.data.history.MetaEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import app.plasmatv.tv.data.history.asSyncFailure
import app.plasmatv.tv.data.history.syncStorageIo

internal fun syncRuntime(db: HistoryDatabase, scope: CoroutineScope, progressBatchMs: Long = PROGRESS_PUBLICATION_MS) =
    SyncRuntime(scope, SyncCore(HistorySyncStore(db)), RoomSyncRuntimeStore(db), progressBatchMs)

private class RoomSyncRuntimeStore(private val db: HistoryDatabase) : SyncRuntimeStore {
    override val revisions = db.dao().observeSyncRevisions().map { it.progress to it.significant }.catch {
        if (it is android.database.sqlite.SQLiteException) throw it.asSyncFailure() else throw it
    }
    override suspend fun loadStatus(): Map<String, ProviderStatus> =
        syncStorageIo { db.dao().meta(STATUS_KEY)?.let { syncJson.decodeFromString<Map<String, ProviderStatus>>(it) }.orEmpty() }

    override suspend fun saveStatus(state: Map<String, ProviderStatus>) = syncStorageIo {
        val raw = syncJson.encodeToString(state)
        db.withTransaction {
            if (db.dao().meta(STATUS_KEY) != raw) db.dao().putMeta(MetaEntity(STATUS_KEY, raw))
        }
    }

    private companion object { const val STATUS_KEY = "sync.provider-status.v1" }
}

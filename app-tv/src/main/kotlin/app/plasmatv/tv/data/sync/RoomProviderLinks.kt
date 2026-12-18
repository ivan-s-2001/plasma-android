package app.plasmatv.tv.data.sync

import androidx.room.withTransaction
import app.plasmatv.core.sync.ProviderLinkStore
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.MetaEntity
import app.plasmatv.tv.data.history.syncStorageIo

internal class RoomProviderLinks(private val db: HistoryDatabase) : ProviderLinkStore {
    override suspend fun read(providerId: String) = syncStorageIo { db.dao().meta("sync.$providerId-link.v3") }
    override suspend fun write(providerId: String, value: String) =
        syncStorageIo { db.dao().putMeta(MetaEntity("sync.$providerId-link.v3", value)) }
    override suspend fun transaction(block: suspend () -> Unit) = syncStorageIo { db.withTransaction { block() } }
}

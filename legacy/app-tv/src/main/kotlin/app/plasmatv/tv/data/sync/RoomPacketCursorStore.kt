package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.syncJson
import app.plasmatv.providers.sync.plasmasync.PacketCursor
import app.plasmatv.providers.sync.plasmasync.PacketCursorStore
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.MetaEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** DEVICE metadata, excluded from shared snapshots. A malformed cursor safely starts at zero. */
internal class RoomPacketCursorStore(private val db: HistoryDatabase) : PacketCursorStore {
    override suspend fun load(serverId: String): PacketCursor? = withContext(Dispatchers.IO) {
        db.dao().meta("sync.plasma.cursor.$serverId")?.let {
            runCatching { syncJson.decodeFromString<PacketCursor>(it) }.getOrNull()
        }
    }
    override suspend fun save(serverId: String, cursor: PacketCursor) = withContext(Dispatchers.IO) {
        db.dao().putMeta(MetaEntity("sync.plasma.cursor.$serverId", syncJson.encodeToString(PacketCursor.serializer(), cursor)))
    }
}

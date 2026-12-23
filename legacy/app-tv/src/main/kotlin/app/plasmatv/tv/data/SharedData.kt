package app.plasmatv.tv.data

import androidx.room.withTransaction
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.history.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** Internal data adapter. Providers cannot obtain this object or its Room connection. */
class SharedData(private val db: HistoryDatabase) {
    val core = SyncCore(HistorySyncStore(db))
    fun observe(section: String): Flow<List<Event>> = observe().map { records ->
        records.filter { it.address.section == section && it.action == "put" }
    }

    fun observe(): Flow<List<Event>> = flow {
        emitAll(db.dao().observeMeta(SIGNIFICANT_REVISION).distinctUntilChanged().map { core.nonProgressRecords() })
    }.flowOn(Dispatchers.IO)

    suspend fun set(section: String, entity: String, value: JsonElement?) =
        core.change(Address(section, entity), value, delete = value == null)
}

package app.plasmatv.tv.remote

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.plasmatv.remote.server.SessionStore
import app.plasmatv.remote.server.StoredSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** DEVICE-only hashes, excluded from Android backup, sync and export. One instance per app. */
class RemoteSessionStore(context: Context, scope: CoroutineScope) : SessionStore {
    private val key = stringPreferencesKey("sessions")
    private val store = PreferenceDataStoreFactory.create(scope = scope,
        produceFile = { context.noBackupFilesDir.resolve("remote-sessions.preferences_pb") })
    override suspend fun read(): List<StoredSession> = store.data.first()[key]?.let { Json.decodeFromString(it) } ?: emptyList()
    override suspend fun write(sessions: List<StoredSession>) { store.edit { it[key] = Json.encodeToString(sessions) } }
}

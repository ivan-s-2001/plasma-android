package app.plasmatv.tv.data.services

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.util.Base64

private val Context.manifestStore: DataStore<Preferences> by preferencesDataStore(name = "services-manifest")

private val Context.updateManifestStore: DataStore<Preferences> by preferencesDataStore(name = "update-manifest")

/** Device-only cache of the last verified manifest copy; never enters the sync journal. */
class DataStoreManifestCache private constructor(private val store: DataStore<Preferences>) : ManifestCache {
    constructor(context: Context) : this(context.manifestStore)

    companion object {
        internal fun forUpdates(context: Context) = DataStoreManifestCache(context.updateManifestStore)
    }

    private val bytesKey = stringPreferencesKey("manifest")
    private val signatureKey = stringPreferencesKey("signature")
    private val issuedKey = longPreferencesKey("issuedMs")
    private val fetchedKey = longPreferencesKey("fetchedAtMs")

    override suspend fun read(): CachedManifest? {
        val prefs = store.data.first()
        val bytes = prefs[bytesKey] ?: return null
        val signature = prefs[signatureKey] ?: return null
        return CachedManifest(
            Base64.getDecoder().decode(bytes),
            Base64.getDecoder().decode(signature),
            prefs[issuedKey] ?: 0L,
            prefs[fetchedKey] ?: 0L,
        )
    }

    override suspend fun lastAttemptMs(): Long? = store.data.first()[fetchedKey]

    override suspend fun recordAttempt(atMs: Long) {
        store.edit { it[fetchedKey] = atMs }
    }

    override suspend fun write(cached: CachedManifest) {
        store.edit { prefs ->
            prefs[bytesKey] = Base64.getEncoder().encodeToString(cached.bytes)
            prefs[signatureKey] = Base64.getEncoder().encodeToString(cached.signature)
            prefs[issuedKey] = cached.issuedMs
        }
    }
}

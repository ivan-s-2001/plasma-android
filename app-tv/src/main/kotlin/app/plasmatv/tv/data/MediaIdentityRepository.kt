package app.plasmatv.tv.data

import androidx.room.withTransaction
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaIdentityIndex
import app.plasmatv.core.model.media.verifiedImdbId
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.MetaEntity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

/** Device-local, durable provider equivalence. Does not expose credentials or rewrite synced rows. */
class MediaIdentityRepository(private val db: HistoryDatabase) {
    private val dao get() = db.dao()
    val identities = dao.observeMeta(KEY).distinctUntilChanged().map(::decode).distinctUntilChanged()

    suspend fun snapshot(): MediaIdentityIndex = decode(dao.meta(KEY))

    suspend fun recordVerified(id: MediaId, imdbId: String?) {
        if (verifiedImdbId(imdbId) != null) update { it.observe(id, imdbId) }
    }

    suspend fun recordVerifiedPair(first: MediaId, firstImdb: String?, second: MediaId, secondImdb: String?) {
        if (verifiedImdbId(firstImdb) != null && firstImdb == secondImdb)
            update { it.observePair(first, firstImdb, second, secondImdb) }
    }

    private suspend fun update(transform: (MediaIdentityIndex) -> MediaIdentityIndex) = db.withTransaction {
        val old = snapshot()
        val updated = transform(old)
        if (old != updated) dao.putMeta(MetaEntity(KEY, Json.encodeToString(updated.observations)))
    }

    private fun decode(text: String?): MediaIdentityIndex = text?.let {
        try { MediaIdentityIndex(Json.decodeFromString<Map<String, Set<String>>>(it)) }
        catch (_: IllegalArgumentException) { MediaIdentityIndex() }
    } ?: MediaIdentityIndex()

    private companion object { const val KEY = "verified_media_identity.v1" }
}

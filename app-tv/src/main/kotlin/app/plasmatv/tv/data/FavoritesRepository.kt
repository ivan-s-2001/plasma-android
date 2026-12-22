package app.plasmatv.tv.data

import android.content.Context
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.profileSection
import app.plasmatv.tv.data.profile.CurrentProfile
import app.plasmatv.tv.data.profile.profileSection
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.recommendations.StoredRating
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.favoritesStore by preferencesDataStore(name = "favorites")

/** Device-local bookmarks with cached metadata, readable without TMDB. No secrets or torrent IDs. */
class FavoritesRepository(
    context: Context,
    private val profile: CurrentProfile = CurrentProfile(),
    database: app.plasmatv.tv.data.history.HistoryDatabase = app.plasmatv.tv.data.history.HistoryDatabase.open(context),
) {
    private val store = context.applicationContext.favoritesStore
    private val shared = SharedData(database)
    private fun key(id: String) = stringPreferencesKey("profile/$id/items.v1")
    private val json = Json { ignoreUnknownKeys = true }
    // SerializationException is an IllegalArgumentException. Unreadable data reads as empty
    // instead of failing the flow; the next toggle rewrites the key with valid content.
    private fun decode(value: String?) = value?.let {
        try { json.decodeFromString<List<SavedFavorite>>(it) } catch (_: IllegalArgumentException) { null }
    }.orEmpty()
    /**
     * Bookmarks with the time they were added (the shared event's stamp). A missing metadata cache gives a placeholder titled by the key.
     */
    val entries: Flow<List<FavoriteEntry>> = entriesFor(profile.id)
    internal fun entriesFor(id: ProfileId): Flow<List<FavoriteEntry>> = entriesFor(flowOf(id))

    private fun entriesFor(profileIds: Flow<ProfileId?>): Flow<List<FavoriteEntry>> = flow {
        emitAll(combine(shared.observe(), store.data, profileIds) { records, prefs, id ->
            if (id == null) return@combine emptyList()
            val events = records.filter { it.profileSection() == (id.value to "favorites") }
                .groupBy { it.address.entity }.values.mapNotNull { it.maxByOrNull { event -> event.changed } }
                .filter { it.action == "put" }
            val cache = decode(prefs[key(id.value)]).associateBy { it.id }
            events.mapNotNull { e ->
                val summary = cache[e.address.entity]?.summary() ?: MediaId.parse(e.address.entity)?.let { id ->
                    MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null))
                }
                summary?.let { FavoriteEntry(it, e.changed.timeMs, cached = e.address.entity in cache) }
            }
        })
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    val items: Flow<List<MediaSummary>> = entries.map { list -> list.map { it.summary } }

    suspend fun toggle(item: MediaSummary): Unit = withContext(Dispatchers.Default) {
        val id = profile.requireId().value
        val key = key(id)
        val present = shared.core.nonProgressRecords().filter {
            it.profileSection() == (id to "favorites") && it.address.entity == item.id.key
        }.maxByOrNull { it.changed }?.action == "put"
        val saved = SavedFavorite.of(item)
        // Metadata cache stays local and can be refreshed independently of shared membership.
        store.edit { prefs -> prefs[key] = json.encodeToString(decode(prefs[key]).filterNot { it.id == item.id.key } + saved) }
        shared.set(profileSection(id, "favorites"), item.id.key, if (present) null else JsonPrimitive(true))
    }
    internal suspend fun removeLocalProfile(id: ProfileId) { store.edit { it.remove(key(id.value)) } }
}

/** One bookmark. [cached]: false when only the key is known and the metadata must come from the catalog. */
data class FavoriteEntry(val summary: MediaSummary, val addedAtMs: Long, val cached: Boolean = true)

@Serializable
internal data class SavedFavorite(val id: String, val title: String, val original: String?, val year: Int?,
    val overview: String?, val genres: List<String>, val poster: String?, val backdrop: String?, val ratingSource: String?, val ratingValue: Double?,
    val additionalRatings: List<StoredRating> = emptyList(), val imdbId: String? = null, val releaseDate: String? = null) {
    companion object {
        fun of(item: MediaSummary): SavedFavorite {
            val canonical = item.storedArtwork()
            return SavedFavorite(item.id.key, item.title, item.originalTitle, item.year, item.overview, item.genres,
                canonical.artwork.posterUrl, canonical.artwork.backdropUrl, item.rating?.source, item.rating?.value, item.additionalRatings.map(StoredRating::of), item.externalImdbId, item.releaseDate?.toString())
        }
    }
    fun summary(): MediaSummary? = MediaId.parse(id)?.let { media ->
        MediaSummary(media, title, original, year, overview, genres,
            ratingSource?.let { source -> ratingValue?.let { Rating(source, it, null) } }, Artwork(poster, backdrop),
            additionalRatings.map { it.toRating() }, imdbId, releaseDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }).storedArtwork()
    }
}

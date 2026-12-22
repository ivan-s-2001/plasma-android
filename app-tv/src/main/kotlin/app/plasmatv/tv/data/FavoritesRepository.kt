package app.plasmatv.tv.data

import android.content.Context
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.Address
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
    private val identity: MediaIdentityRepository = MediaIdentityRepository(database),
    private val configuredNamespaces: () -> Flow<Set<String>> = { flowOf(setOf(MediaId.TMDB, MediaId.KINOPOISK)) },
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
        emitAll(combine(shared.observe(), store.data, profileIds, identity.identities, configuredNamespaces()) { records, prefs, id, ids, configured ->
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
            }.groupBy { ids.canonical(it.summary.id) }.values.map { group ->
                // Keep a real provider ID and its artwork on the bookmark. The canonical key is
                // only the grouping key, not a way to rewrite another provider's metadata.
                val chosen = group.maxWith(compareBy<FavoriteEntry>({ it.summary.id.namespace in configured }, { it.cached }, { it.addedAtMs }))
                val navigation = ids.navigation(chosen.summary.id, configured)
                val added = group.maxOf { it.addedAtMs }
                if (navigation == chosen.summary.id) chosen.copy(addedAtMs = added)
                else {
                    val cachedAlternative = cache[navigation.key]?.summary()
                    val replacement = cachedAlternative ?: chosen.summary.copy(id = navigation, artwork = Artwork(null, null))
                    FavoriteEntry(replacement, added, cached = cachedAlternative != null)
                }
            }.sortedByDescending { it.addedAtMs }
        })
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    val items: Flow<List<MediaSummary>> = entries.map { list -> list.map { it.summary } }

    /** Membership includes both verified provider IDs while the list above has only one card. */
    val memberKeys: Flow<Set<String>> = combine(entries, identity.identities) { favorites, ids ->
        favorites.flatMap { ids.aliases(it.summary.id) }.mapTo(hashSetOf()) { it.key }
    }.distinctUntilChanged()

    suspend fun find(id: MediaId): MediaSummary? {
        val aliases = identity.snapshot().aliases(id)
        return items.first().firstOrNull { it.id in aliases }
    }

    suspend fun toggle(item: MediaSummary): Unit = withContext(Dispatchers.Default) {
        val id = profile.requireId().value
        val key = key(id)
        identity.recordVerified(item.id, item.externalImdbId)
        val aliases = identity.snapshot().aliases(item.id).map { it.key }.toSet()
        val active = shared.core.nonProgressRecords().filter {
            it.profileSection() == (id to "favorites") && it.address.entity in aliases
        }.groupBy { it.address.entity }.values.mapNotNull { it.maxByOrNull { record -> record.changed } }
            .filter { it.action == "put" }
        val present = active.isNotEmpty()
        val saved = SavedFavorite.of(item)
        // Metadata cache stays local and can be refreshed independently of shared membership.
        store.edit { prefs -> prefs[key] = json.encodeToString(decode(prefs[key]).filterNot { it.id == item.id.key } + saved) }
        val section = profileSection(id, "favorites")
        if (present) shared.core.changeAll(aliases.associate { Address(section, it) to null }, delete = true)
        else shared.set(section, item.id.key, JsonPrimitive(true))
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

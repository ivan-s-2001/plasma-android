package app.plasmatv.tv.data.home

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.currentArtwork
import app.plasmatv.tv.data.recommendations.RecoStore
import app.plasmatv.tv.data.recommendations.StoredTitle
import app.plasmatv.tv.data.tmdbImagePath
import app.plasmatv.tv.data.tmdbImageUrl
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Device-only snapshots of visited cards and seasons. The existing provider still owns request deduplication. */
internal class CatalogMetadataCache(
    private val store: RecoStore,
    private val scopeKey: String,
    private val imageBase: String?,
    private val writeIfCurrent: suspend (suspend () -> Unit) -> Unit = { it() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun details(id: MediaId, upstream: Flow<CatalogEntryState<MediaDetails>>): Flow<CatalogEntryState<MediaDetails>> =
        remember("details:${id.key}", upstream,
            decode = { json.decodeFromString(Card.serializer(), it).restore(id, imageBase) },
            encode = { json.encodeToString(Card.serializer(), Card.of(it)) })

    fun episodes(id: MediaId, season: Int, upstream: Flow<CatalogEntryState<List<EpisodeSummary>>>): Flow<CatalogEntryState<List<EpisodeSummary>>> =
        remember("season:${id.key}:$season", upstream,
            decode = { json.decodeFromString(episodeList, it).map { ep -> ep.restore(id, imageBase) }.takeIf { list -> list.all { ep -> ep.ref.season == season } } },
            encode = { json.encodeToString(episodeList, it.map(Episode::of)) })

    private fun <T : Any> remember(
        suffix: String,
        upstream: Flow<CatalogEntryState<T>>,
        decode: (String) -> T?,
        encode: (T) -> String,
    ): Flow<CatalogEntryState<T>> = flow {
        val key = "$PREFIX$scopeKey:$suffix"
        var disk = bestEffort {
            store.get(key)?.let { (value, at) ->
                if (now() - at in 0..MAX_AGE_MS && value.length <= MAX_BYTES) {
                    withContext(Dispatchers.Default) { decode(value) }
                } else null
            }
        }
        upstream.collect { entry ->
            val previous = disk
            val fallback = previous.takeIf { entry.refreshing || entry.refreshError?.isTransient == true }
            emit(if (entry.value == null && fallback != null) entry.copy(value = fallback) else entry)
            val fresh = entry.value
            if (fresh != null && !entry.refreshing && entry.refreshError == null && fresh != previous) {
                disk = fresh
                bestEffort {
                    val encoded = withContext(Dispatchers.Default) {
                        encode(fresh).takeIf { it.length <= MAX_BYTES && it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES }
                    }
                    if (encoded != null) writeIfCurrent {
                        val at = now()
                        store.put(key, encoded, at)
                        store.prune(PREFIX, at - MAX_AGE_MS)
                        store.trimNewest(PREFIX, MAX_ENTRIES)
                    }
                }
            }
        }
    }

    private suspend fun <T> bestEffort(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object {
        const val PREFIX = "catalog-metadata:v1:"
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        private const val MAX_BYTES = 48 * 1024
        private const val MAX_ENTRIES = 150
        private val json = Json { ignoreUnknownKeys = true }
        private val episodeList = ListSerializer(Episode.serializer())
    }
}

// TMDB stores only path; the other registered source stores its own HTTPS URL.
private fun storedImage(id: MediaId, value: String?) = if (id.namespace == MediaId.TMDB) tmdbImagePath(value) else value
private fun restoredImage(id: MediaId, value: String?, base: String?, size: String) =
    if (id.namespace == MediaId.TMDB) tmdbImageUrl(value, base, size) else value

@Serializable
private data class Episode(val season: Int, val number: Int, val name: String, val overview: String?, val aired: String?, val runtime: Int?, val still: String?) {
    fun restore(id: MediaId, base: String?) = EpisodeSummary(EpisodeRef(id, season, number), name, overview, aired?.let(LocalDate::parse), runtime, restoredImage(id, still, base, "w300"))
    companion object {
        fun of(e: EpisodeSummary) = Episode(e.ref.season, e.ref.episode, e.name, e.overview, e.airDate?.toString(), e.runtimeMinutes, storedImage(e.ref.series, e.stillUrl))
    }
}

@Serializable private data class Season(val number: Int, val name: String, val count: Int, val aired: String?, val poster: String?)
@Serializable private data class Person(val name: String, val role: String, val photo: String?)
@Serializable private data class Collection(val id: Long, val name: String, val parts: List<StoredTitle>)

@Serializable
private data class Card(
    val title: StoredTitle, val release: String?, val runtime: Int?, val tagline: String?, val imdbId: String?,
    val countries: List<String>, val seasons: List<Season>, val people: List<Person>, val related: List<StoredTitle>,
    val collection: Collection?, val last: Episode?, val studios: List<String>, val age: String?, val language: String?,
    val logo: String?,
) {
    fun restore(id: MediaId, base: String?): MediaDetails? {
        val summary = title.toSummary()?.takeIf { it.id == id }?.currentArtwork(base) ?: return null
        return MediaDetails(
            summary, release?.let(LocalDate::parse), runtime, tagline, imdbId, countries,
            seasons.map { SeasonSummary(it.number, it.name, it.count, it.aired?.let(LocalDate::parse), restoredImage(id, it.poster, base, "w342")) },
            people.map { MediaPerson(it.name, it.role, restoredImage(id, it.photo, base, "w342")) },
            related.mapNotNull { it.toSummary()?.currentArtwork(base) },
            collection?.let { MediaCollection(it.id, it.name, it.parts.mapNotNull { part -> part.toSummary()?.currentArtwork(base) }) },
            last?.restore(id, base), studios, age, language, restoredImage(id, logo, base, "w500"),
        )
    }

    companion object {
        fun of(d: MediaDetails) = Card(
            StoredTitle.of(d.summary), d.releaseDate?.toString(), d.runtimeMinutes, d.tagline, d.imdbId, d.countries,
            d.seasons.map { Season(it.number, it.name, it.episodeCount, it.airDate?.toString(), storedImage(d.id, it.posterUrl)) },
            d.people.map { Person(it.name, it.role, storedImage(d.id, it.photoUrl)) }, d.recommendations.map(StoredTitle::of),
            d.collection?.let { Collection(it.id, it.name, it.parts.map(StoredTitle::of)) },
            d.lastAiredEpisode?.let(Episode::of), d.studios, d.ageRating, d.originalLanguage, storedImage(d.id, d.titleLogoUrl),
        )
    }
}

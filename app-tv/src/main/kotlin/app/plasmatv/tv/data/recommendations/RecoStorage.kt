package app.plasmatv.tv.data.recommendations

import app.plasmatv.tv.data.storedArtwork
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Rating
import app.plasmatv.core.model.recommendations.Recommendations
import app.plasmatv.core.model.recommendations.Scored
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Persistent device-only key/value cache of the recommendations (Room `reco_cache`). */
interface RecoStore {
    suspend fun get(key: String): Pair<String, Long>?
    suspend fun put(key: String, json: String, atMs: Long)
    suspend fun delete(key: String)
    /** Drops entries of [prefix] last written before [olderThanMs]. */
    suspend fun prune(prefix: String, olderThanMs: Long)
    /** Keeps at most [limit] of the newest entries with this prefix. */
    suspend fun trimNewest(prefix: String, limit: Int) {}
    /** Drops all entries whose key starts with [prefix]. */
    suspend fun deleteByPrefix(prefix: String) = prune(prefix, Long.MAX_VALUE)
    /** Drops every entry in this store scope. */
    suspend fun clear() = deleteByPrefix("")
}

@Serializable
internal data class StoredRating(val source: String, val value: Double, val votes: Int? = null) {
    fun toRating() = Rating(source, value, votes)
    companion object { fun of(rating: Rating) = StoredRating(rating.source, rating.value, rating.votes) }
}

@Serializable
internal data class StoredTitle(
    val id: String, val title: String, val original: String? = null, val year: Int? = null, val overview: String? = null,
    val genres: List<String> = emptyList(), val poster: String? = null, val backdrop: String? = null,
    val rating: Double? = null, val votes: Int? = null, val ratingSource: String = "TMDB",
    val additionalRatings: List<StoredRating> = emptyList(), val imdbId: String? = null, val releaseDate: String? = null,
    val aliases: List<String> = emptyList(),
) {
    fun toSummary(): MediaSummary? = MediaId.parse(id)?.let { media ->
        MediaSummary(media, title, original, year, overview, genres, rating?.let { Rating(ratingSource, it, votes) }, Artwork(poster, backdrop),
            additionalRatings.map { it.toRating() }, imdbId, releaseDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() },
            aliases.mapNotNull(MediaId::parse).filter { it.type == media.type && it.namespace != media.namespace }.toSet()).storedArtwork()
    }

    companion object {
        fun of(summary: MediaSummary): StoredTitle {
            val s = summary.storedArtwork()
            return StoredTitle(s.id.key, s.title, s.originalTitle, s.year, s.overview, s.genres,
            s.artwork.posterUrl, s.artwork.backdropUrl, s.rating?.value, s.rating?.votes, s.rating?.source ?: "TMDB", s.additionalRatings.map(StoredRating::of), s.externalImdbId, s.releaseDate?.toString(), s.searchAliases.map { it.key })
        }
    }
}

@Serializable internal data class StoredScored(val title: StoredTitle, val anchorScore: Double, val anchor: String? = null)

/** The last result as stored: enough to show the home row and to feed the catalog sort without the network. */
@Serializable
internal data class StoredReco(
    val version: Int,
    val computedAtMs: Long,
    /** What the result was built from; a different value means the history changed in a way that matters. */
    val signature: String,
    val shown: List<String>,
    val pool: List<StoredScored>,
    val genreProfile: Map<String, Double>,
    /** Genres of the anchors, kept so later calculations need no extra requests. */
    val anchorGenres: Map<String, List<String>> = emptyMap(),
) {
    fun toRecommendations(): Recommendations {
        val scored = pool.mapNotNull { p -> p.title.toSummary()?.let { Scored(it, p.anchorScore, p.anchor?.let(MediaId::parse)) } }
        val byKey = scored.associateBy { it.summary.id.key }
        return Recommendations(shown.mapNotNull { byKey[it]?.summary }, scored, genreProfile)
    }

    companion object {
        fun of(r: Recommendations, version: Int, atMs: Long, signature: String, anchorGenres: Map<MediaId, List<String>>) = StoredReco(
            version, atMs, signature, r.shown.map { it.id.key },
            r.pool.map { StoredScored(StoredTitle.of(it.summary), it.anchorScore, it.bestAnchor?.key) }, r.genreProfile,
            anchorGenres.mapKeys { it.key.key })
    }
}

internal object RecoJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val titles = ListSerializer(StoredTitle.serializer())

    fun encode(r: StoredReco) = json.encodeToString(StoredReco.serializer(), r)
    fun decode(text: String): StoredReco? = try { json.decodeFromString(StoredReco.serializer(), text) } catch (_: SerializationException) { null }
        catch (_: IllegalArgumentException) { null }

    fun encodeTitles(items: List<MediaSummary>) = json.encodeToString(titles, items.map(StoredTitle::of))
    fun decodeTitles(text: String): List<MediaSummary>? = try { json.decodeFromString(titles, text).mapNotNull { it.toSummary() } }
        catch (_: SerializationException) { null } catch (_: IllegalArgumentException) { null }
}

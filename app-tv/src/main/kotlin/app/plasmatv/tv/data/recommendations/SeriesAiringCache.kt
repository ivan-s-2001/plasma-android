package app.plasmatv.tv.data.recommendations

import app.plasmatv.tv.data.storedArtwork
import app.plasmatv.tv.data.tmdbImagePath
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.SeasonSummary
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What «следующая / новая серия» needs to know about a series: its card, season sizes and the latest aired episode. */
data class SeriesAiring(val summary: MediaSummary, val seasons: List<SeasonSummary>, val lastAired: EpisodeSummary?) {
    companion object {
        fun of(d: MediaDetails) = SeriesAiring(d.summary.storedArtwork(), d.seasons,
            d.lastAiredEpisode?.let { if (d.id.namespace == MediaId.TMDB) it.copy(stillUrl = tmdbImagePath(it.stillUrl)) else it })
    }
}

@Serializable private data class StoredSeason(val number: Int, val episodes: Int)
@Serializable private data class StoredEpisode(val season: Int, val episode: Int, val name: String, val aired: String? = null)
@Serializable private data class StoredAiring(val title: StoredTitle, val seasons: List<StoredSeason>, val last: StoredEpisode? = null, val language: String? = null)

/**
 * Series data for «Продолжить просмотр», kept on the device for [TTL_MS] (docs/29-recommendations.md: not more than one
 * request per series and day, also across restarts). A failed refresh falls back to the older copy.
 * Checks [configGeneration] before writing to the Room projection so late responses from an earlier
 * language/proxy/profile configuration are never persisted.
 */
class SeriesAiringCache internal constructor(
    private val store: RecoStore,
    private val clock: () -> Long,
    private val configGeneration: () -> Any,
    private val language: () -> String?,
) {
    internal constructor(store: RecoStore, clock: () -> Long = System::currentTimeMillis) : this(store, clock, { Unit }, { null })
    private val json = Json { ignoreUnknownKeys = true }
    // The home row, phone remote and Watch Next can all encounter the same expired entry.
    // One lock per series: a hanging request holds up nobody but readers of that series.
    private val refreshLocks = ConcurrentHashMap<MediaId, Mutex>()

    suspend fun get(series: MediaId, load: suspend () -> MediaDetails): SeriesAiring = get(series, true, load = load)

    /** The stored copy of any age, without a request. */
    suspend fun peek(series: MediaId, expectedLanguage: String? = null, sourceScope: String = ""): SeriesAiring? =
        stored(key(series, sourceScope), series)?.takeIf { expectedLanguage == null || it.third == expectedLanguage }?.first

    /** Drops all cached airing entries so a configuration/language change leaves no stale-language copies. */
    suspend fun clear() {
        store.deleteByPrefix(PREFIX)
    }

    /** Watch Next needs refresh failures to preserve existing provider rows instead of deleting them. */
    suspend fun get(
        series: MediaId,
        allowStale: Boolean,
        expectedLanguage: String? = null,
        isCurrent: (() -> Boolean)? = null,
        sourceScope: String = "",
        load: suspend () -> MediaDetails,
    ): SeriesAiring {
        val startedGen = configGeneration()
        val startedLang = expectedLanguage ?: language()
        fun stillCurrent(): Boolean = isCurrent?.invoke() ?: (configGeneration() == startedGen)
        val key = key(series, sourceScope)
        stored(key, series)?.takeIf { fresh(it.second, it.third, startedLang) && stillCurrent() }?.let { return it.first }
        return refreshLocks.getOrPut(series) { Mutex() }.withLock {
            if (!stillCurrent()) throw CancellationException("Configuration changed")
            // Another reader may have refreshed it while this one waited.
            val cached = stored(key, series)
            if (cached != null && fresh(cached.second, cached.third, startedLang)) return@withLock cached.first
            val now = clock()
            try {
                val loaded = SeriesAiring.of(load())
                if (!stillCurrent()) throw CancellationException("Configuration changed")
                store.put(key, json.encodeToString(StoredAiring.serializer(), encode(loaded, startedLang)), now)
                store.prune(PREFIX, now - PRUNE_AFTER_MS)
                loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                cached?.takeIf { allowStale && (startedLang == null || it.third == startedLang) }?.first ?: throw e
            }
        }
    }

    private fun fresh(storedAt: Long, storedLanguage: String?, currentLanguage: String?) =
        clock() - storedAt < TTL_MS && (currentLanguage == null || storedLanguage == currentLanguage)

    private fun key(series: MediaId, sourceScope: String) = "$PREFIX${series.key}$sourceScope"

    private suspend fun stored(key: String, series: MediaId) =
        store.get(key)?.let { (text, at) -> decode(text, series)?.let { (a, lang) -> Triple(a, at, lang) } }

    private fun encode(a: SeriesAiring, lang: String?) = StoredAiring(StoredTitle.of(a.summary), a.seasons.map { StoredSeason(it.number, it.episodeCount) },
        a.lastAired?.let { StoredEpisode(it.ref.season, it.ref.episode, it.name, it.airDate?.toString()) }, lang)

    private fun decode(text: String, series: MediaId): Pair<SeriesAiring, String?>? = try {
        val s = json.decodeFromString(StoredAiring.serializer(), text)
        s.title.toSummary()?.let { summary ->
            SeriesAiring(summary, s.seasons.map { SeasonSummary(it.number, "", it.episodes, null, null) },
                s.last?.let { EpisodeSummary(EpisodeRef(series, it.season, it.episode), it.name, null, it.aired?.let(LocalDate::parse), null, null) }) to s.language
        }
    } catch (_: SerializationException) { null } catch (_: IllegalArgumentException) { null } catch (_: java.time.DateTimeException) { null }

    companion object {
        const val TTL_MS = 24L * 60 * 60 * 1000
        const val PRUNE_AFTER_MS = 14L * 24 * 60 * 60 * 1000
        const val PREFIX = "airing:"
    }
}

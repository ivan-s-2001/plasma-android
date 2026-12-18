package app.plasmatv.tv.data.ratings

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * IMDb rating of a title (18-design-system.md 7.5). TMDB does not carry it; the source is Stremio
 * Cinemeta, as in NuvioTV (owner decision 2026-11-24, docs/11-decisions.md): keyless, one request per
 * title by IMDb id. Cinemeta is an unofficial public service without published terms — when it does
 * not answer, the IMDb badge is simply absent.
 */
fun interface ImdbRatingSource {
    /** Rating 0–10 for [imdbId], null when the source has none. Throws on network/HTTP failure. */
    suspend fun rating(type: MediaType, imdbId: String): Double?
}

class CinemetaRatingSource(
    private val http: OkHttpClient,
    private val io: CoroutineDispatcher,
    private val base: HttpUrl = "https://v3-cinemeta.strem.io/".toHttpUrl(),
) : ImdbRatingSource {
    override suspend fun rating(type: MediaType, imdbId: String): Double? {
        require(IMDB_ID.matches(imdbId)) { "not an IMDb id" }
        val url = base.newBuilder().addPathSegment("meta").addPathSegment(if (type == MediaType.MOVIE) "movie" else "series")
            .addPathSegment("$imdbId.json").build()
        return http.execute(Request.Builder().url(url).get().build(), io) { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw java.io.IOException("Cinemeta HTTP ${response.code}")
                // Series meta lists every episode; 2 MiB covers long shows with room.
                else -> parseCinemetaRating(response.readUtf8Limited(MAX_BODY_BYTES))
            }
        }
    }

    private companion object { const val MAX_BODY_BYTES = 2L * 1024 * 1024 }
}

private val json = Json { ignoreUnknownKeys = true }
internal val IMDB_ID = Regex("tt\\d{5,10}")

/** `{"meta":{"imdbRating":"8.2"}}` → 8.2; anything else (missing, "N/A", out of range, broken JSON) → null. */
fun parseCinemetaRating(body: String): Double? = try {
    json.parseToJsonElement(body).jsonObject["meta"]?.jsonObject?.get("imdbRating")?.jsonPrimitive?.contentOrNull
        ?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 }
} catch (_: IllegalArgumentException) { null }

/**
 * Process-wide IMDb ratings by [MediaId.key]. [request] is fire-and-forget into [scope] (a screen that
 * leaves does not cancel a load other screens may need), deduplicated, at most [PARALLEL] at a time.
 * A title without a rating is not asked again for [MISS_TTL_MS]; a failed call — for [RETRY_MS].
 * In memory only: ratings change slowly, a new process asks again.
 */
class ImdbRatings(
    private val source: ImdbRatingSource,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _values = MutableStateFlow<Map<String, Double>>(emptyMap())
    val values: StateFlow<Map<String, Double>> = _values.asStateFlow()
    private val lock = Any()
    private val pending = HashSet<String>()
    private val notBefore = HashMap<String, Long>()
    private val gate = Semaphore(PARALLEL)

    /** [imdbId] is called only when needed (it may be a catalog request); it returns null when unknown. */
    fun request(id: MediaId, imdbId: suspend () -> String?) {
        val key = id.key
        synchronized(lock) {
            if (key in _values.value || key in pending) return
            notBefore[key]?.let { if (nowMs() < it) return }
            pending += key
        }
        scope.launch {
            var wait: Long? = null
            try {
                val value = gate.withPermit {
                    val tt = imdbId()?.takeIf { IMDB_ID.matches(it) }
                    tt?.let { source.rating(id.type, it) }
                }
                if (value != null) _values.update { it + (key to value) } else wait = MISS_TTL_MS
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) { wait = RETRY_MS
            } finally {
                synchronized(lock) {
                    pending -= key
                    wait?.let { notBefore[key] = nowMs() + it }
                }
            }
        }
    }

    companion object {
        const val PARALLEL = 2
        const val MISS_TTL_MS = 6L * 60 * 60 * 1000
        const val RETRY_MS = 5L * 60 * 1000
    }
}

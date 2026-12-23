package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.recommendations.RecommendationEngine
import app.plasmatv.core.model.recommendations.RelatedTitles
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Result of one calculation. */
internal sealed interface RecoOutcome {
    /** A new result; stored by the caller. */
    class Computed(val result: StoredReco, /** Uncached TMDB requests it needed (≤ [RecoCalculator.MAX_REQUESTS]). */ val requests: Int) : RecoOutcome
    /** The network failed for some anchors and an older result exists: it stays. */
    data object KeepPrevious : RecoOutcome
    /** No profile, or no candidates at all: no row. */
    data object Nothing : RecoOutcome
}

/**
 * One calculation: asks the cache, then TMDB, for the titles related to the anchors and runs the
 * engine. At most [MAX_REQUESTS] uncached requests per run (docs/29-recommendations.md); answers are
 * reused for [RELATED_TTL_MS]. Cancellation is plain coroutine cancellation: nothing is written here.
 */
internal class RecoCalculator(
    private val store: RecoStore,
    private val source: RelatedTitlesSource,
    /** Genres of a title the cache does not know; one request. Null: unknown. */
    private val genresOf: suspend (MediaId) -> List<String>?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val language: String = "ru",
    private val isCurrentGeneration: () -> Boolean = { true },
    private val manifestIssued: java.time.Instant? = null,
    private val sourceScope: String = "",
) {
    suspend fun compute(
        inputs: RecoInputs,
        known: Map<MediaId, List<String>>,
        previous: StoredReco?,
        today: LocalDate,
        signature: String,
        /** Collections known so far: anchors of one collection merge, candidates of one collection are capped. */
        collectionOf: (MediaId) -> Long? = { null },
    ): RecoOutcome {
        val now = clock()
        val profile = RecommendationEngine.profile(inputs.activities, now, collectionOf)
        if (!profile.exists) return RecoOutcome.Nothing
        val budget = AtomicInteger(MAX_REQUESTS)
        val failed = AtomicBoolean(false)

        val related = coroutineScope {
            val gate = Semaphore(PARALLEL)
            profile.anchors.map { anchor ->
                async {
                    gate.withPermit {
                        val key = relatedKey(anchor.media)
                        val cached = store.get(key)?.let { (json, at) -> RecoJson.decodeTitles(json)?.let { it to at } }
                        when {
                            cached != null && now - cached.second < RELATED_TTL_MS -> RelatedTitles(anchor.media, cached.first)
                            budget.getAndDecrement() <= 0 -> cached?.let { RelatedTitles(anchor.media, it.first) }
                            else -> try {
                                val loaded = source.related(anchor.media)
                                if (!isCurrentGeneration()) throw CancellationException("Configuration changed")
                                store.put(key, RecoJson.encodeTitles(loaded), now)
                                RelatedTitles(anchor.media, loaded)
                            } catch (e: CancellationException) { throw e
                            } catch (_: Exception) {
                                failed.set(true)
                                // A stale answer is better than none.
                                cached?.let { RelatedTitles(anchor.media, it.first) }
                            }
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (failed.get() && previous != null) return RecoOutcome.KeepPrevious

        // Genres of the anchors come from what is already known; only the rest costs a request.
        val genres = HashMap<MediaId, List<String>>()
        profile.anchors.forEach { a ->
            val have = known[a.media]?.takeIf { it.isNotEmpty() } ?: previous?.anchorGenres?.get(a.media.key)?.takeIf { it.isNotEmpty() }
            if (have != null) genres[a.media] = have
            else if (budget.getAndDecrement() > 0) genresOf(a.media)?.let { genres[a.media] = it }
        }

        val recommendations = RecommendationEngine.recommend(profile, genres, related, inputs.seen, today, collectionOf)
        if (recommendations.shown.isEmpty()) return RecoOutcome.Nothing
        if (!isCurrentGeneration()) throw CancellationException("Configuration changed")
        store.prune(RELATED_PREFIX, now - PRUNE_AFTER_MS)
        return RecoOutcome.Computed(StoredReco.of(recommendations, ALGORITHM_VERSION, now, signature, genres), MAX_REQUESTS - budget.get().coerceAtLeast(0))
    }

    private fun relatedKey(id: MediaId) = "$RELATED_PREFIX${id.key}:$language" + (manifestIssued?.let { ":$it" } ?: "") + sourceScope

    companion object {
        const val ALGORITHM_VERSION = 1
        const val MAX_REQUESTS = 10
        const val PARALLEL = 4
        const val RELATED_TTL_MS = 24L * 60 * 60 * 1000
        const val PRUNE_AFTER_MS = 7L * 24 * 60 * 60 * 1000
        const val RELATED_PREFIX = "related:"
    }
}

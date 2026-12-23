package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.recommendations.CollectionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** [requests]: spent; [unresolved]: films of the priority list still without an answer; [failed]: the network gave up. */
internal class ResolveResult(val requests: Int, val unresolved: Int, val failed: Boolean)

/**
 * Learns collections in the background, a few requests per run, most important films first (docs/29-recommendations.md).
 * A film costs one request; a collection met for the first time one more, which names all its parts at once, so the other
 * candidates of the franchise need none. Progress is saved even when the run is cancelled (playback started).
 */
internal class CollectionResolver(private val index: CollectionIndex, private val source: CollectionSource) {
    suspend fun resolve(priority: List<MediaId>, budget: Int): ResolveResult {
        var left = budget
        var failed = false
        try {
            for (id in priority.distinct()) {
                if (id.type != MediaType.MOVIE) continue
                val known = index.collectionOf(id)
                // Known and the collection is spelled out, or known to have none: nothing to ask.
                if (index.isKnown(id) && (known == null || index.isExpanded(known))) continue
                if (left <= 0) break
                val collection = known ?: run {
                    left--
                    source.collectionIdOf(id).also { if (it == null) index.recordNone(id) else index.recordMember(id, it) }
                } ?: continue
                if (!index.isExpanded(collection) && left > 0) {
                    left--
                    index.recordParts(collection, source.partsOf(collection) + id)
                }
            }
        } catch (e: CancellationException) { throw e
        } catch (_: Exception) { failed = true
        } finally {
            withContext(NonCancellable) { index.save() }
        }
        return ResolveResult(budget - left, unresolved(priority), failed)
    }

    /** Films of [priority] whose collection (or the lack of one) is still unknown, or whose collection is not spelled out yet. Local. */
    fun unresolved(priority: List<MediaId>): Int =
        priority.distinct().count { it.type == MediaType.MOVIE && !(index.isKnown(it) && (index.collectionOf(it)?.let(index::isExpanded) ?: true)) }
}

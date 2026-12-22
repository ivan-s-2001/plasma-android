package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest

/** Base title and seasons are emitted immediately. Only the opened screen asks
 * for enrichment, and a newer base emission cancels the previous enrichment. */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<CatalogEntryState<MediaDetails>>.enrichOpenedDetails(
    id: MediaId,
    enrich: suspend (MediaDetails) -> MediaDetails,
    fallback: suspend () -> MediaDetails? = { null },
): Flow<CatalogEntryState<MediaDetails>> = transformLatest { entry ->
    val base = entry.value
    if (base == null && entry.refreshError != null && id.type == MediaType.MOVIE) {
        val alternate = optional { fallback() }?.takeIf { it.id == id }
        if (alternate != null) {
            emit(entry.copy(value = alternate,
                refreshError = entry.refreshError?.takeIf { it.isTransient }))
            return@transformLatest
        }
    }
    emit(entry)
    if (base != null && base.id == id && !entry.refreshing && entry.refreshError == null) {
        val enriched = optional { enrich(base) }?.takeIf { it.id == id }
        if (enriched != null && enriched != base) emit(entry.copy(value = enriched))
    }
}

private suspend fun <T> optional(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    // An optional metadata error must never replace a usable core card.
    null
}

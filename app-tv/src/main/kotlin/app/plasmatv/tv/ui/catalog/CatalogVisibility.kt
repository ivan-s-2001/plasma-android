package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.ReleaseStatus
import app.plasmatv.core.model.media.releaseStatus
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.AppSettings
import java.time.LocalDate

/**
 * Local presentation policy for bulk discovery, never for search or history. It uses only
 * already-loaded metadata, not one details/availability request per card.
 * A premiere date is not a streaming availability date. Unknown metadata stays visible.
 */
internal data class CatalogVisibility(
    val hideUpcoming: Boolean = false,
    val hideWatched: Boolean = false,
    private val watched: Map<String, WatchState> = emptyMap(),
    private val today: LocalDate = LocalDate.now(),
    val minRating: Int = 0,
) {
    val active get() = hideUpcoming || hideWatched || minRating > 0

    fun shows(item: MediaSummary): Boolean {
        if (hideUpcoming && item.releaseStatus(today) == ReleaseStatus.UPCOMING) return false
        // Episode completion is not series completion: the bulk catalog cannot prove all episodes are watched.
        if (hideWatched && item.id.type == MediaType.MOVIE && (watched[item.id.key] is WatchState.Watched || item.searchAliases.any { watched[it.key] is WatchState.Watched })) return false
        // Unknown/zero scores do not mean a bad title. Use only a known score from the selected catalog.
        if (minRating > 0 && item.rating?.value?.let { it > 0.0 && it < minRating } == true) return false
        return true
    }

    fun apply(items: List<MediaSummary>): List<MediaSummary> = if (active) items.filter(::shows) else items

    companion object {
        fun from(settings: AppSettings?, watched: Map<String, WatchState>) =
            CatalogVisibility(settings?.catalogHideUpcoming == true, settings?.catalogHideWatched == true,
                watched.takeIf { settings?.catalogHideWatched == true }.orEmpty(), minRating = settings?.catalogMinRating ?: 0)
    }
}

/** Limit automatic requests through consecutive pages without visible cards. */
internal const val FILTER_EMPTY_PAGE_LIMIT = 3

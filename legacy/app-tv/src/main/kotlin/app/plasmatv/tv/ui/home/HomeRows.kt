package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.Genre
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.catalog.orderGenresByTaste

/**
 * A row that loaded without a card (and without stale data to show) is not drawn — but never above the focus
 * where the user can see it: removing it would move the rows under their eyes. It goes when it is below the
 * focused row or fully off screen ([onScreen]); rows still loading, failed or not marked [HomeRow.hideWhenEmpty] stay.
 */
fun hideEmptyRows(rows: List<HomeRow>, focused: String?, onScreen: (String) -> Boolean): List<HomeRow> {
    if (rows.none { it.isEmptyFeedRow() }) return rows
    val focusIndex = rows.indexOfFirst { it.section.id == focused }
    return rows.filterIndexed { index, row ->
        !row.isEmptyFeedRow() || (index < focusIndex && onScreen(row.section.id))
    }
}

fun HomeRow.isEmptyFeedRow(): Boolean =
    hideWhenEmpty && refreshError == null && (state as? LoadState.Content)?.value?.isEmpty() == true

/**
 * Whether [next] replaces the cards shown in [shown] — a composition change, not just progress/status
 * (ДС 7.8 §7, A58): appending further pages keeps the shown prefix intact; replacing shown cards waits
 * until the focus leaves the row ([app.plasmatv.tv.ui.FocusHeld]). A row that appears or empties counts
 * as a change: [FocusHeld] holds it under the focus, [HomeRowHold] defers it above the focus.
 */
fun replacesShownCards(shown: HomeRow?, next: HomeRow?): Boolean {
    if (shown == null || next == null) return shown != next
    val before = (shown.state as? LoadState.Content)?.value ?: return false
    val after = (next.state as? LoadState.Content)?.value ?: return false
    if (before.isEmpty()) return false
    val beforeIds = before.map { it.id }
    val afterIds = after.map { it.id }
    return !(afterIds.size >= beforeIds.size && afterIds.subList(0, beforeIds.size) == beforeIds)
}

/** What a row without a card shows: why it is empty, or (a feed row that is hidden when it can be) its old height, no text. */
enum class EmptyRowView { Message, HoldGeometry }

fun emptyRowView(row: HomeRow) = if (row.isEmptyFeedRow()) EmptyRowView.HoldGeometry else EmptyRowView.Message

/**
 * Genre rows in the order of the user's taste, like the chips of the catalog (docs/29-recommendations.md, 2026-11-25):
 * liked genres first by share, the rest in the provider's order. The genre rows keep their places among the other
 * rows; a genre the provider's [genres] list does not know goes after the known ones. Without taste or names: as is.
 */
fun orderGenreSections(sections: List<CatalogSection>, genres: List<Genre>, taste: Map<String, Double>): List<CatalogSection> {
    val genreSections = sections.filter { it.genreId != null }
    if (genreSections.size < 2 || genres.isEmpty() || taste.isEmpty()) return sections
    val byId = genres.associateBy { it.id }
    val known = genreSections.filter { it.genreId in byId }
    val ordered = orderGenresByTaste(known.map { byId.getValue(it.genreId!!) }, taste).map { genre -> known.first { it.genreId == genre.id } } +
        genreSections.filter { it.genreId !in byId }
    val next = ordered.iterator()
    return sections.map { if (it.genreId != null) next.next() else it }
}

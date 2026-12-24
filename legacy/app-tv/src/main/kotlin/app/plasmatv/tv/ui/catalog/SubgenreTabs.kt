package app.plasmatv.tv.ui.catalog

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.ui.LoadState

/**
 * What the slot under the genres draws. Empty («Все») collapses; every state of a chosen genre keeps its height —
 * [Reserved] is the empty band of an empty answer or a failure the grid explains (DS 8.3, owner 2026-12-14).
 */
internal enum class SubgenreSlot(val reservesHeight: Boolean = true) { Empty(false), Reserved, Loading, Tabs, Failed }

internal fun subgenreSlot(row: SubgenreRow?, sharedFailure: Boolean): SubgenreSlot = when {
    row == null -> SubgenreSlot.Empty
    row.state is LoadState.Failed -> if (sharedFailure) SubgenreSlot.Reserved else SubgenreSlot.Failed
    row.state is LoadState.Loading -> SubgenreSlot.Loading
    (row.state as LoadState.Content).value.isEmpty() -> SubgenreSlot.Reserved
    else -> SubgenreSlot.Tabs
}

/**
 * Second row of catalog tabs (8.3): «Все» and the subgenres of the chosen genre. The row's height is reserved also
 * while there is nothing to show (genre «Все», an empty answer, a failure the grid explains), so choosing a genre does
 * not push the grid down by a row (A59-P1-FIX 3: the cost is an empty band under the genres on «Все»). Up and Down
 * enter it on the chosen tab.
 *
 * A plain scrolling row, not a lazy one: a genre has a handful of subgenres, and the chosen tab must always exist to
 * take the focus, also when it is scrolled out of sight.
 */
@Composable
internal fun SubgenreTabs(
    row: SubgenreRow?,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    retry: () -> Unit,
    /** The grid explains a shared failure; the row repeats nothing. */
    sharedFailure: Boolean,
) {
    val text = rememberProfileText()
    val slot = subgenreSlot(row, sharedFailure)
    val current = row
    if (current == null || slot == SubgenreSlot.Empty) return
    // A chosen genre keeps the band even with nothing to draw, so the grid does not move (DS 8.3).
    if (slot == SubgenreSlot.Reserved) {
        Spacer(Modifier.height(PlasmaSize.Chip).padding(bottom = PlasmaSpace.x2))
        return
    }
    // A new genre starts at the beginning of its row; back from a title restores the position.
    key(current.genreId) {
        val chosen = remember { FocusRequester() }
        // The -x3 shift aligns the tab text at ContentStart like the genre row above (REV-A59-P5 F3).
        Row(Modifier.offset(x = -PlasmaSpace.x3).fillMaxWidth().padding(bottom = PlasmaSpace.x2).height(PlasmaSize.Chip)
            .enterOnChosen(chosen, listOf(FocusDirection.Down, FocusDirection.Up))
            .focusRow(restoreOnEnter = false)
            .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalAlignment = Alignment.CenterVertically) {
            when (val state = current.state) {
                is LoadState.Content -> {
                    // An id that is not in the list (not possible with a consistent provider) falls back to «Все».
                    val selected = selectedId?.takeIf { id -> state.value.any { it.id == id } }
                    GenreTab(text(R.string.browse_all), selected == null, { onSelect(null) },
                        if (selected == null) Modifier.focusRequester(chosen) else Modifier)
                    state.value.forEach { subgenre ->
                        key(subgenre.id) {
                            GenreTab(subgenre.name, selected == subgenre.id, { onSelect(subgenre.id) },
                                if (selected == subgenre.id) Modifier.focusRequester(chosen) else Modifier)
                        }
                    }
                }
                is LoadState.Failed -> {
                    Text(text(R.string.browse_subgenres_failed), color = PlasmaColors.TextSecondary)
                    GenreTab(text(R.string.browse_retry), false, retry)
                }
                LoadState.Loading -> SkeletonTabs()
            }
        }
    }
}

/**
 * A row of tabs entered by an arrow of [directions] takes the focus on its chosen tab, not on the nearest one; put it
 * before the row's own focus modifier. A chosen tab that is not composed (a lazy row scrolled away) leaves the usual
 * search in charge. A row that is not [open] cannot be entered. One modifier for both: a node has one `onEnter`.
 */
internal fun Modifier.enterOnChosen(chosen: FocusRequester, directions: List<FocusDirection>, open: Boolean = true): Modifier = this
    .focusProperties {
        onEnter = {
            if (!open) cancelFocusChange()
            else if (requestedFocusDirection in directions) runCatching { chosen.requestFocus() }
        }
    }
    .focusGroup()

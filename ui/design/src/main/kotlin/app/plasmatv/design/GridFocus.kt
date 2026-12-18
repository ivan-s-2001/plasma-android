package app.plasmatv.design

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Up/Down in a poster grid (catalog, search, favorites) always keep the column: from the 3rd card of
 * a row to the 3rd card of the next one, whether that row was visited or not.
 *
 * Why: the lazy grid composes a row below the viewport only during the focus search, and the search
 * then lands on the first card of the new row; rows already on screen are searched geometrically.
 * Rows of the home screen (`MediaRow`) keep their own memory and are not affected — this is for grids.
 *
 * Pure index rule: [gridTarget]. Attach with [rememberGridFocus] and [GridFocus.item] on each card,
 * where the index counts cards only (full-width headers are not part of it).
 */
@Stable
class GridFocus internal constructor(private val state: LazyGridState, private val columns: Int,
                                     private val scope: CoroutineScope) {
    private val composed = HashMap<Int, FocusRequester>()

    /**
     * The card at [index] of [count] cards: registers it and moves Up/Down by column. [split]: the first
     * [split] cards form one block and the rest another, with a full-width line between them (the «Для вас»
     * divider); rows do not continue across it.
     */
    fun item(index: Int, count: Int, split: Int? = null): Modifier = Modifier.composed {
        val requester = remember { FocusRequester() }
        DisposableEffect(index, requester) {
            composed[index] = requester
            onDispose { if (composed[index] === requester) composed.remove(index) }
        }
        Modifier.focusRequester(requester).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val down = when (event.key) { Key.DirectionDown -> true; Key.DirectionUp -> false; else -> return@onPreviewKeyEvent false }
            // No row there: the usual search decides (Up to the tabs above, Down stops at the end).
            val target = gridTarget(index, count, columns, down, split) ?: return@onPreviewKeyEvent false
            move(target, down)
            true
        }
    }

    private fun move(target: Int, down: Boolean) {
        composed[target]?.let { if (runCatching { it.requestFocus() }.getOrDefault(false)) return }
        // The row is not composed yet: scroll one row towards it, then focus the card (it brings itself into view).
        scope.launch {
            val info = state.layoutInfo
            val step = (info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0) + info.mainAxisItemSpacing
            if (step > 0) state.scrollBy(if (down) step.toFloat() else -step.toFloat())
            withFrameNanos { }
            composed[target]?.let { runCatching { it.requestFocus() } }
        }
    }
}

@Composable
fun rememberGridFocus(state: LazyGridState, columns: Int): GridFocus {
    val scope = rememberCoroutineScope()
    return remember(state, columns, scope) { GridFocus(state, columns, scope) }
}

/**
 * Card index for Up/Down in a grid of [count] cards and [columns] columns, keeping the column. Down
 * into a shorter last row goes to its last card; null when there is no row in that direction.
 */
fun gridTarget(index: Int, count: Int, columns: Int, down: Boolean, split: Int? = null): Int? {
    if (columns <= 0 || index !in 0 until count) return null
    if (split != null && split in 1 until count) return splitTarget(index, count, columns, down, split)
    val row = index / columns
    val lastRow = (count - 1) / columns
    return if (down) { if (row >= lastRow) null else minOf(index + columns, count - 1) }
    else { if (row == 0) null else index - columns }
}

/** [gridTarget] for two blocks of cards, [split] cards in the first; rows start anew in the second block. */
private fun splitTarget(index: Int, count: Int, columns: Int, down: Boolean, split: Int): Int? {
    val first = index < split
    val start = if (first) 0 else split
    val size = if (first) split else count - split
    val local = index - start
    val row = local / columns
    val column = local % columns
    return if (down) {
        when {
            row < (size - 1) / columns -> start + minOf(local + columns, size - 1)
            first -> split + minOf(column, minOf(columns, count - split) - 1)
            else -> null
        }
    } else {
        when {
            row > 0 -> start + local - columns
            !first -> ((split - 1) / columns * columns).let { lastRow -> lastRow + minOf(column, split - 1 - lastRow) }
            else -> null
        }
    }
}

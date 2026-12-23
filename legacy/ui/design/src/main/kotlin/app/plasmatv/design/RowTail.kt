package app.plasmatv.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** Poster placeholders at the end of a row while its next page loads (18-design-system.md 7.7). */
const val ROW_TAIL_SKELETONS = 3

/**
 * Tail of a row that loads its next page: still [ROW_TAIL_SKELETONS] poster-sized shapes (no pulse, not
 * focusable). Real cards take their place with the same width, so nothing in front of them moves.
 */
fun LazyListScope.rowSkeletonTail(count: Int = ROW_TAIL_SKELETONS) {
    items(count, key = { "row-tail-skeleton-$it" }) { SkeletonBox(PlasmaSize.PosterWidth, PlasmaSize.PosterHeight, Modifier.padding(end = PlasmaSize.FocusOutset)) }
}

/** Key of the retry tile: one item, so it keeps its place (and focus) while the retry runs. */
const val ROW_RETRY_TILE_KEY = "row-tail-retry"

/**
 * End-of-row tile after a failed next page: card geometry, focusable; OK repeats the request. The loaded
 * cards in front stay. [description] is the full error message for accessibility.
 */
@Composable
fun RowRetryTile(title: String, action: String, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ContentCard(onClick, modifier.padding(end = PlasmaSize.FocusOutset).size(PlasmaSize.PosterWidth, PlasmaSize.PosterHeight).semantics { contentDescription = description }) {
        Column(Modifier.fillMaxSize().padding(PlasmaSpace.x3), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally) {
            PlasmaIconImage(PlasmaIcon.Sync, size = PlasmaSize.PlayerIcon, tint = PlasmaColors.TextSecondary)
            Text(title, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary,
                textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(action, style = MaterialTheme.typography.labelSmall, color = PlasmaColors.PlasmaText, maxLines = 1)
        }
    }
}

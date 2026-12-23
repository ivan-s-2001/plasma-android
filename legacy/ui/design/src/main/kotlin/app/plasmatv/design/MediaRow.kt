package app.plasmatv.design

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import kotlin.math.ceil

private object ManagedFocusScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/** Only use where focus changes have an explicit scroll owner, including the parent axis. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun FocusManagedViewport(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides ManagedFocusScroll, content = content)
}

internal val LocalMediaRowScrolling = compositionLocalOf<State<Boolean>> { mutableStateOf(false) }

/**
 * Keeps a growing card inside the row in the same frame as its width changes.
 *
 * A scroll request issued after the width animation (or via [LazyListState.scrollBy], which
 * refuses to move past the last measured end) lags at least one frame behind the growth, so the
 * card visibly crosses the trailing edge first. [LazyListState.requestScrollToItem] is applied by
 * the very measure pass that sees the new width, and that pass clamps the offset to real content.
 */
internal class MediaRowEdge(private val state: LazyListState) {
    var coordinates: LayoutCoordinates? = null
    var endInsetPx = 0f

    /** [card] still has last frame's bounds; [nextWidthPx] is its outer width in this frame. */
    fun keepVisible(card: LayoutCoordinates, nextWidthPx: Float) {
        val row = coordinates?.takeIf { it.isAttached } ?: return
        if (!card.isAttached || state.isScrollInProgress) return
        val left = row.localPositionOf(card, Offset.Zero).x
        val excess = ceil(left + nextWidthPx - (row.size.width - endInsetPx)).toInt()
        if (excess > 0) state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset + excess)
    }
}

internal val LocalMediaRowEdge = staticCompositionLocalOf<MediaRowEdge?> { null }

/** Actual alpha mask: artwork disappears before it reaches the rail, including its focus frame. */
fun Modifier.mediaRowFade(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val start = PlasmaSpace.RowFadeStart.toPx()
        val end = PlasmaSpace.RowFadeEnd.toPx()
        val mask = Brush.horizontalGradient(0f to Color.Transparent, start / end to Color.Transparent,
            1f to Color.Black, endX = end)
        // Beyond the fade the source alpha is 1, so DstIn leaves the destination intact.
        val strip = Size(minOf(end, size.width), size.height)
        onDrawWithContent {
            drawContent()
            drawRect(mask, size = strip, blendMode = BlendMode.DstIn)
        }
    }

/** Native focus relocation follows the current measured bounds, including a collapsing neighbour. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    state: LazyListState,
    modifier: Modifier = Modifier,
    fallback: FocusRequester = FocusRequester.Default,
    content: LazyListScope.() -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val inherited = LocalBringIntoViewSpec.current
    val reduced = LocalReducedMotion.current
    val focusScroll = remember(state, density, inherited, reduced) {
        val start = with(density) { PlasmaSpace.ContentStart.toPx() }
        val end = with(density) { PlasmaSpace.SafeEnd.toPx() }
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec: androidx.compose.animation.core.AnimationSpec<Float> =
                if (reduced) androidx.compose.animation.core.snap() else inherited.scrollAnimationSpec
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                // At the real end of the row, a fully visible card must not chase an
                // unreachable leading anchor while its neighbour collapses.
                if (!state.canScrollForward && offset >= start && offset + size <= containerSize - end) return 0f
                val anchor = minOf(start, (containerSize - size).coerceAtLeast(0f))
                return offset - anchor
            }
        }
    }
    // No scroll-to-index job and no artificial trailing expansion space. LazyRow owns
    // focus relocation and clamps its trailing edge to the same safe inset as ordinary rows.
    val scrolling = remember(state) { derivedStateOf { state.isScrollInProgress } }
    val edge = remember(state) { MediaRowEdge(state) }
    edge.endInsetPx = with(density) { PlasmaSpace.SafeEnd.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides focusScroll,
        LocalMediaRowScrolling provides scrolling, LocalMediaRowEdge provides edge) {
        LazyRow(state = state, modifier = modifier.onPlaced { edge.coordinates = it }
            .focusRow(fallback).mediaRowFade(),
            contentPadding = PaddingValues(start = PlasmaSpace.ContentStart,
                end = PlasmaSpace.SafeEnd, top = PlasmaSpace.x3, bottom = PlasmaSpace.x3),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.RowGap), content = content)
    }
}

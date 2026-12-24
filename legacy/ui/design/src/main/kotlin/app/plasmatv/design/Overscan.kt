package app.plasmatv.design

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/** The viewport of [overscanViewport]: what the child is measured with and the height the box reports to its parent. */
class OverscanViewport(val minHeight: Int, val maxHeight: Int, val layoutHeight: Int)

/** A box of [minHeight]…[maxHeight] whose child may bleed [top] above and [bottom] below it. An unbounded box is left alone. */
fun overscanViewport(minHeight: Int, maxHeight: Int, top: Int, bottom: Int): OverscanViewport {
    if (maxHeight == Int.MAX_VALUE) return OverscanViewport(minHeight, maxHeight, maxHeight)
    val extra = top + bottom
    return OverscanViewport(minHeight + extra, maxHeight + extra, maxHeight)
}

/**
 * Soft edge of a scrolled list (18-design-system.md 6, 8.5): the viewport reaches [top] above and [bottom] below the box, so
 * rows and the focus frame leave through the edge of the screen and are not cut by a line inside the layout. The box keeps its
 * size and the child keeps its place: add the same amounts as the content padding inside the scroll, and give focus
 * [OverscanFocus] so that it still keeps rows inside the old box. No mask and no layer: a bigger clip costs nothing (6.1).
 */
fun Modifier.scrollOverscan(top: Dp = PlasmaSpace.Zero, bottom: Dp = PlasmaSpace.Zero): Modifier = layout { measurable, constraints ->
    val t = top.roundToPx(); val b = bottom.roundToPx()
    val viewport = overscanViewport(constraints.minHeight, constraints.maxHeight, t, b)
    val placeable = measurable.measure(Constraints(constraints.minWidth, constraints.maxWidth,
        viewport.minHeight.coerceAtMost(viewport.maxHeight), viewport.maxHeight))
    layout(placeable.width, viewport.layoutHeight.coerceAtMost((placeable.height - t - b).coerceAtLeast(0).coerceAtLeast(constraints.minHeight))) {
        placeable.place(0, -t)
    }
}

/**
 * How far the list scrolls to show a row at [offset] of [size] in a viewport of [containerSize] with [topInset] / [bottomInset]
 * of bleed: the row stays between the old edges, [margin] away from them. Positive scrolls down.
 */
fun overscanScrollDistance(offset: Float, size: Float, containerSize: Float, topInset: Float, bottomInset: Float, margin: Float): Float {
    val low = topInset + margin
    val high = containerSize - bottomInset - margin
    return when {
        size > high - low -> offset - low
        offset < low -> offset - low
        offset + size > high -> offset + size - high
        else -> 0f
    }
}

/** Focus keeps its rows inside the old box of an [scrollOverscan] list, not inside the bleed. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OverscanFocus(top: Dp = PlasmaSpace.Zero, bottom: Dp = PlasmaSpace.Zero, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val spec = remember(top, bottom, density) {
        val t = with(density) { top.toPx() }; val b = with(density) { bottom.toPx() }; val m = with(density) { PlasmaSpace.x3.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                overscanScrollDistance(offset, size, containerSize, t, b, m)
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

package app.plasmatv.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.drawOutline
import androidx.tv.material3.Text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme

/**
 * Loading placeholders (18-design-system.md 7.7, 6.1 rule 6): still `surface2` shapes that repeat the
 * layout of the screen, no pulse and no spinners. On the reference TV the whole screen is redrawn every
 * frame, so an endless animation costs a full frame for as long as loading lasts (the pulse of 2026-11-20
 * was replaced by this rule on 2026-11-22). They are not focusable: focus stays on the content anchor.
 */
@Composable
internal fun rememberSkeletonAlpha(): State<Float> = remember { mutableFloatStateOf(SKELETON_ALPHA) }

internal fun Modifier.skeletonShape(alpha: State<Float>, radius: Dp) = drawWithCache {
    val outline = RoundedCornerShape(radius).createOutline(size, layoutDirection, this)
    onDrawBehind { drawOutline(outline, PlasmaColors.Surface2, alpha = alpha.value) }
}

/** A bar of [fraction] of the height, centred vertically. */
internal fun Modifier.skeletonBar(alpha: State<Float>, radius: Dp, fraction: Float) = drawWithCache {
    val bar = Size(size.width, size.height * fraction)
    val corner = CornerRadius(radius.toPx())
    onDrawBehind { drawRoundRect(PlasmaColors.Surface2, Offset(0f, (size.height - bar.height) / 2f), bar, corner, alpha = alpha.value) }
}

@Composable
fun SkeletonBox(width: Dp, height: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(width, height).skeletonShape(rememberSkeletonAlpha(), PlasmaShape.Md))
}

/**
 * One text line still loading. The height comes from a transparent [Text] of the same [style], i.e. from the very
 * measure of a real line (on the TV a 16 sp line is not 16 dp tall), so the layout does not move when the text
 * arrives; a bar of 70 % of that height is drawn inside it.
 */
@Composable
fun SkeletonTextLine(width: Dp, style: TextStyle, modifier: Modifier = Modifier) = SkeletonTextLine(modifier.width(width), style)

/** The same with a [fraction] of the parent's width, for panels whose width the caller does not know. */
@Composable
fun SkeletonTextLine(fraction: Float, style: TextStyle, modifier: Modifier = Modifier) = SkeletonTextLine(modifier.fillMaxWidth(fraction), style)

@Composable
private fun SkeletonTextLine(modifier: Modifier, style: TextStyle) {
    val alpha = rememberSkeletonAlpha()
    Box(modifier) {
        Text("\u00A0", style = style, maxLines = 1, color = Color.Transparent, modifier = Modifier.clearAndSetSemantics { })
        Box(Modifier.matchParentSize().skeletonBar(alpha, PlasmaShape.Sm, .7f))
    }
}

/** A bar of a given size and corner: the hero of the home screen while it loads (`state-home-loading.html`). */
@Composable
fun SkeletonBlock(size: androidx.compose.ui.unit.DpSize, radius: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).skeletonShape(rememberSkeletonAlpha(), radius))
}

/**
 * A row of poster placeholders with the geometry of the real row (no jump when data arrives). [firstWide]: the first
 * shape is the opened card (`ExpandedPoster`), where the focus lands first (`state-home-loading.html`).
 */
@Composable
fun SkeletonRow(modifier: Modifier = Modifier, count: Int = 8, width: Dp = PlasmaSize.PosterWidth, height: Dp = PlasmaSize.PosterHeight,
                firstWide: Boolean = false) {
    val alpha = rememberSkeletonAlpha()
    Row(modifier.padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x3, bottom = PlasmaSpace.x3),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        repeat(count) { Box(Modifier.size(if (firstWide && it == 0) PlasmaSize.ExpandedPoster else width, height).skeletonShape(alpha, PlasmaShape.Md)) }
    }
}

/**
 * Episode row of the series card while a season loads (18-design-system.md 8.2): the geometry of [EpisodeCard]
 * and of its `FocusRow` (same lazy row, same padding, same gaps), so the block below does not move when the
 * cards arrive. [shapes] = false keeps the layout and draws nothing: the room for an error message.
 */
@Composable
fun SkeletonEpisodeRow(modifier: Modifier = Modifier, count: Int = 8, shapes: Boolean = true) {
    val alpha = rememberSkeletonAlpha()
    val title = MaterialTheme.typography.titleMedium
    val caption = MaterialTheme.typography.bodySmall
    LazyRow(modifier, userScrollEnabled = false, contentPadding = PaddingValues(PlasmaSpace.x3),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
        items(count) {
            Column(Modifier.width(PlasmaSize.EpisodeWidth)) {
                Box(Modifier.fillMaxWidth().height(PlasmaSize.EpisodeHeight).then(if (shapes) Modifier.skeletonShape(alpha, PlasmaShape.Md) else Modifier))
                Spacer(Modifier.height(PlasmaSpace.x2))
                Column(Modifier.height(PlasmaSize.TitleReserve)) {
                    if (shapes) {
                        SkeletonTextLine(PlasmaSize.EpisodeWidth * .85f, title)
                        SkeletonTextLine(PlasmaSize.EpisodeWidth * .55f, title)
                    }
                }
                if (shapes) SkeletonTextLine(PlasmaSize.EpisodeWidth * .45f, caption)
                else Text("\u00A0", style = caption, maxLines = 1, color = Color.Transparent)
            }
        }
    }
}

/** Tab labels still loading (genres, subgenres): [widths] at the height of a tab, [PlasmaSpace.x2] apart like the real tabs. */
@Composable
fun SkeletonTabs(modifier: Modifier = Modifier, widths: List<Dp> = PlasmaSize.SkeletonTabWidths) {
    val alpha = rememberSkeletonAlpha()
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        widths.forEach { Box(Modifier.size(it, PlasmaSize.Chip).skeletonShape(alpha, PlasmaShape.Md)) }
    }
}

/** Height of [SkeletonRow] with its padding: what a row takes while it waits for its cards. */
fun skeletonRowHeight(height: Dp = PlasmaSize.PosterHeight): Dp = height + PlasmaSpace.x3 * 2

/** The height a row that turned out empty keeps while it is still on screen: the same as its skeleton had, so nothing moves. */
val HeldRowHeight: Dp = skeletonRowHeight()

/** Grid placeholders: [rows] × [columns] tiles. */
@Composable
fun SkeletonGrid(columns: Int, width: Dp, height: Dp, modifier: Modifier = Modifier, rows: Int = 2) {
    val alpha = rememberSkeletonAlpha()
    Column(modifier.padding(vertical = PlasmaSpace.x3), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x6)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x5)) { repeat(columns) { Box(Modifier.size(width, height).skeletonShape(alpha, PlasmaShape.Md)) } }
        }
    }
}

/** Text lines of a page that is still loading: title, meta, paragraph. */
@Composable
fun SkeletonLines(modifier: Modifier = Modifier, widths: List<Dp> = listOf(PlasmaSize.HeroTextWidth * .7f, PlasmaSize.HeroTextWidth * .45f,
    PlasmaSize.HeroTextWidth, PlasmaSize.HeroTextWidth * .9f)) {
    val alpha = rememberSkeletonAlpha()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        widths.forEachIndexed { i, w -> Box(Modifier.size(w, if (i == 0) PlasmaSpace.x10 else PlasmaSpace.x4).skeletonShape(alpha, PlasmaShape.Md)) }
    }
}

/** Full-width list placeholders (release rows, file rows). */
@Composable
fun SkeletonList(rows: Int, rowHeight: Dp, modifier: Modifier = Modifier, spacing: Dp = PlasmaSpace.x3) {
    val alpha = rememberSkeletonAlpha()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        repeat(rows) { Box(Modifier.fillMaxWidth().height(rowHeight).skeletonShape(alpha, PlasmaShape.Lg)) }
    }
}

/** The former «Меньше анимаций» level of the pulse, now the only one. */
private const val SKELETON_ALPHA = .8f

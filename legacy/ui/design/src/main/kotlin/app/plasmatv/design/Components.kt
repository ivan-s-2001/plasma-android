package app.plasmatv.design

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*


@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
           contentPadding: PaddingValues = PaddingValues(horizontal = PlasmaSpace.x5), content: @Composable RowScope.() -> Unit) {
    androidx.tv.material3.Button(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = PlasmaSize.Button).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = contentPadding, scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Plasma, contentColor = PlasmaColors.Bg,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus), content = content)
}

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                   contentPadding: PaddingValues = PaddingValues(horizontal = PlasmaSpace.x5),
                   height: Dp = Dp.Unspecified, content: @Composable RowScope.() -> Unit) {
    val sizeModifier = if (height != Dp.Unspecified) Modifier.height(height) else Modifier.heightIn(min = PlasmaSize.Button)
    androidx.tv.material3.Button(onClick = onClick, enabled = enabled,
        modifier = modifier.then(sizeModifier).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = contentPadding, scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface3, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus), content = content)
}

@Composable
fun FilterChip(label: String, selected: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    androidx.tv.material3.Button(onClick = onClick,
        modifier = modifier.height(PlasmaSize.Chip).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x4), scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = if (selected) PlasmaColors.PlasmaContainer else PlasmaColors.Surface3,
            contentColor = if (selected) PlasmaColors.PlasmaText else PlasmaColors.TextSecondary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.Bg)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Chip that opens a choice (7.4): leading icon, «Параметр: значение» and `expand_more`. [active]: a
 * non-default value — `plasmaContainer` with `plasmaText`.
 */
@Composable
fun OptionChip(label: String, icon: PlasmaIcon, active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, expand: Boolean = true,
               maxWidth: Dp = Dp.Unspecified) {
    androidx.tv.material3.Button(onClick = onClick,
        modifier = modifier.then(if (maxWidth == Dp.Unspecified) Modifier else Modifier.widthIn(max = maxWidth))
            .height(PlasmaSize.Chip).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = PaddingValues(start = PlasmaSpace.x3, end = if (expand) PlasmaSpace.x3 else PlasmaSpace.x4),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = if (active) PlasmaColors.PlasmaContainer else PlasmaColors.Surface3,
            contentColor = if (active) PlasmaColors.PlasmaText else PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        PlasmaIconImage(icon, size = PlasmaSize.RailIcon)
        Spacer(Modifier.width(PlasmaSpace.x2))
        // A capped chip clips the label, not the arrow after it.
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        if (expand) {
            Spacer(Modifier.width(PlasmaSpace.x1))
            PlasmaIconImage(PlasmaIcon.ExpandMore, size = PlasmaSize.RailIcon)
        }
    }
}

@Composable
fun GenreTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    warning: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    androidx.tv.material3.Button(onClick = onClick, modifier = modifier
        .height(if (count == null) PlasmaSize.Chip else 32.dp)
        .onFocusChanged { focused = it.isFocused }
        .semantics { this.selected = selected; role = Role.Tab },
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent,
            contentColor = if (selected) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Row(Modifier.fillMaxHeight().drawWithContent {
            drawContent()
            if (selected) {
                val stroke = if (count == null) PlasmaSize.ContinueProgress.toPx() else 3.dp.toPx()
                val y = size.height - (if (count == null) PlasmaSpace.x1 else 2.dp).toPx() - stroke / 2
                drawLine(PlasmaColors.Plasma, Offset(stroke / 2, y), Offset(size.width - stroke / 2, y),
                    strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = if (count == null) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium)
            if (count != null) {
                val (background, foreground) = when {
                    focused -> Color(0xFFE4E2EC) to PlasmaColors.OnFocus
                    warning -> Color(0xFF4A3412) to PlasmaColors.Warning
                    selected -> PlasmaColors.Surface4 to PlasmaColors.TextPrimary
                    else -> PlasmaColors.Surface2 to PlasmaColors.TextSecondary
                }
                Box(Modifier.height(18.dp).widthIn(min = 20.dp)
                    .background(background, RoundedCornerShape(50)).padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center) {
                    Text(count.toString(), color = foreground,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                }
            }
        }
    }
}

@Composable
fun SegmentedTabs(labels: List<String>, selected: Int, onSelected: (Int) -> Unit, modifier: Modifier = Modifier,
                  containerColor: Color = PlasmaColors.Surface2, itemHeight: Dp = PlasmaSize.Chip,
                  itemMinWidth: Dp = Dp.Unspecified, inset: Dp = PlasmaSpace.Zero, selectedFocus: FocusRequester? = null,
                  downFocus: FocusRequester? = null, horizontalPadding: Dp = PlasmaSpace.x4) {
    Row(modifier.background(containerColor, RoundedCornerShape(50)).padding(inset)) {
        labels.forEachIndexed { index, label ->
            androidx.tv.material3.Button(onClick = { onSelected(index) },
                modifier = Modifier.height(itemHeight).widthIn(min = itemMinWidth)
                    .then(if (downFocus == null) Modifier else Modifier.focusProperties { down = downFocus })
                    .then(if (index == selected && selectedFocus != null) Modifier.focusRequester(selectedFocus) else Modifier)
                    .semantics { this.selected = index == selected },
                contentPadding = PaddingValues(horizontal = horizontalPadding), scale = ButtonDefaults.scale(focusedScale = 1f),
                colors = ButtonDefaults.colors(containerColor = if (index == selected) PlasmaColors.Surface4 else Color.Transparent,
                    contentColor = if (index == selected) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary,
                    focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.Bg)) {
                Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    modifier = if (itemMinWidth == Dp.Unspecified) Modifier
                        else Modifier.widthIn(min = itemMinWidth - horizontalPadding * 2))
            }
        }
    }
}

@Composable
fun ContentCard(onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(PlasmaShape.Md)
    // Long OK goes through longPressOk, not Card.onLongClick: the KeyUp of that press must not click
    // whatever receives focus next (KeySwallow).
    val long = onLongClick?.let { action -> Modifier.longPressOk { action(); true } } ?: Modifier
    Card(onClick = onClick, modifier = modifier.then(long).plasmaFocus(shape, 1f),
        shape = CardDefaults.shape(shape), border = CardDefaults.border(focusedBorder = Border.None),
        scale = CardDefaults.scale(focusedScale = 1f),
        colors = CardDefaults.colors(containerColor = PlasmaColors.Surface2, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Surface3, focusedContentColor = PlasmaColors.TextPrimary), content = content)
}

/** A square action. The optional focus label is drawn below the button; callers reserve its space. */
@Composable
fun IconButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    showFocusLabel: Boolean = false,
    successSelected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(label, modifier, showFocusLabel, successSelected, enabled, RoundedCornerShape(50), onClick) {
        Icon(icon, label, Modifier.size(PlasmaSize.Icon))
    }
}

@Composable
fun IconButton(
    label: String,
    icon: PlasmaIcon,
    modifier: Modifier = Modifier,
    showFocusLabel: Boolean = false,
    listening: Boolean = false,
    round: Boolean = false,
    onClick: () -> Unit,
) = IconButton(
    label, modifier.semantics { contentDescription = label }, showFocusLabel, false, true,
    if (round) RoundedCornerShape(50) else RoundedCornerShape(PlasmaShape.Md), onClick,
) {
    if (listening) VoiceLevelBars(LocalContentColor.current) else PlasmaIconImage(icon)
}

@Composable
private fun IconButton(
    label: String,
    modifier: Modifier,
    showFocusLabel: Boolean,
    successSelected: Boolean,
    enabled: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(PlasmaSize.Button)) {
        androidx.tv.material3.Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.size(PlasmaSize.Button).onFocusChanged { focused = it.isFocused }
                .plasmaFocus(shape, if (showFocusLabel) 1f else 1.04f),
            shape = ButtonDefaults.shape(shape),
            contentPadding = PaddingValues(),
            scale = ButtonDefaults.scale(focusedScale = 1f),
            colors = ButtonDefaults.colors(
                containerColor = if (successSelected) PlasmaColors.Success else PlasmaColors.Surface3,
                contentColor = if (successSelected) PlasmaColors.Bg else PlasmaColors.TextPrimary,
                focusedContainerColor = PlasmaColors.Focus,
                focusedContentColor = PlasmaColors.Bg,
            ),
        ) {
            Box(
                Modifier.size(PlasmaSpace.x6).background(
                    if (successSelected && focused) PlasmaColors.Success else Color.Transparent, shape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
        if (showFocusLabel && focused) Text(
            label,
            Modifier.align(Alignment.BottomCenter).offset(y = PlasmaSpace.x6)
                .wrapContentSize(Alignment.Center, unbounded = true).clearAndSetSemantics { },
            maxLines = 1,
            style = MaterialTheme.typography.labelMedium,
            color = PlasmaColors.TextSecondary,
        )
    }
}

/** Four rounded bars in the icon box (20 dp), heights cycling out of phase; drawn, not laid out. */
@Composable
private fun VoiceLevelBars(color: androidx.compose.ui.graphics.Color) {
    val reduced = LocalReducedMotion.current
    val phase = if (reduced) null else androidx.compose.animation.core.rememberInfiniteTransition(label = "voice").animateFloat(0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(VOICE_CYCLE_MS,
            easing = androidx.compose.animation.core.LinearEasing)), label = "voice-phase")
    androidx.compose.foundation.Canvas(Modifier.size(PlasmaSize.Icon)) {
        val bars = VOICE_BARS.size
        val gap = size.width / (bars * 3 - 1)
        val width = gap * 2
        val t = phase?.value ?: 0f
        for (i in 0 until bars) {
            val wave = if (phase == null) VOICE_BARS[i]
                else (kotlin.math.sin((t + i * .23f) * 2 * Math.PI).toFloat() + 1f) / 2f * .7f + .3f
            val h = size.height * wave
            drawRoundRect(color, topLeft = androidx.compose.ui.geometry.Offset(i * (width + gap), (size.height - h) / 2),
                size = androidx.compose.ui.geometry.Size(width, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(width / 2))
        }
    }
}

private const val VOICE_CYCLE_MS = 900
/** Still bar heights for «Меньше анимаций». */
private val VOICE_BARS = floatArrayOf(.45f, .9f, .65f, .35f)

/**
 * A label that changes between [reserve] texts keeps the width of the widest of them, so a button or a row
 * around it does not change size when the text does (loading captions, A59-P1 L10).
 */
@Composable
fun FixedWidthText(text: String, vararg reserve: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        reserve.forEach { Text(it, maxLines = 1, color = Color.Transparent, modifier = Modifier.clearAndSetSemantics { }) }
        Text(text, maxLines = 1)
    }
}

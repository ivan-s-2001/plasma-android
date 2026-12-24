package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** Preview with a stable text width and an action only when the full text is truncated. */
@Composable
fun DescriptionBlock(text: String, maxLines: Int, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(PlasmaShape.Md)
    val style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.None)
    val measurer = rememberTextMeasurer()
    val horizontalPaddingPx = with(LocalDensity.current) { PlasmaSpace.x3.roundToPx() }
    // Measure the full text at the same width as the preview. The cache ignores focus and color.
    BoxWithConstraints(modifier) {
        val width = if (constraints.hasBoundedWidth) (constraints.maxWidth - horizontalPaddingPx * 2).coerceAtLeast(0)
            else Constraints.Infinity
        val layout = measurer.measure(text, style, overflow = TextOverflow.Ellipsis, maxLines = maxLines,
            constraints = Constraints(maxWidth = width))
        val overflow = layout.hasVisualOverflow
        val preview = remember(text, layout) {
            if (!overflow) text else {
                val end = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
                val visible = text.take(end)
                val trimmed = if (end in 1 until text.length && !text[end - 1].isWhitespace() && !text[end].isWhitespace()) {
                    visible.take(visible.indexOfLast(Char::isWhitespace) + 1)
                } else visible
                trimmed.trimEnd().trimEnd('.', '…') + "…"
            }
        }
        val english = LocalUiLanguage.current.startsWith("en")
        var focused by remember { mutableStateOf(false) }
        Column(
            Modifier
                .plasmaFocus(shape, scale = 1f)
                .onFocusChanged { focused = it.isFocused }
                .background(if (focused) PlasmaColors.Surface3 else Color.Transparent, shape)
                .then(if (overflow) Modifier
                    .semantics { contentDescription = if (english) "Full description" else "Описание полностью" }
                    .clickable(role = Role.Button, onClick = onOpen) else Modifier)
                .padding(horizontal = PlasmaSpace.x3, vertical = PlasmaSpace.x2),
        ) {
            Text(
                preview, style = style,
                color = if (focused) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary,
                maxLines = maxLines, overflow = TextOverflow.Ellipsis,
            )
            if (overflow) Text(
                if (english) "More ›" else "Полностью ›",
                modifier = Modifier.padding(top = PlasmaSpace.x1),
                style = MaterialTheme.typography.labelMedium,
                color = PlasmaColors.TextTertiary,
            )
        }
    }
}

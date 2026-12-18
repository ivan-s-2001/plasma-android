package app.plasmatv.design

import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*

val LocalReducedMotion = compositionLocalOf { false }
private val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold),
)
/**
 * [titles]: syllable hyphenation and paragraph line breaking, for multi-line titles in narrow cards and display
 * titles, where a long Russian word would otherwise be cut without a hyphen. It is the most expensive text layout
 * mode, so the other styles break between words only (design system 4).
 */
private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal, titles: Boolean = false) = TextStyle(
    fontFamily = Inter, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight,
    hyphens = if (titles) Hyphens.Auto else Hyphens.None, lineBreak = if (titles) LineBreak.Paragraph else LineBreak.Simple,
)
private val typography = Typography(
    displayLarge = type(40, 46, FontWeight.Bold, titles = true), displayMedium = type(34, 40, FontWeight.Bold, titles = true),
    displaySmall = type(40, 46, FontWeight.Bold, titles = true),
    headlineLarge = type(24, 30, FontWeight.SemiBold), headlineMedium = type(24, 30, FontWeight.SemiBold),
    headlineSmall = type(24, 30, FontWeight.SemiBold),
    titleLarge = type(18, 24, FontWeight.SemiBold), titleMedium = type(15, 20, FontWeight.SemiBold, titles = true),
    titleSmall = type(15, 20, FontWeight.SemiBold, titles = true),
    bodyLarge = type(15, 22), bodyMedium = type(13, 18), bodySmall = type(12, 16, FontWeight.Medium),
    labelLarge = type(14, 18, FontWeight.SemiBold), labelMedium = type(14, 18, FontWeight.SemiBold),
    labelSmall = type(12, 16, FontWeight.Medium),
)

/**
 * Metrics of the player panel row (player-releases.html, REV-A59-P5 F7): title 12sp/15 semibold,
 * tag 9sp/12 semibold inside the 15 dp chip, caption 10sp/13 medium — the row content adds up to
 * the mockup 61 dp with the gaps and padding of the row.
 */
val PanelTitleText = type(12, 15, FontWeight.SemiBold)
val PanelTagText = type(9, 12, FontWeight.SemiBold)
val PanelCaptionText = type(10, 13, FontWeight.Medium)
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlasmaTheme(reducedMotion: Boolean = false, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val margin = with(density) { PlasmaSpace.x3.toPx() }
    val visibleFocus = remember(margin) { object : BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
            size > containerSize -> offset
            offset < margin -> offset - margin
            offset + size > containerSize - margin -> offset + size - containerSize + margin
            else -> 0f
        }
    } }
    val c = PlasmaColors
    val colors = darkColorScheme(primary = c.Plasma, onPrimary = c.Bg, background = c.Bg,
        onBackground = c.TextPrimary, surface = c.Surface1, onSurface = c.TextPrimary,
        surfaceVariant = c.Surface3, onSurfaceVariant = c.TextSecondary, border = c.StrokeStrong,
        error = c.Danger)
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(LocalContentColor provides c.TextPrimary, LocalReducedMotion provides reducedMotion, LocalBringIntoViewSpec provides visibleFocus, content = content)
    }
}

/**
 * Card titles hyphenate long words only: «Голодные иг-ры» in a narrow card reads worse than moving
 * «игры» whole (Google TV, 4K HDR check). A word joiner (U+2060, zero width) inside words of at most
 * [SHORT_WORD] letters makes the hyphenator skip them; line breaking between words is unchanged.
 */
fun keepShortWordsWhole(title: String): String = SHORT_WORD_REGEX.replace(title) { m ->
    m.value.substring(0, 1) + '⁠' + m.value.substring(1)
}
private const val SHORT_WORD = 6
private val SHORT_WORD_REGEX = Regex("(?<![\\p{L}\\u2060])\\p{L}{2,$SHORT_WORD}(?![\\p{L}\\u2060])")

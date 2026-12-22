package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.util.Locale

/** Rating sources of 7.5 with their brand colours — the only colours outside the palette, used in this badge only. */
enum class RatingSource(val label: String, internal val brand: Color, internal val onBrand: Color) {
    IMDB("IMDb", Color(0xFFF5C518), Color(0xFF000000)),
    TMDB("TMDB", Color(0xFF01B4E4), Color(0xFF04121A)),
    KINOPOISK("КП", Color(0xFFFF6600), Color(0xFF111111)),
}

/** «8.2»: one decimal, a dot as on the sources' own sites. */
fun ratingValue(value: Double): String = String.format(Locale.US, "%.1f", value)

/**
 * `RatingBadge` (7.5): 20 dp, radius 5 dp, two parts — the source on its brand colour (`labelS`,
 * the heaviest bundled weight) and the value (`titleS` 700) on white 12 %, which sits on artwork.
 */
@Composable
fun RatingBadge(source: RatingSource, value: Double, modifier: Modifier = Modifier) {
    Row(modifier.height(PlasmaSize.RatingBadge).clip(RoundedCornerShape(PlasmaShape.Badge))
        .clearAndSetSemantics { contentDescription = "${if (source == RatingSource.KINOPOISK) "Кинопоиск" else source.label} ${ratingValue(value)}" },
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.fillMaxHeight().background(source.brand).padding(horizontal = PlasmaSpace.x1 + PlasmaSpace.x1 / 2),
            contentAlignment = Alignment.Center) {
            Text(source.label, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = source.onBrand, maxLines = 1)
        }
        Box(Modifier.fillMaxHeight().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge))
            .padding(horizontal = PlasmaSpace.x1 + PlasmaSpace.x1 / 2), contentAlignment = Alignment.Center) {
            Text(ratingValue(value), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = PlasmaColors.TextPrimary, maxLines = 1)
        }
    }
}

/**
 * IMDb, then TMDB, 6 dp apart. A missing value is not drawn and keeps no place; nothing at all → nothing.
 * Stands in one line after the `MetaLine`.
 */
@Composable
fun RatingBadges(imdb: Double?, tmdb: Double?, modifier: Modifier = Modifier, kinopoisk: Double? = null) {
    if (imdb == null && tmdb == null && kinopoisk == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 + PlasmaSpace.x1 / 2), verticalAlignment = Alignment.CenterVertically) {
        imdb?.let { RatingBadge(RatingSource.IMDB, it) }
        tmdb?.let { RatingBadge(RatingSource.TMDB, it) }
        kinopoisk?.let { RatingBadge(RatingSource.KINOPOISK, it) }
    }
}

/** `MetaLine` with the badges after it in one line (7.5, home hero / title card / open poster). */
@Composable
fun MetaWithRatings(meta: String, imdb: Double?, tmdb: Double?, modifier: Modifier = Modifier,
                    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium, kinopoisk: Double? = null) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = Alignment.CenterVertically) {
        Text(meta, style = style, color = PlasmaColors.TextSecondary, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        RatingBadges(imdb, tmdb, kinopoisk = kinopoisk)
    }
}

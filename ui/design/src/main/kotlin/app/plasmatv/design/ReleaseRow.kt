package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*

enum class ReleaseTagKind { Plain, Quality, Special, Audio, Subtitles, Muted }

data class ReleaseChip(val label: String, val kind: ReleaseTagKind = ReleaseTagKind.Plain)

@Composable
fun ReleaseRow(title: String, tracker: String, chips: List<ReleaseChip>, size: String,
               seeders: Int?, peers: Int?, onClick: () -> Unit, modifier: Modifier = Modifier,
               noSeeders: String = "") {
    val shape = RoundedCornerShape(PlasmaShape.Lg)
    // No seeders: weaker title colour instead of a container alpha, which would put each row into its own layer (6.1, rule 5).
    val dead = seeders == 0
    Card(onClick = onClick, modifier = modifier.fillMaxWidth().plasmaFocus(shape, 1f),
        border = CardDefaults.border(focusedBorder = Border.None),
        shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f),
        colors = CardDefaults.colors(containerColor = PlasmaColors.Surface1, contentColor = PlasmaColors.TextPrimary, focusedContainerColor = PlasmaColors.Surface3, focusedContentColor = PlasmaColors.TextPrimary)) {
        Row(Modifier.padding(PlasmaSpace.x4), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x5)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (dead) PlasmaColors.TextSecondary else PlasmaColors.TextPrimary)
                Text(tracker, color = PlasmaColors.PlasmaText, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    chips.forEach { chip ->
                        ReleaseTag(chip.label, chip.kind)
                    }
                }
            }
            Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                Text(size, style = MaterialTheme.typography.titleLarge)
                Text(if (seeders == 0) noSeeders else "↑ ${seeders ?: "?"}", color = if (seeders == 0) PlasmaColors.Warning else PlasmaColors.Success,
                    style = MaterialTheme.typography.bodySmall)
                Text("↓ ${peers ?: "?"}", color = PlasmaColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun ReleaseTag(label: String, kind: ReleaseTagKind = ReleaseTagKind.Plain) {
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    val textColor = when (kind) {
        ReleaseTagKind.Quality -> PlasmaColors.Bg
        ReleaseTagKind.Special -> PlasmaColors.PlasmaText
        ReleaseTagKind.Muted -> PlasmaColors.TextTertiary
        ReleaseTagKind.Plain, ReleaseTagKind.Audio, ReleaseTagKind.Subtitles -> PlasmaColors.TextSecondary
    }
    val bgColor = when (kind) {
        ReleaseTagKind.Quality -> PlasmaColors.TextPrimary
        ReleaseTagKind.Special -> PlasmaColors.PlasmaContainer
        ReleaseTagKind.Muted -> PlasmaColors.Surface2
        ReleaseTagKind.Plain, ReleaseTagKind.Audio, ReleaseTagKind.Subtitles -> PlasmaColors.Surface3
    }
    val icon = when (kind) {
        ReleaseTagKind.Audio -> PlasmaIcon.Audio
        ReleaseTagKind.Subtitles -> PlasmaIcon.Subtitles
        else -> null
    }
    Row(
        modifier = Modifier.background(bgColor, shape).padding(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x1),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1),
    ) {
        if (icon != null) PlasmaIconImage(icon, size = PlasmaSize.StatIcon, tint = textColor)
        Text(label, style = MaterialTheme.typography.bodySmall, color = textColor)
    }
}

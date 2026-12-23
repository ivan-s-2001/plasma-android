package app.plasmatv.tv.ui.details

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.design.DescriptionBlock
import app.plasmatv.design.OptionSheet
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.LocalUiLanguage
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.components.formatRuntime

@Composable
internal fun DetailsDescription(
    details: MediaDetails,
    maxLines: Int,
    focus: FocusRequester,
    up: FocusRequester,
    modifier: Modifier = Modifier,
    down: FocusRequester = FocusRequester.Default,
) {
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    var open by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    val item = details.summary
    val overview = item.overview?.takeIf(String::isNotBlank) ?: text(R.string.home_no_overview)
    DescriptionBlock(
        overview, maxLines, onOpen = { open = true },
        modifier = modifier.focusRequester(focus).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionUp -> up.requestFocus()
                Key.DirectionDown -> down != FocusRequester.Default && down.requestFocus()
                else -> false
            }
        },
    )
    LaunchedEffect(open) {
        if (!open && restoreFocus) {
            restoreFocus = false
            withFrameNanos { }
            focus.requestFocus()
        }
    }
    if (open) {
        val subtitle = listOfNotNull(
            item.originalTitle?.takeIf(String::isNotBlank),
            item.year?.toString(),
            details.runtimeMinutes?.let { formatRuntime(it, language) },
            details.ageRating?.takeIf(String::isNotBlank),
        ).joinToString(" · ").ifEmpty { null }
        val facts = remember(details, text) {
            listOf(
                text(R.string.details_fact_director) to details.people.filter { crewRole(it.role) == CrewRole.DIRECTOR }.map { it.name },
                text(R.string.details_fact_writer) to details.people.filter { crewRole(it.role) == CrewRole.WRITER }.map { it.name },
                text(R.string.details_fact_country) to details.countries,
                text(R.string.details_fact_studio) to details.studios,
                text(R.string.details_fact_premiere) to listOfNotNull(details.releaseDate?.let { premiereDate(it, language) }),
                text(R.string.details_fact_genres) to item.genres,
            ).mapNotNull { (label, values) ->
                values.filter(String::isNotBlank).distinct().joinToString(", ")
                    .takeIf(String::isNotEmpty)?.let { label to it }
            }
        }
        OptionSheet(
            item.title,
            onDismiss = { restoreFocus = true; open = false },
            subtitle = subtitle,
            width = PlasmaSize.DescriptionSheet,
            scrollWithArrows = true,
            slideIn = true,
        ) {
            Text(overview, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextPrimary)
            facts.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                    row.forEach { (label, value) ->
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary)
                            Text(value, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextPrimary)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

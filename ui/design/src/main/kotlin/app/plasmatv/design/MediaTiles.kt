package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusable
import androidx.compose.runtime.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*

/**
 * Person of the cast/crew. Focusable even without an action (filmography comes after R1): the row
 * has to be reachable, or the page could never scroll to it.
 */
@Composable
fun PersonCard(name: String, role: String, photo: @Composable (Modifier) -> Unit) {
    Column(Modifier.width(PlasmaSize.PersonWidth), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(PlasmaSize.PersonPhoto).plasmaFocus(CircleShape, PlasmaFocusMetrics.PosterScale).focusable()
            .clip(CircleShape).background(PlasmaColors.Surface2), contentAlignment = Alignment.Center) {
            Text(name.split(" ").mapNotNull { it.firstOrNull() }.take(2).joinToString(""), style = MaterialTheme.typography.titleLarge)
            photo(Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(PlasmaSpace.x3))
        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(PlasmaSize.TitleReserve))
        Text(role, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun EpisodeCard(title: String, metadata: String, onClick: () -> Unit, modifier: Modifier = Modifier, watch: WatchState = WatchState.None, number: Int? = null,
                artwork: @Composable (Modifier) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Column(modifier.width(PlasmaSize.EpisodeWidth).bringIntoViewRequester(bring)) {
        ContentCard(onClick, Modifier.fillMaxWidth().height(PlasmaSize.EpisodeHeight).onFocusChanged { focused = it.isFocused; if (it.isFocused) scope.launch { bring.bringIntoView() } }) {
            Box(Modifier.fillMaxSize().background(PlasmaColors.Surface2)) {
                artwork(Modifier.fillMaxSize())
                number?.let { EpisodeNumberBadge(it, Modifier.align(Alignment.TopStart)) }
                WatchBadge(watch, Modifier.align(Alignment.TopEnd), inset = PlasmaSpace.EpisodeBadgeInset)
                if (watch is WatchState.InProgress) WatchProgressBar(watch.fraction, Modifier.align(Alignment.BottomStart))
            }
        }
        Spacer(Modifier.height(PlasmaSpace.x2))
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(PlasmaSize.TitleReserve))
        // In focus a started episode tells where it stopped instead of «длительность · дата» (8.2).
        if (focused && watch is WatchState.InProgress) WatchStatusLine(watch.copy(episode = null))
        else Text(metadata, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
    }
}

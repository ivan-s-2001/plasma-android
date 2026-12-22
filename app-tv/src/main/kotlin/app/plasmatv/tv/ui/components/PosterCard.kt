package app.plasmatv.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import app.plasmatv.core.catalog.BackgroundCatalogLoad
import app.plasmatv.core.catalog.ReleaseWhenUnused
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import app.plasmatv.design.*
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.EpisodeRef


/** Watch statuses by [app.plasmatv.core.model.media.MediaId.key] / episode key, provided once by the shell. */
val LocalWatchStates = compositionLocalOf<Map<String, WatchState>> { emptyMap() }

val LocalPosterWatchStatus = compositionLocalOf { true }

internal fun posterWatchState(enabled: Boolean, watch: WatchState): WatchState = if (enabled) watch else WatchState.None

/**
 * Title card of rows and grids. Long OK opens the shared title menu (8.15) for [menu] — every screen
 * that shows titles with this card gets it; null only where a menu makes no sense.
 */
@Composable
fun PosterCard(item: MediaSummary, onClick: () -> Unit, modifier: Modifier = Modifier, progress: Float? = null,
               expandOnFocus: Boolean = true, search: Boolean = false, continueLabel: String? = null, badge: String? = null,
               menu: TitleList? = TitleList.DEFAULT,
               wide: Boolean = false, pill: String? = null, captionColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
               captionBelow: Boolean = false, hasUpNext: Boolean = false, markedEpisode: EpisodeRef? = null) {
    val watch = LocalWatchStates.current[item.id.key] ?: WatchState.None
    val menuWatch = if (hasUpNext) {
        markedEpisode?.let { LocalWatchStates.current[app.plasmatv.tv.data.history.episodeKey(it)] as? WatchState.Watched }
            ?: WatchState.None
    } else watch
    val focused = remember(item.id) { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as? app.plasmatv.tv.PlasmaApp
    if (focused.value && app?.container?.constrainedPlaybackDevice == false) {
        LaunchedEffect(app, item.id) {
            if (app == null) return@LaunchedEffect
            delay(350)
            try {
                // Foreground observers promote this same cache entry. Scrolling cancels unused work.
                withContext(BackgroundCatalogLoad + ReleaseWhenUnused) {
                    app.container.catalog().details(item.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An optional preview must not replace the real details screen's error handling.
            }
        }
    }
    val observed = modifier.onFocusChanged { focused.value = it.hasFocus }
    MediaArtworkCard(item.title, item.artwork.posterUrl, item.artwork.backdropUrl, item.year, item.ratingText(),
        onClick, if (menu != null) observed.titleMenu(item, menu, episode = markedEpisode, watch = menuWatch, hasUpNext = hasUpNext) else observed, progress, expandOnFocus,
        gridWidth = if (search) PlasmaSize.SearchPosterWidth else PlasmaSize.GridWidth,
        gridHeight = if (search) PlasmaSize.SearchPosterHeight else PlasmaSize.GridHeight, caption = continueLabel, badge = badge, wide = wide, pill = pill, captionColor = captionColor,
        captionBelow = captionBelow,
        watch = posterWatchState(LocalPosterWatchStatus.current, if (hasUpNext) WatchState.None else watch),
        // The open card shows the badges; IMDb only if already loaded (the hero above asks for the same title).
        ratings = { RatingBadges(item.ratingFrom("IMDb")?.value ?: LocalTitleRatings.current?.imdb?.value?.get(item.id.key), item.tmdbRating(), kinopoisk = item.ratingFrom("Кинопоиск")?.value) })
}

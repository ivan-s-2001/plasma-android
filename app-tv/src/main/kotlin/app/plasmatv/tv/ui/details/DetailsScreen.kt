package app.plasmatv.tv.ui.details

import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.Button
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import app.plasmatv.design.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.episodeKey
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.tv.material3.*
import app.plasmatv.core.model.media.*
import app.plasmatv.tv.ui.*
import app.plasmatv.tv.ui.components.*
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText

@Composable
fun DetailsScreen(vm: DetailsViewModel, onBack: () -> Unit, onSources: () -> Unit, onSettings: () -> Unit, onContinue: () -> Unit = {}, onRelated: (MediaId) -> Unit = {}, isFavorite: Boolean = false, onFavorite: (MediaSummary) -> Unit = {}, onEpisode: (EpisodeRef) -> Unit = {},
                  onWatch: (EpisodeRef?, fromStart: Boolean, auto: Boolean) -> Unit = { _, _, _ -> }) {
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    val words = WatchWords.of(language)
    val content by vm.contentState.collectAsState()
    val state = content.details
    val autoPick by vm.autoPickEnabled.collectAsState()
    val historyReady by vm.historyReady.collectAsState()
    val markEpisode by vm.markEpisode.collectAsState()
    val undoMark by vm.undoMark.collectAsState()
    val markError by vm.markError.collectAsState()
    val episodes = content.episodes
    val last by vm.lastViewing.collectAsState()
    val watchStates = app.plasmatv.tv.ui.components.LocalWatchStates.current
    // «Продолжить» реактивен: обмен, пришедший на открытой карточке, обновляет его сам (щель 4 исследования).
    when (val result = detailsShown(state, historyReady)) {
        LoadState.Loading -> Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x16),
            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x6)) {
            SkeletonLines()
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                SkeletonBox(PlasmaSize.SettingsMenu * .6f, PlasmaSize.Button); SkeletonBox(PlasmaSize.Button, PlasmaSize.Button); SkeletonBox(PlasmaSize.Button, PlasmaSize.Button)
            }
        }
        is LoadState.Failed -> ErrorView(result.message, vm::reload, onSettings, secondaryLabel = text(R.string.details_back), onSecondary = onBack)
        is LoadState.Content -> {
            val d = result.value
            val item = d.summary
            var seasonNumber by remember { mutableStateOf(content.selectedSeason
                ?: d.seasons.firstOrNull { it.number == last?.episode?.season }?.number
                ?: d.seasons.firstOrNull { it.number > 0 }?.number ?: d.seasons.firstOrNull()?.number) }
            LaunchedEffect(content.selectedSeason, d.seasons) {
                val resolved = content.selectedSeason
                if (resolved != null && d.seasons.any { it.number == resolved }) {
                    seasonNumber = resolved
                } else if (seasonNumber != null && d.seasons.none { it.number == seasonNumber }) {
                    seasonNumber = d.seasons.minByOrNull { kotlin.math.abs(it.number - (seasonNumber ?: 0)) }?.number
                }
            }
            LaunchedEffect(seasonNumber) { seasonNumber?.let(vm::loadSeason) }
            val series = d.id.type == MediaType.SERIES
            val resume = last?.takeIf {
                it.positionMs >= ProgressPolicy.MIN_RESUME_MS &&
                    !ProgressPolicy.isFinished(it.positionMs, it.durationMs)
            }
            val targetEpisode = remember(d, markEpisode, resume?.episode, watchStates) {
                detailsEpisode(d.id, d.seasons, markEpisode ?: resume?.episode) { ref ->
                    watchStates[episodeKey(ref)] is WatchState.Watched
                }
            }
            val targetKey = if (series) targetEpisode?.let(::episodeKey) else d.id.key
            val watched = watchStates[targetKey] as? WatchState.Watched
            val undo = undoMark
            val detailsScroll = rememberScrollState()
            val page = rememberFocusPageState(detailsScroll)
            val first = remember { FocusRequester() }
            val seasonFocus = remember { FocusRequester() }
            val episodeFocus = remember { FocusRequester() }
            val sourcesFocus = remember { FocusRequester() }
            val favoriteFocus = remember { FocusRequester() }
            val markFocus = remember { FocusRequester() }
            val descriptionFocus = remember { FocusRequester() }
            val peopleFocus = remember { FocusRequester() }
            val collectionFocus = remember { FocusRequester() }
            val relatedFocus = remember { FocusRequester() }
            val firstBlock = when {
                d.seasons.isNotEmpty() -> seasonFocus
                d.people.isNotEmpty() -> peopleFocus
                d.collection?.parts?.isNotEmpty() == true -> collectionFocus
                d.recommendations.isNotEmpty() -> relatedFocus
                else -> FocusRequester.Default
            }
            // Back from releases lands where the user left (Google TV, 4K HDR check), even when a new «Продолжить»
            // took the first place: 0 first button, 1 «Другие раздачи», 2 episode row.
            var leftFrom by rememberSaveable { mutableStateOf(0) }
            val openSources = { leftFrom = 1; onSources() }
            LaunchedEffect(d.id) {
                withFrameNanos { }
                val target = when (leftFrom) { 1 -> sourcesFocus; 2 -> episodeFocus; else -> first }
                if (runCatching { target.requestFocus() }.isFailure) runCatching { first.requestFocus() }
            }
            Box(Modifier.fillMaxSize()) {
                app.plasmatv.tv.ui.components.ReportScreensaverArt(item.artwork.backdropUrl)
                Backdrop(item.artwork.backdropUrl, Modifier.offset { androidx.compose.ui.unit.IntOffset(0, -detailsScroll.value) }.fillMaxWidth().height(PlasmaSize.ArtworkHeight))
                FocusPage(page) {
                Column(Modifier.fillMaxSize().verticalScroll(detailsScroll).padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.x16, bottom = PlasmaSpace.SafeTop), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                  // Section 0 shows the page from the top (hero) whenever focus returns to it.
                  Column(Modifier.focusSection(page, 0), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                    // 8.2: the localized TMDB title logo stands for the text when there is one.
                    if (d.titleLogoUrl != null) {
                        AsyncImage(d.titleLogoUrl, null, Modifier.height(PlasmaSize.TitleLogo).widthIn(max = PlasmaSize.DetailTitleWidth),
                            contentScale = ContentScale.Fit)
                    } else {
                        Text(item.title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.widthIn(max = PlasmaSize.DetailTitleWidth))
                    }
                    item.originalTitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextTertiary) }
                    MetaWithRatings(item.metaLine(d.runtimeMinutes, text(R.string.home_type_movie), text(R.string.home_type_series), language), item.ratingFrom("IMDb")?.value ?: app.plasmatv.tv.ui.components.imdbRating(item.id, d.imdbId),
                        item.tmdbRating(), style = MaterialTheme.typography.bodyLarge, kinopoisk = item.ratingFrom("Кинопоиск")?.value)
                    Row(
                        Modifier.widthIn(max = PlasmaSize.HeroTextWidth).onPreviewKeyEvent { event ->
                            event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown &&
                                (descriptionFocus.requestFocus() ||
                                    (firstBlock != FocusRequester.Default && firstBlock.requestFocus()))
                        }.focusRow(restoreOnEnter = false).padding(bottom = PlasmaSpace.x5),
                        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
                    ) {
                        val canResume = resume != null && watched == null &&
                            (markEpisode == null || markEpisode == resume.episode)
                        val label = when {
                            watched != null -> text(R.string.details_watch_again)
                            canResume -> text(R.string.details_continue, resume.episode?.let { EpisodeNumber(it.season, it.episode).short(words) }
                                ?: positionClock(resume.positionMs))
                            else -> text(R.string.details_watch)
                        }
                        Button(
                            onClick = {
                                leftFrom = 0
                                if (canResume) onContinue() else onWatch(targetEpisode, watched != null, autoPick)
                            },
                            modifier = Modifier.focusRequester(first),
                        ) {
                            Icon(Icons.Filled.PlayArrow, null, Modifier.size(PlasmaSize.Icon))
                            Spacer(Modifier.width(PlasmaSpace.x2))
                            Text(label)
                        }
                        OutlinedButton(onClick = openSources, modifier = Modifier.focusRequester(sourcesFocus)) {
                            PlasmaIconImage(PlasmaIcon.Search)
                            Spacer(Modifier.width(PlasmaSpace.x2))
                            Text(text(R.string.details_other_releases))
                        }
                        app.plasmatv.design.IconButton(
                            text(if (isFavorite) R.string.details_in_favorites else R.string.details_add_favorite),
                            if (isFavorite) PlasmaIcon.BookmarkActive else PlasmaIcon.Bookmark,
                            modifier = Modifier.focusRequester(favoriteFocus),
                            showFocusLabel = true,
                            round = true,
                        ) { onFavorite(item) }
                        app.plasmatv.design.IconButton(
                            text(if (watched == null) R.string.details_mark_watched else R.string.details_mark_unwatched),
                            Icons.Filled.Check,
                            modifier = Modifier.focusRequester(markFocus).longPressOk {
                                if (undo == null) false else {
                                    vm.undoWatched(undo)
                                    true
                                }
                            },
                            showFocusLabel = true,
                            successSelected = watched != null,
                            enabled = historyReady && targetKey != null,
                        ) { vm.setWatched(targetEpisode, watched == null) }
                    }
                    if (watched != null) {
                        WatchStatusLine(watched)
                    } else if (resume != null && (markEpisode == null || markEpisode == resume.episode)) {
                        val remaining = remainingDuration(resume.positionMs, resume.durationMs, words)?.let { text(R.string.details_remaining, it) }
                        remaining?.let {
                            ResumeRemaining(WatchState.InProgress(resume.positionMs, resume.durationMs).fraction, it)
                        }
                    }
                    d.tagline?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                    DetailsDescription(
                        d, maxLines = if (series) 3 else 4, focus = descriptionFocus,
                        up = if (historyReady && targetKey != null) markFocus else favoriteFocus,
                        down = firstBlock,
                        modifier = Modifier.offset(x = -PlasmaSpace.x3).widthIn(max = PlasmaSize.HeroTextWidth + PlasmaSpace.x6),
                    )
                    if (d.countries.isNotEmpty()) Text(d.countries.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                    if (d.seasons.isNotEmpty()) Column(Modifier.focusSection(page, 1), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                        // One row: the heading and the season tabs (details-series.html).
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text(R.string.details_episodes), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = PlasmaSpace.x3))
                            FocusRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), contentPadding = PaddingValues(PlasmaSpace.x3), fallback = seasonFocus) {
                                items(d.seasons, key = { it.number }) { season ->
                                    GenreTab("${season.name} · ${text.count(R.plurals.details_season_episodes, season.episodeCount)}", seasonNumber == season.number,
                                        onClick = { seasonNumber = season.number },
                                        modifier = Modifier.then(if (seasonNumber == season.number) Modifier.focusRequester(seasonFocus) else Modifier))
                                }
                            }
                        }
                        // Only this tab's own answer is drawn: while it loads (and in the frame before the request starts)
                        // a skeleton of the same height stands in, never the row of the previous season.
                        when (val eps = episodes.stateFor(seasonNumber)) {
                            LoadState.Loading -> SkeletonEpisodeRow()
                            is LoadState.Failed -> Box(contentAlignment = Alignment.CenterStart) {
                                SkeletonEpisodeRow(count = 1, shapes = false)
                                Column(Modifier.padding(horizontal = PlasmaSpace.x3), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                                    Text(eps.message.localized(language).text)
                                    OutlinedButton(onClick = { seasonNumber?.let(vm::retrySeason) }) { Text(text(R.string.state_retry)) }
                                }
                            }
                            is LoadState.Content -> if (seasonRow(eps) == SeasonRow.Empty) Box(contentAlignment = Alignment.CenterStart) {
                                // A season TMDB lists without episodes: the row keeps its height.
                                SkeletonEpisodeRow(count = 1, shapes = false)
                                Text(text(R.string.details_season_empty), color = PlasmaColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = PlasmaSpace.x3))
                            } else FocusRow(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4), contentPadding = PaddingValues(PlasmaSpace.x3), fallback = episodeFocus) {
                                items(eps.value, key = { it.ref.episode }) { episode ->
                                    EpisodeCard(episodeCardTitle(episode.ref.episode, episode.name),
                                        episodeCaption(episode.runtimeMinutes, episode.airDate), number = episode.ref.episode,
                                        onClick = { leftFrom = 2; onEpisode(episode.ref) },
                                        watch = watchStates[app.plasmatv.tv.data.history.episodeKey(episode.ref)] ?: WatchState.None,
                                        modifier = Modifier.then(
                                            if (episode == (eps.value.firstOrNull { it.ref == last?.episode } ?: eps.value.firstOrNull())) Modifier.focusRequester(episodeFocus) else Modifier)) { imageModifier ->
                                        // Without a still the series artwork stands in, dimmed (8.2), like the file row (8.9).
                                        val frame = episodeFrame(episode.stillUrl, item.artwork.backdropUrl)
                                        AsyncImage(frame.url, null, imageModifier, contentScale = ContentScale.Crop,
                                            alpha = if (frame.dimmed) EPISODE_ARTWORK_DIM else 1f)
                                    }
                                }
                            }
                        }
                        Text(text(R.string.details_pick_after), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                    }
                    if (d.people.isNotEmpty()) Column(Modifier.focusSection(page, 2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                        Text(text(R.string.details_cast), style = MaterialTheme.typography.titleLarge)
                        FocusRow(modifier = Modifier.focusRequester(peopleFocus), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                            items(d.people) { person ->
                                PersonCard(person.name, personRole(person.role, text).orEmpty()) { imageModifier ->
                                    AsyncImage(person.photoUrl, null, imageModifier, contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                    d.collection?.let { collection ->
                        Column(Modifier.focusSection(page, 3).fillMaxWidth().background(PlasmaColors.Surface1, androidx.compose.foundation.shape.RoundedCornerShape(PlasmaShape.Lg)).padding(PlasmaSpace.x6),
                            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                            Text(text(R.string.details_collection), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                            Text(collection.name, style = MaterialTheme.typography.titleLarge)
                            val years = collection.parts.mapNotNull { it.year }
                            if (collection.parts.isNotEmpty()) Text(listOfNotNull(text.count(R.plurals.details_films, collection.parts.size),
                                years.takeIf { it.isNotEmpty() }?.let { if (it.min() == it.max()) "${it.min()}" else "${it.min()}–${it.max()}" }).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                            if (collection.parts.isNotEmpty()) FocusRow(modifier = Modifier.focusRequester(collectionFocus), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), contentPadding = PaddingValues(PlasmaSpace.x3)) {
                                items(collection.parts, key = { it.id.key }) { movie ->
                                    PosterCard(movie, onClick = { if (movie.id != d.id) onRelated(movie.id) }, expandOnFocus = false,
                                        badge = if (movie.id == d.id) text(R.string.details_you_are_here) else null)
                                }
                            }
                        }
                    }
                    if (d.recommendations.isNotEmpty()) Column(Modifier.focusSection(page, 4), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                        Text(text(R.string.details_related), style = MaterialTheme.typography.titleLarge)
                        FocusRow(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), contentPadding = PaddingValues(PlasmaSpace.x3)) {
                            items(d.recommendations, key = { it.id.key }) { movie -> PosterCard(movie, onClick = { onRelated(movie.id) }) }
                        }
                    }
                    Spacer(Modifier.height(PlasmaSpace.x8))
                }
                }
                if (markError) {
                    Toast(text(R.string.details_mark_failed), onTimeout = vm::dismissMarkError)
                } else if (undo != null) key(undo) {
                    DisposableEffect(undo) { onDispose { vm.dismissUndo(undo) } }
                    Toast(
                        text(R.string.details_marked_watched),
                        onTimeout = { vm.dismissUndo(undo) },
                        action = ToastAction(text(R.string.details_undo)) { vm.undoWatched(undo) },
                    )
                }
            }
        }
    }
}

/** Dim of the stand-in artwork of an episode card without a still (8.2); the file row of 8.9 dims it the same. */
private const val EPISODE_ARTWORK_DIM = 0.4f

/** A crew role as the catalog names it, in the language of the profile; a character name stays as it is. */
internal fun personRole(role: String?, text: ProfileText): String? = when (crewRole(role)) {
    CrewRole.DIRECTOR -> text(R.string.details_fact_director)
    CrewRole.WRITER -> text(R.string.details_fact_writer)
    CrewRole.COMPOSER -> text(R.string.details_role_composer)
    CrewRole.CINEMATOGRAPHER -> text(R.string.details_role_cinematographer)
    null -> role
}

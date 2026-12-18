package app.plasmatv.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Words of the watch status in the language of the profile (`ru-RU` / `en-US`, [LocalUiLanguage]); any other
 * language is Russian, like everywhere in the app. Plain Kotlin: the design module has no string resources.
 */
class WatchWords private constructor(private val english: Boolean) {
    private val locale: Locale = if (english) Locale.forLanguageTag("en") else Locale.forLanguageTag("ru")
    private val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern(if (english) "MMMM d" else "d MMMM", locale)

    /** «С1 Э3» / «S1 E3». */
    fun episode(season: Int, episode: Int): String = if (english) "S$season E$episode" else "С$season Э$episode"
    /** «1 ч 41 мин» / «1 h 41 min»: [minutes] >= 1. */
    fun duration(minutes: Long): String = when {
        english -> if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min".replace(" 0 min", "") else "$minutes min"
        else -> if (minutes >= 60) "${minutes / 60} ч ${minutes % 60} мин".replace(" 0 мин", "") else "$minutes мин"
    }
    /** «ещё 47 мин» / «47 min left». */
    fun left(minutes: Long): String = if (english) "${duration(minutes)} left" else "ещё ${duration(minutes)}"
    /** «на 29:04» / «at 29:04». */
    fun at(clock: String): String = if (english) "at $clock" else "на $clock"
    fun watched(): String = if (english) "Watched" else "Просмотрено"
    fun watchedOn(atMs: Long, zone: ZoneId): String = watched() + " " + dayMonth.format(Instant.ofEpochMilli(atMs).atZone(zone))
    fun watchedSeasons(n: Int): String = watched() + " · " + seasons(n)
    fun seasons(n: Int): String = if (english) "$n season" + if (n == 1) "" else "s" else "$n " + when {
        n % 100 in 11..14 -> "сезонов"
        n % 10 == 1 -> "сезон"
        n % 10 in 2..4 -> "сезона"
        else -> "сезонов"
    }
    val badgeWatching: String get() = if (english) "Watching" else "Смотрю"
    val badgeWatched: String get() = watched()
    val newEpisode: String get() = if (english) "New episode" else "Новая серия"
    val newEpisodeDescription: String get() = if (english) "new episode" else "новая серия"
    fun upper(text: String): String = text.replaceFirstChar { it.titlecase(locale) }

    companion object {
        val Ru = WatchWords(false)
        val En = WatchWords(true)
        fun of(language: String): WatchWords = if (language.startsWith("en", ignoreCase = true)) En else Ru
    }
}

/** Season/episode numbers as shown on a card («С1 Э3»; [short] with the words of another language). */
data class EpisodeNumber(val season: Int, val episode: Int) {
    val short: String get() = short(WatchWords.Ru)
    fun short(words: WatchWords): String = words.episode(season, episode)
}

/**
 * Watch status of one card (18-design-system.md 7.3a). Built by the ViewModel from the watch history;
 * the card only draws it.
 */
sealed interface WatchState {
    data object None : WatchState
    /** A saved position that does not yet count as watched. [episode] for a series. */
    data class InProgress(val positionMs: Long, val durationMs: Long, val episode: EpisodeNumber? = null) : WatchState {
        val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }
    /** Watched at [atMs]; [seasons] when a whole series is done. */
    data class Watched(val atMs: Long, val seasons: Int? = null) : WatchState
}

/** Minutes left, null under a minute (such a card already counts as watched). */
private fun minutesLeft(positionMs: Long, durationMs: Long): Long? {
    val minutes = (durationMs - positionMs) / 60_000
    return if (durationMs <= 0 || minutes < 1) null else minutes
}

/** «ещё 1 ч 41 мин» / «ещё 47 мин»; null under a minute (such a card already counts as watched). */
fun remainingWords(positionMs: Long, durationMs: Long, words: WatchWords = WatchWords.Ru): String? =
    minutesLeft(positionMs, durationMs)?.let(words::left)

/** «1 ч 41 мин» without the «ещё»; null under a minute. */
fun remainingDuration(positionMs: Long, durationMs: Long, words: WatchWords = WatchWords.Ru): String? =
    minutesLeft(positionMs, durationMs)?.let(words::duration)

/** Player-style position: `1:12:40` / `29:04`. */
fun positionClock(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60) else "%d:%02d".format(total / 60, total % 60)
}

/** «12 ноября» / «November 12». */
fun watchedDate(atMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: WatchWords = WatchWords.Ru): String =
    words.watchedOn(atMs, zone).removePrefix(words.watched() + " ")

/**
 * Text of [WatchStatusLine]. [wide]: a wide (16:9 / focused) card shows the position, a narrow grid
 * card only what is left. Null when there is nothing to say.
 */
fun watchStatusText(state: WatchState, wide: Boolean, words: WatchWords = WatchWords.Ru, zone: ZoneId = ZoneId.systemDefault()): String? = when (state) {
    WatchState.None -> null
    // atMs <= 0: marked without a date (an episode ticked in the season list) — no «1 января 1970».
    is WatchState.Watched -> state.seasons?.let(words::watchedSeasons)
        ?: if (state.atMs > 0) words.watchedOn(state.atMs, zone) else words.watched()
    is WatchState.InProgress -> {
        val left = remainingWords(state.positionMs, state.durationMs, words)
        val episode = state.episode?.short(words)
        if (wide) {
            val at = words.at(positionClock(state.positionMs))
            listOfNotNull(episode, if (episode == null) words.upper(at) else at, left).joinToString(" · ")
        } else {
            listOfNotNull(episode, left).joinToString(" · ").let(words::upper).ifEmpty { null }
        }
    }
}

/** One line under a card title: plasma for «Смотрю», success with a check for «Просмотрено». */
@Composable
fun WatchStatusLine(state: WatchState, modifier: Modifier = Modifier, wide: Boolean = true,
                    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall) {
    val text = watchStatusText(state, wide, WatchWords.of(LocalUiLanguage.current)) ?: return
    val watched = state is WatchState.Watched
    val color = if (watched) PlasmaColors.Success else PlasmaColors.PlasmaText
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
        if (watched) PlayerIconImage(PlayerIcon.Check, size = PlasmaSize.WatchCheck, tint = color)
        Text(text, style = style.copy(fontWeight = FontWeight.Medium), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Thin progress at the bottom edge of artwork; square ends, the card's corners clip it. */
@Composable
fun WatchProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = PlasmaSize.ContinueProgress) {
    Box(modifier.fillMaxWidth().height(height).background(Color.White.copy(alpha = PlasmaScrim.WatchTrack))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(PlasmaColors.Plasma))
    }
}

/** «Осталось 1 ч 33 мин» on the card with the bar of what is watched before it (details-movie.html). */
@Composable
fun ResumeRemaining(fraction: Float, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Box(Modifier.width(PlasmaSize.ResumeBar).height(PlasmaSize.ResumeBarHeight)
            .background(Color.White.copy(alpha = PlasmaScrim.WatchTrack), RoundedCornerShape(50))) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(PlasmaColors.Plasma, RoundedCornerShape(50)))
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, maxLines = 1)
    }
}

/**
 * Top-right badge: a progress ring (with «С1 Э3» for a series) or a check. Nothing for [WatchState.None].
 * Place it with [Modifier.align] inside the artwork box; the inset is part of the badge.
 */
@Composable
fun WatchBadge(state: WatchState, modifier: Modifier = Modifier, inset: Dp = PlasmaSpace.WatchBadgeInset) {
    if (state == WatchState.None) return
    val pill = RoundedCornerShape(50)
    val words = WatchWords.of(LocalUiLanguage.current)
    val label = when (state) {
        is WatchState.InProgress -> words.badgeWatching + (state.episode?.let { ", ${it.short(words)}" } ?: "")
        else -> words.badgeWatched
    }
    Row(modifier.padding(inset).height(PlasmaSize.WatchBadge).widthIn(min = PlasmaSize.WatchBadge)
        .background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge), pill).semantics { contentDescription = label }
        .padding(horizontal = (PlasmaSize.WatchBadge - PlasmaSize.WatchRing) / 2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1, Alignment.CenterHorizontally)) {
        when (state) {
            is WatchState.InProgress -> {
                WatchRing(state.fraction)
                state.episode?.let {
                    Text(it.short(words), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = PlasmaColors.TextPrimary, maxLines = 1, modifier = Modifier.padding(end = PlasmaSpace.x1 / 2))
                }
            }
            is WatchState.Watched -> PlayerIconImage(PlayerIcon.Check, size = PlasmaSize.WatchRing, tint = PlasmaColors.Success)
            WatchState.None -> Unit
        }
    }
}

/** Episode number on the picture of an [EpisodeCard], top left (details-series.html): a pill, a circle up to one digit. */
@Composable
fun EpisodeNumberBadge(number: Int, modifier: Modifier = Modifier, inset: Dp = PlasmaSpace.EpisodeBadgeInset) {
    Box(modifier.padding(inset).height(PlasmaSize.EpisodeNumberBadge).widthIn(min = PlasmaSize.EpisodeNumberBadge)
        .background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge), RoundedCornerShape(50))
        .padding(horizontal = PlasmaSpace.x1 * 1.5f), contentAlignment = Alignment.Center) {
        Text(number.toString(), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = PlasmaColors.TextPrimary, maxLines = 1)
    }
}

@Composable
private fun WatchRing(fraction: Float) {
    Canvas(Modifier.size(PlasmaSize.WatchRing)) {
        val stroke = size.minDimension * RING_STROKE
        val inset = stroke / 2
        val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
        drawArc(Color.White.copy(alpha = PlasmaScrim.WatchTrack), 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
        if (fraction > 0f) drawArc(PlasmaColors.Plasma, -90f, 360f * fraction.coerceIn(0f, 1f), false, topLeft, arc,
            style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/** Badge and bar of [state] on top of an artwork box (small cards at rest, 7.3a). */
@Composable
fun BoxScope.WatchOverlay(state: WatchState, showBadge: Boolean = true, barHeight: Dp = PlasmaSize.ContinueProgress) {
    if (showBadge) WatchBadge(state, Modifier.align(Alignment.TopEnd))
    if (state is WatchState.InProgress) WatchProgressBar(state.fraction, Modifier.align(Alignment.BottomStart), barHeight)
}

/**
 * Card of the «История» screen (8.8): 16:9 backdrop with the 7.3a status, title, what was watched
 * and when. In focus the third line becomes the [WatchStatusLine]. Long OK: attach [contextMenu] to [modifier].
 */
@Composable
fun HistoryCard(title: String, subtitle: String, whenText: String, imageUrl: String?, watch: WatchState,
                onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Md)
    Column(modifier.width(PlasmaSize.HistoryWidth), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Card(onClick = onClick,
            modifier = Modifier.fillMaxWidth().height(PlasmaSize.HistoryHeight).onFocusChanged { focused = it.hasFocus }
                .plasmaFocus(shape, PlasmaFocusMetrics.HistoryScale),
            shape = CardDefaults.shape(shape), border = CardDefaults.border(focusedBorder = Border.None),
            scale = CardDefaults.scale(focusedScale = 1f),
            colors = CardDefaults.colors(containerColor = PlasmaColors.Surface2, focusedContainerColor = PlasmaColors.Surface2)) {
            Box(Modifier.fillMaxSize()) {
                if (imageUrl == null) Box(Modifier.fillMaxSize().padding(PlasmaSpace.x3), contentAlignment = Alignment.Center) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else AsyncImage(imageUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                // Watched items step back a little (8.8).
                if (watch is WatchState.Watched) Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.WatchedDim)))
                WatchOverlay(watch)
            }
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) PlasmaColors.TextSecondary else PlasmaColors.TextTertiary)
            if (focused && watch != WatchState.None) WatchStatusLine(watch)
            else Text(whenText, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, maxLines = 1)
        }
    }
}

private const val RING_STROKE = 3.2f / 24f

/**
 * Card of «Новые серии» in «Избранное» (8.11): 16:9 frame (episode still or series backdrop) with the
 * «Новая серия» badge top-left, series title and «С2 Э1 · вышла вчера» under it.
 */
@Composable
fun NewEpisodeCard(title: String, caption: String, imageUrl: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Md)
    val words = WatchWords.of(LocalUiLanguage.current)
    Column(modifier.width(PlasmaSize.HistoryWidth), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Card(onClick = onClick,
            modifier = Modifier.fillMaxWidth().height(PlasmaSize.HistoryHeight).onFocusChanged { focused = it.hasFocus }
                .plasmaFocus(shape, PlasmaFocusMetrics.HistoryScale)
                .semantics { contentDescription = "$title, ${words.newEpisodeDescription}, $caption" },
            shape = CardDefaults.shape(shape), border = CardDefaults.border(focusedBorder = Border.None),
            scale = CardDefaults.scale(focusedScale = 1f),
            colors = CardDefaults.colors(containerColor = PlasmaColors.Surface2, focusedContainerColor = PlasmaColors.Surface2)) {
            Box(Modifier.fillMaxSize()) {
                if (imageUrl == null) Box(Modifier.fillMaxSize().padding(PlasmaSpace.x3), contentAlignment = Alignment.Center) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else AsyncImage(imageUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Text(words.newEpisode, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = PlasmaColors.Bg,
                    maxLines = 1, modifier = Modifier.align(Alignment.TopStart).padding(PlasmaSpace.WatchBadgeInset)
                        .height(PlasmaSize.WatchBadge).background(PlasmaColors.Plasma, RoundedCornerShape(50))
                        .wrapContentHeight(Alignment.CenterVertically).padding(horizontal = PlasmaSpace.x2))
            }
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary)
            Text(caption, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = PlasmaColors.TextTertiary)
        }
    }
}

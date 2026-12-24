package app.plasmatv.tv.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.components.Backdrop
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.rememberProfileText
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

/** Where the stream is between choosing a source and the first frame. */
enum class PreparePhase {
    /** «Смотреть» pressed while the card is still choosing a release (8.10). */
    PICKING, METADATA, FILE, BUFFERING,
}

/**
 * Auto-pick (8.10): on a stall the splash offers the next ranked release instead of the list.
 * [onNext] is null when no candidates are left; [onAll] opens the full release list.
 */
class NextSourceOffer(val onNext: (() -> Unit)?, val onAll: () -> Unit)

/**
 * Stage line of the splash (8.7): «Получаем сведения о раздаче…» → «Подключаемся к пирам…» →
 * «Буферизация · 42%». The percentage is shown only when it is known.
 */
internal fun prepareStage(phase: PreparePhase, bufferedFraction: Float?, text: UiText? = null): String = when (phase) {
    PreparePhase.PICKING -> text?.invoke(R.string.player_prepare_picking) ?: "Подбираем раздачу…"
    PreparePhase.METADATA -> text?.invoke(R.string.player_prepare_metadata) ?: "Получаем сведения о раздаче…"
    PreparePhase.FILE -> text?.invoke(R.string.player_prepare_file) ?: "Подключаемся к пирам…"
    PreparePhase.BUFFERING -> bufferedFraction?.let {
        val pct = (it.coerceIn(0f, 1f) * 100).toInt()
        text?.invoke(R.string.player_prepare_buffering_pct, pct) ?: "Буферизация · $pct%"
    } ?: text?.invoke(R.string.player_prepare_buffering) ?: "Буферизация…"
}

/** What a line of the splash shows: its value, a skeleton while the value is awaited, or just its room. */
internal enum class Slot { Text, Skeleton, Blank }

internal data class PrepareSlots(val title: Slot, val subtitle: Slot, val progress: Slot, val stats: Slot, val files: Slot)

/**
 * Every line has its height from the first frame (A59-P1 L3), so the bar and the stage line do not move when the
 * title, the picked release, the statistics or the file count arrive. The search pill keeps its room in every phase
 * (it is blank outside the search), so the bar stays where it was when the stage changes from picking to metadata.
 */
internal fun prepareSlots(
    title: String?, fileName: String?, subtitle: String?, phase: PreparePhase, searchProgress: String?,
    stats: List<StatItem>, hasMetadata: Boolean,
) = PrepareSlots(
    title = if (title != null || fileName != null) Slot.Text else Slot.Skeleton,
    subtitle = when { subtitle != null -> Slot.Text; phase == PreparePhase.PICKING -> Slot.Skeleton; else -> Slot.Blank },
    progress = if (searchProgress != null) Slot.Text else Slot.Blank,
    stats = if (stats.isNotEmpty()) Slot.Text else Slot.Skeleton,
    files = when { phase == PreparePhase.BUFFERING -> Slot.Blank; hasMetadata -> Slot.Text; else -> Slot.Skeleton },
)

/** «19,1 МБ загружено · 36 сидов · 45 пиров · 1,5 МБ/с»; unknown values are omitted, never zeros. */
internal fun preparingStatItems(stats: TorrentStats?, text: UiText? = null): List<StatItem> = listOfNotNull(
    stats?.preloadedBytes?.takeIf { it > 0 }?.let {
        val size = megabytes(it, text)
        StatItem(text?.invoke(R.string.player_stat_loaded, size) ?: "$size загружено", PlayerIcon.StatDown)
    },
    stats?.connectedSeeders?.takeIf { it > 0 }?.let { StatItem(seedersWord(it, text), PlayerIcon.StatUp) },
    (stats?.activePeers ?: stats?.totalPeers)?.takeIf { it > 0 }?.let { StatItem(peersWord(it, text), PlayerIcon.StatPeers) },
    stats?.downloadSpeedBytesPerSecond?.takeIf { it >= MIN_SPEED }?.let { StatItem(speed(it, text)) },
)

private val RU = Locale.forLanguageTag("ru")

/** Below 1 КБ/с the speed rounds to «0 КБ/с»: not shown (unknown is better than a zero). */
internal const val MIN_SPEED = 1024.0

internal fun speed(bytesPerSecond: Double, text: UiText? = null): String {
    val mb = bytesPerSecond / 1_048_576.0
    return if (mb >= 1) text?.invoke(R.string.player_speed_mbps, mb) ?: String.format(RU, "%.1f МБ/с", mb)
    else text?.invoke(R.string.player_speed_kbps, bytesPerSecond / 1024.0) ?: String.format(RU, "%.0f КБ/с", bytesPerSecond / 1024.0)
}

private fun megabytes(bytes: Long, text: UiText? = null): String {
    val mb = bytes / 1_048_576.0
    return if (mb >= 1024) text?.invoke(R.string.player_size_gb, mb / 1024) ?: String.format(RU, "%.1f ГБ", mb / 1024)
    else text?.invoke(R.string.player_size_mb, mb) ?: String.format(RU, "%.1f МБ", mb)
}

internal fun plural(n: Int, one: String, few: String, many: String) = "$n " + when {
    n % 100 in 11..14 -> many
    n % 10 == 1 -> one
    n % 10 in 2..4 -> few
    else -> many
}

internal fun seedersWord(n: Int, text: UiText? = null) = text?.plural(R.plurals.player_seeders, n, n) ?: plural(n, "сид", "сида", "сидов")
internal fun peersWord(n: Int, text: UiText? = null) = text?.plural(R.plurals.player_peers, n, n) ?: plural(n, "пир", "пира", "пиров")
internal fun filesCount(n: Int, text: UiText? = null) = text?.plural(R.plurals.player_files, n, n) ?: plural(n, "файл", "файла", "файлов")

/**
 * Preparation splash (18-design-system.md 8.7): full-screen artwork with a vignette, the title in
 * capitals, the real stage, a thin progress line and torrent statistics. No buttons: Back (owned by
 * the parent) cancels and releases the session. When nothing grows for [STALL_HINT_MS] a hint and
 * «К раздачам» appear, or with [nextSource] «Следующая раздача» (8.10). Subscribes to [stats], the
 * session's shared snapshot flow; a failed read just hides the values.
 */
@Composable
fun PreparingView(
    title: String?,
    subtitle: String?,
    phase: PreparePhase,
    metadata: TorrentMetadata?,
    file: TorrentFile?,
    backdropUrl: String?,
    onCancel: () -> Unit,
    onSources: (() -> Unit)?,
    stats: Flow<TorrentStats?>? = null,
    bufferedFraction: Float? = null,
    nextSource: NextSourceOffer? = null,
    cancelHint: String? = null,
    searchProgress: String? = null,
    titleLogoUrl: String? = null,
) {
    val text = rememberProfileText()
    val resolvedCancelHint = cancelHint ?: text(R.string.player_cancel_hint)
    var snapshot by remember { mutableStateOf<TorrentStats?>(null) }
    if (stats != null) LaunchedEffect(stats) { stats.collect { snapshot = it } }
    // Progress = anything that grows: preloaded bytes or the player's buffer.
    val progressKey = (snapshot?.preloadedBytes ?: 0L) + ((bufferedFraction ?: 0f) * 1000).toLong()
    var stalled by remember { mutableStateOf(false) }
    // Choosing a release is not a stall of the peers: the card's search has its own timeouts.
    LaunchedEffect(progressKey, phase) { stalled = false; if (phase != PreparePhase.PICKING) { delay(STALL_HINT_MS); stalled = true } }
    val holder = remember { FocusRequester() }
    val sources = remember { FocusRequester() }
    val fallback = onSources ?: onCancel
    // Back is the parent's (one step back). Nothing to press until the hint appears: focus waits on
    // an invisible anchor so arrows cannot leave the splash.
    ModalLayer(null, holder) {
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
            Backdrop(backdropUrl, Modifier.fillMaxSize())
            // No full-screen radial vignette: it was drawn uncached on every statistics update (6.1, effects-audit).
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.4f)
                .background(Brush.verticalGradient(listOf(PlasmaColors.Bg.copy(alpha = 0f), PlasmaColors.Bg.copy(alpha = .95f)))))
            Box(Modifier.size(PlasmaSpace.x1).focusRequester(holder).focusable())
            // The column stands above the hint zone (A41-REST 3): with the stall zone reserved below, the
            // block fits between the top of the screen and the hint on a 540 dp screen.
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = PlasmaSize.PrepareBottom, start = PlasmaSpace.x12, end = PlasmaSpace.x12),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                val stats = preparingStatItems(snapshot, text)
                val slots = prepareSlots(title, file?.name, subtitle, phase, searchProgress, stats, metadata != null)
                // Two lines of room however long the title is: the skeleton, one line and two lines of text fill the same box.
                Box(contentAlignment = Alignment.Center) {
                    Text("\u00A0", style = splashTitleStyle(), color = Color.Transparent, minLines = 2, maxLines = 2)
                    // 8.7: the localized TMDB title logo stands for the capitals when there is one.
                    if (slots.title == Slot.Text && titleLogoUrl != null) {
                        AsyncImage(titleLogoUrl, null, Modifier.height(PlasmaSize.TitleLogo).widthIn(max = PlasmaSize.HeroTextWidth),
                            contentScale = ContentScale.Fit)
                    } else if (slots.title == Slot.Text) Text((title ?: file?.name).orEmpty().uppercase(), style = splashTitleStyle(), textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else SkeletonTextLine(PlasmaSize.HeroTextWidth * .6f, splashTitleStyle())
                }
                when (slots.subtitle) {
                    Slot.Text -> Text(subtitle.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary, maxLines = 1)
                    Slot.Skeleton -> SkeletonTextLine(PlasmaSize.HeroTextWidth * .7f, MaterialTheme.typography.bodyMedium)
                    Slot.Blank -> Text("\u00A0", style = MaterialTheme.typography.bodyMedium)
                }
                Text(prepareStage(phase, bufferedFraction, text), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                if (slots.progress == Slot.Text) Text(searchProgress.orEmpty(), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.background(PlasmaColors.Surface1, RoundedCornerShape(50))
                        .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x2))
                // The pill's height without the pill.
                else Text("\u00A0", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = PlasmaSpace.x2))
                ThinBar(if (phase == PreparePhase.BUFFERING) bufferedFraction ?: 0f else null, PlasmaSize.PrepareBar, PlasmaColors.Plasma)
                if (slots.stats == Slot.Text) TorrentStatLine(stats)
                else SkeletonTextLine(PlasmaSize.HeroTextWidth * .8f, MaterialTheme.typography.bodySmall)
                when (slots.files) {
                    Slot.Text -> Text(filesCount(metadata?.files?.size ?: 0, text), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary)
                    Slot.Skeleton -> SkeletonTextLine(PlasmaSize.HeroTextWidth * .3f, MaterialTheme.typography.bodySmall)
                    Slot.Blank -> Text("\u00A0", style = MaterialTheme.typography.bodySmall)
                }
                // The stall zone keeps its room from the first frame (A41-REST 3): the warning and the button
                // appear in it without moving the lines above and without covering the hint.
                Box(Modifier.height(PlasmaSize.PrepareStall), contentAlignment = Alignment.Center) {
                    val next = nextSource?.onNext
                    when {
                        stalled && nextSource != null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                            Text(text(if (next != null) R.string.player_low_seeds_next else R.string.player_low_seeds_none),
                                style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Warning)
                            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                                if (next != null) Button(onClick = next, modifier = Modifier.focusRequester(sources)) { Text(text(R.string.player_next_release)) }
                                OutlinedButton(onClick = nextSource.onAll, modifier = if (next == null) Modifier.focusRequester(sources) else Modifier) {
                                    Text(text(R.string.player_show_all_releases))
                                }
                            }
                        }
                        stalled -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                            Text(text(R.string.player_low_seeds_other), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Warning)
                            OutlinedButton(onClick = fallback, modifier = Modifier.focusRequester(sources)) { Text(text(R.string.player_to_releases)) }
                        }
                    }
                }
                if (stalled) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { sources.requestFocus() } }
            }
            Text(resolvedCancelHint, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = PlasmaSpace.x6))
        }
    }
}

/** 20 s without growth (8.7). */
private const val STALL_HINT_MS = 20_000L

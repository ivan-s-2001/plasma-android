package app.plasmatv.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/** Timings of 8.18 and section 14 («Защита OLED»). */
object ScreensaverTiming {
    /** The picture stands still this long between moves (30–60 s, default 45 s). */
    const val MOVE_EVERY_MS = 45_000L
    /** Fade out → move → fade in. */
    const val FADE_MS = 400
    /** Player: dim after this long on pause without a key. */
    const val OLED_PAUSE_MS = 3 * 60_000L
    /** «Интерфейс → Заставка»: minutes; 0 is «Выкл». */
    val TIMEOUT_CHOICES = listOf(0, 5, 10, 15, 30)
    const val DEFAULT_TIMEOUT_MINUTES = 5
}

/**
 * Idle timer of the app screensaver. Counts only real remote keys ([onKey], called from the
 * activity's key dispatch, not from Compose events). [blocked]: playback, a long wait the user is
 * watching, or a system dialog over the app. A key while [visible] wakes the app; the press itself
 * is swallowed by the caller ([KeySwallow]) so it does nothing underneath. Pure, virtual-time testable.
 */
class IdleTimer(private val scope: CoroutineScope) {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()
    private var timeoutMs: Long? = null
    private var blocks = 0
    private var job: Job? = null

    /** Null or ≤ 0: «Выкл». */
    fun setTimeout(ms: Long?) {
        val next = ms?.takeIf { it > 0 }
        if (next == timeoutMs) return
        timeoutMs = next
        if (next == null) _visible.value = false
        restart()
    }

    /** Returns true when the key only woke the screensaver (the caller swallows the press). */
    fun onKey(): Boolean {
        val woke = _visible.value
        _visible.value = false
        restart()
        return woke
    }

    fun block() { blocks++; _visible.value = false; restart() }
    fun unblock() { if (blocks > 0) blocks--; restart() }

    private fun restart() {
        job?.cancel()
        val timeout = timeoutMs ?: return
        if (blocks > 0) return
        job = scope.launch { delay(timeout); _visible.value = true }
    }
}

/**
 * Where the artwork and the clock stand, as fractions of the free space (0 = start edge, 1 = end
 * edge), so one spot works on any screen. The artwork takes one of the eight edge spots (never the
 * centre) and never the previous one; the clock goes to the opposite side, so they never overlap.
 */
data class ScreensaverSpot(val artX: Float, val artY: Float, val clockX: Float, val clockY: Float)

private val EDGE_SPOTS = listOf(0f to 0f, .5f to 0f, 1f to 0f, 0f to .5f, 1f to .5f, 0f to 1f, .5f to 1f, 1f to 1f)

fun nextScreensaverSpot(previous: ScreensaverSpot?, random: Random): ScreensaverSpot {
    val (x, y) = EDGE_SPOTS.filter { previous == null || it != previous.artX to previous.artY }.random(random)
    fun opposite(v: Float) = when { v < .5f -> 1f; v > .5f -> 0f; else -> if (random.nextBoolean()) 0f else 1f }
    return ScreensaverSpot(x, y, opposite(x), opposite(y))
}

private val TIME = DateTimeFormatter.ofPattern("H:mm")
private val DATE = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.forLanguageTag("ru"))

/** «Суббота, 21 ноября». */
fun screensaverDate(at: LocalDateTime): String = DATE.format(at).replaceFirstChar { it.uppercase() }

/** Delay until the next whole minute: the clock is redrawn once a minute, not every second. */
fun msToNextMinute(at: LocalDateTime): Long = 60_000L - (at.second * 1_000L + at.nano / 1_000_000)

/**
 * Screensaver (8.18) and player OLED guard (section 14): pure black, a 520 × 292 dp frame at 40 %,
 * and either the clock with the date (60 %) or the title. Everything stands still and moves to a
 * new spot every [ScreensaverTiming.MOVE_EVERY_MS] through a 400 ms fade; «Меньше анимаций» moves it
 * instantly. No continuous drift: between moves not a single frame is drawn. Takes no focus — keys
 * are handled by the owner.
 */
@Composable
fun Screensaver(imageUrl: String?, modifier: Modifier = Modifier, title: String? = null, clock: Boolean = true) {
    val reduced = LocalReducedMotion.current
    val random = remember { Random(System.nanoTime()) }
    var spot by remember { mutableStateOf(nextScreensaverSpot(null, random)) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(reduced) {
        while (true) {
            delay(ScreensaverTiming.MOVE_EVERY_MS)
            if (!reduced) alpha.animateTo(0f, tween(ScreensaverTiming.FADE_MS, easing = LinearEasing))
            spot = nextScreensaverSpot(spot, random)
            if (!reduced) alpha.animateTo(1f, tween(ScreensaverTiming.FADE_MS, easing = LinearEasing))
        }
    }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    if (clock) LaunchedEffect(Unit) {
        while (true) { delay(msToNextMinute(LocalDateTime.now())); now = LocalDateTime.now() }
    }
    Box(modifier.fillMaxSize().background(PlasmaColors.Video)) {
        // The fade changes only this layer's alpha; the content inside is not re-recorded.
        Layout(content = {
            Box(Modifier.size(PlasmaSize.ScreensaverArtWidth, PlasmaSize.ScreensaverArtHeight).clip(RoundedCornerShape(PlasmaShape.Lg))) {
                if (imageUrl != null) AsyncImage(imageUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    alpha = PlasmaScrim.ScreensaverArt)
                if (title != null) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(PlasmaColors.Video.copy(alpha = 0f), PlasmaColors.Video))),
                    contentAlignment = Alignment.BottomStart) {
                    Text(title, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = PlasmaColors.TextPrimary.copy(alpha = PlasmaScrim.ScreensaverClock), modifier = Modifier.padding(PlasmaSpace.x5))
                }
            }
            if (clock) Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 / 2)) {
                Text(TIME.format(now), style = ClockStyle, color = PlasmaColors.TextPrimary.copy(alpha = PlasmaScrim.ScreensaverClock))
                Text(screensaverDate(now), style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary.copy(alpha = PlasmaScrim.ScreensaverClock))
            } else Box(Modifier)
        }, modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val art = measurables[0].measure(loose)
            val text = measurables[1].measure(loose)
            val margin = PlasmaSpace.x12.roundToPx()
            fun place(fraction: Float, free: Int) = margin + (fraction * (free - 2 * margin).coerceAtLeast(0)).toInt()
            layout(constraints.maxWidth, constraints.maxHeight) {
                art.place(IntOffset(place(spot.artX, constraints.maxWidth - art.width), place(spot.artY, constraints.maxHeight - art.height)))
                text.place(IntOffset(place(spot.clockX, constraints.maxWidth - text.width), place(spot.clockY, constraints.maxHeight - text.height)))
            }
        }
    }
}

/**
 * Clock of 8.18: `display` 60 sp. The package carries no Inter Light, so the regular face is used
 * instead of synthesising a thinner one.
 */
private val ClockStyle @Composable get() = MaterialTheme.typography.displayLarge.copy(fontSize = 60.sp, lineHeight = 64.sp, fontWeight = FontWeight.Normal)

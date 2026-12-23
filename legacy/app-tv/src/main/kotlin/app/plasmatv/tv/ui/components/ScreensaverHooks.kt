package app.plasmatv.tv.ui.components

import androidx.compose.runtime.*
import app.plasmatv.design.IdleTimer

/** Frame of the title currently or recently shown (hero of Главная, open card): the screensaver picture (8.18). */
@Stable
class ScreensaverArt { var url by mutableStateOf<String?>(null) }

val LocalScreensaverArt = staticCompositionLocalOf<ScreensaverArt?> { null }

/** Idle timer of the activity; screens block it while the user watches something without pressing keys. */
val LocalIdleTimer = staticCompositionLocalOf<IdleTimer?> { null }

/** The screen shows [url] as its main picture; only the screensaver reads it, nothing recomposes. */
@Composable
fun ReportScreensaverArt(url: String?) {
    val art = LocalScreensaverArt.current ?: return
    LaunchedEffect(art, url) { if (url != null) art.url = url }
}

/**
 * No app screensaver while this is composed and [active]: playback and stream preparation, a sign-in
 * code the user is typing on a phone.
 */
@Composable
fun BlockScreensaver(active: Boolean = true) {
    val timer = LocalIdleTimer.current ?: return
    DisposableEffect(timer, active) {
        if (active) timer.block()
        onDispose { if (active) timer.unblock() }
    }
}

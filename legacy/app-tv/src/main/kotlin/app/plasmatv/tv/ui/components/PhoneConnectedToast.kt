package app.plasmatv.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.remote.RemoteDevice
import app.plasmatv.tv.ui.profile.rememberProfileText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

internal const val PHONE_TOAST_MS = 4_000L

/** Shows each connected phone for [PHONE_TOAST_MS]; a newer one replaces it and starts its own time. */
internal suspend fun <T : Any> showForAWhile(events: Flow<T>, show: (T?) -> Unit) {
    try {
        events.collectLatest {
            show(it)
            delay(PHONE_TOAST_MS)
            show(null)
        }
    } finally { show(null) }
}

/**
 * «Телефон подключён» (18-design-system.md 8.16, mockup remote-connected): a notice only, there is nothing
 * to confirm (owner 2026-11-30). It has nothing focusable. Bottom right; [overPlayer] moves it to the left
 * under the title, because the right side and the bottom of the player belong to its controls and panels.
 */
@Composable
internal fun PhoneConnectedToast(events: Flow<RemoteDevice>, overPlayer: Boolean) {
    var device by remember { mutableStateOf<RemoteDevice?>(null) }
    LaunchedEffect(events) { showForAWhile(events) { device = it } }
    val shown = device ?: return
    val text = rememberProfileText()
    val reduced = LocalReducedMotion.current
    val away = remember(shown, reduced) { Animatable(if (reduced) 0f else 1f) }
    LaunchedEffect(away) { if (!reduced) away.animateTo(0f, tween(PlasmaMotion.Medium, easing = PlasmaMotion.Easing)) }
    val shape = RoundedCornerShape(PlasmaShape.Md)
    Box(Modifier.fillMaxSize().padding(
        start = PlasmaSpace.x12, end = PlasmaSpace.SafeEnd,
        top = if (overPlayer) PlasmaSize.PlayerTopShade2 else PlasmaSpace.Zero,
        bottom = if (overPlayer) PlasmaSpace.Zero else PlasmaSpace.x8 + PlasmaSpace.x1),
        contentAlignment = if (overPlayer) Alignment.TopStart else Alignment.BottomEnd) {
        Row(Modifier.width(PlasmaRemote.ToastWidth)
            // Moves as one layer (27-ui-performance); «Меньше анимаций» shows it in place at once.
            .graphicsLayer {
                alpha = 1f - away.value
                translationX = away.value * size.width / 4 * if (overPlayer) -1 else 1
            }
            .background(PlasmaColors.Surface1, shape).border(PlasmaSize.MenuBorder, PlasmaColors.Surface3, shape)
            .padding(horizontal = PlasmaSpace.x3 + PlasmaSpace.x1 / 2, vertical = PlasmaSpace.x3)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2 + PlasmaSpace.x1 / 2),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(PlasmaRemote.ToastPlate).background(PlasmaColors.Surface3, RoundedCornerShape(PlasmaShape.Sm)),
                contentAlignment = Alignment.Center) { PlasmaIconImage(PlasmaIcon.Phone) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 / 4)) {
                Text(text(R.string.remote_connected_toast, shown.name), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Text(text(R.string.remote_connected_toast_hint), style = MaterialTheme.typography.bodySmall,
                    color = PlasmaColors.TextSecondary)
            }
        }
    }
}

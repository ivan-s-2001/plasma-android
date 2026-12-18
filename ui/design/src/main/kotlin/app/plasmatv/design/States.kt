package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.tv.material3.*

/** Who is at fault, which decides the icon colour of a [ContentState] (18-design-system.md 8.14). */
enum class StateTone(internal val tint: Color) {
    /** Nothing is broken: empty list, nothing found. */
    Neutral(PlasmaColors.TextTertiary),
    /** An outside service does not answer (catalog, search aggregator). */
    External(PlasmaColors.Warning),
    /** The user's own connection does not work (TorrServer, settings). */
    Own(PlasmaColors.Danger),
}

/**
 * Empty or failed state in the content area, the menu stays (8.14): round 60 dp plate with a 32 dp icon,
 * headline, what happened and what to do, up to three actions; the first one fixes the problem and is
 * focused by the caller. Static: no animation (6.1).
 */
@Composable
fun ContentState(title: String, modifier: Modifier = Modifier, body: String? = null, icon: PlasmaIcon = PlasmaIcon.Error,
                 tone: StateTone = StateTone.Neutral, actions: @Composable RowScope.() -> Unit = {}) {
    Column(modifier.widthIn(max = PlasmaSize.StateColumn), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        Box(Modifier.size(PlasmaSize.StatePlate).background(PlasmaColors.Focus.copy(alpha = STATE_PLATE_ALPHA), CircleShape),
            contentAlignment = Alignment.Center) {
            PlasmaIconImage(icon, size = PlasmaSize.StateIcon, tint = tone.tint)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary, textAlign = TextAlign.Center) }
        // The buttons may be wider than the text column; squeezing them would wrap labels (Google TV, 4K HDR check).
        Row(Modifier.padding(top = PlasmaSpace.x2).wrapContentWidth(unbounded = true), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), content = actions)
    }
}

/**
 * Banner at the top of a screen that still works partly, e.g. no internet on the home (8.14):
 * opaque `surface1` strip with icon, headline, explanation and one action.
 */
@Composable
fun StatusBanner(title: String, body: String?, icon: PlasmaIcon, modifier: Modifier = Modifier, tone: StateTone = StateTone.External,
                 action: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Md))
        .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x3),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4), verticalAlignment = Alignment.CenterVertically) {
        PlasmaIconImage(icon, size = PlasmaSize.PlayerIcon, tint = tone.tint)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            body?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary) }
        }
        action()
    }
}

private const val STATE_PLATE_ALPHA = 0.05f

/** Where content will appear once the cause is gone, e.g. a catalog row offline (state-home-offline.html). */
@Composable
fun DashedPlaceholder(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(PlasmaSize.DashedPlaceholder).drawBehind {
        val stroke = PlasmaSize.FocusWidth.toPx() / 2
        val dash = PathEffect.dashPathEffect(floatArrayOf(PlasmaSpace.x2.toPx(), PlasmaSpace.x2.toPx()))
        drawRoundRect(PlasmaColors.Surface4, topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(PlasmaShape.Md.toPx()), style = Stroke(stroke, pathEffect = dash))
    }, contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextTertiary)
    }
}

/**
 * Dialog (8.15, dialog-resume.html): opaque `surface1`, 1 dp `surface3` edge, no shadow or blur (6.1);
 * headline, text and a row of actions on the left. The caller dims the screen under it and handles Back.
 */
@Composable
fun DialogCard(title: String, modifier: Modifier = Modifier, body: String? = null, content: @Composable ColumnScope.() -> Unit = {},
               actions: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(PlasmaShape.Lg)
    Column(modifier.width(PlasmaSize.Dialog).background(PlasmaColors.Surface1, shape)
        .border(PlasmaSize.FocusWidth / 2, PlasmaColors.Surface3, shape).padding(PlasmaSpace.x6),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary) }
        content()
        Row(Modifier.padding(top = PlasmaSpace.x3), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), content = actions)
    }
}

/**
 * Dangerous confirmation (18-design-system.md 8.15, dialog-clear-history.html / dialog-reset-reco.html):
 * the card of [DialogCard] with a danger icon beside the headline, a red destructive action,
 * «Отмена» in focus and Back cancels. The only dim is `bg` 70 % under the card; no window animation.
 * One component for history and settings (A59-P4): the caller passes the labels in the profile language.
 */
@Composable
fun DangerDialog(title: String, body: String, confirm: String, cancel: String,
                 onCancel: () -> Unit, onConfirm: () -> Unit, icon: PlasmaIcon = PlasmaIcon.Info) {
    val cancelFocus = remember { FocusRequester() }
    var confirmFocused by remember { mutableStateOf(false) }
    RegisterModal()
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setWindowAnimations(0)
            // The only dim is the `bg` 70 % below (8.15); the system one would add to it.
            window?.setDimAmount(0f)
        }
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.DialogDim)),
            contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(PlasmaShape.Lg)
            Column(Modifier.width(PlasmaSize.Dialog).background(PlasmaColors.Surface1, shape)
                .border(PlasmaSize.FocusWidth / 2, PlasmaColors.Surface3, shape).padding(PlasmaSpace.x6),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    PlasmaIconImage(icon, tint = PlasmaColors.Danger)
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                }
                Text(body, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
                Row(Modifier.padding(top = PlasmaSpace.x3), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                    Button(onClick = onCancel, modifier = Modifier.focusRequester(cancelFocus)) { Text(cancel) }
                    GhostButton(onClick = onConfirm, modifier = Modifier.onFocusChanged { confirmFocused = it.isFocused }) {
                        // The white focus fill keeps the dark content colour, like the context menu.
                        Text(confirm, color = if (confirmFocused) Color.Unspecified else PlasmaColors.Danger)
                    }
                }
            }
        }
        RequestFocusOnShow(cancelFocus)
    }
}

/** Optional toast action. The caller can route a shortcut to the same callback. */
data class ToastAction(val label: String, val onClick: () -> Unit)

/** Toast (7.7). Showing it leaves focus on the active control. Action toasts last four seconds. */
@Composable
fun Toast(message: String, onTimeout: () -> Unit, modifier: Modifier = Modifier, action: ToastAction? = null) {
    val timeout = androidx.compose.runtime.rememberUpdatedState(onTimeout)
    androidx.compose.runtime.LaunchedEffect(message, action?.label) {
        kotlinx.coroutines.delay(if (action == null) PlasmaMotion.ToastMs else 4_000L)
        timeout.value()
    }
    val shape = RoundedCornerShape(PlasmaShape.Lg)
    Box(
        modifier.fillMaxSize().padding(end = if (action == null) PlasmaSpace.Zero else PlasmaSpace.SafeEnd,
            bottom = if (action == null) PlasmaSpace.x10 else PlasmaSpace.x8 + PlasmaSpace.x1),
        contentAlignment = if (action == null) Alignment.BottomCenter else Alignment.BottomEnd,
    ) {
        if (action == null) Text(
            message, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextPrimary,
            modifier = Modifier.widthIn(max = PlasmaSize.StateColumn).background(PlasmaColors.Surface1, shape)
                .padding(horizontal = PlasmaSpace.x6, vertical = PlasmaSpace.x4),
        ) else Row(
            Modifier.widthIn(max = PlasmaSize.StateColumn).background(PlasmaColors.Surface1, shape)
                .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x2),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlasmaIconImage(PlasmaIcon.Check, tint = PlasmaColors.Success)
            Text(message, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextPrimary)
            OutlinedButton(onClick = action.onClick) { Text(action.label) }
        }
    }
}

package app.plasmatv.tv.ui.components

import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.Button
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.withFrameNanos
import app.plasmatv.design.*
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.UserMessage
import app.plasmatv.tv.ui.localized
import app.plasmatv.tv.ui.profile.rememberProfileText

/** Fallback loading text for areas without a skeleton of their own; skeletons are preferred (7.7). */
@Composable
fun LoadingView(text: String? = null, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text ?: rememberProfileText()(R.string.tv_settings_loading), style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextSecondary)
    }
}

/**
 * Error state (8.14): what failed, the reason in plain words and up to three actions. The icon follows
 * the cause ([UserMessage.icon], state-*.html); the first action fixes the problem and takes focus:
 * Настройки when the fix is there, otherwise Повторить; the settings section is offered when it may
 * help ([UserMessage.settingsLabel]), and «Найти в сети» between them for a TorrServer that is off
 * (state-torrserver-error.html: Повторить · Найти в сети · Настройки TorrServer).
 */
@Composable
fun ErrorView(
    message: UserMessage,
    onRetry: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    title: String? = null,
    /** «Найти в сети» (8.14): the quick fix between Повторить and the settings. */
    onDiscover: (() -> Unit)? = null,
    discoverLabel: String? = null,
    /** Next ranked torrent candidate after a failed automatic pick. */
    nextLabel: String? = null,
    onNext: (() -> Unit)? = null,
    /** False for an error inside one area of a screen: it must not pull focus from where the user is. */
    takeFocus: Boolean = true,
) {
    val focus = remember { FocusRequester() }
    val text = rememberProfileText()
    val shown = message.localized(LocalUiLanguage.current)
    val settingsFirst = onOpenSettings != null && shown.fixInSettings
    val settingsLabel = shown.settingsLabel ?: text(R.string.state_settings)
    val heading = title ?: shown.title ?: text(if (shown.fixInSettings) R.string.state_error_need_setup else R.string.state_error_title)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ContentState(heading, Modifier.padding(PlasmaSpace.x6), body = shown.text, icon = shown.icon ?: PlasmaIcon.Error, tone = shown.tone) {
            // All secondary: the white focus marks the suggested action (player-error.html, state-*.html).
            // The first button of the mockup order has the focus (8.14).
            var focused = false
            if (settingsFirst) {
                OutlinedButton(onClick = onOpenSettings!!, modifier = Modifier.focusRequester(focus)) { Text(settingsLabel) }
                focused = true
            }
            if (onRetry != null) {
                OutlinedButton(onClick = onRetry, modifier = if (!focused) Modifier.focusRequester(focus) else Modifier) { Text(text(R.string.state_retry)) }
                focused = true
            }
            if (nextLabel != null && onNext != null) {
                OutlinedButton(onClick = onNext, modifier = if (!focused) Modifier.focusRequester(focus) else Modifier) { Text(nextLabel) }
                focused = true
            }
            if (onDiscover != null && discoverLabel != null) {
                OutlinedButton(onClick = onDiscover, modifier = if (!focused) Modifier.focusRequester(focus) else Modifier) { Text(discoverLabel) }
                focused = true
            }
            if (!settingsFirst && onOpenSettings != null && shown.settingsLabel != null) {
                OutlinedButton(onClick = onOpenSettings, modifier = if (!focused) Modifier.focusRequester(focus) else Modifier) { Text(settingsLabel) }
                focused = true
            }
            if (secondaryLabel != null && onSecondary != null) {
                OutlinedButton(onClick = onSecondary, modifier = if (!focused) Modifier.focusRequester(focus) else Modifier) { Text(secondaryLabel) }
            }
        }
    }
    if (takeFocus) LaunchedEffect(message) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}

/** Nothing to show (8.14): what is empty, what will appear here and an optional action. */
@Composable
fun EmptyView(title: String, text: String?, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null,
              icon: PlasmaIcon = PlasmaIcon.Find, secondaryLabel: String? = null, onSecondary: (() -> Unit)? = null,
              /** Root screens with nothing else to focus give the action the focus. */
              takeFocus: Boolean = false) {
    val focus = remember { FocusRequester() }
    Box(modifier.fillMaxWidth().padding(vertical = PlasmaSpace.x10), contentAlignment = Alignment.Center) {
        ContentState(title, body = text, icon = icon) {
            if (actionLabel != null && onAction != null) OutlinedButton(onClick = onAction, modifier = Modifier.focusRequester(focus)) { Text(actionLabel) }
            if (secondaryLabel != null && onSecondary != null) GhostButton(onClick = onSecondary) { Text(secondaryLabel) }
        }
    }
    if (takeFocus && actionLabel != null && onAction != null) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}

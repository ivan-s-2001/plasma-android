package app.plasmatv.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.plasmatv.design.DangerDialog
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText

/** Whether «Отключить провайдера?» is on screen. Not saved: a recreated activity asks again. */
internal class SyncDisconnectState {
    var isOpen by mutableStateOf(false)
        private set

    fun request() { isOpen = true }

    fun cancel() { isOpen = false }

    /** Runs [disconnect] once per opened dialog: a repeated OK finds it closed. */
    fun confirm(disconnect: () -> Unit) {
        if (!isOpen) return
        isOpen = false
        disconnect()
    }
}

/** Lets a long server name wrap after «-» and «.» instead of in the middle of a word. */
internal fun wrappableName(name: String): String = name.replace(Regex("[-.](?=\\p{L})"), "$0\u200B")

/**
 * Dangerous action (18-design-system.md 8.15, dialog-clear-history.html): the shared
 * [app.plasmatv.design.DangerDialog] with a `danger` icon at the title and a `danger` action text;
 * «Отмена» has the initial focus and Back cancels. No appearance animation.
 */
@Composable
internal fun SyncDisconnectDialog(provider: String, onCancel: () -> Unit, onConfirm: () -> Unit,
                                   body: Int = R.string.sync_disconnect_body) {
    val copy = rememberProfileText()
    val name = wrappableName(provider)
    DangerDialog(copy(R.string.sync_disconnect_title, name), copy(body, name), copy(R.string.sync_disconnect_confirm),
        copy(R.string.sync_disconnect_cancel), onCancel, onConfirm, icon = PlasmaIcon.Info)
}
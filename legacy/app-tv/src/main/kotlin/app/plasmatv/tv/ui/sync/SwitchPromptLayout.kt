package app.plasmatv.tv.ui.sync

import androidx.annotation.StringRes
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.DatasetSwitchPrompt

/**
 * REV-SYNC P1-1: the mandatory dialog's answer actions as pure logic (unit-tested). The dialog is
 * [app.plasmatv.design.PlasmaSize.Dialog] wide (440 dp), and the longest RU/EN labels («Взять данные
 * из облака» / «Оставить данные этого телевизора» / «Take the data from the cloud» / «Keep this TV's
 * data») do not fit one `Row` — «Повторить» got zero width on tv34. The actions stack vertically (one
 * button per row, full width), so every action stays visible and arrow-reachable in both locales.
 */
internal enum class SwitchAction { CLOUD, LOCAL, RETRY, SIGN_IN, DISCONNECT }
internal enum class RecoveryFocusTarget { SIGN_IN, CANCEL, RETRY }

/** Focus target of the sign-in recovery step: «Отмена» during loading/QR, «Повторить» on error, else «Войти снова». */
internal fun recoveryFocusTarget(
    signingIn: Boolean,
    loadingAfterSignIn: Boolean,
    hasError: Boolean = false,
): RecoveryFocusTarget = when {
    loadingAfterSignIn -> RecoveryFocusTarget.CANCEL
    hasError -> RecoveryFocusTarget.RETRY
    signingIn -> RecoveryFocusTarget.CANCEL
    else -> RecoveryFocusTarget.SIGN_IN
}

/** Maps a route key of [DatasetSwitchPrompt.State] to [ChoiceProvider] for [DatasetChoiceSheet]. */
internal fun switchChoiceProvider(route: String): ChoiceProvider = when (route) {
    "google" -> ChoiceProvider.GOOGLE_DRIVE
    "onedrive" -> ChoiceProvider.ONEDRIVE
    "yandex" -> ChoiceProvider.YANDEX_DISK
    else -> ChoiceProvider.PLASMA_SYNC
}

/** The answer actions the dialog shows, top to bottom. RETRY only in FAILED — a failed answer keeps
 *  the window open so the transfer can be repeated («Повторить»). */
internal fun switchActions(state: DatasetSwitchPrompt.State): List<SwitchAction> = when {
    state.busy -> emptyList()
    state.needsSignIn -> listOf(SwitchAction.SIGN_IN, SwitchAction.DISCONNECT)
    state.phase == DatasetSwitchPrompt.Phase.FAILED -> listOf(SwitchAction.CLOUD, SwitchAction.LOCAL, SwitchAction.RETRY)
    else -> listOf(SwitchAction.CLOUD, SwitchAction.LOCAL)
}

/** Where the focus opens: the cloud answer by default, and «Повторить» as soon as an error appears —
 *  the retry is the way out of a failed answer. */
internal fun switchFocusTarget(state: DatasetSwitchPrompt.State): SwitchAction? =
    when {
        state.busy -> null
        state.needsSignIn -> SwitchAction.SIGN_IN
        state.phase == DatasetSwitchPrompt.Phase.FAILED -> SwitchAction.RETRY
        else -> SwitchAction.CLOUD
    }
/** SYNC-EMU: the name of a provider in the window follows the interface language. The route key
 *  comes from the watcher ([app.plasmatv.core.sync.ProviderStatus] id); the title string captured when
 *  the container was built is Russian and stays the fallback for a route this list does not know. */
@StringRes
internal fun switchTitleRes(route: String): Int? = when (route) {
    "google" -> R.string.profile_onb_google
    "onedrive" -> R.string.profile_onb_onedrive
    "yandex" -> R.string.profile_onb_yandex
    "plasma-sync" -> R.string.sync_plasma_name
    else -> null
}

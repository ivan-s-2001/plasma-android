package app.plasmatv.tv.ui.sync

import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.TransferProgress
import app.plasmatv.design.Footnote
import app.plasmatv.design.GhostButton
import app.plasmatv.design.OptionSheet
import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.SettingRow
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Both this TV and a provider hold user data: only the user decides which set replaces the other
 * (docs/14-sync.md). [confirm] is the answer; leaving the sheet answers nothing.
 */
internal class PendingChoice(
    val localDateMs: Long?,
    val remoteDateMs: Long?,
    val confirm: suspend (useRemote: Boolean) -> Unit,
)

/** Wording that names the provider; the rest of the sheet is the same for all of them. */
internal enum class ChoiceProvider(
    @StringRes val title: Int,
    @StringRes val hint: Int,
    @StringRes val remote: Int,
    @StringRes val connecting: Int,
) {
    GOOGLE_DRIVE(R.string.sync_provider_google_drive, R.string.sync_choice_hint_google,
        R.string.sync_choice_remote_google, R.string.sync_connecting_google),
    ONEDRIVE(R.string.profile_onb_onedrive, R.string.sync_choice_hint_onedrive,
        R.string.sync_choice_remote_onedrive, R.string.sync_connecting_onedrive),
    YANDEX_DISK(R.string.profile_onb_yandex, R.string.sync_choice_hint_yandex,
        R.string.sync_choice_remote_yandex, R.string.sync_connecting_yandex),
    PLASMA_SYNC(R.string.sync_plasma_name, R.string.sync_choice_hint_plasma,
        R.string.sync_choice_remote_plasma, R.string.sync_connecting_plasma),
}

/** Pure resource mapping for the transfer status line: counted progress when total is known, else connecting. */
internal fun transferStatusRes(provider: ChoiceProvider, progress: TransferProgress?): Pair<Int, List<Int>> =
    progress?.total?.let { R.string.sync_download_progress to listOf(progress.done, it) }
        ?: (provider.connecting to emptyList())

/** Localized error resource for a cloud storage [SyncError], shared by onboarding and the mandatory modal. */
@StringRes
internal fun cloudSyncErrorRes(reason: SyncError, service: CloudService): Int = when (reason) {
    SyncError.OFFLINE, SyncError.TIMEOUT -> service.errorNetwork
    SyncError.QUOTA -> service.errorQuota
    SyncError.AUTHORIZATION -> service.errorAuth
    SyncError.UPDATE_REQUIRED -> R.string.profile_onb_error_update
    SyncError.STALE_CHOICE -> R.string.profile_onb_error_stale
    SyncError.INITIAL_CHOICE_REQUIRED, SyncError.BOOTSTRAP_REQUIRED -> R.string.profile_onb_sync_choose
    SyncError.GENERATION_CONFLICT -> service.errorConflict
    SyncError.INVALID_DATA, SyncError.PENDING_LIMIT -> service.errorInvalid
    SyncError.HTTPS_REQUIRED -> R.string.sync_error_https_required
    SyncError.TEMPORARY_FAILURE, SyncError.STORAGE -> R.string.profile_onb_error_storage
}

/**
 * «Какие данные оставить?» (18-design-system 8.12, `settings-sync-choice.html`). Used both in Settings
 * (aligned [Alignment.CenterEnd], dismissible with «Отмена») and in the mandatory dataset-switch modal
 * (aligned [Alignment.Center], non-dismissible once the choice is shown). A null [choice] means the sets
 * are being compared or downloaded; [progress] names the counted work («Загружаем данные N из M») once
 * numbers arrive, falling back to [ChoiceProvider.connecting].
 */
@Composable
internal fun DatasetChoiceSheet(
    provider: ChoiceProvider,
    choice: PendingChoice?,
    busy: Boolean,
    error: String?,
    progress: TransferProgress? = null,
    onChoose: (useRemote: Boolean) -> Unit,
    onRetry: () -> Unit,
    onDismiss: (() -> Unit)?,
    alignment: Alignment = Alignment.CenterEnd,
    subtitleOverride: String? = null,
    showRetryWithChoice: Boolean = false,
    focusRetry: Boolean = false,
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
) {
    val copy = rememberProfileText()
    val cancel = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    var retryFocused by remember { mutableStateOf(false) }
    val dismissible = onDismiss != null
    LaunchedEffect(choice != null) {
        // The retry button is replaced by the two sets: never leave the focus nowhere.
        if (choice != null && retryFocused && dismissible) {
            retryFocused = false
            withFrameNanos { }
            runCatching { cancel.requestFocus() }
        }
    }
    LaunchedEffect(focusRetry, busy) {
        if (focusRetry && !busy) {
            withFrameNanos { }
            runCatching { retryFocus.requestFocus() }
        }
    }
    LaunchedEffect(busy, dismissible) {
        if (busy && dismissible && choice == null) {
            withFrameNanos { }
            runCatching { cancel.requestFocus() }
        }
    }
    OptionSheet(
        title = copy(if (choice == null) provider.title else R.string.sync_choice_title),
        onDismiss = onDismiss ?: {},
        subtitle = if (choice == null) null else (subtitleOverride ?: copy(provider.hint)),
        closeLabel = if (dismissible) copy(R.string.profile_cancel) else null,
        focusClose = dismissible && !focusRetry,
        initialFocus = if (focusRetry && !busy) retryFocus else null,
        bodySpacing = PlasmaSpace.SheetGap,
        headerGap = PlasmaSpace.x2,
        secondaryClose = true,
        closeFocus = cancel,
        alignment = alignment,
    ) {
        val statusLine = if (busy) {
            val (res, args) = transferStatusRes(provider, progress)
            if (args.isEmpty()) copy(res) else copy(res, *args.toTypedArray())
        } else null
        if (choice == null) {
            if (statusLine != null) {
                Text(statusLine, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            }
            if (!busy || retryFocused) OutlinedButton(onClick = onRetry, enabled = !busy,
                modifier = Modifier.focusRequester(retryFocus).onFocusChanged {
                    if (it.isFocused) retryFocused = true else if (!busy) retryFocused = false
                }) {
                Text(copy(R.string.sync_retry))
            }
        } else {
            if (statusLine != null) {
                Text(statusLine, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            }
            SettingRow(copy(provider.remote), choiceValue(copy, choice.remoteDateMs, R.string.sync_choice_replaces_tv),
                { onChoose(true) }, enabled = !busy, valueMaxLines = Int.MAX_VALUE)
            SettingRow(copy(R.string.sync_choice_local), choiceValue(copy, choice.localDateMs, R.string.sync_choice_replaces_all),
                { onChoose(false) }, enabled = !busy, valueMaxLines = Int.MAX_VALUE)
            if (showRetryWithChoice && !busy) {
                OutlinedButton(onClick = onRetry, modifier = Modifier.focusRequester(retryFocus)) {
                    Text(copy(R.string.sync_retry))
                }
            }
            Footnote(copy(R.string.sync_choice_footnote))
        }
        if (extraActionLabel != null && onExtraAction != null && !busy) {
            GhostButton(onClick = onExtraAction) { Text(extraActionLabel) }
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger) }
    }
}

private fun choiceValue(copy: ProfileText, dateMs: Long?, @StringRes consequence: Int): String {
    val date = dateMs?.let { relativeSyncDate(copy, it) } ?: copy(R.string.sync_choice_no_date)
    return copy(R.string.sync_choice_changed, date) + "\n" + copy(consequence)
}

/** How old a moment is, as 18-design-system 8.12 words it. */
internal sealed interface SyncMoment {
    data object Now : SyncMoment
    data class Minutes(val count: Int) : SyncMoment
    data class Today(val time: String) : SyncMoment
    data class Yesterday(val time: String) : SyncMoment
    data class Date(val text: String) : SyncMoment
}

internal fun syncMoment(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): SyncMoment {
    val minutes = (nowMs - ms) / 60_000
    val time = Instant.ofEpochMilli(ms).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    fun format(pattern: String) = DateTimeFormatter.ofPattern(pattern).format(time)
    return when {
        minutes < 1 -> SyncMoment.Now
        minutes < 60 -> SyncMoment.Minutes(minutes.toInt())
        time.toLocalDate() == today -> SyncMoment.Today(format("HH:mm"))
        time.toLocalDate() == today.minusDays(1) -> SyncMoment.Yesterday(format("HH:mm"))
        else -> SyncMoment.Date(format("dd.MM.yyyy HH:mm"))
    }
}

internal fun relativeSyncDate(copy: ProfileText, ms: Long, nowMs: Long = System.currentTimeMillis()): String =
    when (val moment = syncMoment(ms, nowMs)) {
        SyncMoment.Now -> copy(R.string.sync_date_now)
        is SyncMoment.Minutes -> copy(R.string.sync_date_minutes, moment.count)
        is SyncMoment.Today -> copy(R.string.sync_date_today, moment.time)
        is SyncMoment.Yesterday -> copy(R.string.sync_date_yesterday, moment.time)
        is SyncMoment.Date -> moment.text
    }

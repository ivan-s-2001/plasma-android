package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.core.sync.TransferProgress
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.DatasetSwitchPrompt
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mandatory dataset-switch modal layout, focus and DatasetChoiceSheet reuse tests.
 */
class SyncSwitchPromptLayoutTest {

    @Test fun `asking shows the two answers`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.ASKING)
        assertEquals(listOf(SwitchAction.CLOUD, SwitchAction.LOCAL), switchActions(state))
    }

    @Test fun `failed shows all three actions including retry`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.FAILED, error = SyncError.STORAGE)
        assertEquals(listOf(SwitchAction.CLOUD, SwitchAction.LOCAL, SwitchAction.RETRY), switchActions(state))
    }

    @Test fun `working hides actions and has no focus target`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.WORKING)
        assertEquals(emptyList<SwitchAction>(), switchActions(state))
        assertEquals(null, switchFocusTarget(state))
    }

    @Test fun `recovery focus stays on cancel during loading, retry on error, sign in initially`() {
        assertEquals(RecoveryFocusTarget.CANCEL,
            recoveryFocusTarget(signingIn = false, loadingAfterSignIn = true))
        assertEquals(RecoveryFocusTarget.RETRY,
            recoveryFocusTarget(signingIn = false, loadingAfterSignIn = false, hasError = true))
        assertEquals(RecoveryFocusTarget.SIGN_IN,
            recoveryFocusTarget(signingIn = false, loadingAfterSignIn = false))
        assertEquals(RecoveryFocusTarget.CANCEL,
            recoveryFocusTarget(signingIn = true, loadingAfterSignIn = false))
    }

    @Test fun `transfer status switches from connecting to counted progress as numbers arrive`() {
        assertEquals(R.string.sync_connecting_google to emptyList<Int>(),
            transferStatusRes(ChoiceProvider.GOOGLE_DRIVE, null))
        assertEquals(R.string.sync_connecting_google to emptyList<Int>(),
            transferStatusRes(ChoiceProvider.GOOGLE_DRIVE, TransferProgress(0, null)))
        assertEquals(R.string.sync_download_progress to listOf(1, 12),
            transferStatusRes(ChoiceProvider.GOOGLE_DRIVE, TransferProgress(1, 12)))
        assertEquals(R.string.sync_download_progress to listOf(9, 12),
            transferStatusRes(ChoiceProvider.GOOGLE_DRIVE, TransferProgress(9, 12)))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `mandatory modal five minute loading updates N of M without timeout, retries on error, and cancels cleanly`() = runTest {
        val progress = MutableStateFlow<TransferProgress?>(null)
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(DatasetSwitchPrompt.Waiting("google", "Google Диск", null, SyncError.AUTHORIZATION) {}),
            suppressed = false,
            networkAvailable = true,
        )
        val question = requireNotNull(prompt.state.value.question)
        var attempts = 0
        var linked = 0
        var cancelled = false
        val recovery = DataChoiceState(
            scope = backgroundScope,
            connect = {
                prompt.beginLoading(question)
                try {
                    attempts++
                    when (attempts) {
                        1 -> {
                            for (step in 1..5) {
                                delay(60_000L)
                                progress.value = TransferProgress(step, 5)
                            }
                            throw SyncFailure(SyncError.TIMEOUT)
                        }
                        2 -> {
                            try {
                                kotlinx.coroutines.awaitCancellation()
                            } finally {
                                cancelled = true
                            }
                        }
                        else -> null
                    }
                } finally {
                    prompt.endLoading(question)
                }
            },
            linked = { linked++ },
            progress = progress,
        )

        // Before sign-in completes, modal shows sign-in recovery (sheet model is null).
        assertNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value))

        // 1. Long 5-minute load stays busy past 60s with growing N of M in the mandatory modal sheet model.
        recovery.compare()
        runCurrent()
        val initial = requireNotNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value))
        assertTrue(initial.busy)
        assertTrue(initial.dismissible)
        assertEquals(R.string.sync_connecting_google to emptyList<Int>(),
            transferStatusRes(initial.provider, initial.progress))
        for (minute in 1..4) {
            advanceTimeBy(60_000L)
            runCurrent()
            val live = requireNotNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value))
            assertTrue("minute $minute stays busy without artificial timeout", live.busy)
            assertEquals(DatasetSwitchPrompt.Phase.WORKING, prompt.state.value.phase)
            assertEquals(TransferProgress(minute, 5), live.progress)
            assertEquals(R.string.sync_download_progress to listOf(minute, 5),
                transferStatusRes(live.provider, live.progress))
        }
        advanceTimeBy(60_000L)
        runCurrent()
        val failed = requireNotNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value))
        assertFalse(failed.busy)
        assertEquals(SyncError.TIMEOUT, failed.error)
        assertTrue(failed.focusRetry)
        assertTrue(failed.showContinueOffline)

        // 2. Retry starts again and user cancel aborts the running coroutine and returns to sign-in.
        recovery.compare()
        runCurrent()
        assertTrue(requireNotNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value)).busy)
        recovery.cancel()
        runCurrent()
        assertTrue("cancel must abort the running connect job", cancelled)
        assertNull(switchModalSheetModel(prompt.state.value, recovery.state.value, progress.value))

        // 3. Subsequent retry succeeds.
        recovery.compare()
        runCurrent()
        assertFalse(recovery.state.value.busy)
        assertNull(recovery.state.value.error)
        assertEquals(1, linked)
    }

    @Test fun `plasma sync modal exposes counted block progress when total is known`() = runTest {
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(DatasetSwitchPrompt.Waiting("plasma-sync", "Plasma Sync", "g-plasma") {}),
            suppressed = false,
            networkAvailable = true,
        )
        val sheet = requireNotNull(switchModalSheetModel(
            state = prompt.state.value,
            recovery = null,
            routeProgress = TransferProgress(2, 8),
        ))
        assertEquals(ChoiceProvider.PLASMA_SYNC, sheet.provider)
        assertEquals(TransferProgress(2, 8), sheet.progress)
        assertEquals(R.string.sync_download_progress to listOf(2, 8),
            transferStatusRes(sheet.provider, sheet.progress))
        assertFalse(sheet.dismissible)
    }

    @Test fun `switch prompt reuses centered DatasetChoiceSheet and DataChoiceState with live progress and no timer`() {
        val root = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
        val source = File(root, "app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt").readText()
        assertTrue("modal must reuse DatasetChoiceSheet", source.contains("DatasetChoiceSheet("))
        assertTrue("modal must reuse DataChoiceState", source.contains("DataChoiceState("))
        assertTrue("modal must align DatasetChoiceSheet to Center", source.contains("alignment = Alignment.Center"))
        assertTrue("modal must wire model progress into DatasetChoiceSheet", source.contains("progress = sheet.progress"))
        assertTrue("modal must wire plasmaSync downloadProgress", source.contains("container.plasmaSync.downloadProgress"))
        assertTrue("reauth must keep waitForNewGrant = true", source.contains("waitForNewGrant = true"))
        assertTrue("recovery focus must guard detached requester", source.contains("runCatching { focus.requestFocus() }"))
        assertFalse("modal must never hardcode progress = null", Regex("""progress\s*=\s*null""").containsMatchIn(source))
        assertFalse("modal must have no delay timer of any form", Regex("""\bdelay\s*\(""").containsMatchIn(source))
        assertFalse("custom Canvas spinner must be removed", source.contains("Canvas("))
        assertFalse("duplicate loadingAfterSignIn must be removed", source.contains("var loadingAfterSignIn"))
        assertFalse("duplicate recoveryError state must be removed", source.contains("var recoveryError"))
        assertFalse("duplicate retryJob must be removed", source.contains("retryJob"))
        assertFalse("signInTimedOut must be removed", source.contains("signInTimedOut"))
        assertFalse("timeout string must be removed", source.contains("sync_switch_loading_timeout"))
    }

    @Test fun `authorization failure replaces data actions with login and disconnect`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.FAILED,
            question = DatasetSwitchPrompt.QuestionId(null, "google", 1), error = SyncError.AUTHORIZATION)
        assertEquals(listOf("SIGN_IN", "DISCONNECT"), switchActions(state).map { it.name })
        assertEquals(SwitchAction.SIGN_IN, switchFocusTarget(state))
    }

    @Test fun `focus opens on the cloud answer`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.ASKING)
        assertEquals(SwitchAction.CLOUD, switchFocusTarget(state))
    }

    @Test fun `focus moves to retry when the error appears`() {
        val state = DatasetSwitchPrompt.State(phase = DatasetSwitchPrompt.Phase.FAILED, error = SyncError.STORAGE)
        assertEquals(SwitchAction.RETRY, switchFocusTarget(state))
    }

    /** SYNC-EMU: названия облаков в окне — локализованные ресурсы по ключу маршрута. */
    @Test fun `route titles come from localized resources`() {
        assertEquals(app.plasmatv.tv.R.string.profile_onb_google, switchTitleRes("google"))
        assertEquals(app.plasmatv.tv.R.string.profile_onb_onedrive, switchTitleRes("onedrive"))
        assertEquals(app.plasmatv.tv.R.string.profile_onb_yandex, switchTitleRes("yandex"))
        assertEquals(app.plasmatv.tv.R.string.sync_plasma_name, switchTitleRes("plasma-sync"))
        assertEquals(null, switchTitleRes("unknown"))
    }

    @Test fun `route maps to matching ChoiceProvider`() {
        assertEquals(ChoiceProvider.GOOGLE_DRIVE, switchChoiceProvider("google"))
        assertEquals(ChoiceProvider.ONEDRIVE, switchChoiceProvider("onedrive"))
        assertEquals(ChoiceProvider.YANDEX_DISK, switchChoiceProvider("yandex"))
        assertEquals(ChoiceProvider.PLASMA_SYNC, switchChoiceProvider("plasma-sync"))
    }
}

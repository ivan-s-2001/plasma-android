package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.tv.data.sync.syncErrorReason
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A48, п.5 (основание: ревью W2-a34, P3 — онбординг и настройки дублировали управление листами):
 * общая модель — один маппинг ошибки, отмена и повтор одной операции; оба экрана зовут её,
 * своих копий маппинга у них больше нет.
 */
class SyncSheetStateTest {
    private fun root(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String) = File(root(), path).readText()

    @Test fun `every failure maps to its single sync reason`() {
        assertEquals(SyncError.AUTHORIZATION, syncErrorReason(SyncFailure(SyncError.AUTHORIZATION)))
        assertEquals(SyncError.GENERATION_CONFLICT, syncErrorReason(SyncFailure(SyncError.GENERATION_CONFLICT)))
        assertEquals(SyncError.TIMEOUT, syncErrorReason(SocketTimeoutException()))
        assertEquals(SyncError.OFFLINE, syncErrorReason(IOException()))
        assertEquals(SyncError.STORAGE, syncErrorReason(IllegalStateException()))
    }

    @Test fun `a second run is rejected while busy and the error clears on the next run`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = SyncSheetHost(scope)
            val gate = CompletableDeferred<Unit>()
            var runs = 0
            host.run { runs++; gate.await() }
            assertEquals(1, runs)
            assertTrue("пока операция идёт, хост занят", host.busy.value)
            host.run { runs++ }
            assertEquals("повтор при занятом хосте отклонён", 1, runs)
            gate.complete(Unit)
            assertFalse(host.busy.value)
            assertNull(host.error.value)
            host.run { throw IOException() }
            assertEquals("ошибка упавшей операции дошла до состояния", SyncError.OFFLINE, host.error.value)
            host.run { }
            assertNull("повтор после ошибки стартует с чистым состоянием", host.error.value)
            assertFalse(host.busy.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `cancel stops the operation and keeps cancellation out of the error`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = SyncSheetHost(scope)
            val started = CompletableDeferred<Unit>()
            host.run { started.complete(Unit); awaitCancellation() }
            withTimeout(5_000) { started.await() }
            assertTrue(host.busy.value)
            host.cancel()
            withTimeout(5_000) { while (host.busy.value) delay(10) }
            assertNull("отмена не превращается в ошибку хранилища", host.error.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `a cancelled operation finishing late does not release a newer operation`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = SyncSheetHost(scope)
            val oldStarted = CompletableDeferred<Unit>()
            val oldRelease = CompletableDeferred<Unit>()
            val oldFinished = CompletableDeferred<Unit>()
            // The old operation ignores cancellation for a while (a non-cancellable cleanup).
            host.run {
                try { oldStarted.complete(Unit); awaitCancellation() }
                finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { oldRelease.await() }; oldFinished.complete(Unit) }
            }
            withTimeout(5_000) { oldStarted.await() }
            host.cancel()
            assertFalse("закрытие листа сразу освобождает хост", host.busy.value)
            val newGate = CompletableDeferred<Unit>()
            host.run { newGate.await() }
            assertTrue(host.busy.value)
            oldRelease.complete(Unit)
            withTimeout(5_000) { oldFinished.await() }
            delay(50)
            assertTrue("поздний конец старой операции не снимает занятость новой", host.busy.value)
            newGate.complete(Unit)
            withTimeout(5_000) { while (host.busy.value) delay(10) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun `both screens run through the shared host and keep no copy of the mapping`() {
        val onboarding = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt")
        assertTrue("онбординг использует общий хост", onboarding.contains("SyncSheetHost(scope)"))
        assertFalse("копия маппинга ошибки удалена из онбординга",
            onboarding.contains("is SocketTimeoutException -> SyncError.TIMEOUT"))
        assertFalse("собственный busy удалён из онбординга", onboarding.contains("var busy by remember"))

        val settings = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt")
        assertTrue("настройки используют общий хост", settings.contains("SyncSheetHost(scope)"))
        assertFalse("копия маппинга ошибки удалена из настроек",
            settings.contains("is SocketTimeoutException -> SyncError.TIMEOUT"))
        assertFalse("собственный busy удалён из настроек", settings.contains("var busy by remember"))
    }
}
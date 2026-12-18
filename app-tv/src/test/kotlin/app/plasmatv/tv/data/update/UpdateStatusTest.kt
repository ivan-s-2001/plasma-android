package app.plasmatv.tv.data.update

import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

private class StatusPreferences : UpdatePreferences {
    override var checkedAt = 0L
    override var dismissed: String? = null
    override var pending: String? = null
    override var automatic = true
}

/** «О приложении»: the manual check, its status line and the switch of automatic checks. */
class UpdateStatusTest {
    private val directory = Files.createTempDirectory("update-status").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val preferences = StatusPreferences()
    private var time = 100 * DAY
    private var requests = 0
    private var response: String? = release("0.2.0")

    @After fun cleanUp() {
        scope.cancel()
        directory.deleteRecursively()
    }

    private fun release(version: String) = """{"tag_name":"v$version","assets":[{"name":"tv-universal.apk","size":3,
        "browser_download_url":"https://github.com/plasma-media/plasma-android/releases/download/v$version/tv-universal.apk"}]}"""

    private fun repository() = UpdateRepository(
        preferences,
        UpdateChecker { requests++; response ?: throw IOException() },
        ApkDownloader(directory, ApkTransport { _, _, _ -> }),
        scope, "0.1.0", "x86", now = { time }, io = Dispatchers.Unconfined,
    )

    private fun settle() = runBlocking { withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() } }
    private fun UpdateRepository.checked() = also { checkNow(); settle() }
    private fun UpdateRepository.home() = also { onHome(); settle() }

    @Test fun nothingNewerIsReportedAndRecorded() {
        response = release("0.1.0")
        val repository = repository().checked()
        assertEquals(UpdateStatus.UpToDate, repository.status.value)
        assertNull(repository.offer.value)
        assertEquals(time, preferences.checkedAt)
    }

    @Test fun newerVersionIsOfferedEvenAfterLater() {
        preferences.dismissed = "0.2.0"
        val repository = repository().checked()
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository.status.value)
        assertEquals(Version(0, 2, 0), repository.offer.value?.update?.version)
    }

    @Test fun failedCheckIsReportedAndNotRecorded() {
        response = null
        val repository = repository().checked()
        assertEquals(UpdateStatus.Failed, repository.status.value)
        assertEquals(0L, preferences.checkedAt)
        assertNull(repository.offer.value)
    }

    @Test fun manualCheckIgnoresTheTwelveHourInterval() {
        val repository = repository().home()
        assertEquals(1, requests)
        time += 1
        repository.checked()
        assertEquals(2, requests)
    }

    @Test fun statusStartsUnknownAndFollowsWhatWasFoundAfterRestart() {
        assertEquals(UpdateStatus.Unknown, repository().status.value)
        repository().checked()
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository().status.value)
        response = release("0.1.0")
        time += 1
        repository().checked()
        assertEquals(UpdateStatus.UpToDate, repository().status.value)
    }

    @Test fun withoutAutomaticChecksHomeAsksNothingAndOffersNothing() {
        preferences.automatic = false
        val repository = repository().home()
        assertEquals(0, requests)
        assertNull(repository.offer.value)
        // A saved offer is not shown either: the switch is off.
        preferences.automatic = true
        repository().home()
        preferences.automatic = false
        assertNull(repository().home().offer.value)
    }

    @Test fun turningAutomaticChecksBackOnLetsHomeCheck() {
        val repository = repository()
        repository.setAutomatic(false)
        repository.home()
        assertEquals(0, requests)
        repository.setAutomatic(true)
        assertTrue(repository.automatic.value)
        assertNotNull(repository.home().offer.value)
        assertEquals(1, requests)
    }

    @Test fun secondPressWhileCheckingIsIgnored() {
        val gate = CompletableDeferred<Unit>()
        val repository = UpdateRepository(preferences, UpdateChecker { requests++; gate.await(); release("0.1.0") },
            ApkDownloader(directory, ApkTransport { _, _, _ -> }), scope, "0.1.0", "x86", now = { time }, io = Dispatchers.Unconfined)
        repository.checkNow()
        repository.checkNow()
        assertEquals(UpdateStatus.Checking, repository.status.value)
        gate.complete(Unit)
        settle()
        assertEquals(1, requests)
        assertEquals(UpdateStatus.UpToDate, repository.status.value)
    }

    @Test fun statusKeepsTheVersionHiddenByLaterAfterRestart() {
        val first = repository().checked()
        first.later()
        assertNull(first.offer.value)
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository().status.value)
        // The hidden version is not offered again, only reported.
        assertNull(repository().home().offer.value)
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository().status.value)
    }

    /** First request is the slow one from home; any later request would see 0.2.0. */
    private fun slowHome(gate: CompletableDeferred<Unit>, firstAnswer: String?): UpdateRepository {
        var calls = 0
        return UpdateRepository(preferences,
            UpdateChecker { requests++; if (calls++ == 0) { gate.await(); firstAnswer ?: throw IOException() } else release("0.2.0") },
            ApkDownloader(directory, ApkTransport { _, _, _ -> }), scope, "0.1.0", "x86", now = { time }, io = Dispatchers.Unconfined)
    }

    private fun assertStatusMatchesOffer(repository: UpdateRepository) {
        val offered = repository.offer.value?.update?.version
        val saved = preferences.pending != null
        when (val status = repository.status.value) {
            is UpdateStatus.Available -> {
                assertEquals(status.version, offered)
                assertTrue(saved)
            }
            else -> {
                assertNull(offered)
                assertFalse(saved)
            }
        }
    }

    @Test fun manualPressDuringAutomaticCheckLeavesStatusOfferAndSavedAnswerAgreeing() {
        val gate = CompletableDeferred<Unit>()
        val repository = slowHome(gate, release("0.1.0"))
        repository.onHome()
        assertEquals(UpdateStatus.Checking, repository.status.value)
        repository.checkNow()
        gate.complete(Unit)
        settle()
        assertStatusMatchesOffer(repository)
        assertNotEquals(UpdateStatus.Checking, repository.status.value)
    }

    @Test fun manualPressDuringAutomaticCheckOffersAHiddenVersion() {
        preferences.dismissed = "0.2.0"
        val gate = CompletableDeferred<Unit>()
        val repository = slowHome(gate, release("0.2.0"))
        repository.onHome()
        repository.checkNow()
        gate.complete(Unit)
        settle()
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository.status.value)
        assertEquals(Version(0, 2, 0), repository.offer.value?.update?.version)
    }

    /** The press lands after the automatic check read its flag and before it published (REV-A59-P3-2, finding 1). */
    @Test fun manualPressWhileTheAutomaticResultIsBeingPublishedStillGivesAManualResult() {
        preferences.dismissed = "0.2.0"
        var repository: UpdateRepository? = null
        var clock = 0
        repository = UpdateRepository(preferences, UpdateChecker { requests++; release("0.2.0") },
            ApkDownloader(directory, ApkTransport { _, _, _ -> }), scope, "0.1.0", "x86",
            now = { if (++clock == 2) repository?.checkNow(); time }, io = Dispatchers.Unconfined)
        repository.onHome()
        settle()
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository.status.value)
        assertEquals(Version(0, 2, 0), repository.offer.value?.update?.version)
    }

    @Test fun manualPressAfterTheAutomaticCheckFinishedStartsItsOwnCheck() {
        preferences.dismissed = "0.2.0"
        val repository = repository().home()
        assertNull(repository.offer.value)
        repository.checkNow()
        settle()
        assertEquals(2, requests)
        assertEquals(Version(0, 2, 0), repository.offer.value?.update?.version)
    }

    @Test fun automaticCheckHidesAVersionHiddenByLaterWithoutAManualPress() {
        preferences.dismissed = "0.2.0"
        val gate = CompletableDeferred<Unit>()
        val repository = slowHome(gate, release("0.2.0"))
        repository.onHome()
        gate.complete(Unit)
        settle()
        assertEquals(UpdateStatus.Available(Version(0, 2, 0)), repository.status.value)
        assertNull(repository.offer.value)
    }

    @Test fun failedAutomaticCheckGivesBackTheOldStatusUnlessTheUserAsked() {
        val quiet = CompletableDeferred<Unit>()
        val repository = slowHome(quiet, null)
        repository.onHome()
        quiet.complete(Unit)
        settle()
        assertEquals(UpdateStatus.Unknown, repository.status.value)

        val asked = CompletableDeferred<Unit>()
        val pressed = slowHome(asked, null)
        pressed.onHome()
        pressed.checkNow()
        asked.complete(Unit)
        settle()
        assertEquals(UpdateStatus.Failed, pressed.status.value)
    }

    @Test fun automaticCheckAfterAManualOneDoesNotAskAgain() {
        val gate = CompletableDeferred<Unit>()
        val repository = slowHome(gate, release("0.1.0"))
        repository.checkNow()
        repository.onHome()
        gate.complete(Unit)
        settle()
        assertEquals(1, requests)
        assertEquals(UpdateStatus.UpToDate, repository.status.value)
    }

    private companion object { const val DAY = 24 * 60 * 60 * 1000L }
}

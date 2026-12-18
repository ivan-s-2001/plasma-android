package app.plasmatv.tv.data.update

import app.plasmatv.tv.ui.update.updateSummary
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

private class MemoryPreferences : UpdatePreferences {
    override var checkedAt = 0L
    override var dismissed: String? = null
    override var pending: String? = null
    override var automatic = true
}

class UpdateRepositoryTest {
    private val directory = Files.createTempDirectory("update-repository").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val preferences = MemoryPreferences()
    private var time = 100 * DAY
    private var requests = 0
    private var downloads = 0
    private var response: String? = release("0.2.0")
    private var transfer: suspend (File) -> Unit = { it.writeText("abc") }

    @After fun cleanUp() {
        scope.cancel()
        directory.deleteRecursively()
    }

    private fun release(version: String) = """{"tag_name":"v$version","assets":[{"name":"tv-universal.apk","size":3,
        "browser_download_url":"https://github.com/plasma-media/plasma-android/releases/download/v$version/tv-universal.apk"}]}"""

    /** A new instance over the same preferences and directory is a new process. */
    private fun repository(current: String = "0.1.0") = UpdateRepository(
        preferences,
        UpdateChecker { requests++; response ?: throw IOException() },
        ApkDownloader(directory, ApkTransport { _, file, _ -> downloads++; transfer(file) }),
        scope, current, "x86", now = { time }, io = Dispatchers.Unconfined,
    )

    /** `Unconfined` still hops through the real IO dispatcher inside the checker and downloader. */
    private fun UpdateRepository.await(condition: (UpdateOffer?) -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!condition(offer.value)) delay(5) }
        offer.value
    }

    /** [UpdateRepository.onHome] and wait for its whole job, including the «nothing to offer» outcome. */
    private fun UpdateRepository.start() = also {
        it.onHome()
        runBlocking { withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() } }
    }

    private fun downloaded() = repository().start().also {
        it.download()
        it.await { offer -> offer?.stage is UpdateStage.Ready }
    }

    @Test fun offerStaysInRepositoryAndHomeChecksOnce() {
        val repository = repository().start()
        repository.start() // home recomposed or activity recreated
        assertEquals(Version(0, 2, 0), repository.offer.value?.update?.version)
        assertEquals(1, requests)
        assertEquals(time, preferences.checkedAt)
    }

    @Test fun failedCheckIsNotRecorded() {
        for (failure in listOf(null, "malformed", """{"tag_name":"nightly"}""")) {
            response = failure
            assertNull(repository().start().offer.value)
            assertEquals(0L, preferences.checkedAt)
        }
        response = release("0.2.0")
        assertNotNull(repository().start().offer.value)
        assertEquals(4, requests)
    }

    @Test fun cancelledCheckIsNotRecorded() {
        val repository = UpdateRepository(preferences, UpdateChecker { awaitCancellation() },
            ApkDownloader(directory, ApkTransport { _, _, _ -> }), scope, "0.1.0", "x86", now = { time },
            io = Dispatchers.Unconfined)
        repository.onHome()
        scope.cancel()
        assertEquals(0L, preferences.checkedAt)
    }

    @Test fun unansweredOfferSurvivesRestartWithoutNewRequest() {
        repository().start()
        time += DAY / 2 - 1
        assertEquals(Version(0, 2, 0), repository().start().offer.value?.update?.version)
        assertEquals(1, requests)
    }

    @Test fun checksAgainAfterTwelveHours() {
        response = release("0.1.0")
        assertNull(repository().start().offer.value)
        response = release("0.2.0")
        time += DAY / 2 - 1
        assertNull(repository().start().offer.value)
        assertEquals(1, requests)
        time += 1
        assertNotNull(repository().start().offer.value)
        assertEquals(2, requests)
    }

    @Test fun savedOfferIsUsedWhenDueCheckFails() {
        repository().start()
        time += DAY
        response = null
        assertNotNull(repository().start().offer.value)
        assertEquals(100 * DAY, preferences.checkedAt)
    }

    @Test fun savedOfferIsDroppedAfterUpdating() {
        repository().start()
        assertNull(repository(current = "0.2.0").start().offer.value)
        assertNull(preferences.pending)
    }

    @Test fun backOnlyClosesTheDialog() {
        val repository = repository().start()
        repository.close()
        repository.start()
        assertNull(repository.offer.value)
        assertNull(preferences.dismissed)
        assertNotNull(repository().start().offer.value)
    }

    @Test fun laterHidesVersionUntilANewerOne() {
        repository().start().later()
        assertEquals("0.2.0", preferences.dismissed)
        time += DAY
        assertNull(repository().start().offer.value)
        response = release("0.3.0")
        time += DAY
        assertEquals(Version(0, 3, 0), repository().start().offer.value?.update?.version)
    }

    @Test fun installerOpensOnlyWhenAsked() {
        val repository = downloaded()
        // Nothing launches by itself: a background download waits for the resumed screen.
        assertEquals(UpdateStage.Ready(File(directory, "update.apk")), repository.offer.value?.stage)
        var opened = 0
        repository.install(allowed = true) { opened++; true }
        assertEquals(1, opened)
        assertNull(repository.offer.value)
        assertNull(preferences.dismissed)
        assertNull(preferences.pending)
    }

    @Test fun permissionKeepsDownloadedFile() {
        val repository = downloaded()
        repository.install(allowed = false) { fail("Not allowed yet"); true }
        assertTrue(repository.offer.value?.stage is UpdateStage.Permission)
        repository.settingsUnavailable()
        assertEquals(InstallError.Settings, (repository.offer.value?.stage as UpdateStage.Ready).error)
        repository.install(allowed = false) { true }
        repository.install(allowed = true) { true }
        assertNull(repository.offer.value)
        assertEquals(1, downloads)
    }

    @Test fun installerRetryDoesNotDownloadAgain() {
        val repository = downloaded()
        repository.install(allowed = true) { false }
        assertEquals(InstallError.Installer, (repository.offer.value?.stage as UpdateStage.Ready).error)
        var retried: File? = null
        repository.install(allowed = true) { retried = it; true }
        assertEquals("abc", retried?.readText())
        assertEquals(1, downloads)
    }

    @Test fun clearedCacheOffersDownloadAgain() {
        val repository = downloaded()
        File(directory, "update.apk").delete()
        repository.install(allowed = true) { fail("No file"); true }
        assertEquals(UpdateStage.Offer, repository.offer.value?.stage)
    }

    @Test fun cancelReturnsToOfferAndDeletesPartialFile() {
        val writing = CompletableDeferred<Unit>()
        transfer = { it.writeText("a"); writing.complete(Unit); awaitCancellation() }
        val repository = repository().start()
        repository.download()
        runBlocking { writing.await() }
        repository.download() // a second press must not start a second transfer
        repository.cancelDownload()
        repository.await { it?.stage == UpdateStage.Offer }
        assertFalse(File(directory, "update.apk").exists())
        assertEquals(1, downloads)
    }

    @Test fun failedDownloadCanBeRetried() {
        transfer = { throw IOException() }
        val repository = repository().start()
        repository.download()
        repository.await { it?.stage == UpdateStage.DownloadFailed(noSpace = false) }
        transfer = { it.writeText("abc") }
        repository.download()
        repository.await { it?.stage is UpdateStage.Ready }
    }

    @Test fun summaryHasNoSizeWithoutApk() {
        assertEquals("1 января 2026 · у вас 0.1.0", updateSummary(null, "1 января 2026", "у вас 0.1.0"))
        assertEquals("12,0 МБ · — · у вас 0.1.0", updateSummary("12,0 МБ", "—", "у вас 0.1.0"))
    }

    private companion object { const val DAY = 24 * 60 * 60 * 1000L }
}

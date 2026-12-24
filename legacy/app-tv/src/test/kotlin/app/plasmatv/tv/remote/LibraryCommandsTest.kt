package app.plasmatv.tv.remote

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.data.recommendations.MemoryRecoStore
import app.plasmatv.tv.data.recommendations.SeriesAiringCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** The actual serialized write/switch race is exercised against Room by RemoteBridgeProbe. */
class LibraryCommandsTest {
    @Test fun staleAndMissingProfilesHaveDistinctWireErrors() {
        assertEquals(ErrorCode.PROFILE_CHANGED, remoteError(ProfileRepository.RevisionChanged()).code)
        assertEquals(ErrorCode.NO_ACTIVE_PROFILE, remoteError(ProfileRepository.NoActiveProfile()).code)
    }
    @Test fun libraryItemsCarryOnlySafeBackdrops() {
        fun summary(backdrop: String?) = MediaSummary(mediaId("tmdb:tv:123"), "Сериал", null, null, null, emptyList(), null,
            Artwork(posterUrl = null, backdropUrl = backdrop))
        val item = summary("https://image.example/backdrop.jpg").libraryItem(episode = EpisodeRef(2, 1), addedAtMs = 5)
        assertEquals("https://image.example/backdrop.jpg", item.backdropUrl)
        assertEquals(EpisodeRef(2, 1), item.episode)
        assertEquals(5L, item.addedAtMs)
        assertNull(summary("https://image.example/backdrop.jpg?token=fixture").libraryItem().backdropUrl)
        assertNull(summary(null).libraryItem().backdropUrl)
    }
    @Test fun episodeTitleComesFromItsSeasonAndFailuresLeaveItEmpty() = runBlocking {
        val ref = EpisodeRef(1, 3).core(mediaId("tmdb:tv:123"))
        val season = listOf(EpisodeSummary(ref, "Долго, долго", null, null, null, null))
        assertEquals("Долго, долго", episodeTitle(ref) { series, number -> season.also { assertEquals(ref.series to 1, series to number) } })
        assertNull(episodeTitle(ref) { _, _ -> emptyList() })
        assertNull(episodeTitle(ref) { _, _ -> error("catalogue down") })
        try { episodeTitle(ref) { _, _ -> throw CancellationException("gone") }; fail("cancellation must propagate") }
        catch (_: CancellationException) { }
    }
    @Test fun marksKeepEpisodeAndCatalogNamespaces() {
        val id = mediaId("tmdb:tv:123")
        assertEquals("tmdb:tv:123/s2e7", episodeKey(EpisodeRef(2, 7).core(id)))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun remoteAiringPassesLanguageAndRejectsStaleConfiguration() = runTest {
        val series = mediaId("tmdb:tv:555")
        val store = MemoryRecoStore()
        var currentLang = "ru"
        val cache = SeriesAiringCache(store, clock = { 1_000L }, configGeneration = { currentLang }, language = { currentLang })
        fun details(lang: String) = MediaDetails(
            summary = MediaSummary(series, "Show-$lang", null, 2024, null, emptyList(), null, Artwork(null, null)),
            releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
            countries = emptyList(), seasons = emptyList(),
        )

        // Seed cache with Russian entry.
        val ru = fetchRemoteAiring(cache, series, expectedLanguage = "ru", isCurrent = { currentLang == "ru" }) { details("ru") }
        assertEquals("Show-ru", ru.summary.title)

        // Requesting English must not serve the cached Russian entry even if cache.language() still lags.
        val en = fetchRemoteAiring(cache, series, expectedLanguage = "en", isCurrent = { true }) { details("en") }
        assertEquals("Show-en", en.summary.title)

        // An in-flight Russian load whose configuration changes before completion must throw and not overwrite English.
        val gate = CompletableDeferred<Unit>()
        var stillCurrent = true
        val staleCall = async {
            fetchRemoteAiring(cache, series, expectedLanguage = "ru", isCurrent = { stillCurrent }) {
                gate.await()
                details("ru")
            }
        }
        runCurrent()
        stillCurrent = false
        gate.complete(Unit)
        try {
            staleCall.await()
            fail("Expected CancellationException on configuration change")
        } catch (_: CancellationException) {
        }
        assertEquals("Show-en", cache.peek(series)?.summary?.title)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `F2 optional remote airing skips on config change, propagates caller cancel and profile change`() = runTest {
        val series = mediaId("tmdb:tv:556")
        val store = MemoryRecoStore()
        var currentLang = "ru"
        val cache = SeriesAiringCache(store, clock = { 1_000L }, configGeneration = { currentLang }, language = { currentLang })
        fun details(lang: String) = MediaDetails(
            summary = MediaSummary(series, "Show-$lang", null, 2024, null, emptyList(), null, Artwork(null, null)),
            releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
            countries = emptyList(), seasons = emptyList(),
        )

        // 1. Mid-flight catalog config change returns null instead of failing library.continue.
        val configGate = CompletableDeferred<Unit>()
        var configCurrent = true
        val configChangedCall = async {
            fetchRemoteAiringOrNull(
                cache = cache,
                series = series,
                expectedLanguage = "ru",
                isProfileCurrent = { true },
                isConfigCurrent = { configCurrent },
            ) {
                configGate.await()
                details("ru")
            }
        }
        runCurrent()
        configCurrent = false
        configGate.complete(Unit)
        assertNull("config change must skip optional airing instead of throwing", configChangedCall.await())
        assertNull("cancelled RU load must not write into cache", cache.peek(series))

        // 2. Profile switch mid-flight must propagate CancellationException so execute() emits PROFILE_CHANGED.
        val profileGate = CompletableDeferred<Unit>()
        var profileCurrent = true
        val profileChangedCall = async {
            fetchRemoteAiringOrNull(
                cache = cache,
                series = series,
                expectedLanguage = "en",
                isProfileCurrent = { profileCurrent },
                isConfigCurrent = { true },
            ) {
                profileGate.await()
                details("en")
            }
        }
        runCurrent()
        profileCurrent = false
        profileGate.complete(Unit)
        try {
            profileChangedCall.await()
            fail("Expected CancellationException on profile switch")
        } catch (_: CancellationException) {
            // Expected.
        }

        // 3. Caller coroutine cancellation must propagate.
        val cancelGate = CompletableDeferred<Unit>()
        val callerCancelled = async {
            fetchRemoteAiringOrNull(
                cache = cache,
                series = series,
                expectedLanguage = "en",
                isProfileCurrent = { true },
                isConfigCurrent = { true },
            ) {
                cancelGate.await()
                details("en")
            }
        }
        runCurrent()
        callerCancelled.cancel()
        try {
            callerCancelled.await()
            fail("Expected CancellationException when caller coroutine is cancelled")
        } catch (_: CancellationException) {
            // Expected.
        }

        // 4. F3 via remote helper: RU cached + EN refresh fails -> null (no RU fallback).
        cache.get(series, allowStale = true, expectedLanguage = "ru", isCurrent = { true }) { details("ru") }
        currentLang = "en"
        val failedEn = fetchRemoteAiringOrNull(
            cache = cache,
            series = series,
            expectedLanguage = "en",
            isProfileCurrent = { true },
            isConfigCurrent = { true },
        ) {
            throw java.io.IOException("network down")
        }
        assertNull("failed EN refresh must not return cached RU airing", failedEn)
    }
}

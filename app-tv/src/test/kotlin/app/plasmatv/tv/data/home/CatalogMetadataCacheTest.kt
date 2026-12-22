package app.plasmatv.tv.data.home

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.recommendations.RecoStore
import java.time.LocalDate
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CatalogMetadataCacheTest {
    private class Store : RecoStore {
        val records = mutableMapOf<String, Pair<String, Long>>()
        override suspend fun get(key: String) = records[key]
        override suspend fun put(key: String, json: String, atMs: Long) { records[key] = json to atMs }
        override suspend fun delete(key: String) { records.remove(key) }
        override suspend fun prune(prefix: String, olderThanMs: Long) { records.keys.removeAll { it.startsWith(prefix) && records.getValue(it).second < olderThanMs } }
    }

    private val id = MediaId.tmdb(MediaType.SERIES, 1)
    private val base = "https://image.tmdb.org/t/p/"
    private val date = LocalDate.of(2026, 12, 22)
    private val episode = EpisodeSummary(EpisodeRef(id, 1, 2), "Episode", "Description", date, 42, "${base}w300/episode.jpg")
    private val card = MediaDetails(
        MediaSummary(id, "Series", null, 2026, "Description", emptyList(), Rating("TMDB", 7.0, 100), Artwork("${base}w342/poster.jpg", "${base}w1280/bg.jpg")),
        releaseDate = date, runtimeMinutes = 42, tagline = null, imdbId = "tt0000001", countries = listOf("RU"),
        seasons = listOf(SeasonSummary(1, "Season 1", 5, date, "${base}w342/season.jpg")),
        people = listOf(MediaPerson("Actor", "Role", "${base}w342/person.jpg")),
        lastAiredEpisode = episode, titleLogoUrl = "${base}w500/logo.png",
    )

    @Test fun restartedCardDisplaysImmediatelyAndSurvivesTimeout() = runTest {
        val store = Store()
        fun cache() = CatalogMetadataCache(store, "tmdb/ru/RU", base)
        cache().details(id, flowOf(CatalogEntryState(value = card))).toList()
        assertEquals(1, store.records.size)
        val states = cache().details(id, flowOf(
            CatalogEntryState(refreshing = true), CatalogEntryState(refreshError = CatalogError.Timeout),
        )).toList()
        assertEquals(CatalogEntryState(card, refreshing = true), states[0])
        assertEquals(CatalogEntryState(card, refreshError = CatalogError.Timeout), states[1])
    }

    @Test fun cachedSeasonIsIsolatedByLanguageAndSeasonAndEventuallyExpires() = runTest {
        val store = Store()
        var now = 1000L
        fun cache(lang: String) = CatalogMetadataCache(store, lang, base, now = { now })
        val result = flowOf(CatalogEntryState(value = listOf(episode)))
        cache("ru").episodes(id, 1, result).toList()
        val loading = flowOf(CatalogEntryState<List<EpisodeSummary>>(refreshing = true))
        assertEquals(listOf(episode), cache("ru").episodes(id, 1, loading).toList().single().value)
        assertNull(cache("ru").episodes(id, 2, loading).toList().single().value)
        assertNull(cache("en").episodes(id, 1, loading).toList().single().value)
        now += CatalogMetadataCache.MAX_AGE_MS + 1
        assertNull(cache("ru").episodes(id, 1, loading).toList().single().value)
    }

    @Test fun diskCopyNeverMasksNotFoundOrPreventsRefresh() = runTest {
        val store = Store()
        fun cache() = CatalogMetadataCache(store, "ru", base)
        cache().details(id, flowOf(CatalogEntryState(value = card))).toList()
        val updated = card.copy(runtimeMinutes = 78)
        val states = cache().details(id, flowOf(
            CatalogEntryState(refreshing = true),
            CatalogEntryState(value = updated),
            CatalogEntryState(refreshError = CatalogError.NotFound),
        )).toList()
        assertEquals(card, states[0].value)
        assertEquals(updated, states[1].value)
        assertNull(states[2].value)
    }

    @Test fun oversizedRecordsAreNotPersisted() = runTest {
        val store = Store()
        val oversized = card.copy(summary = card.summary.copy(overview = "ю".repeat(26_000)))
        val flow = flowOf(CatalogEntryState(value = oversized))
        val displayed = CatalogMetadataCache(store, "ru", base).details(id, flow).toList().single()
        assertEquals(oversized, displayed.value)
        assertTrue(store.records.isEmpty())
    }

    @Test fun aWriteRejectedByConfigurationGuardDoesNotPersist() = runTest {
        val store = Store()
        val cache = CatalogMetadataCache(store, "ru", base, writeIfCurrent = {})
        val displayed = cache.details(id, flowOf(CatalogEntryState(value = card))).toList().single()
        assertEquals(card, displayed.value)
        assertTrue(store.records.isEmpty())
    }
}

package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.currentArtwork
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesAiringCacheTest {
    private val id = MediaId.tmdb(MediaType.SERIES, 7)
    private val day = 24L * 60 * 60 * 1000
    private var now = 1_800_000_000_000L
    private val store = MemoryRecoStore()
    private val cache = SeriesAiringCache(store) { now }
    private var loads = 0

    private fun details(lastEpisode: Int = 3) = MediaDetails(
        MediaSummary(id, "Сериал", "Show", 2020, "Описание", listOf("Драма"), Rating("TMDB", 8.0, 900), Artwork("p", "b")),
        null, 45, null, null, emptyList(), listOf(SeasonSummary(1, "С1", 8, null, null), SeasonSummary(2, "С2", 10, null, null)),
        lastAiredEpisode = EpisodeSummary(EpisodeRef(id, 2, lastEpisode), "Серия", null, LocalDate.of(2026, 11, 20), null, null))

    private fun get(load: suspend () -> MediaDetails = { loads++; details() }) = runBlocking { cache.get(id, load) }

    @Test fun `fresh episode still is canonical and cached artwork rebases without network`() {
        val loaded = details().copy(
            summary = details().summary.copy(artwork = Artwork("https://old.example/base/t/p/w342/p.jpg", null)),
            lastAiredEpisode = details().lastAiredEpisode!!.copy(stillUrl = "https://old.example/base/t/p/w300/still.jpg"))
        val fresh = get { loaded }
        assertEquals("/still.jpg", fresh.lastAired?.stillUrl)
        val back = get { error("cached") }
        assertEquals("https://new.example/root/t/p/w342/p.jpg",
            back.summary.currentArtwork("https://new.example/root/t/p/").artwork.posterUrl)
    }

    @Test fun `one request per day, also after a restart`() {
        get(); get()
        assertEquals(1, loads)
        // A new cache object over the same store is a restart of the app.
        runBlocking { SeriesAiringCache(store) { now + day / 2 }.get(id) { loads++; details() } }
        assertEquals(1, loads)
        now += day + 1
        get()
        assertEquals(2, loads)
    }

    @Test fun `concurrent readers share one successful refresh`() = runTest {
        cache.get(id) { details() }
        now += day + 1
        val watchNext = async {
            cache.get(id, allowStale = false) {
                loads++
                delay(100)
                details(4)
            }
        }
        val home = async {
            cache.get(id) {
                loads++
                details(5)
            }
        }
        assertEquals(4, watchNext.await().lastAired?.ref?.episode)
        assertEquals(watchNext.await().lastAired?.ref, home.await().lastAired?.ref)
        assertEquals(1, loads)
    }

    @Test fun `N2 a hanging refresh delays no other series`() = runTest {
        // Ids that shared one of the former 32 lock stripes with the hanging one.
        fun stripe(id: MediaId) = Math.floorMod(id.hashCode(), 32)
        val (fresh, missing) = (100L..10_000L).map { MediaId.tmdb(MediaType.SERIES, it) }.filter { stripe(it) == stripe(id) }.take(2)
        cache.get(fresh) { details() }
        backgroundScope.launch { cache.get(id) { awaitCancellation() } }
        runCurrent()
        var served = 0
        backgroundScope.launch { cache.get(fresh) { error("must come from the store") }; served++ }
        backgroundScope.launch { cache.get(missing) { details() }; served++ }
        runCurrent()
        assertEquals(2, served)
    }

    @Test fun `what is stored is enough for the card and the next episode`() {
        get()
        val back = runBlocking { SeriesAiringCache(store) { now }.get(id) { error("must come from the store") } }
        assertEquals("Сериал", back.summary.title)
        assertEquals(listOf("Драма"), back.summary.genres)
        assertEquals("p", back.summary.artwork.posterUrl)
        assertEquals(listOf(1 to 8, 2 to 10), back.seasons.map { it.number to it.episodeCount })
        assertEquals(EpisodeRef(id, 2, 3), back.lastAired?.ref)
        assertEquals(LocalDate.of(2026, 11, 20), back.lastAired?.airDate)
    }

    @Test fun `failed refresh falls back to the older copy, no copy means the error`() {
        get()
        now += 2 * day
        assertEquals(EpisodeRef(id, 2, 3), get { throw IOException("down") }.lastAired?.ref)
        try { runBlocking { SeriesAiringCache(MemoryRecoStore()) { now }.get(id) { throw IOException("down") } }; fail() } catch (_: IOException) { }
    }

    @Test fun `watch next refresh failure is observable even with an old copy`() {
        get()
        now += 2 * day
        try {
            runBlocking { cache.get(id, allowStale = false) { throw IOException("offline") } }
            fail("Watch Next must preserve its previous row on refresh failure")
        } catch (_: IOException) { }
        assertEquals(EpisodeRef(id, 2, 3), get { throw IOException("offline") }.lastAired?.ref)
    }

    @Test fun `F6 the stored copy is readable however old it is`() = runBlocking {
        assertNull(cache.peek(id))
        get()
        now += 10 * day
        assertEquals(EpisodeRef(id, 2, 3), cache.peek(id)?.lastAired?.ref)
        assertEquals(1, loads)
    }

    @Test fun `damaged entry is reloaded`() {
        store.data["airing:${id.key}"] = "{broken" to now
        assertEquals(EpisodeRef(id, 2, 4), get { loads++; details(4) }.lastAired?.ref)
        assertEquals(1, loads)
    }

    @Test fun `old entries are pruned`() {
        store.data["airing:tmdb:tv:99"] = "{}" to now - 15 * day
        get()
        assertNull(store.data["airing:tmdb:tv:99"])
    }

    @Test fun `late response of old config generation is not written to store`() = runTest {
        var generation = "ru|p1"
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val guarded = SeriesAiringCache(store, { now }, configGeneration = { generation }, language = { generation.substringBefore('|') })

        val first = async {
            guarded.get(id, allowStale = false) {
                gate.await()
                details(lastEpisode = 3)
            }
        }
        runCurrent()

        // Config generation changes while the old request is in flight.
        generation = "en|p1"
        gate.complete(Unit)

        var cancelled = false
        try {
            first.await()
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue("stale generation response must be rejected", cancelled)
        assertNull("old generation response must not be written to Room projection", store.data["airing:${id.key}"])
    }

    @Test fun `language change reloads cached airing projection in new language`() = runBlocking {
        var lang = "ru"
        val guarded = SeriesAiringCache(store, { now }, configGeneration = { lang }, language = { lang })
        val ru = guarded.get(id) { loads++; details(3) }
        assertEquals("Сериал", ru.summary.title)
        assertEquals(1, loads)

        // Same language within 24h -> cache hit.
        guarded.get(id) { error("must hit cache") }
        assertEquals(1, loads)

        // Language changes -> must reload even within 24h.
        lang = "en"
        val en = guarded.get(id) {
            loads++
            details(3).copy(summary = details(3).summary.copy(title = "Show EN"))
        }
        assertEquals("Show EN", en.summary.title)
        assertEquals(2, loads)
    }

    @Test fun `shared CachingCatalogProvider serves details and airing in one fetch and Watch Next observes expired failure`() = runTest {
        var fail = false
        var calls = 0
        var monoNow = 1_000L
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails {
                if (fail) throw CatalogException(CatalogError.Unreachable)
                calls++
                return details(lastEpisode = 3 + calls)
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val catalog = app.plasmatv.core.catalog.CachingCatalogProvider(
            delegate,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler) + kotlinx.coroutines.SupervisorJob()),
            nowMs = { monoNow },
        )
        val airingCache = SeriesAiringCache(store, clock = { now })

        // Foreground details loads once; Airing reuses the same shared fetch (0 extra calls).
        val card = catalog.details(id)
        val airing = airingCache.get(id, allowStale = false) { catalog.details(id, maxAgeMs = SeriesAiringCache.TTL_MS) }
        assertEquals(card.lastAiredEpisode?.ref, airing.lastAired?.ref)
        assertEquals("details + airing share one request", 1, calls)

        // After 24h + offline: Watch Next (allowStale = false) must observe failure, NOT stale memory or Room copy!
        now += day + 1
        monoNow += day + 1
        fail = true
        var failed = false
        try {
            airingCache.get(id, allowStale = false) { catalog.details(id, maxAgeMs = SeriesAiringCache.TTL_MS) }
        } catch (e: CatalogException) {
            failed = e.error == CatalogError.Unreachable
        }
        assertTrue("Watch Next must observe offline failure instead of stale copy", failed)

        // Home (allowStale = true) still falls back to Room copy without refreshing its timestamp.
        val fallback = airingCache.get(id, allowStale = true) { catalog.details(id, maxAgeMs = SeriesAiringCache.TTL_MS) }
        assertEquals(card.lastAiredEpisode?.ref, fallback.lastAired?.ref)
    }

    @Test fun `explicit caller language and generation check avoid lagging repository language race`() = runTest {
        var repoLang = "ru"
        var liveGen = "en"
        val guarded = SeriesAiringCache(store, { now }, configGeneration = { repoLang }, language = { repoLang })

        // Watch Next already observed "en" while RecommendationsRepository still has "ru".
        val en = guarded.get(
            series = id,
            allowStale = false,
            expectedLanguage = "en",
            isCurrent = { liveGen == "en" },
        ) {
            loads++
            details(4).copy(summary = details(4).summary.copy(title = "Show EN"))
        }
        assertEquals("Show EN", en.summary.title)
        assertEquals(1, loads)

        // Once repository catches up to "en", the stored entry is tagged "en" and hits without reloading.
        repoLang = "en"
        val cached = guarded.get(id, allowStale = false) { error("must hit cache tagged with caller language") }
        assertEquals("Show EN", cached.summary.title)
        assertEquals(1, loads)

        // If caller's live generation changes while a refresh is in flight, the late write is rejected.
        now += day + 1
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val stale = async {
            guarded.get(id, allowStale = false, expectedLanguage = "en", isCurrent = { liveGen == "en" }) {
                gate.await()
                details(5).copy(summary = details(5).summary.copy(title = "Stale EN"))
            }
        }
        runCurrent()
        liveGen = "de"
        gate.complete(Unit)
        var cancelled = false
        try { stale.await() } catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue("stale caller generation must be rejected", cancelled)
        assertEquals("Show EN", guarded.peek(id)?.summary?.title)
    }

    @Test fun `F3 allowStale does not fall back to cached entry of another language on refresh failure`() = runBlocking {
        val guardedRu = SeriesAiringCache(store, { now }, configGeneration = { "ru" }, language = { "ru" })
        val ru = guardedRu.get(id, allowStale = true, expectedLanguage = "ru") {
            details(1).copy(summary = details(1).summary.copy(title = "Сериал-ru"))
        }
        assertEquals("Сериал-ru", ru.summary.title)

        val guardedEn = SeriesAiringCache(store, { now }, configGeneration = { "en" }, language = { "en" })
        try {
            guardedEn.get(id, allowStale = true, expectedLanguage = "en", isCurrent = { true }) {
                throw IOException("network down")
            }
            fail("Expected IOException, not stale Russian fallback")
        } catch (_: IOException) {
            // Expected.
        }
    }

    @Test fun `peek with expectedLanguage ignores cached entry of another language`() = runBlocking {
        val guardedRu = SeriesAiringCache(store, { now }, configGeneration = { "ru" }, language = { "ru" })
        guardedRu.get(id, allowStale = true, expectedLanguage = "ru") {
            details(1).copy(summary = details(1).summary.copy(title = "Сериал-ru"))
        }

        assertEquals("Сериал-ru", guardedRu.peek(id, expectedLanguage = "ru")?.summary?.title)
        assertNull(guardedRu.peek(id, expectedLanguage = "en"))
        assertEquals("Сериал-ru", guardedRu.peek(id)?.summary?.title)
    }
}

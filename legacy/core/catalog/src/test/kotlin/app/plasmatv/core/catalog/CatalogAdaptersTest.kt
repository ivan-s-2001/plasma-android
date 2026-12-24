package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.recommendations.CollectionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CatalogAdaptersTest {
    private class Fake(val namespace: String = "one") : CatalogProvider {
        var reads = 0
        override val capabilities = setOf(CatalogCapability.DISCOVER)
        override suspend fun details(id: MediaId): MediaDetails {
            reads++
            return MediaDetails(MediaSummary(id, namespace, null, null, null, emptyList(), null, Artwork(null, null)),
                null, null, null, null, emptyList(), emptyList())
        }
        override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
        override fun homeSections() = listOf(CatalogSection(namespace, namespace, null))
        override suspend fun discover(filter: CatalogFilter, page: Int) =
            Page(listOf(details(MediaId(namespace, MediaType.MOVIE, "1")).summary), page, 1)
    }

    private fun registration(create: (String) -> CatalogProvider = { Fake() }) =
        CatalogRegistration(AdapterInfo("one", "One"), { s: String -> s }, create)

    @Test fun `same config key reuses one instance`() = runTest {
        var created = 0
        val adapters = CatalogAdapters(listOf(registration { created++; Fake() }), { this })
        assertSame(adapters.open("one", "a"), adapters.open("one", String(charArrayOf('a'))))
        assertEquals(1, created)
    }

    @Test fun `changed config key creates a new instance with an empty cache`() = runTest {
        val sources = mutableListOf<Fake>()
        val adapters = CatalogAdapters(listOf(registration { Fake().also(sources::add) }), { this })
        val id = MediaId("one", MediaType.MOVIE, "1")
        val first = adapters.open("one", "a")!!
        first.details(id); first.details(id)
        val second = adapters.open("one", "b")!!
        assertNotSame(first, second)
        second.details(id)
        assertEquals(listOf(1, 1), sources.map { it.reads })
    }

    @Test fun `create failure propagates and is not stored`() = runTest {
        var attempts = 0
        val failure = CatalogException(CatalogError.NotConfigured)
        val adapters = CatalogAdapters(listOf(registration { attempts++; throw failure }), { this })
        repeat(2) {
            try { adapters.open("one", "a"); fail() } catch (e: CatalogException) { assertSame(failure, e) }
        }
        assertEquals(2, attempts)
    }

    @Test fun `checkConfig runs on every open including cached`() = runTest {
        var checks = 0
        val adapters = CatalogAdapters(listOf(registration()), { this }, { checks++; if (checks == 3) throw CancellationException() })
        adapters.open("one", "a"); adapters.open("one", "a")
        try { adapters.raw("one", "a"); fail() } catch (_: CancellationException) { }
        assertEquals(3, checks)
    }

    @Test fun `reset drops instances`() = runTest {
        val adapters = CatalogAdapters(listOf(registration()), { this })
        val first = adapters.open("one", "a")
        adapters.reset()
        assertNotSame(first, adapters.open("one", "a"))
    }

    @Test fun `reset during create does not keep the stale instance`() = runTest {
        lateinit var adapters: CatalogAdapters<String>
        var creates = 0
        adapters = CatalogAdapters(listOf(registration { if (++creates == 1) adapters.reset(); Fake() }), { this })
        val stale = adapters.open("one", "a")
        val fresh = adapters.open("one", "a")
        assertNotSame(stale, fresh)
        assertSame(fresh, adapters.open("one", "a"))
        assertEquals(2, creates)
    }

    @Test fun `unknown id returns null`() = runTest {
        val adapters = CatalogAdapters(listOf(registration { error("must not create") }), { this }, { error("must not check") })
        assertNull(adapters.open("unknown", "a"))
        assertNull(adapters.raw("unknown", "a"))
        assertEquals("one", adapters.selected(null).id)
        assertEquals("one", adapters.selected("unknown").id)
    }

    @Test fun `raw returns the undecorated instance behind open`() = runTest {
        val raw = Fake()
        val adapters = CatalogAdapters(listOf(registration { raw }), { this })
        val decorated = adapters.open("one", "a")!!
        val id = MediaId("one", MediaType.MOVIE, "1")
        decorated.details(id)
        assertSame(raw, adapters.raw("one", "a"))
        assertEquals(1, raw.reads)
        decorated.details(id)
        assertEquals(1, raw.reads)
    }

    @Test fun `catalog routes details by namespace and discovery to the selected adapter`() = runTest {
        val adapters = CatalogAdapters(listOf(registration(),
            CatalogRegistration(AdapterInfo("two", "Two"), { s: String -> s }, { Fake("two") })), { this })
        val catalog = adapters.catalog("a", "two")
        assertEquals("one", catalog.details(MediaId("one", MediaType.MOVIE, "1")).summary.title)
        assertEquals("two", catalog.discover(CatalogFilter(MediaType.MOVIE)).items.single().title)
        try { catalog.details(MediaId("unknown", MediaType.MOVIE, "1")); fail() }
        catch (e: CatalogException) { assertEquals(CatalogError.NotFound, e.error) }
    }

    @Test fun `capabilities of the selected adapter`() = runTest {
        val adapters = CatalogAdapters(listOf(registration(),
            CatalogRegistration(AdapterInfo("two", "Two"), { s: String -> s }, {
                object : CatalogProvider {
                    override suspend fun details(id: MediaId): MediaDetails = error("unused")
                    override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
                }
            })), { this })
        assertEquals(setOf(CatalogCapability.DISCOVER), adapters.catalog("a", "one").capabilities())
        assertTrue(adapters.catalog("a", "two").capabilities().isEmpty())
    }

    @Test fun `collectionSource shares collection fetch with cached details`() = runTest {
        val part1 = MediaId("one", MediaType.MOVIE, "1")
        val part2 = MediaId("one", MediaType.MOVIE, "2")
        var collectionCalls = 0
        val provider = object : DeferredCollectionCatalog, CollectionSource {
            override suspend fun details(id: MediaId) = detailsWithoutCollection(id)
            override suspend fun detailsWithoutCollection(id: MediaId) = MediaDetails(
                MediaSummary(id, "T", null, null, null, emptyList(), null, Artwork(null, null)),
                null, null, null, null, emptyList(), emptyList(),
                collection = MediaCollection(77L, "Col", emptyList()),
            )
            override suspend fun collection(collectionId: Long): MediaCollection {
                collectionCalls++
                return MediaCollection(collectionId, "Col", listOf(part1, part2).map {
                    MediaSummary(it, "T", null, null, null, emptyList(), null, Artwork(null, null))
                })
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
            override suspend fun collectionIdOf(id: MediaId): Long = 77L
            override suspend fun partsOf(collectionId: Long): List<MediaId> = collection(collectionId).parts.map { it.id }
        }
        val adapters = CatalogAdapters(listOf(registration { provider }), { this })
        val cached = adapters.open("one", "a")!!
        val source = adapters.collectionSource("one", "a")!!
        val d = cached.details(part1)
        val parts = source.partsOf(77L)
        assertEquals(listOf(part1, part2), d.collection?.parts?.map { it.id })
        assertEquals(listOf(part1, part2), parts)
        assertEquals(1, collectionCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `language change invalidates previous cache instance and prevents cross-language mixing`() = runTest {
        val ruGate = CompletableDeferred<Unit>()
        var ruEntered = false
        var ruCancelled = false
        val adapters = CatalogAdapters<String>(
            listOf(CatalogRegistration(AdapterInfo("one", "One"), { lang -> lang }) { lang ->
                object : CatalogProvider {
                    override suspend fun details(id: MediaId): MediaDetails {
                        if (lang == "ru-RU") {
                            ruEntered = true
                            try { ruGate.await() } catch (e: CancellationException) { ruCancelled = true; throw e }
                        }
                        return MediaDetails(MediaSummary(id, "Title-$lang", null, null, null, emptyList(), null, Artwork(null, null)),
                            null, null, null, null, emptyList(), emptyList())
                    }
                    override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
                }
            }),
            cacheScope = { CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()) },
        )
        val id = MediaId("one", MediaType.MOVIE, "1")
        val ru = adapters.open("one", "ru-RU")!!
        val ruLoad = async { try { ru.details(id) } catch (_: CancellationException) { null } }
        advanceUntilIdle()
        assertTrue("ru load entered details", ruEntered)

        // Switch language to English while Russian load is still in flight.
        val en = adapters.open("one", "en-US")!!
        advanceUntilIdle()
        ruGate.complete(Unit)
        advanceUntilIdle()

        assertTrue("in-flight load of old language was cancelled", ruCancelled)
        assertNull(ruLoad.await())
        assertEquals("Title-en-US", en.details(id).summary.title)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `profile reset invalidates active cache instance and prevents cross-profile mixing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var activeProfile = "p1"
        var p1Cancelled = false
        val adapters = CatalogAdapters<String>(
            listOf(CatalogRegistration(AdapterInfo("one", "One"), { cfg -> cfg }) { cfg ->
                val owner = activeProfile
                object : CatalogProvider {
                    override suspend fun details(id: MediaId): MediaDetails {
                        if (owner == "p1") {
                            try { gate.await() } catch (e: CancellationException) { p1Cancelled = true; throw e }
                        }
                        return MediaDetails(MediaSummary(id, "Profile-$owner", null, null, null, emptyList(), null, Artwork(null, null)),
                            null, null, null, null, emptyList(), emptyList())
                    }
                    override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
                }
            }),
            cacheScope = { CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()) },
        )
        val id = MediaId("one", MediaType.MOVIE, "1")
        val p1 = adapters.open("one", "ru-RU")!!
        val p1Load = async { try { p1.details(id) } catch (_: CancellationException) { null } }
        advanceUntilIdle()

        activeProfile = "p2"
        adapters.reset()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("in-flight load of old profile was cancelled", p1Cancelled)
        assertNull(p1Load.await())
        val p2 = adapters.open("one", "ru-RU")!!
        assertEquals("Profile-p2", p2.details(id).summary.title)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `relatedSource and collectionSource reuse cached details and fall back to light raw calls`() = runTest {
        var detailsCalls = 0
        var relatedCalls = 0
        var collectionIdCalls = 0
        var collectionCalls = 0
        val movieInCollection = MediaId("one", MediaType.MOVIE, "1")
        val movieNoCollection = MediaId("one", MediaType.MOVIE, "2")
        val uncachedMovie = MediaId("one", MediaType.MOVIE, "3")
        val rec = MediaSummary(MediaId("one", MediaType.MOVIE, "99"), "Rec", null, 2020, null, listOf("Drama"), null, Artwork(null, null))
        val adapters = CatalogAdapters<String>(
            listOf(CatalogRegistration(AdapterInfo("one", "One"), { it }) {
                object : DeferredCollectionCatalog, app.plasmatv.core.model.recommendations.RelatedTitlesSource,
                    app.plasmatv.core.model.recommendations.CollectionSource {
                    override suspend fun details(id: MediaId): MediaDetails = error("use detailsWithoutCollection")
                    override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails {
                        detailsCalls++
                        return MediaDetails(
                            MediaSummary(id, "M-${id.value}", null, 2020, null, listOf("Drama"), null, Artwork(null, null)),
                            null, null, null, null, emptyList(), emptyList(),
                            recommendations = if (id == movieInCollection) listOf(rec) else emptyList(),
                            collection = if (id == movieInCollection) MediaCollection(77L, "Saga", emptyList()) else null,
                        )
                    }
                    override suspend fun collection(collectionId: Long): MediaCollection {
                        collectionCalls++
                        return MediaCollection(collectionId, "Saga", listOf(
                            MediaSummary(movieInCollection, "M-1", null, 2020, null, emptyList(), null, Artwork(null, null)),
                        ))
                    }
                    override suspend fun related(id: MediaId): List<MediaSummary> {
                        relatedCalls++
                        return listOf(rec)
                    }
                    override suspend fun collectionIdOf(id: MediaId): Long? {
                        collectionIdCalls++
                        return if (id == uncachedMovie) 88L else null
                    }
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = error("must route via collection")
                    override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
                }
            }),
            cacheScope = { CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()) },
        )

        val catalog = adapters.open("one", "ru-RU")!!
        catalog.details(movieInCollection)
        catalog.details(movieNoCollection)
        assertEquals(2, detailsCalls)
        assertEquals(1, collectionCalls)

        val related = adapters.relatedSource("one", "ru-RU")!!
        val collections = adapters.collectionSource("one", "ru-RU")!!

        // movieInCollection has cached Details with non-empty recommendations and collection 77 -> 0 extra calls!
        assertEquals(listOf(rec), related.related(movieInCollection))
        assertEquals(77L, collections.collectionIdOf(movieInCollection))
        assertEquals(listOf(movieInCollection), collections.partsOf(77L))
        assertEquals(0, relatedCalls)
        assertEquals(0, collectionIdCalls)
        assertEquals(1, collectionCalls)

        // movieNoCollection has cached Details with collection == null -> 0 extra collectionIdOf calls!
        assertNull(collections.collectionIdOf(movieNoCollection))
        assertEquals(0, collectionIdCalls)
        // movieNoCollection has empty recommendations -> falls back to raw.related (for /similar).
        assertEquals(listOf(rec), related.related(movieNoCollection))
        assertEquals(1, relatedCalls)

        // uncachedMovie is not in cache -> uses light raw.related and raw.collectionIdOf (0 details calls).
        assertEquals(listOf(rec), related.related(uncachedMovie))
        assertEquals(88L, collections.collectionIdOf(uncachedMovie))
        assertEquals(2, relatedCalls)
        assertEquals(1, collectionIdCalls)
        assertEquals(2, detailsCalls)
    }
}

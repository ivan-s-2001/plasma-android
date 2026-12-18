package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** REV-A60-5 probe: two background details hold both permits and then join a background collection(X) that waits for a permit. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundGateDeadlockProbeTest {
    @Test
    fun `background details joining a queued background collection do not deadlock`() = runTest {
        val m1 = MediaId.tmdb(MediaType.MOVIE, 1)
        val m2 = MediaId.tmdb(MediaType.MOVIE, 2)
        val release = CompletableDeferred<Unit>()
        fun sum(id: MediaId) = MediaSummary(id, "t", null, null, null, emptyList(), null, Artwork(null, null))
        val delegate = object : DeferredCollectionCatalog {
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails {
                release.await()
                return MediaDetails(sum(id), null, null, null, null, emptyList(), emptyList(),
                    collection = MediaCollection(55L, "Saga", emptyList()))
            }
            override suspend fun collection(collectionId: Long): MediaCollection = MediaCollection(collectionId, "Saga", emptyList())
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(delegate, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), maxBackgroundConcurrency = 2)
        val a = async { withContext(BackgroundCatalogLoad) { cache.details(m1) } }
        val b = async { withContext(BackgroundCatalogLoad) { cache.details(m2) } }
        runCurrent()
        // both permits are held (details are in flight); a background collection(55) queues for a permit
        val c = async { withContext(BackgroundCatalogLoad) { cache.collection(55L) } }
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()
        assertTrue("details A completed", a.isCompleted)
        assertTrue("details B completed", b.isCompleted)
        assertTrue("collection C completed", c.isCompleted)
    }

    @Test
    fun `control without queued collection completes`() = runTest {
        val m1 = MediaId.tmdb(MediaType.MOVIE, 1)
        val m2 = MediaId.tmdb(MediaType.MOVIE, 2)
        val release = CompletableDeferred<Unit>()
        fun sum(id: MediaId) = MediaSummary(id, "t", null, null, null, emptyList(), null, Artwork(null, null))
        val delegate = object : DeferredCollectionCatalog {
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails {
                release.await()
                return MediaDetails(sum(id), null, null, null, null, emptyList(), emptyList(),
                    collection = MediaCollection(55L, "Saga", emptyList()))
            }
            override suspend fun collection(collectionId: Long): MediaCollection = MediaCollection(collectionId, "Saga", emptyList())
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(delegate, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), maxBackgroundConcurrency = 2)
        val a = async { withContext(BackgroundCatalogLoad) { cache.details(m1) } }
        val b = async { withContext(BackgroundCatalogLoad) { cache.details(m2) } }
        runCurrent()
        // both permits are held (details are in flight); a background collection(55) queues for a permit
        release.complete(Unit)
        advanceUntilIdle()
        assertTrue("details A completed", a.isCompleted)
        assertTrue("details B completed", b.isCompleted)
    }

    @Test
    fun `nested background details to collection releases permit before joining queued collection at concurrency 1`() = runTest {
        val m1 = MediaId.tmdb(MediaType.MOVIE, 10)
        val detailsGate = CompletableDeferred<Unit>()
        var active = 0
        var peak = 0
        fun sum(id: MediaId) = MediaSummary(id, "t", null, null, null, emptyList(), null, Artwork(null, null))
        val delegate = object : DeferredCollectionCatalog {
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails {
                active++
                peak = maxOf(peak, active)
                try {
                    detailsGate.await()
                } finally {
                    active--
                }
                return MediaDetails(sum(id), null, null, null, null, emptyList(), emptyList(),
                    collection = MediaCollection(77L, "Saga", emptyList()))
            }
            override suspend fun collection(collectionId: Long): MediaCollection {
                active++
                peak = maxOf(peak, active)
                try {
                    return MediaCollection(collectionId, "Saga", listOf(sum(m1)))
                } finally {
                    active--
                }
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(delegate, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), maxBackgroundConcurrency = 1)
        val detailsJob = async { withContext(BackgroundCatalogLoad) { cache.details(m1) } }
        runCurrent()
        // Single permit is held by detailsWithoutCollection(m1); background collection(77) queues for the permit.
        val collectionJob = async { withContext(BackgroundCatalogLoad) { cache.collection(77L) } }
        runCurrent()
        detailsGate.complete(Unit)
        advanceUntilIdle()
        assertTrue("details completed", detailsJob.isCompleted)
        assertTrue("collection completed", collectionJob.isCompleted)
        assertEquals(listOf(m1), detailsJob.await().collection?.parts?.map { it.id })
        assertEquals("nested leaf calls never exceed maxBackgroundConcurrency", 1, peak)
    }
}

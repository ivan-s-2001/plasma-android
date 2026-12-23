package app.plasmatv.tv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A60-6 (пункт 2): кеш короткой свежести — повторные чтения подряд, инвалидация, окно. */
class FreshReadCacheTest {
    /** Fake clock the test advances to prove the window, not wall time. */
    private class Clock {
        @Volatile var ms = 0L
        fun advance(delta: Long) { ms += delta }
    }

    private val loads = java.util.concurrent.atomic.AtomicInteger(0)

    @Test fun backToBackReadsShareOneLoad() = runBlocking {
        val clock = Clock()
        val cache = FreshReadCache<String>(windowMs = 5_000, now = { clock.ms })
        val first = cache.getOrLoad("settings") { loads.incrementAndGet(); "value" }
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "other" }
        assertEquals("value", first)
        assertEquals("value", second)
        assertEquals("the second read must not hit the loader", 1, loads.get())
    }

    @Test fun aReadAfterTheWindowReadsAgain() = runBlocking {
        val clock = Clock()
        val cache = FreshReadCache<String>(windowMs = 5_000, now = { clock.ms })
        cache.getOrLoad("settings") { loads.incrementAndGet(); "first" }
        clock.advance(5_000) // the window has passed
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "second" }
        assertEquals("second", second)
        assertEquals("a read past the window must load again", 2, loads.get())
    }

    @Test fun invalidateMakesTheNextReadFresh() = runBlocking {
        val clock = Clock()
        val cache = FreshReadCache<String>(windowMs = 5_000, now = { clock.ms })
        cache.getOrLoad("settings") { loads.incrementAndGet(); "stale" }
        cache.invalidate("settings") // a mutation happened
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "fresh" }
        assertEquals("fresh", second)
        assertEquals("invalidation must force a reload", 2, loads.get())
    }

    @Test fun differentKeysDoNotShare() = runBlocking {
        val clock = Clock()
        val cache = FreshReadCache<String>(windowMs = 5_000, now = { clock.ms })
        val a = cache.getOrLoad("target-a") { loads.incrementAndGet(); "a" }
        val b = cache.getOrLoad("target-b") { loads.incrementAndGet(); "b" }
        assertEquals("a", a)
        assertEquals("b", b)
        assertEquals("each key loads on its own", 2, loads.get())
    }

    @Test fun aFailedLoadIsNotCached() = runBlocking {
        val clock = Clock()
        val cache = FreshReadCache<String>(windowMs = 5_000, now = { clock.ms })
        val failed = runCatching { cache.getOrLoad("settings") { loads.incrementAndGet(); throw IllegalStateException("boom") } }
        assertEquals("boom", failed.exceptionOrNull()?.message)
        // The failure is not cached: the next read retries.
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "recovered" }
        assertEquals("recovered", second)
        assertEquals("a failed load must be retried", 2, loads.get())
    }

    // --- A60-6 FIX (F1): чтение, начатое до invalidate/clear, не записывает устаревшее значение. ---

    @Test fun aLoadCompletedAfterInvalidationIsNotCached() = runBlocking {
        val cache = FreshReadCache<String>(windowMs = 5_000)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val first = async {
            cache.getOrLoad("settings") { loads.incrementAndGet(); started.complete(Unit); gate.await(); "stale-value" }
        }
        started.await() // загрузка в полёте; getOrLoad уже запомнил поколение
        cache.invalidate("settings") // мутация произошла, пока load() висел в сети
        gate.complete(Unit)
        assertEquals("вызывающему результат возвращается в любом случае", "stale-value", first.await())
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "fresh-value" }
        assertEquals("устаревшее чтение не должно попадать в кеш", 2, loads.get())
        assertEquals("следующее чтение идёт в сеть, а не из кеша", "fresh-value", second)
    }

    @Test fun aLoadCompletedAfterClearIsNotCached() = runBlocking {
        val cache = FreshReadCache<String>(windowMs = 5_000)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val first = async {
            cache.getOrLoad("settings") { loads.incrementAndGet(); started.complete(Unit); gate.await(); "stale-value" }
        }
        started.await()
        cache.clear() // выход/смена аккаунта, пока load() висел в сети
        gate.complete(Unit)
        assertEquals("stale-value", first.await())
        val second = cache.getOrLoad("settings") { loads.incrementAndGet(); "fresh-value" }
        assertEquals("устаревшее чтение не должно попадать в кеш", 2, loads.get())
        assertEquals("fresh-value", second)
    }
}
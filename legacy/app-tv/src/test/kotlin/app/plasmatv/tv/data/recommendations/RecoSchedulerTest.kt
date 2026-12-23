package app.plasmatv.tv.data.recommendations

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecoSchedulerTest {
    private class Harness(scope: TestScope, startDelay: Long = 0) {
        val playing = MutableStateFlow(false)
        val snapshots = MutableStateFlow(1)
        val local = mutableListOf<Int>()
        val heavy = mutableListOf<Pair<Int, Long>>()
        val started = mutableListOf<Int>()
        var immediate: (Int) -> Boolean = { false }
        var work: suspend () -> Unit = {}
        val scheduler = RecoScheduler<Int>(playing, { scope.currentTime }, debounceMs = 2_000, graceMs = 30_000, startDelayMs = startDelay)

        fun start(scope: TestScope) = scope.launch {
            scheduler.run(snapshots, { local += it }, { immediate(it) }) { s -> started += s; work(); heavy += s to scope.currentTime }
        }
    }

    @Test fun `runs after the debounce when nothing plays`() = runTest {
        val h = Harness(this)
        val job = h.start(this)
        runCurrent()
        assertEquals(listOf(1), h.local)
        assertTrue(h.heavy.isEmpty())
        advanceTimeBy(2_001)
        assertEquals(listOf(1 to 2_000L), h.heavy)
        job.cancel()
    }

    @Test fun `playback blocks reading and running, the end waits the grace`() = runTest {
        val h = Harness(this)
        h.playing.value = true
        val job = h.start(this)
        runCurrent()
        // A progress write every 15 s while playing changes nothing: no snapshots are even read.
        h.snapshots.value = 2; advanceTimeBy(60_000)
        assertTrue(h.local.isEmpty()); assertTrue(h.started.isEmpty())
        val endedAt = currentTime
        h.playing.value = false
        runCurrent()
        // Local work is immediate, the heavy part waits for the grace.
        assertEquals(listOf(2), h.local)
        advanceTimeBy(29_000)
        assertTrue(h.started.isEmpty())
        advanceTimeBy(2_000)
        assertEquals(listOf(2), h.started)
        assertTrue(h.heavy.single().second >= endedAt + 30_000)
        job.cancel()
    }

    @Test fun `next episode starting inside the grace cancels the wait`() = runTest {
        val h = Harness(this)
        h.playing.value = true
        val job = h.start(this)
        runCurrent()
        h.playing.value = false; advanceTimeBy(10_000)
        h.playing.value = true; advanceTimeBy(120_000)
        assertTrue(h.started.isEmpty())
        h.playing.value = false; advanceTimeBy(29_000)
        assertTrue(h.started.isEmpty())
        advanceTimeBy(3_000)
        assertEquals(1, h.started.size)
        job.cancel()
    }

    @Test fun `playback during a calculation aborts it and the next snapshot repeats it`() = runTest {
        val h = Harness(this)
        h.work = { delay(10_000) }
        val job = h.start(this)
        advanceTimeBy(2_001 + 1_000)
        assertEquals(listOf(1), h.started)
        h.playing.value = true; runCurrent()
        advanceTimeBy(20_000)
        // Aborted: it never finished.
        assertTrue(h.heavy.isEmpty())
        h.snapshots.value = 2
        h.playing.value = false
        advanceTimeBy(2_000 + 30_000 + 12_000)
        assertEquals(listOf(2 to h.heavy.single().second), h.heavy)
        job.cancel()
    }

    @Test fun `a setting skips the grace but not the playback`() = runTest {
        val h = Harness(this)
        h.playing.value = true
        h.immediate = { it == 2 }
        val job = h.start(this)
        runCurrent()
        h.playing.value = false; runCurrent()
        h.snapshots.value = 2
        advanceTimeBy(2_001)
        // 2 s after playback ended, no 30 s wait.
        assertEquals(listOf(2), h.started)
        job.cancel()
    }

    @Test fun `first run after launch waits the start delay only once`() = runTest {
        val h = Harness(this, startDelay = 10_000)
        val job = h.start(this)
        advanceTimeBy(11_000)
        assertTrue(h.started.isEmpty())
        advanceTimeBy(2_000)
        assertEquals(listOf(1), h.started)
        h.snapshots.value = 2
        advanceTimeBy(2_001)
        assertEquals(listOf(1, 2), h.started)
        job.cancel()
    }

    @Test fun `playback activity counts nested screens`() {
        val a = PlaybackActivity()
        assertFalse(a.playing.value)
        a.enter(); a.enter()
        a.leave(); assertTrue(a.playing.value)
        a.leave(); assertFalse(a.playing.value)
        a.leave(); assertFalse(a.playing.value)
    }
}

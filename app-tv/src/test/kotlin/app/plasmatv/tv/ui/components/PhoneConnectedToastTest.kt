package app.plasmatv.tv.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneConnectedToastTest {
    @Test fun `notice stays four seconds and a newer phone restarts the time`() = runTest {
        val events = MutableSharedFlow<String>(extraBufferCapacity = 8)
        var shown: String? = null
        val job = launch { showForAWhile(events) { shown = it } }
        runCurrent()
        assertNull(shown)
        events.emit("iPhone"); runCurrent()
        advanceTimeBy(3_999); runCurrent()
        assertEquals("iPhone", shown)
        advanceTimeBy(1); runCurrent()
        assertNull(shown)
        events.emit("iPhone"); runCurrent()
        advanceTimeBy(3_000)
        events.emit("Android"); runCurrent()
        advanceTimeBy(3_999); runCurrent()
        assertEquals("Android", shown)
        advanceTimeBy(1); runCurrent()
        assertNull(shown)
        events.emit("iPad"); runCurrent()
        job.cancelAndJoin()
        assertNull(shown) // Nothing stays on screen after the host leaves.
    }
}

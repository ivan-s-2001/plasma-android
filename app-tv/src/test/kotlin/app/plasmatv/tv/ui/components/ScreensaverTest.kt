package app.plasmatv.tv.ui.components

import app.plasmatv.design.IdleTimer
import app.plasmatv.design.ScreensaverTiming
import app.plasmatv.design.msToNextMinute
import app.plasmatv.design.nextScreensaverSpot
import app.plasmatv.design.screensaverDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ScreensaverTest {
    private val minute = 60_000L

    @Test fun showsAfterTheTimeoutWithoutKeys() = runTest {
        val idle = IdleTimer(backgroundScope)
        idle.setTimeout(5 * minute)
        advanceTimeBy(5 * minute - 1); runCurrent()
        assertFalse(idle.visible.value)
        advanceTimeBy(2); runCurrent()
        assertTrue(idle.visible.value)
    }

    @Test fun everyKeyRestartsTheTimerAndTheWakingKeyIsReported() = runTest {
        val idle = IdleTimer(backgroundScope)
        idle.setTimeout(5 * minute)
        advanceTimeBy(4 * minute); runCurrent()
        assertFalse("a key before the timeout only restarts", idle.onKey())
        advanceTimeBy(4 * minute); runCurrent()
        assertFalse(idle.visible.value)
        advanceTimeBy(minute + 1); runCurrent()
        assertTrue(idle.visible.value)
        assertTrue("this key woke the screensaver: the caller swallows it", idle.onKey())
        assertFalse(idle.visible.value)
    }

    @Test fun offAndBlocked() = runTest {
        val idle = IdleTimer(backgroundScope)
        idle.setTimeout(0)
        advanceTimeBy(60 * minute); runCurrent()
        assertFalse(idle.visible.value)
        idle.setTimeout(minute)
        idle.block() // playback, sign-in code, system dialog
        advanceTimeBy(10 * minute); runCurrent()
        assertFalse(idle.visible.value)
        idle.unblock()
        advanceTimeBy(minute + 1); runCurrent()
        assertTrue(idle.visible.value)
        idle.block()
        assertFalse("blocking hides it at once", idle.visible.value)
        coroutineContext.cancelChildren()
    }

    @Test fun nestedBlocksNeedEveryUnblock() = runTest {
        val idle = IdleTimer(backgroundScope)
        idle.setTimeout(minute)
        idle.block(); idle.block(); idle.unblock()
        advanceTimeBy(2 * minute); runCurrent()
        assertFalse(idle.visible.value)
        idle.unblock()
        advanceTimeBy(minute + 1); runCurrent()
        assertTrue(idle.visible.value)
    }

    @Test fun movesToAnotherEdgeSpotAndTheClockStaysOpposite() {
        val random = Random(1)
        var spot = nextScreensaverSpot(null, random)
        repeat(500) {
            val next = nextScreensaverSpot(spot, random)
            assertFalse("never the same place twice", next.artX == spot.artX && next.artY == spot.artY)
            assertFalse("never the centre", next.artX == .5f && next.artY == .5f)
            if (next.artX != .5f) assertEquals(1f - next.artX, next.clockX)
            if (next.artY != .5f) assertEquals(1f - next.artY, next.clockY)
            spot = next
        }
        assertEquals(45_000L, ScreensaverTiming.MOVE_EVERY_MS)
        assertEquals(400, ScreensaverTiming.FADE_MS)
        assertEquals(3 * minute, ScreensaverTiming.OLED_PAUSE_MS)
    }

    @Test fun clockTicksOncePerMinute() {
        assertEquals(60_000L, msToNextMinute(LocalDateTime.of(2026, 11, 21, 18, 42, 0)))
        assertEquals(15_500L, msToNextMinute(LocalDateTime.of(2026, 11, 21, 18, 42, 44, 500_000_000)))
        assertEquals("Суббота, 21 ноября", screensaverDate(LocalDateTime.of(2026, 11, 21, 18, 42)))
    }
}

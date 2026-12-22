package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class StreamStallWatchdogTest {
    private class Clocked(private val watchdog: StreamStallWatchdog = StreamStallWatchdog()) {
        private var now = 0L
        var position = 0L
        var buffered = 0L
        var bytes = 0L
        var active = true
        var buffering = true
        var playing = false

        fun tick(): StallRecovery? =
            watchdog.sample(now, active, buffering, playing, position, buffered, bytes).also { now += 1_000 }

        fun wait(seconds: Int) = repeat(seconds) { assertNull("at tick $now", tick()) }
        fun gap(ms: Long) { now += ms }
        fun reset() = watchdog.resetObservation()
        fun manualRetry() = watchdog.resetOnUserRetry()
        fun transportFailed() = watchdog.recover()
    }

    @Test fun startupOrShortNetworkOutageDoesNotRestart() {
        val c = Clocked()
        c.wait(32)
        // A 30 s outage has ended; real data arrives, then playback starts.
        c.bytes += 1_024
        c.wait(1)
        c.buffered += 8_000
        c.wait(1)
        c.buffering = false
        c.playing = true
        repeat(90) {
            c.position += 1_000
            c.buffered += 1_000
            c.wait(1)
        }
    }

    @Test fun slowMediaTransferDoesNotRestartUntilBothSignalsGoSilent() {
        val c = Clocked()
        repeat(150) {
            // HTTP transfers arrive very slowly. The next frame is not ready yet.
            if (it % 20 == 0) c.bytes += 1_024
            c.wait(1)
        }
        // The last transfer was at 140 s. The first restart is at 175 s.
        c.wait(25)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun growingPlayableBufferWithoutNetworkReadsIsNotStuck() {
        val c = Clocked()
        repeat(150) {
            if (it % 15 == 0) c.buffered += 200
            c.wait(1)
        }
        c.wait(60)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun confirmedBufferingStallReopensOnceAndThenStops() {
        val c = Clocked()
        c.wait(75)
        assertEquals(StallRecovery.REOPEN, c.tick())
        // A new HTTP reader starts with a new counter; no forward playback after reopening.
        c.reset()
        c.wait(75)
        assertEquals(StallRecovery.EXHAUSTED, c.tick())
        c.manualRetry()
        c.wait(75)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun readyButNotMovingReopensOnlyAfterContinuousReadyWindow() {
        val c = Clocked()
        c.buffering = false
        c.playing = true
        c.buffered = 20_000
        c.wait(21)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun pauseBackgroundStageAndDiscontinuityNeverManufactureAStall() {
        val c = Clocked()
        c.wait(70)
        c.active = false
        c.wait(120)
        c.active = true
        c.wait(70)
        // Seek observation is cleared, without counting wait before the user seek.
        c.reset()
        c.position = 10_000_000L
        c.buffered = c.position
        c.wait(70)
        // A long blocked main thread/suspend must not count as an observed stall.
        c.gap(90_000)
        c.wait(75)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun readyBufferingTransitionsCannotHideAnActualFreeze() {
        val c = Clocked()
        repeat(75) {
            c.buffering = it % 2 == 0
            c.playing = !c.buffering
            c.wait(1)
        }
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun cooldownRequiresActualContinuousPlaybackNotWallClock() {
        val c = Clocked()
        assertEquals(StallRecovery.REOPEN, c.transportFailed())
        c.active = false
        c.wait(300)
        c.active = true
        c.wait(75)
        assertEquals(StallRecovery.EXHAUSTED, c.tick())

        c.buffering = false
        c.playing = true
        repeat(61) {
            c.position += 1_000
            c.buffered += 1_000
            c.wait(1)
        }
        c.buffering = true
        c.playing = false
        c.wait(74)
        assertEquals(StallRecovery.REOPEN, c.tick())
    }

    @Test fun networkErrorsShareTheSameSingleReopenBudget() {
        val c = Clocked()
        assertEquals(StallRecovery.REOPEN, c.transportFailed())
        c.wait(75)
        assertEquals(StallRecovery.EXHAUSTED, c.tick())
        assertEquals(StallRecovery.EXHAUSTED, c.transportFailed())
    }
}

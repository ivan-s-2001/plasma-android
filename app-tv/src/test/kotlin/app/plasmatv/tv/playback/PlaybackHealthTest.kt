package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackHealthTest {
    @Test fun forecastAndMemoryBounds() {
        assertEquals(180.0, depletionSeconds(60000, 2.0 / 3)!!, .01)
        assertNull(depletionSeconds(60000, 1.0))
        assertEquals(32, autoPlayerMiB(256, 200, true))
        assertEquals(16, autoPlayerMiB(256, 64, false))
        assertEquals(96, autoPlayerMiB(512, 400, false))
    }

    @Test fun oneStallPerTransitionAndCooldown() {
        val p = RefillPolicy()
        repeat(3) { i ->
            val start = i * 30000L + 1
            repeat(1000) { p.update(true, start + it) }
            assertEquals(8000 + 6000 * i, p.goalMs)
            p.update(false, start + 3000)
        }
        assertEquals(3, p.stalls)
        assertEquals(9000L, p.stalledMs(100000))
        p.update(true, 200000)
        assertEquals(8000, p.goalMs)
    }

    @Test fun tenSimulatedHoursWithOutagesAndSeeks() {
        val health = PlaybackHealth()
        var pos = 0L
        var ahead = 45000L
        repeat(36000) { tick ->
            val offline = tick % 600 in 30..59 || tick % 600 in 300..309
            pos += 1000
            if (tick % 1200 == 200) pos += 300000
            ahead = minOf(45000L, ahead + if (offline) -1000L else 1000L)
            health.sample(tick * 1000L, pos, pos + ahead, 100000000, 375000000000L,
                1f, if (offline) 0.0 else 8000000.0, true, 1048576L)
            assertTrue(ahead > 0)
            if (offline || tick % 1200 == 200) assertFalse(health.surplus)
            if (tick % 600 == 59) assertTrue(health.runway!! < 16)
            if (tick % 600 == 180) assertTrue(health.surplus)
        }
    }
}

package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToLong
import kotlin.random.Random

class FrameRateEstimatorTest {
    @Test fun tenThousandStartsPerRateWithMillisecondPts() {
        for (rate in STANDARD_FRAME_RATES) for (round in listOf(false, true)) {
            var wrong = 0
            var missing = 0
            for (start in 0 until 10_000) {
                val estimator = FrameRateEstimator()
                var result: Float? = null
                for (frame in 0..640) {
                    val milliseconds = (start + frame) * 1000.0 / rate
                    val pts = (if (round) milliseconds.roundToLong() else milliseconds.toLong()) * 1000
                    val next = estimator.add(pts)
                    if (frame * 1_000_000.0 / rate < 5_000_000) assertNull(next)
                    if (next != null && next > 0) { result = next; break }
                }
                if (result == null) missing++ else if (result != rate) wrong++
            }
            println("rate=$rate round=$round starts=10000 wrong=$wrong missing=$missing")
            assertEquals("rate=$rate round=$round missing", 0, missing)
            assertTrue("rate=$rate round=$round wrong=$wrong", wrong < 100)
        }
    }

    @Test fun outliersDoNotBecomeSourceRate() {
        val estimator = FrameRateEstimator()
        var pts = 0L
        estimator.add(pts)
        var result: Float? = null
        repeat(400) { i ->
            pts += when (i) { in 0..5 -> 80_000L; 15 -> 1_000L; else -> 40_000L }
            estimator.add(pts)?.takeIf { it > 0 }?.let { result = it }
        }
        assertEquals(25f, result)
    }

    @Test fun discontinuityAndNewSourceResetSample() {
        val estimator = FrameRateEstimator()
        repeat(100) { estimator.add(it * 40_000L) }
        estimator.add(0L)
        repeat(124) { assertNull(estimator.add((it + 1) * 40_000L)) }
        var result: Float? = null
        for (i in 125..200) estimator.add(i * 40_000L)?.let { result = it }
        assertEquals(25f, result)
        estimator.reset()
        assertNull(estimator.add(100L))
        assertFalse(useMedia3FrameRateHint(false, -1f))
        assertFalse(useMedia3FrameRateHint(true, 25f))
        assertTrue(useMedia3FrameRateHint(true, -1f))
        assertTrue(useMedia3FrameRateHint(true, 0f))
    }

    @Test fun slidesAfterFailedEstimate() {
        for (initialRate in listOf(27.0, 240.0)) {
            val estimator = FrameRateEstimator()
            var pts = 0L
            var initial: Float? = null
            repeat(if (initialRate > 60) 3000 else 400) {
                estimator.add(pts)?.let { initial = it }
                pts += (1_000_000.0 / initialRate).roundToLong()
            }
            assertEquals(-1f, initial)
            var result: Float? = null
            repeat(800) {
                estimator.add(pts)?.let { result = it }
                pts += 33_333L
            }
            assertEquals(30f, result)
        }
    }

    @Test fun seekAfterFixationNeverReleasesOrRepeatsMode() {
        for (rate in listOf(23.976f, 25f, 59.94f, 60f)) {
            val estimator = FrameRateEstimator()
            val port = ModeProbe()
            val requests = FrameRateRequests(port)
            fun add(pts: Long) { estimator.add(pts)?.let { port.publish(requests, it) } }
            repeat(800) { add((it * 1_000_000.0 / rate).roundToLong()) }
            assertEquals(1, port.count)
            var pts = (800 * 1_000_000.0 / rate).roundToLong() + 10_000_000L
            repeat(1000) { add(pts); pts += (1_000_000.0 / rate).roundToLong() }
            assertEquals(1, port.count)
            assertEquals(0, port.clears)
            assertEquals(rate, port.rate)
            assertTrue(requests.ownsSurface)
        }
    }

    @Test fun forwardSeekBeforeFixationDoesNotCountAsSamplingTimeOrFailure() {
        val estimator = FrameRateEstimator()
        repeat(120) { assertNull(estimator.add(it * 40_000L)) }
        val afterSeek = 120 * 40_000L + 10_000_000L
        assertNull(estimator.add(afterSeek))
        repeat(124) { assertNull(estimator.add(afterSeek + (it + 1) * 40_000L)) }
        val results = (125..300).mapNotNull { estimator.add(afterSeek + it * 40_000L) }
        assertEquals(listOf(25f), results)
    }

    @Test fun minuteWithFivePercentDropsPublishesOneUnchangingMode() {
        for ((exact, expected) in listOf(60000.0 / 1001 to 59.94f, 60.0 to 60f)) {
            for (seed in 0 until 100) {
                val random = Random(seed)
                val phase = random.nextDouble() * 1_000_000
                val estimator = FrameRateEstimator()
                val port = ModeProbe()
                val requests = FrameRateRequests(port)
                repeat((exact * 60).toInt()) { frame ->
                    if (random.nextDouble() >= 0.05) {
                        val pts = ((phase + frame * 1_000_000 / exact) / 1000).roundToLong() * 1000
                        estimator.add(pts)?.let { port.publish(requests, it) }
                    }
                }
                assertEquals("$expected seed=$seed", 1, port.count)
                assertEquals("$expected seed=$seed", expected, port.rate)
                assertEquals(0, port.clears)
            }
        }
    }

    @Test fun newVideoResetsFixationButEquivalentFormatDoesNotIdentifyANewVideo() {
        assertEquals(FrameRateVideoIdentity.of(-1f, 1920, 1080), FrameRateVideoIdentity.of(0f, 1920, 1080))
        assertEquals(FrameRateVideoIdentity.of(23.98f, 1920, 1080), FrameRateVideoIdentity.of(23.976f, 1920, 1080))
        assertNotEquals(FrameRateVideoIdentity.of(-1f, 1920, 1080), FrameRateVideoIdentity.of(-1f, 3840, 2160))
        assertNotEquals(FrameRateVideoIdentity.of(25f, 1920, 1080), FrameRateVideoIdentity.of(30f, 1920, 1080))
        val estimator = FrameRateEstimator()
        repeat(400) { estimator.add(it * 40_000L) }
        estimator.reset() // New MediaItem or rate/resolution key, not a PTS seek.
        var result: Float? = null
        repeat(400) { estimator.add((it * 1_000_000.0 / 30).roundToLong())?.let { result = it } }
        assertEquals(30f, result)
    }

    private class ModeProbe : FrameRatePort {
        var count = 0
        var clears = 0
        var rate = 0f
        fun publish(requests: FrameRateRequests, value: Float) {
            requests.apply(true, value, FrameRateMode(1, 1920, 1080, value).takeIf { value > 0 }, FrameRatePath.SURFACE_ALWAYS)
        }
        override fun request(rate: Float, mode: FrameRateMode, path: FrameRatePath) { count++; this.rate = rate }
        override fun clearSurface() { clears++ }
        override fun restoreWindow() = Unit
    }

    @Test fun declaredAndEstimatedRatesUseSameTableAndOwnership() {
        assertEquals(23.976f, standardFrameRate(23.98))
        assertEquals(29.97f, standardFrameRate(29.971))
        assertEquals(60f, standardFrameRate(60.001))
        assertNull(standardFrameRate(27.0))
        assertNull(standardFrameRate(-1.0))
        // Same effective rate for MP4 Format or estimated MKV, including pause/resume.
        for (effective in listOf(23.976f, 25f, 60f)) {
            assertFalse(useMedia3FrameRateHint(true, effective))
            assertFalse(useMedia3FrameRateHint(false, effective))
        }
    }
}

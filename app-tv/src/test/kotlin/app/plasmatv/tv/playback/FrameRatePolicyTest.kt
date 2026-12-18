package app.plasmatv.tv.playback

import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SettingScope
import org.junit.Assert.*
import org.junit.Test

class FrameRatePolicyTest {
    private fun mode(id: Int, rate: Float, width: Int = 3840, height: Int = 2160) = FrameRateMode(id, width, height, rate)

    @Test fun ratesAndResolutions() {
        val rates = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)
        for ((width, height) in listOf(3840 to 2160, 1920 to 1080)) {
            val current = mode(99, 60f, width, height)
            val modes = rates.mapIndexed { index, rate -> mode(index, rate, width, height) }
            for (rate in rates) assertEquals("$width x $height $rate", rate,
                selectFrameRateMode(modes, current, rate)!!.rate, 0.001f)
        }
    }

    @Test fun integerMultiplesAndFractionalFamilies() {
        for ((source, multiple) in listOf(23.976f to 47.952f, 24f to 48f, 25f to 50f, 29.97f to 59.94f, 30f to 60f)) {
            val current = mode(99, 60f)
            assertEquals(multiple, selectFrameRateMode(listOf(mode(1, multiple)), current, source)!!.rate, 0.001f)
        }
        assertNull(selectFrameRateMode(listOf(mode(1, 24f)), mode(99, 60f), 23.976f))
        assertNull(selectFrameRateMode(listOf(mode(1, 60f)), mode(99, 60f), 29.97f))
    }

    @Test fun noResolutionChangeOrGuessForUnknownRate() {
        val current = mode(99, 60f)
        assertNull(selectFrameRateMode(listOf(mode(1, 24f, 1920, 1080)), current, 24f))
        for (rate in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(selectFrameRateMode(listOf(current), current, rate))
        }
        assertNull(selectFrameRateMode(listOf(current), current, 25f))
        assertNull(selectFrameRateMode(emptyList(), current, 24f))
        assertEquals(1, selectFrameRateMode(listOf(mode(2, 48f), mode(1, 24f)), current, 24f)?.id)
    }

    @Test fun preferSeamlessMultipleToNonSeamlessExactMode() {
        val current = mode(99, 60f)
        val modes = listOf(mode(1, 24f), mode(2, 48f))
        assertEquals(2, selectFrameRateMode(modes, current, 24f, listOf(60f, 48f))?.id)
        assertEquals(99, selectFrameRateMode(listOf(mode(1, 30f), current), current, 30f, listOf(60f))?.id)
    }

    @Test fun apiBranches() {
        for (api in listOf(28, 29)) for (seamless in listOf(false, true)) assertEquals(FrameRatePath.WINDOW, frameRatePath(api, seamless))
        assertEquals(FrameRatePath.SURFACE, frameRatePath(30, true))
        assertEquals(FrameRatePath.SURFACE_AND_WINDOW, frameRatePath(30, false))
        for (api in listOf(31, 34, 37)) {
            assertEquals(FrameRatePath.SURFACE_SEAMLESS, frameRatePath(api, true))
            assertEquals(FrameRatePath.SURFACE_ALWAYS, frameRatePath(api, false))
        }
    }

    @Test fun offNeverRequestsAndStopRestoresOriginalPreferenceOnce() {
        val port = FakePort()
        val requests = FrameRateRequests(port)
        requests.apply(false, 24f, mode(2, 24f), FrameRatePath.WINDOW)
        assertEquals(0, port.requests)
        assertEquals(0, port.restores)
        requests.apply(true, 24f, mode(2, 24f), FrameRatePath.WINDOW)
        assertEquals(2, port.preference)
        requests.stop()
        requests.stop()
        assertEquals(0, port.preference)
        assertEquals(0f, port.hint)
        assertEquals(1, port.restores)
        assertEquals(SettingScope.DEVICE, SettingKeys.FRAME_RATE_AUTO.scope)
        assertTrue(SettingKeys.FRAME_RATE_AUTO in SettingKeys.ALL)
    }

    @Test fun nextVideoWithoutModeOrKnownRateReleasesPreviousRequest() {
        for (rate in listOf(25f, -1f, Float.NaN)) {
            val port = FakePort()
            val requests = FrameRateRequests(port)
            requests.apply(true, 24f, mode(2, 24f), FrameRatePath.SURFACE_AND_WINDOW)
            requests.apply(true, 0f, null, FrameRatePath.WINDOW) // still waiting for new format
            assertEquals(2, port.preference)
            assertEquals(24f, port.hint)
            assertTrue(requests.ownsSurface)
            assertFalse(useMedia3FrameRateHint(true, 0f, requests.ownsSurface))
            requests.apply(true, rate, null, FrameRatePath.WINDOW)
            assertEquals(0, port.preference)
            assertEquals(0f, port.hint)
            assertFalse(requests.ownsSurface)
            assertTrue(useMedia3FrameRateHint(true, -1f, requests.ownsSurface))
            assertEquals(1, port.restores)
        }
    }

    @Test fun surfaceOnlyNeverPinsWindowAndClearsNativeHintOnExit() {
        val port = FakePort()
        val requests = FrameRateRequests(port)
        requests.apply(true, 24f, mode(2, 24f), FrameRatePath.SURFACE_ALWAYS)
        requests.stop()
        assertEquals(0, port.preference)
        assertEquals(0f, port.hint)
        assertEquals(0, port.restores)
        port.hint = 25f // unknown-format Media3 owns this hint, independent of our requests
        requests.stop()
        assertEquals(0f, port.hint)
    }

    private class FakePort : FrameRatePort {
        var preference = 0
        var hint = 0f
        var requests = 0
        var restores = 0
        override fun request(rate: Float, mode: FrameRateMode, path: FrameRatePath) {
            requests++
            hint = rate
            if (path == FrameRatePath.WINDOW || path == FrameRatePath.SURFACE_AND_WINDOW) preference = mode.id
        }
        override fun clearSurface() { hint = 0f }
        override fun restoreWindow() { preference = 0; restores++ }
    }
}

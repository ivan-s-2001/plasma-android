package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.DefaultAllocator
import app.plasmatv.tv.data.PlayerBuffer
import org.junit.Assert.*
import org.junit.Test

/** Media3 exposes no getters: the fields of the built load control are read directly. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerLoadControlTest {
    private fun DefaultLoadControl.field(name: String): Any? =
        DefaultLoadControl::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private fun DefaultLoadControl.values() = listOf("minBufferUs", "maxBufferUs", "bufferForPlaybackUs",
        "bufferForPlaybackAfterRebufferUs", "backBufferDurationUs", "targetBufferBytesOverwrite",
        "retainBackBufferFromKeyframe", "prioritizeTimeOverSizeThresholds").associateWith { field(it) }

    private fun expected(min: Int, max: Int, start: Int, rebuffer: Int, back: Int, bytes: Int) = mapOf<String, Any>(
        "minBufferUs" to min * 1_000_000L, "maxBufferUs" to max * 1_000_000L, "bufferForPlaybackUs" to start * 1_000_000L,
        "bufferForPlaybackAfterRebufferUs" to rebuffer * 1_000_000L, "backBufferDurationUs" to back * 1_000_000L,
        "targetBufferBytesOverwrite" to bytes, "retainBackBufferFromKeyframe" to (back > 0),
        "prioritizeTimeOverSizeThresholds" to false)

    private val custom = PlayerBuffer(true, minSec = 15, maxSec = 90, startSec = 3, rebufferSec = 6, backSec = 30, targetMb = 48)
    private val kinds = listOf<(PlayerBuffer) -> DefaultLoadControl>({ playerLoadControl(it) }, { playerLoadControl(it) { true } })

    @Test fun `without a custom buffer the player keeps its values and 64 MiB`() {
        // Stored numbers are ignored while the switch is off.
        kinds.forEach { build -> assertEquals(expected(50, 50, 3, 8, 0, 64 * 1024 * 1024), build(custom.copy(custom = false)).values()) }
    }

    @Test fun `a custom buffer reaches both the player and the staged candidate`() {
        kinds.forEach { build -> assertEquals(expected(15, 90, 3, 6, 30, 48 * 1024 * 1024), build(custom).values()) }
    }

    @Test fun `target auto is 64 MiB and a large value is cut to the heap limit`() {
        assertEquals(PLAYER_BUFFER_BYTES, targetBufferBytes(custom.copy(targetMb = 0), 96))
        assertEquals(96 * 1024 * 1024, targetBufferBytes(custom.copy(targetMb = 256), 96))
    }

    @Test fun `indicators follow the custom thresholds only when they are on`() {
        assertEquals(3_000f, startIndicatorMs(PlayerBuffer()))
        assertEquals(8_000f, rebufferIndicatorMs(PlayerBuffer()))
        assertEquals(3_000f, startIndicatorMs(custom))
        assertEquals(6_000f, rebufferIndicatorMs(custom))
    }

    private val timeline = SinglePeriodTimeline(
        60_000_000L,
        true,
        false,
        false,
        null,
        MediaItem.Builder().setUri("http://127.0.0.1:8090/stream.mkv").build(),
    )

    private fun loadParams(bufferedDurationUs: Long, refill: Boolean = false) = LoadControl.Parameters(
        PlayerId.UNSET,
        timeline,
        MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
        0L,
        bufferedDurationUs,
        1f,
        true,
        refill,
        C.TIME_UNSET,
        C.TIME_UNSET,
    )

    @Test fun repeatedStallsRequireMorePlayableTimeButRespectTheByteLimit() {
        // Under pressure no extra reserve is safe; the byte limit must allow progress.
        val control = playerLoadControl(PlayerBuffer(), DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), { 32L * MIB })
        control.onPrepared(PlayerId.UNSET)
        assertFalse(control.shouldStartPlayback(loadParams(2_900_000)))
        assertTrue(control.shouldStartPlayback(loadParams(3_000_000)))
        assertFalse(control.shouldStartPlayback(loadParams(5_000_000, true)))
        assertTrue(control.shouldStartPlayback(loadParams(8_000_000, true)))
        assertFalse(control.shouldStartPlayback(loadParams(8_000_000, true)))
        assertTrue(control.shouldStartPlayback(loadParams(14_000_000, true)))
        allocateBytes(control, PLAYER_BUFFER_BYTES)
        assertTrue(control.shouldStartPlayback(loadParams(4_000_000, true)))
    }

    @Test fun `recovery keeps loading past the soft byte target before resuming`() {
        val control = playerLoadControl(PlayerBuffer(), DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), { 128L * MIB })
        control.onPrepared(PlayerId.UNSET)
        allocateBytes(control, PLAYER_BUFFER_BYTES)
        val short = loadParams(4_000_000, refill = true)
        assertFalse(control.shouldStartPlayback(short))
        assertTrue(control.shouldContinueLoading(short))
        assertTrue(control.shouldStartPlayback(loadParams(8_000_000, refill = true)))
    }

    @Test fun `recovery resumes when the bounded reserve is exhausted`() {
        val control = playerLoadControl(PlayerBuffer(), DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), { 128L * MIB })
        control.onPrepared(PlayerId.UNSET)
        allocateBytes(control, PLAYER_BUFFER_BYTES + 16 * MIB)
        val short = loadParams(4_000_000, refill = true)
        assertFalse(control.shouldContinueLoading(short))
        assertTrue(control.shouldStartPlayback(short))
    }

    @Test fun `recovery backs off safely if heap pressure rises during refill`() {
        var headroom = 128L * MIB
        val control = playerLoadControl(PlayerBuffer(), DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), { headroom })
        control.onPrepared(PlayerId.UNSET)
        allocateBytes(control, PLAYER_BUFFER_BYTES)
        val short = loadParams(4_000_000, refill = true)
        assertFalse(control.shouldStartPlayback(short))
        headroom = 64L * MIB
        assertFalse(control.shouldContinueLoading(short))
        assertTrue(control.shouldStartPlayback(short))
    }

    @Test fun `constrained TV disables speculative reserve and limits recovery to eight MiB`() {
        val control = PlasmaLoadControl(PlayerBuffer(), DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            null, { 128L * MIB }, budget = 32 * MIB, constrained = true)
        control.onPrepared(PlayerId.UNSET)
        allocateBytes(control, 32 * MIB)
        control.atRisk = true
        assertFalse(control.shouldContinueLoading(loadParams(4_000_000)))
        val short = loadParams(4_000_000, refill = true)
        assertFalse(control.shouldStartPlayback(short))
        assertTrue(control.shouldContinueLoading(short))
        allocateBytes(control, 8 * MIB)
        assertFalse(control.shouldContinueLoading(short))
        assertTrue(control.shouldStartPlayback(short))
    }

    private fun allocateBytes(control: DefaultLoadControl, bytes: Int) {
        val playerAllocator = control.getAllocator(PlayerId.UNSET)
        val count = bytes / C.DEFAULT_BUFFER_SEGMENT_SIZE
        repeat(count) { playerAllocator.allocate() }
    }

    @Test fun `allows overflow above target bytes when buffered duration is below 1 s and heap headroom is sufficient`() {
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        var headroom = DEADLOCK_HEAP_HEADROOM_BYTES + 1
        val control = playerLoadControl(PlayerBuffer(), allocator = allocator, heapHeadroomBytes = { headroom })
        control.onPrepared(PlayerId.UNSET)
        // Fill exactly to the 64 MiB target so DefaultLoadControl would normally stop loading.
        allocateBytes(control, PLAYER_BUFFER_BYTES)

        assertTrue(control.shouldContinueLoading(loadParams(DEADLOCK_BUFFER_FLOOR_US - 1)))
        // At >= 1 s of buffered media, normal byte limit applies again.
        assertFalse(control.shouldContinueLoading(loadParams(DEADLOCK_BUFFER_FLOOR_US)))

        // Low heap (<= 48 MiB) refuses overflow even below 1 s.
        headroom = DEADLOCK_HEAP_HEADROOM_BYTES
        assertFalse(control.shouldContinueLoading(loadParams(DEADLOCK_BUFFER_FLOOR_US - 1)))
    }

    @Test fun `caps deadlock overflow at +64 MiB even with plenty of heap`() {
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val control = playerLoadControl(
            PlayerBuffer(),
            allocator = allocator,
            heapHeadroomBytes = { 512L * 1024 * 1024 },
        )
        control.onPrepared(PlayerId.UNSET)
        // Fill up to target + 64 MiB - 1 segment: still allowed.
        allocateBytes(control, PLAYER_BUFFER_BYTES + DEADLOCK_OVERFLOW_MAX_BYTES - C.DEFAULT_BUFFER_SEGMENT_SIZE)
        assertTrue(control.shouldContinueLoading(loadParams(500_000L)))
        // Reaching target + 64 MiB stops overflow.
        control.getAllocator(PlayerId.UNSET).allocate()
        assertFalse(control.shouldContinueLoading(loadParams(500_000L)))
    }
}

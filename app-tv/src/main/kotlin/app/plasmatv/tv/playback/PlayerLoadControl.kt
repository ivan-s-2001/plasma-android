package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import app.plasmatv.tv.data.PlayerBuffer

/**
 * Bytes the player buffers ahead, in the Java heap (64 KiB segments). Media3's default for a network
 * source is ≈144 MB (video 125 MB + audio 12.5 MB): a 4K file reaches it within ~15 s of the 50 s
 * target, and the heap of a TV app is limited to 192 MiB (Google TV, 4K HDR/.13: 150-185 MB during 4K, docs/27).
 * TorrServer already reads ahead from peers in its own cache, so the player buffer only has to cover
 * the LAN: 64 MiB is ≈29 s of an 18.6 Mbit/s 4K encode and ≈7 s of an 80 Mbit/s remux.
 */
internal const val PLAYER_BUFFER_BYTES = 64 * 1024 * 1024

/**
 * Minimum buffered duration across all tracks before a byte-cap deadlock can happen:
 * on multi-track 4K remuxes or loosely interleaved TS, filling [targetBufferBytes] before
 * 1 s of the lagging track arrives would otherwise stall loading forever.
 */
internal const val DEADLOCK_BUFFER_FLOOR_US = 1_000_000L

/** Maximum extra bytes allowed above [targetBufferBytes] when breaking a byte-cap deadlock. */
internal const val DEADLOCK_OVERFLOW_MAX_BYTES = 64 * 1024 * 1024

/** Minimum free Java heap headroom required before allowing deadlock overflow (protects 192 MiB TV heaps). */
internal const val DEADLOCK_HEAP_HEADROOM_BYTES = 48L * 1024 * 1024

private const val REFILL_RESERVE_BYTES = 16L * MIB
private const val REFILL_RESERVE_HEADROOM = 64L * MIB
private const val STAGING_BYTES = 16 * 1024 * 1024
private const val STAGING_MIN_US = 3_000_000L

internal fun targetBufferBytes(buffer: PlayerBuffer, maxTargetMb: Int = PlayerBuffer.maxTargetMb()): Int =
    if (buffer.custom && buffer.targetMb > 0) buffer.targetMb.coerceAtMost(maxTargetMb) * 1024 * 1024 else PLAYER_BUFFER_BYTES

internal fun defaultHeapHeadroomBytes(): Long {
    val runtime = Runtime.getRuntime()
    val used = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
    return (runtime.maxMemory() - used).coerceAtLeast(0L)
}

internal fun shouldOverflowForDeadlock(
    bufferedDurationUs: Long,
    allocatedBytes: Long,
    maxOverflowBytes: Long,
    heapHeadroomBytes: Long,
): Boolean = bufferedDurationUs < DEADLOCK_BUFFER_FLOOR_US &&
    allocatedBytes < maxOverflowBytes &&
    heapHeadroomBytes > DEADLOCK_HEAP_HEADROOM_BYTES

/** The player's own values unless «Свой буфер» is on. [staging] marks a candidate prepared next to the playing one. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun playerLoadControl(
    buffer: PlayerBuffer,
    staging: (() -> Boolean)? = null,
): DefaultLoadControl = playerLoadControl(
    buffer = buffer,
    allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    heapHeadroomBytes = ::defaultHeapHeadroomBytes,
    staging = staging,
)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playerLoadControl(
    buffer: PlayerBuffer,
    allocator: DefaultAllocator,
    heapHeadroomBytes: () -> Long,
    staging: (() -> Boolean)? = null,
): DefaultLoadControl = PlasmaLoadControl(buffer, allocator, staging, heapHeadroomBytes)

/**
 * Extends [DefaultLoadControl] with:
 * - deadlock overflow: when [LoadControl.Parameters.bufferedDurationUs] < 1 s, allows loading past
 *   [targetBufferBytes] by up to +64 MiB while Java heap headroom stays > 48 MiB;
 * - staging cap: avoids filling a second full player buffer during episode/source switch overlap.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlasmaLoadControl(
    private val buffer: PlayerBuffer,
    private val allocator: DefaultAllocator,
    private val staging: (() -> Boolean)?,
    private val heapHeadroomBytes: () -> Long,
    val budget: Int = targetBufferBytes(buffer),
    val refill: RefillPolicy = RefillPolicy(),
    private val constrained: Boolean = false,
) : DefaultLoadControl(
    allocator,
    if (buffer.custom) buffer.minSec * 1000 else DEFAULT_MIN_BUFFER_MS,
    // Media3 validates both local and streaming thresholds, even for an HTTP stream.
    if (buffer.custom) buffer.minSec * 1000 else maxOf(DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS, 8_000),
    if (buffer.custom) buffer.maxSec * 1000 else DEFAULT_MAX_BUFFER_MS,
    if (buffer.custom) buffer.maxSec * 1000 else DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    if (buffer.custom) buffer.startSec * 1000 else 3_000,
    if (buffer.custom) buffer.startSec * 1000 else 3_000,
    if (buffer.custom) buffer.rebufferSec * 1000 else 8_000,
    if (buffer.custom) buffer.rebufferSec * 1000 else 8_000,
    budget, false, false,
    if (buffer.custom) buffer.backSec * 1000 else DEFAULT_BACK_BUFFER_DURATION_MS,
    if (buffer.custom) buffer.backSec > 0 else DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
) {
    /** The candidate must still reach the start threshold, however long the user made it. */
    private val stagingUs = maxOf(STAGING_MIN_US, if (buffer.custom) buffer.startSec * 1_000_000L else 0L)
    private val maxOverflowBytes = budget.toLong() + if (constrained) 16L * MIB else DEADLOCK_OVERFLOW_MAX_BYTES.toLong()
    private val recoveryReserveBytes = if (constrained) 8L * MIB else REFILL_RESERVE_BYTES

    @Volatile var atRisk = false
    val allocatedBytes get() = allocator.totalBytesAllocated

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        refill.update(parameters.rebuffering, System.nanoTime() / 1_000_000)
        val ready = super.shouldStartPlayback(parameters)
        if (!ready) return false
        if (buffer.custom || !parameters.rebuffering || staging?.invoke() == true) {
            refill.update(false, System.nanoTime() / 1_000_000)
            return true
        }
        // A byte target is not a hard limit: if the recovery reserve can still load data,
        // wait for playable time instead of restarting repeatedly with only a few seconds.
        // Fall back at the actual safe ceiling so a high-bitrate / poorly interleaved file
        // cannot deadlock when its requested duration does not fit in memory.
        val allocated = allocatedBytes.toLong()
        val start = parameters.bufferedDurationUs >= refillGoalUs(parameters) ||
            (allocated >= budget && !extraLoadingAllowed(parameters, allocated, heapHeadroomBytes()))
        if (start) refill.update(false, System.nanoTime() / 1_000_000)
        return start
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val allocated = allocator.totalBytesAllocated.toLong()
        val withinStagingCap = staging == null || !staging() ||
            allocated < STAGING_BYTES || parameters.bufferedDurationUs < stagingUs
        if (!withinStagingCap) return false
        val loading = super.shouldContinueLoading(parameters)
        if (loading) {
            // Reserve codec headroom, but never block reaching a mandatory refill threshold.
            if (!buffer.custom && !parameters.rebuffering && parameters.bufferedDurationUs >= 12_000_000L &&
                heapHeadroomBytes() < 32L * MIB) return false
            return true
        }
        return extraLoadingAllowed(parameters, allocated, heapHeadroomBytes())
    }

    private fun refillGoalUs(parameters: LoadControl.Parameters): Long =
        (refill.goalMs * 1000.0 * parameters.playbackSpeed).toLong()

    /** Keep start and load decisions consistent even before the UI's next risk sample. */
    private fun extraLoadingAllowed(parameters: LoadControl.Parameters, allocated: Long, headroom: Long): Boolean {
        val targetUs = if (parameters.rebuffering) refillGoalUs(parameters) else 24_000_000L
        if (!buffer.custom && staging?.invoke() != true && (parameters.rebuffering || (!constrained && atRisk)) &&
            parameters.bufferedDurationUs < targetUs && allocated < budget + recoveryReserveBytes &&
            headroom > REFILL_RESERVE_HEADROOM) return true
        return shouldOverflowForDeadlock(
            bufferedDurationUs = parameters.bufferedDurationUs,
            allocatedBytes = allocated,
            maxOverflowBytes = maxOverflowBytes,
            heapHeadroomBytes = headroom,
        )
    }
}

package app.plasmatv.tv.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/** Sliding PTS window until the first stable result; fixed until [reset] for a new video. */
internal class FrameRateEstimator {
    private var previous: Long? = null
    private val deltas = LongArray(640) // Includes 10 seconds even at 60 fps.
    private var head = 0
    private var size = 0
    private var sum = 0L
    private var elapsed = 0L
    private var sinceAnalysis = 0
    private var candidate: Float? = null
    private var fixedRate: Float? = null
    private var intervalUs = 0.0
    fun reset() {
        fixedRate = null
        resetSample()
    }
    private fun resetSample() {
        previous = null; head = 0; size = 0; sum = 0; elapsed = 0
        sinceAnalysis = 0; candidate = null; intervalUs = 0.0
    }
    fun add(presentationTimeUs: Long): Float? {
        val last = previous
        previous = presentationTimeUs
        if (last == null) return null
        val delta = presentationTimeUs - last
        val reference = fixedRate?.let { 1_000_000.0 / it } ?: intervalUs
        // Allow 2 ms for millisecond timestamp quantization, including a single
        // dropped frame. A seek resets sampling time, never the established mode.
        if (delta <= 0 || reference > 0 && delta > reference * 2 + 2_000) {
            resetSample(); previous = presentationTimeUs; return null
        }
        if (fixedRate != null) return null
        if (intervalUs == 0.0) intervalUs = delta.toDouble()
        elapsed += delta
        if (size == deltas.size) removeFirst()
        deltas[(head + size) % deltas.size] = delta
        size++; sum += delta
        while (size > 1 && sum > 10_000_000L) removeFirst()
        if (++sinceAnalysis < 30) return null
        sinceAnalysis = 0
        if (sum < 5_000_000L) {
            candidate = null
            return if (elapsed >= 10_000_000L) -1f else null
        }
        val ordered = LongArray(size) { deltas[(head + it) % deltas.size] }
        ordered.sort()
        val median = ordered[size / 2]
        intervalUs = median.toDouble()
        var acceptedSum = 0L
        var acceptedCount = 0
        var acceptedDeltas = 0
        for (value in ordered) {
            val multiple = (value.toDouble() / median).roundToInt().coerceIn(1, 2)
            if (abs(value - median * multiple) <= median * multiple * 0.10) {
                acceptedSum += value; acceptedCount += multiple; acceptedDeltas++
            }
        }
        // Without outliers this is (PTS_last - PTS_first) / n, not the median
        // interval (41/42 ms quantization cannot distinguish 24 from 23.976).
        val next = if (acceptedSum >= 5_000_000L && acceptedDeltas >= size * 0.8)
            standardFrameRate(1_000_000.0 * acceptedCount / acceptedSum) else null
        val stable = next != null && next == candidate
        candidate = next
        return when {
            stable -> next.also { fixedRate = it }
            elapsed >= 10_000_000L -> -1f // Explicit failed estimate; keep sliding to recover.
            else -> null
        }
    }
    private fun removeFirst() {
        sum -= deltas[head]; head = (head + 1) % deltas.size; size--
    }
}

/** Only frequency/resolution identify a new video Format; bitrate/metadata do not. */
internal data class FrameRateVideoIdentity(val rate: Float, val width: Int, val height: Int) {
    companion object {
        fun of(rate: Float, width: Int, height: Int) = FrameRateVideoIdentity(
            standardFrameRate(rate.toDouble()) ?: rate.takeIf { it.isFinite() && it > 0 } ?: 0f, width, height,
        )
    }
}

internal val STANDARD_FRAME_RATES = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)
internal fun standardFrameRate(rate: Double): Float? {
    if (!rate.isFinite() || rate <= 0) return null
    return STANDARD_FRAME_RATES.minBy { abs(it - rate) }.takeIf { abs(it - rate) / it <= 0.0005 }
}
internal fun useMedia3FrameRateHint(auto: Boolean, effectiveRate: Float, afrOwnsSurface: Boolean = false): Boolean =
    auto && !afrOwnsSurface && (!effectiveRate.isFinite() || effectiveRate <= 0f)

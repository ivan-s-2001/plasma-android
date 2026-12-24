package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/** Shared by the main thread and the playback thread for one file. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackAudioAdjustments {
    @Volatile var delayMs = 0
        private set
    @Volatile private var gain = 1f

    fun setDelay(valueMs: Int) {
        delayMs = valueMs.coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS)
    }

    fun setGain(valueDb: Int) {
        gain = 10.0.pow(valueDb.coerceIn(0, MAX_GAIN_DB) / 20.0).toFloat()
    }

    fun synchronize(renderer: Renderer): Renderer = object : ForwardingRenderer(renderer) {
        // Keep the audio clock and cue timing intact. A positive delay presents the
        // corresponding video earlier without changing timestamps or seeking the torrent.
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
            super.render(positionUs + delayMs * 1_000L, elapsedRealtimeUs)

        override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
            super.getDurationToProgressUs(positionUs + delayMs * 1_000L, elapsedRealtimeUs)
    }

    fun pcmGainProcessor(): BaseAudioProcessor = object : BaseAudioProcessor() {
        override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
            if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val factor = gain
            val output = replaceOutputBuffer(inputBuffer.remaining())
            if (factor == 1f) {
                output.put(inputBuffer)
            } else {
                val samples = inputBuffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (samples.hasRemaining()) {
                    val amplified = (samples.get() * factor).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    output.putShort(amplified.toShort())
                }
                inputBuffer.position(inputBuffer.limit())
            }
            output.flip()
        }
    }

    companion object {
        const val DELAY_STEP_MS = 50
        const val MAX_DELAY_MS = 2_000
        const val MAX_GAIN_DB = 10
    }
}

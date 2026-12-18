package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PlaybackAudioAdjustmentsTest {
    @Test fun `gain preserves PCM at zero and saturates amplified samples`() {
        val adjustments = PlaybackAudioAdjustments()
        val processor = adjustments.pcmGainProcessor()
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.queueInput(AudioProcessor.EMPTY_BUFFER)
        assertFalse(processor.output.hasRemaining())

        fun output(): ShortArray {
            val samples = shortArrayOf(1_000, -1_000, 20_000, -20_000)
            val input = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
            input.asShortBuffer().put(samples)
            processor.queueInput(input)
            return ShortArray(samples.size).also { processor.output.asShortBuffer().get(it) }
        }

        assertArrayEquals(shortArrayOf(1_000, -1_000, 20_000, -20_000), output())
        adjustments.setGain(6)
        assertArrayEquals(shortArrayOf(1_995, -1_995, Short.MAX_VALUE, Short.MIN_VALUE), output())
    }
}

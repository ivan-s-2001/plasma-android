package app.plasmatv.tv.playback

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyVisionSamplesTest {
    @Test
    fun keepsBaseLayerAndRpuAndRemovesEnhancementNal() {
        val base = annexB(19, 7)
        val enhancement = annexB(63, 42)
        val rpu = annexB(62, 18)
        val source = base + enhancement + rpu
        val target = ByteBuffer.allocate(source.size)

        val size = Dv7Converter.copyWithoutEnhancementLayer(source, source.size, target)

        assertArrayEquals(base + rpu, target.array().copyOf(size))
        assertEquals(-1, Dv7Converter.copyWithoutEnhancementLayer(base, base.size, target.apply { clear() }))
    }

    @Test
    fun readsRpuFromLengthPrefixedBlockAdditions() {
        val enhancement = byteArrayOf(0, 0, 0, 3, 126, 1, 41)
        val rpu = byteArrayOf(0, 0, 0, 3, 124, 1, 25)
        val block = enhancement + rpu
        val range = IntArray(2)

        assertTrue(Dv7Converter.findRpu(block, block.size, 4, range))
        assertArrayEquals(rpu.copyOfRange(4, rpu.size), block.copyOfRange(range[0], range[0] + range[1]))
        assertFalse(Dv7Converter.findRpu(block, block.size - 1, 4, range))
    }

    @Test
    fun makesDv10BaseLayerAvailableOnlyWithAnExplicitCompatibilityId() {
        assertFalse(Dv7Converter.hasCompatibleAv1BaseLayer(byteArrayOf(1, 0, 20, 1)))
        assertFalse(Dv7Converter.hasCompatibleAv1BaseLayer(byteArrayOf(1, 0, 20, 1, 0)))
        assertFalse(Dv7Converter.hasCompatibleAv1BaseLayer(byteArrayOf(1, 0, 20, 0, 16)))
        assertFalse(Dv7Converter.hasCompatibleAv1BaseLayer(byteArrayOf(1, 0, 10, 1, 16)))
        for (compatibilityId in listOf(1, 2, 4)) {
            assertTrue(Dv7Converter.hasCompatibleAv1BaseLayer(
                byteArrayOf(1, 0, 20, 1, (compatibilityId shl 4).toByte()),
            ))
        }
    }

    private fun annexB(type: Int, value: Int): ByteArray =
        byteArrayOf(0, 0, 0, 1, (type shl 1).toByte(), 1, value.toByte())
}

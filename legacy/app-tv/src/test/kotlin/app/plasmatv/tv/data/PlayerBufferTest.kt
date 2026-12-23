package app.plasmatv.tv.data

import org.junit.Assert.*
import org.junit.Test

class PlayerBufferTest {
    private val on = PlayerBuffer(custom = true)
    private fun PlayerBuffer.changed(field: BufferField, direction: Int, max: Int = 96) =
        (step(field, direction, max) as BufferStep.Changed).buffer
    private fun PlayerBuffer.refused(field: BufferField, direction: Int) = (step(field, direction, 96) as BufferStep.Refused).limit

    @Test fun `defaults are off and repeat the Media3 network values`() {
        assertEquals(PlayerBuffer(false, 50, 50, 1, 2, 0, 0), PlayerBuffer.read { "" })
    }

    @Test fun `start and after-rebuffer cannot exceed the minimum`() {
        val tight = on.copy(minSec = 5, startSec = 5, rebufferSec = 5)
        assertEquals(BufferLimit.START_ABOVE_MIN, tight.refused(BufferField.START, 1))
        assertEquals(BufferLimit.REBUFFER_ABOVE_MIN, tight.refused(BufferField.REBUFFER, 1))
    }

    @Test fun `minimum stays between the thresholds and the maximum`() {
        assertEquals(BufferLimit.MIN_ABOVE_MAX, on.refused(BufferField.MIN, 1))
        assertEquals(BufferLimit.MAX_BELOW_MIN, on.refused(BufferField.MAX, -1))
        assertEquals(BufferLimit.MIN_BELOW_START, on.copy(minSec = 10, startSec = 8).refused(BufferField.MIN, -1))
        assertEquals(BufferLimit.MIN_BELOW_REBUFFER, on.copy(minSec = 10, rebufferSec = 8).refused(BufferField.MIN, -1))
        assertEquals(55, on.changed(BufferField.MAX, 1).changed(BufferField.MIN, 1).minSec)
    }

    @Test fun `every field moves by its step and stops at its borders`() {
        assertEquals(45, on.changed(BufferField.MIN, -1).minSec)
        assertEquals(55, on.changed(BufferField.MAX, 1).maxSec)
        assertEquals(2, on.changed(BufferField.START, 1).startSec)
        assertEquals(1, on.changed(BufferField.REBUFFER, -1).rebufferSec)
        assertEquals(5, on.changed(BufferField.BACK, 1).backSec)
        assertEquals(BufferStep.AtBorder, on.step(BufferField.START, -1, 96))
        assertEquals(BufferStep.AtBorder, on.step(BufferField.BACK, -1, 96))
        assertEquals(BufferStep.AtBorder, on.copy(maxSec = 300).step(BufferField.MAX, 1, 96))
    }

    @Test fun `target size goes from auto to 32 MiB and up to the heap limit`() {
        var buffer = on
        val seen = mutableListOf<Int>()
        while (true) {
            buffer = (buffer.step(BufferField.TARGET, 1, 96) as? BufferStep.Changed)?.buffer ?: break
            seen += buffer.targetMb
        }
        assertEquals(listOf(32, 48, 64, 80, 96), seen)
        assertEquals(0, on.copy(targetMb = 32).changed(BufferField.TARGET, -1).targetMb)
        // A value saved with a larger heap steps down from the limit of this one.
        assertEquals(80, on.copy(targetMb = 256).changed(BufferField.TARGET, -1).targetMb)
        assertEquals(96, PlayerBuffer.maxTargetMb(192L * 1024 * 1024))
        assertEquals(256, PlayerBuffer.maxTargetMb(1024L * 1024 * 1024))
        assertEquals(64, PlayerBuffer.maxTargetMb(96L * 1024 * 1024))
    }

    @Test fun `no sequence of presses breaks the order Media3 requires`() {
        val random = kotlin.random.Random(7)
        var buffer = on
        repeat(5_000) {
            val field = BufferField.entries.random(random)
            buffer = (buffer.step(field, if (random.nextBoolean()) 1 else -1, 96) as? BufferStep.Changed)?.buffer ?: buffer
            assertEquals(buffer, buffer.sanitized())
        }
    }

    @Test fun `damaged stored values are repaired and a value survives the round trip`() {
        val stored = mapOf(SettingKeys.BUFFER_MIN to "20", SettingKeys.BUFFER_MAX to "10", SettingKeys.BUFFER_START to "30",
            SettingKeys.BUFFER_REBUFFER to "99", SettingKeys.BUFFER_BACK to "-1", SettingKeys.BUFFER_TARGET to "5")
        assertEquals(PlayerBuffer(false, 20, 20, 20, 20, 0, 32), PlayerBuffer.read { stored[it].orEmpty() })
        val value = PlayerBuffer(true, 15, 90, 3, 6, 30, 80)
        assertEquals(value, PlayerBuffer.read { value.stored()[it].orEmpty() })
        assertTrue(value.stored().keys.all { it.scope == SettingScope.DEVICE && !it.remoteWritable && it in SettingKeys.ALL })
    }
}

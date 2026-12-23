package app.plasmatv.tv.data

/** One value of «Воспроизведение → Буфер»: its borders and the step of the left / right keys. */
enum class BufferField(val key: SettingDefinition, val range: IntRange, val step: Int) {
    MIN(SettingKeys.BUFFER_MIN, 5..120, 5),
    MAX(SettingKeys.BUFFER_MAX, 5..300, 5),
    START(SettingKeys.BUFFER_START, 1..30, 1),
    REBUFFER(SettingKeys.BUFFER_REBUFFER, 1..60, 1),
    BACK(SettingKeys.BUFFER_BACK, 0..60, 5),
    /** MiB; 0 is «Авто», the next value is [PlayerBuffer.MIN_TARGET_MB]. The upper border depends on the heap. */
    TARGET(SettingKeys.BUFFER_TARGET, 0..PlayerBuffer.MAX_TARGET_MB, 16),
}

/** Why a step is refused: Media3 requires start ≤ min, after rebuffer ≤ min and min ≤ max. */
enum class BufferLimit { MIN_ABOVE_MAX, MIN_BELOW_START, MIN_BELOW_REBUFFER, MAX_BELOW_MIN, START_ABOVE_MIN, REBUFFER_ABOVE_MIN }

sealed interface BufferStep {
    data class Changed(val buffer: PlayerBuffer) : BufferStep
    data class Refused(val limit: BufferLimit) : BufferStep
    /** Already at the border of the range. */
    data object AtBorder : BufferStep
}

/**
 * Player buffer of this TV (DEVICE). With [custom] off the player keeps its own values; the numbers here are
 * then kept but unused. The defaults repeat Media3 1.11.1 for network streams.
 */
data class PlayerBuffer(
    val custom: Boolean = false,
    val minSec: Int = 50,
    val maxSec: Int = 50,
    val startSec: Int = 1,
    val rebufferSec: Int = 2,
    val backSec: Int = 0,
    val targetMb: Int = 0,
) {
    operator fun get(field: BufferField): Int = when (field) {
        BufferField.MIN -> minSec
        BufferField.MAX -> maxSec
        BufferField.START -> startSec
        BufferField.REBUFFER -> rebufferSec
        BufferField.BACK -> backSec
        BufferField.TARGET -> targetMb
    }

    private fun with(field: BufferField, value: Int) = when (field) {
        BufferField.MIN -> copy(minSec = value)
        BufferField.MAX -> copy(maxSec = value)
        BufferField.START -> copy(startSec = value)
        BufferField.REBUFFER -> copy(rebufferSec = value)
        BufferField.BACK -> copy(backSec = value)
        BufferField.TARGET -> copy(targetMb = value)
    }

    /** One press of left ([direction] < 0) or right. A step never leaves the values inconsistent. */
    fun step(field: BufferField, direction: Int, maxTargetMb: Int): BufferStep {
        val value = this[field]
        val next = if (field == BufferField.TARGET) when {
            direction > 0 && value == 0 -> MIN_TARGET_MB
            direction > 0 -> (value + field.step).coerceAtMost(maxTargetMb)
            value <= MIN_TARGET_MB -> 0
            else -> (value.coerceAtMost(maxTargetMb) - field.step).coerceAtLeast(MIN_TARGET_MB)
        } else (value + if (direction > 0) field.step else -field.step).coerceIn(field.range)
        if (next == value) return BufferStep.AtBorder
        val limit = when {
            field == BufferField.MIN && next > maxSec -> BufferLimit.MIN_ABOVE_MAX
            field == BufferField.MIN && next < startSec -> BufferLimit.MIN_BELOW_START
            field == BufferField.MIN && next < rebufferSec -> BufferLimit.MIN_BELOW_REBUFFER
            field == BufferField.MAX && next < minSec -> BufferLimit.MAX_BELOW_MIN
            field == BufferField.START && next > minSec -> BufferLimit.START_ABOVE_MIN
            field == BufferField.REBUFFER && next > minSec -> BufferLimit.REBUFFER_ABOVE_MIN
            else -> null
        }
        return limit?.let { BufferStep.Refused(it) } ?: BufferStep.Changed(with(field, next))
    }

    /** Stored values may be damaged: bring them into the ranges and the required order. */
    fun sanitized(): PlayerBuffer {
        val min = minSec.coerceIn(BufferField.MIN.range)
        return copy(
            minSec = min,
            maxSec = maxSec.coerceIn(BufferField.MAX.range).coerceAtLeast(min),
            startSec = startSec.coerceIn(BufferField.START.range).coerceAtMost(min),
            rebufferSec = rebufferSec.coerceIn(BufferField.REBUFFER.range).coerceAtMost(min),
            backSec = backSec.coerceIn(BufferField.BACK.range),
            targetMb = if (targetMb <= 0) 0 else targetMb.coerceIn(MIN_TARGET_MB, MAX_TARGET_MB),
        )
    }

    fun stored(): Map<SettingDefinition, String> =
        BufferField.entries.associate { it.key to this[it].toString() } + (SettingKeys.BUFFER_CUSTOM to custom.toString())

    companion object {
        const val MIN_TARGET_MB = 32
        const val MAX_TARGET_MB = 256

        /**
         * The buffer lives in the Java heap (docs/27: a TV app gets about 192 MiB): half of it at most,
         * in steps of 16, never below the 64 MiB of «Авто».
         */
        fun maxTargetMb(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
            ((heapBytes / 2 / (1024 * 1024)).coerceAtMost(MAX_TARGET_MB.toLong()).toInt() / 16 * 16).coerceAtLeast(64)

        fun read(plain: (SettingDefinition) -> String): PlayerBuffer {
            val defaults = PlayerBuffer()
            fun number(field: BufferField) = plain(field.key).toIntOrNull() ?: defaults[field]
            return PlayerBuffer(
                custom = plain(SettingKeys.BUFFER_CUSTOM).toBooleanStrictOrNull() ?: false,
                minSec = number(BufferField.MIN), maxSec = number(BufferField.MAX), startSec = number(BufferField.START),
                rebufferSec = number(BufferField.REBUFFER), backSec = number(BufferField.BACK), targetMb = number(BufferField.TARGET),
            ).sanitized()
        }
    }
}

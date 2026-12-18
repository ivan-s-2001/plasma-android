package app.plasmatv.tv.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Перенос патча ресинхронизации из TorrStream b82283e9: битый размер элемента > 2 ГБ
 * (IndexOutOfBoundsException в DefaultEbmlReader) не роняет чтение — обёртка просит переоткрытие
 * потока на текущей позиции (RESULT_SEEK), а на новом вводе продолжает со следующего кластера.
 * Внешний seek() сбрасывает отложенную ошибку, чтобы восстановление не звалось зря.
 *
 * Делегат управляемый: точь-в-точь воспроизводит сбой «обычного» разборщика Media3 (индекс-выход
 * за границей при отрицательной длине элемента) и поведение восстановления после переоткрытия.
 * Поток — последовательность кластеров с корректной структурой (ID + размер + Timecode), чтобы
 * поиск следующего кластера в [MatroskaResyncExtractor] их находил.
 */
@OptIn(UnstableApi::class)
class MatroskaResyncExtractorTest {

    @Test
    fun `index out of bounds asks to reopen at the current position`() {
        val delegate = FailingExtractor(failWithIndexOutOfBoundsAt = 2)
        val wrapper = MatroskaResyncExtractor(delegate)
        wrapper.init(RecordingOutput())
        val data = buildClusterStream(clusters = 3)
        val input = newInput(data, 0)
        val seekPosition = PositionHolder()
        var iterations = 0
        var sawSeek = false
        while (iterations++ < MAX_ITERATIONS) {
            when (wrapper.read(input, seekPosition)) {
                Extractor.RESULT_SEEK -> {
                    // Позиция ввода — начало кластера, на котором случился сбой (после 1-го кластера).
                    assertEquals(CLUSTER_TOTAL.toLong(), seekPosition.position)
                    sawSeek = true
                    break
                }
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_CONTINUE -> input.skipFully(CLUSTER_TOTAL)
            }
        }
        assertTrue("ожидался RESULT_SEEK после IndexOutOfBoundsException", sawSeek)
    }

    @Test
    fun `reopen resumes at the next cluster and playback continues`() {
        val delegate = FailingExtractor(failWithIndexOutOfBoundsAt = 2)
        val wrapper = MatroskaResyncExtractor(delegate)
        val output = RecordingOutput()
        wrapper.init(output)
        val data = buildClusterStream(clusters = 4)
        var input = newInput(data, 0)
        val seekPosition = PositionHolder()
        var iterations = 0
        var reopened = false
        while (iterations++ < MAX_ITERATIONS) {
            when (wrapper.read(input, seekPosition)) {
                Extractor.RESULT_SEEK -> {
                    input = newInput(data, seekPosition.position)
                    reopened = true
                }
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_CONTINUE -> input.skipFully(CLUSTER_TOTAL)
            }
        }
        assertTrue("воспроизведение не продолжается после переоткрытия", reopened)
        // Чтение доходит до конца без падения: сэмпл есть, END_OF_INPUT достигнут.
        assertTrue("сэмпл не выдан после восстановления", output.sampleCount > 0)
    }

    @Test
    fun `seek clears the pending reopen error`() {
        val delegate = FailingExtractor(failWithIndexOutOfBoundsAt = 1)
        val wrapper = MatroskaResyncExtractor(delegate)
        wrapper.init(RecordingOutput())
        val data = buildClusterStream(clusters = 2)
        val seekPosition = PositionHolder()
        // Первый read: делегат бросает → обёртка просит переоткрытие (RESULT_SEEK), ошибка отложена.
        assertEquals(Extractor.RESULT_SEEK, wrapper.read(newInput(data, 0), seekPosition))
        // Внешний seek() сбрасывает отложенную ошибку и зовёт делегат.
        wrapper.seek(0, C.TIME_UNSET)
        assertEquals(1, delegate.seekCalls)
        // Следующий read уже не восстанавливает, а просто читает (не RESULT_SEEK).
        val res = wrapper.read(newInput(data, 0), seekPosition)
        assertTrue("после seek() чтение не должно требовать переоткрытия", res != Extractor.RESULT_SEEK)
    }

    @Test
    fun `parser exception recovers by scanning to the next cluster`() {
        val delegate = FailingExtractor(failWithParserExceptionAt = 2)
        val wrapper = MatroskaResyncExtractor(delegate)
        val output = RecordingOutput()
        wrapper.init(output)
        val data = buildClusterStream(clusters = 3)
        var input = newInput(data, 0)
        val seekPosition = PositionHolder()
        var iterations = 0
        while (iterations++ < MAX_ITERATIONS) {
            when (wrapper.read(input, seekPosition)) {
                Extractor.RESULT_SEEK -> input = newInput(data, seekPosition.position)
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_CONTINUE -> input.skipFully(CLUSTER_TOTAL)
            }
        }
        // ParserException — восстановление на том же вводе: кластер найден, чтение продолжается.
        assertTrue("кластеры после повреждения не прочитаны", output.sampleCount >= 1)
    }

    // --- Управляемый делегат ---

    /**
     * Имитирует разборщик Media3: на [failWithIndexOutOfBoundsAt]-м чтении бросает
     * IndexOutOfBoundsException (случай > 2 ГБ), на [failWithParserExceptionAt]-м — ParserException.
     * После этого выдаёт сэмпл на каждый кластер.
     */
    private class FailingExtractor(
        private val failWithIndexOutOfBoundsAt: Int = 0,
        private val failWithParserExceptionAt: Int = 0,
    ) : Extractor {
        var reads = 0
        var seekCalls = 0
        private var trackOutput: TrackOutput? = null

        override fun sniff(input: ExtractorInput): Boolean = true

        override fun init(output: ExtractorOutput) {
            trackOutput = output.track(1, C.TRACK_TYPE_VIDEO)
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            reads++
            if (failWithIndexOutOfBoundsAt > 0 && reads == failWithIndexOutOfBoundsAt) {
                throw IndexOutOfBoundsException("simulated >2GB element size")
            }
            if (failWithParserExceptionAt > 0 && reads == failWithParserExceptionAt) {
                throw androidx.media3.common.ParserException.createForMalformedContainer(
                    "simulated damaged element", null)
            }
            if (input.position >= input.length) {
                return Extractor.RESULT_END_OF_INPUT
            }
            val sampleSize = (input.length - input.position).coerceAtMost(CLUSTER_TOTAL.toLong()).toInt()
            trackOutput?.sampleMetadata(input.position, 0, sampleSize, 0, null)
            return Extractor.RESULT_CONTINUE
        }

        override fun seek(position: Long, timeUs: Long) {
            seekCalls++
        }

        override fun release() {}
    }

    // --- Синтетический поток кластеров ---

    /**
     * Поток из [clusters] кластеров. Каждый: ID (1F 43 B6 75) + размер (vint) + Timecode (E7 + 4 байта)
     * + данные. Структура совпадает с ожиданиями [MatroskaResyncExtractor.matchesCluster].
     */
    private fun buildClusterStream(clusters: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        repeat(clusters) {
            val body = element(byteArrayOf(TIMECODE_ID.toByte()), uint(1000L * it, 4)) + ByteArray(8)
            out.write(CLUSTER_ID)
            out.write(vint(body.size.toLong()))
            out.write(body)
        }
        return out.toByteArray()
    }

    private fun element(id: ByteArray, content: ByteArray): ByteArray = id + vint(content.size.toLong()) + content

    private fun vint(value: Long): ByteArray {
        require(value >= 0)
        var length = 1
        while (length < 8 && value > (1L shl (8 * length - 1)) - 1) length++
        require(value <= (1L shl (8 * length - 1)) - 1)
        val bytes = ByteArray(length)
        var rest = value
        for (i in length - 1 downTo 1) {
            bytes[i] = (rest and 0xFF).toByte()
            rest = rest shr 8
        }
        bytes[0] = ((rest and 0x7F) or (1L shl (8 - length))).toByte()
        return bytes
    }

    private fun uint(value: Long, byteLength: Int): ByteArray {
        val bytes = ByteArray(byteLength)
        var rest = value
        for (i in byteLength - 1 downTo 0) {
            bytes[i] = (rest and 0xFF).toByte()
            rest = rest shr 8
        }
        return bytes
    }

    private fun newInput(data: ByteArray, position: Long): ExtractorInput =
        DefaultExtractorInput(ByteArrayDataReader(data, position.toInt()), position, data.size.toLong())

    private class ByteArrayDataReader(private val data: ByteArray, private var position: Int) : DataReader {
        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, data.size - position)
            data.copyInto(target, offset, position, position + count)
            position += count
            return count
        }
    }

    private class RecordingOutput : ExtractorOutput {
        var sampleCount = 0
        override fun track(id: Int, type: Int): TrackOutput = RecordingTrackOutput(this)
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }

    private class RecordingTrackOutput(private val output: RecordingOutput) : TrackOutput {
        override fun format(format: Format) {}
        override fun sampleData(source: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int = length
        override fun sampleData(source: ParsableByteArray, length: Int, part: Int) {}
        override fun sampleMetadata(timeUs: Long, flags: Int, sampleSize: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            output.sampleCount++
        }
    }

    companion object {
        private const val MAX_ITERATIONS = 1000
        private const val TIMECODE_ID = 0xE7
        private val CLUSTER_ID = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        // Кластер: ID(4) + vint(1) + Timecode(2+4) + данные(8) = 19 байт
        private const val CLUSTER_TOTAL = 4 + 1 + 6 + 8
    }
}
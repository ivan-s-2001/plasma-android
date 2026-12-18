package app.plasmatv.tv.playback.avi

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.Log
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
import org.junit.BeforeClass
import org.junit.Test

/**
 * Перенос патча ресинхронизации из TorrStream b82283e9: размеры больше 2 ГБ — беззнаковые, а на
 * мусоре вместо заголовка чанка (TorrServer отдал не те байты) — поиск следующего чанка (resync).
 * Отрицательный размер уводил переход в отрицательную позицию, и загрузка падала.
 *
 * Байты синтетические: минимальный AVI с видеодорожкой (XVID) и индексом idx1. В movi подставляется
 * чанк с мусорным заголовком и размером > 2 ГБ — именно он ронял «обычный» экстрактор.
 */
@OptIn(UnstableApi::class)
class RobustAviExtractorTest {

    @Test
    fun `intact avi emits one sample per video chunk`() {
        val samples = extract(RobustAviExtractor(), buildAvi(corruptChunk = -1))
        assertEquals(2, samples)
    }

    @Test
    fun `garbage chunk header with over 2GB size resyncs and continues`() {
        val intact = extract(RobustAviExtractor(), buildAvi(corruptChunk = -1))
        val resumed = extract(RobustAviExtractor(), buildAvi(corruptChunk = 0))
        // Мусорный чанк пропущен через resync, чтение продолжается со следующего чанка.
        assertTrue("воспроизведение не продолжается ($resumed сэмплов)", resumed > 0)
        assertTrue("потеря не больше одного чанка ($resumed из $intact)", resumed < intact)
    }

    @Test
    fun `resync does not move to a negative position`() {
        // Размер > 2 ГБ как беззнаковый не даёт отрицательной позиции: resync находит чанк вперёд.
        val data = buildAvi(corruptChunk = 0)
        val output = RecordingOutput()
        val extractor = RobustAviExtractor()
        extractor.init(output)
        var input = newInput(data, 0)
        val seekPosition = PositionHolder()
        var iterations = 0
        while (iterations++ < MAX_ITERATIONS) {
            val res = extractor.read(input, seekPosition)
            assertTrue("позиция ввода не должна стать отрицательной", input.position >= 0)
            if (res == Extractor.RESULT_END_OF_INPUT) break
            if (res == Extractor.RESULT_SEEK) {
                input = newInput(data, seekPosition.position)
            }
        }
        assertTrue("сэмпл не выдан после resync", output.sampleCount > 0)
    }

    // --- Прогон экстрактора ---

    private fun extract(extractor: Extractor, data: ByteArray): Int {
        val output = RecordingOutput()
        extractor.init(output)
        var input = newInput(data, 0)
        val seekPosition = PositionHolder()
        var iterations = 0
        while (iterations++ < MAX_ITERATIONS) {
            when (extractor.read(input, seekPosition)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> input = newInput(data, seekPosition.position)
            }
        }
        extractor.release()
        assertTrue("прогон упёрся в лимит итераций", iterations <= MAX_ITERATIONS)
        return output.sampleCount
    }

    private fun newInput(data: ByteArray, position: Long): ExtractorInput =
        DefaultExtractorInput(ByteArrayDataReader(data, position.toInt()), position, data.size.toLong())

    // --- Сборка синтетического AVI ---

    /**
     * Минимальный AVI: RIFF(AVI  hdrl(avih + strl(vids strh + strf XVID)) movi(00dc чанки) idx1).
     * [corruptChunk] — индекс чанка в movi, заголовок которого портится мусором с размером > 2 ГБ.
     */
    private fun buildAvi(corruptChunk: Int): ByteArray {
        val frameData = ByteArray(FRAME_SIZE)
        val chunks = mutableListOf<ByteArray>()
        repeat(VIDEO_CHUNK_COUNT) { index ->
            chunks += if (index == corruptChunk) {
                // Мусорный заголовок: четыре байта вне печатного диапазона + размер > 2 ГБ.
                byteArrayOf(0x00, 0x00, 0x00, 0x00) + le32(HUGE_CHUNK_SIZE) + frameData
            } else {
                chunk(VIDEO_FOURCC, frameData)
            }
        }
        val moviBody = concat(*chunks.toTypedArray())
        val moviList = listChunk(MOVI_FOURCC, moviBody)
        val hdrl = hdrl()
        // idx1: смещения чанков относительно начала fourcc «movi».
        val moviStart = RIFF_HEADER_LEN + hdrl.size
        val chunk0DataOffset = moviStart + 12
        val entries = mutableListOf<IntArray>()
        repeat(VIDEO_CHUNK_COUNT) { index ->
            val dataOffset = chunk0DataOffset + index * (8 + FRAME_SIZE)
            entries += intArrayOf(VIDEO_FOURCC, AVIIF_KEYFRAME, dataOffset - (moviStart + 4), FRAME_SIZE)
        }
        val idx1 = idx1(entries)
        val aviBody = concat(hdrl, moviList, idx1)
        return concat(riffHeader(aviBody.size), aviBody)
    }

    private fun hdrl(): ByteArray = listChunk(HDRL_FOURCC, concat(avih(), strlVideo()))

    private fun strlVideo(): ByteArray =
        listChunk(STRL_FOURCC, concat(strh(VIDS_FOURCC, XVID_FOURCC), strfVideo()))

    private fun avih(): ByteArray = chunk(AVIH_FOURCC, concat(
        le32(33L), le32(0L), le32(0L), le32(AVIF_HASINDEX.toLong()), le32(VIDEO_CHUNK_COUNT.toLong()),
        le32(0L), le32(1L), le32(0L), le32(640L), le32(480L), le32(0L), le32(0L),
    ))

    private fun strh(fccType: Int, fccHandler: Int): ByteArray = chunk(STRH_FOURCC, concat(
        intBytes(fccType), intBytes(fccHandler), le32(0L), le16(0), le16(0),
        le32(0L), le32(1L), le32(25L), le32(0L), le32(VIDEO_CHUNK_COUNT.toLong()),
        le32(0L), le32(0L), le32(0L),
    ))

    private fun strfVideo(): ByteArray = chunk(STRF_FOURCC, concat(
        le32(40L), le32(640L), le32(480L), le16(1), le16(24),
        intBytes(XVID_FOURCC), le32(0L), le32(0L), le32(0L), le32(0L), le32(0L),
    ))

    private fun idx1(entries: List<IntArray>): ByteArray {
        val parts = mutableListOf<ByteArray>()
        for (e in entries) {
            parts += intBytes(e[0])
            parts += intBytes(e[1])
            parts += intBytes(e[2])
            parts += intBytes(e[3])
        }
        return chunk(IDX1_FOURCC, concat(*parts.toTypedArray()))
    }

    private fun chunk(fourcc: Int, body: ByteArray): ByteArray =
        concat(intBytes(fourcc), le32(body.size.toLong()), body)

    private fun listChunk(listType: Int, body: ByteArray): ByteArray =
        concat(intBytes(LIST_FOURCC), le32(body.size.toLong() + 4), intBytes(listType), body)

    private fun riffHeader(aviBodySize: Int): ByteArray =
        concat(intBytes(RIFF_FOURCC), le32(aviBodySize.toLong() + 4), intBytes(AVI_FOURCC))

    private fun intBytes(value: Int): ByteArray {
        val b = ByteArray(4)
        b[0] = (value and 0xFF).toByte()
        b[1] = ((value shr 8) and 0xFF).toByte()
        b[2] = ((value shr 16) and 0xFF).toByte()
        b[3] = ((value shr 24) and 0xFF).toByte()
        return b
    }

    private fun le32(value: Long): ByteArray = intBytes(value.toInt())

    private fun le16(value: Int): ByteArray {
        val b = ByteArray(2)
        b[0] = (value and 0xFF).toByte()
        b[1] = ((value shr 8) and 0xFF).toByte()
        return b
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var p = 0
        for (part in parts) { part.copyInto(out, p); p += part.size }
        return out
    }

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
        override fun sampleData(source: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int {
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val count = source.read(buffer, read, length - read)
                if (count <= 0) break
                read += count
            }
            return read
        }
        override fun sampleData(source: ParsableByteArray, length: Int, part: Int) {}
        override fun sampleMetadata(timeUs: Long, flags: Int, sampleSize: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            output.sampleCount++
        }
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun disableLimitEnforcement() {
            // Юнит-тест: ParsableByteArray иначе включает строгие границы (детект JUnit) и падает на
            // не-замоканном android.os.Build.FINGERPRINT. Выключаем принуждение к лимиту.
            ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(false)
            // Log.w в resync/ChunkReader иначе зовёт не-замоканый android.util.Log и падает.
            Log.setLogLevel(Log.LOG_LEVEL_OFF)
        }

        private const val MAX_ITERATIONS = 1000
        private const val FRAME_SIZE = 16
        private const val VIDEO_CHUNK_COUNT = 2
        private const val HUGE_CHUNK_SIZE = 0xC000_0000L // > 2 ГБ; (int) → отрицательный размер
        private const val AVIIF_KEYFRAME = 0x10
        private const val AVIF_HASINDEX = 0x10
        private const val RIFF_HEADER_LEN = 12

        private const val RIFF_FOURCC = 0x46464952 // "RIFF"
        private const val AVI_FOURCC = 0x20495641 // "AVI "
        private const val LIST_FOURCC = 0x5453494c // "LIST"
        private const val HDRL_FOURCC = 0x6c726468 // "hdrl"
        private const val AVIH_FOURCC = 0x68697661 // "avih"
        private const val STRL_FOURCC = 0x6c727473 // "strl"
        private const val STRH_FOURCC = 0x68727473 // "strh"
        private const val STRF_FOURCC = 0x66727473 // "strf"
        private const val VIDS_FOURCC = 0x73646976 // "vids"
        private const val XVID_FOURCC = 0x44495658 // "XVID"
        private const val MOVI_FOURCC = 0x69766f6d // "movi"
        private const val IDX1_FOURCC = 0x31786469 // "idx1"
        private const val VIDEO_FOURCC = 0x63643030 // "00dc"
    }
}
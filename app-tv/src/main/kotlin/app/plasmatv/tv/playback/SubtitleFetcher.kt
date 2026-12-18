package app.plasmatv.tv.playback

import app.plasmatv.core.network.execute
import app.plasmatv.tv.ui.files.ExternalSubtitle
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** An external subtitle converted to a local UTF-8 file for Media3. */
class LoadedSubtitle(val source: ExternalSubtitle, val file: File)

/**
 * Downloads subtitle files of the selected torrent before playback starts. Russian releases often
 * ship SRT/ASS in Windows-1251, which Media3 would show garbled, so text is normalized to UTF-8.
 * Bounded in size and time; anything not loaded in time is skipped, never blocking the video.
 */
class SubtitleFetcher(
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
    private val cacheRoot: File,
) {
    suspend fun fetchAll(subtitles: List<ExternalSubtitle>, directory: String, timeoutMs: Long = 8_000): List<LoadedSubtitle> {
        if (subtitles.isEmpty()) return emptyList()
        val dir = File(cacheRoot, directory)
        return withContext(ioDispatcher) {
            dir.mkdirs()
            coroutineScope {
                subtitles.mapIndexed { index, sub ->
                    async { withTimeoutOrNull(timeoutMs) { fetch(sub, File(dir, "$index.${sub.file.extension}")) } }
                }.awaitAll().filterNotNull()
            }
        }
    }

    /** Removes the files of one playback (called on close). */
    suspend fun delete(directory: String) = withContext(ioDispatcher) { File(cacheRoot, directory).deleteRecursively() }

    private suspend fun fetch(sub: ExternalSubtitle, target: File): LoadedSubtitle? = try {
        val request = Request.Builder().url(sub.handle.uri).apply {
            sub.handle.requestHeaders.forEach { (k, v) -> header(k, v) }
        }.build()
        val bytes = client.execute(request, ioDispatcher) { response ->
            if (!response.isSuccessful) null else response.body.byteStream().use { input ->
                // InputStream.readNBytes needs API 33; minSdk is 28.
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (out.size() <= MAX_BYTES) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                out.toByteArray().takeIf { it.size <= MAX_BYTES }
            }
        }
        bytes?.let { target.writeText(decodeSubtitle(it), Charsets.UTF_8); LoadedSubtitle(sub, target) }
    } catch (e: CancellationException) { throw e
    } catch (_: Exception) { null } // URL/headers stay out of logs and UI.

    companion object { const val MAX_BYTES = 4 * 1024 * 1024 }
}

/** BOM → its charset; valid UTF-8 → UTF-8; otherwise Windows-1251 (the common legacy Cyrillic). */
internal fun decodeSubtitle(bytes: ByteArray): String {
    fun bom(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
    return when {
        bom(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        bom(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        bom(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1251"))
        }
    }
}

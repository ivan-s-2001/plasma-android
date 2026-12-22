package app.plasmatv.tv.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import app.plasmatv.tv.ui.files.ExternalSubtitle
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InterruptedIOException

private const val SUBTITLE_SCHEME = "plasma-subtitle"

internal fun lazySubtitleUri(index: Int): Uri = Uri.parse("$SUBTITLE_SCHEME://local/$index")

/** Never expose an unavailable optional subtitle as a fatal video error. */
internal fun emptySubtitle(extension: String): ByteArray = when (extension.lowercase()) {
    "vtt" -> "WEBVTT\n\n"
    "ass", "ssa" -> "[Script Info]\nScriptType: v4.00+\n[Events]\n"
    else -> "1\n00:00:00,000 --> 00:00:00,001\n \n\n"
}.toByteArray(Charsets.UTF_8)

/**
 * The progressive subtitle media period declares its format before reading data in Media3 1.11.
 * Only a selected track opens this source. External sidecars have their own headers and a
 * bounded fetch, preserving legacy Cyrillic encodings without holding up video preparation.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LazySubtitleDataSource private constructor(
    private val upstream: DataSource,
    private val subtitles: List<ExternalSubtitle>,
    private val fetcher: SubtitleFetcher,
    private val directory: String,
) : DataSource {
    class Factory(
        private val upstream: DataSource.Factory,
        private val subtitles: List<ExternalSubtitle>,
        private val fetcher: SubtitleFetcher,
        private val directory: String,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            LazySubtitleDataSource(upstream.createDataSource(), subtitles, fetcher, directory)
    }

    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        upstream.addTransferListener(transferListener)
        active?.takeIf { it !== upstream }?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.scheme != SUBTITLE_SCHEME) {
            active = upstream
            return upstream.open(dataSpec)
        }
        val index = dataSpec.uri.lastPathSegment?.toIntOrNull() ?: throw IOException("Unknown subtitle")
        val subtitle = subtitles.getOrNull(index) ?: throw IOException("Unknown subtitle")
        // Media3 calls open on a loader thread. Interrupting that loader cancels the HTTP call.
        val loaded = try {
            runBlocking { fetcher.fetchOne(subtitle, directory, index) }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Subtitle load cancelled")
        }
        val source = if (loaded == null) ByteArrayDataSource(emptySubtitle(subtitle.file.extension))
            else FileDataSource()
        listeners.forEach(source::addTransferListener)
        active = source
        val spec = if (loaded == null) dataSpec else dataSpec.withUri(Uri.fromFile(loaded.file))
        return source.open(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}

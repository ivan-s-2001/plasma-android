package app.plasmatv.tv.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import app.plasmatv.tv.playback.avi.RobustAviExtractor

@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackExtractors(context: Context, private val forceBaseLayer: Boolean) : ExtractorsFactory {
    private val delegate = DefaultExtractorsFactory()
    private val dolbyVision = DolbyVisionBaseLayer(context, forceBaseLayer)

    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(delegate.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        Array(extractors.size) { index ->
            when (val extractor = extractors[index]) {
                is AviExtractor -> SeekGuardExtractor(RobustAviExtractor(0, DefaultSubtitleParserFactory()))
                is MatroskaExtractor -> {
                    val matroska = Dv7Converter.Matroska(DefaultSubtitleParserFactory())
                    val resilient = MkvCuesLink(MatroskaResyncExtractor(matroska), matroska)
                    val converted = if (forceBaseLayer) resilient else Dv7Converter.wrap(resilient)
                    SeekGuardExtractor(DolbyVisionBaseLayerExtractor(converted, dolbyVision))
                }
                else -> {
                    val converted = if (forceBaseLayer) extractor else Dv7Converter.wrap(extractor)
                    DolbyVisionBaseLayerExtractor(converted, dolbyVision)
                }
            }
        }
}

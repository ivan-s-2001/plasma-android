package app.plasmatv.tv.playback

import app.plasmatv.core.model.source.*
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class StableSourcePickTest {
    private fun release(id: Int, resolution: VideoResolution, bitrate: Long): SourceCandidate {
        val hex = id.toString(16).padStart(40, '0')
        return SourceCandidate(ProviderId("test"), hex, "Фильм | Дубляж", listOf("tracker"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:$hex", InfoHash.parse(hex)!!), null, null, 120, 20,
            Instant.EPOCH, null, Detected(resolution, AttributeSource.TITLE), emptySet(), null,
            Detected(VideoCodec.HEVC, AttributeSource.TITLE), emptyList(), emptyList(), emptySet(), emptySet(), null,
            videoBitrateBps = Detected(bitrate, AttributeSource.PROVIDER))
    }

    @Test fun `limited link picks a source with bandwidth margin instead of remux`() {
        val remux = release(1, VideoResolution.UHD_4K, 56_500_000L)
        val safe4k = release(2, VideoResolution.UHD_4K, 26_000_000L)
        val safeHd = release(3, VideoResolution.FULL_HD, 10_000_000L)
        val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.UHD_4K))
        val tv = TvCapabilities(emptySet(), setOf(VideoCodec.HEVC))
        val context = app.plasmatv.tv.ui.details.autoPickContext(null, measuredSpeedMbps = 54.0)
        fun best(sources: List<SourceCandidate>) = (AutoPick.choose(sources, prefs, tv, context = context) as AutoPickResult.Picked).best
        assertEquals(safe4k, best(listOf(remux, safe4k, safeHd)))
        assertEquals(remux, best(listOf(remux, safeHd)))
    }
}

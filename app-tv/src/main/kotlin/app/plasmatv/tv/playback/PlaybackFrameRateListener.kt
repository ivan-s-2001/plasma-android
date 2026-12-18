package app.plasmatv.tv.playback

import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.exoplayer.video.VideoFrameMetadataListener

/** Renderer-thread estimate; callback must marshal to Main before touching player/window state. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackFrameRateListener(
    private val enabled: () -> Boolean,
    private val onEstimate: (Float) -> Unit,
) : VideoFrameMetadataListener {
    private val estimator = FrameRateEstimator()
    private var previousFormat: FrameRateVideoIdentity? = null
    private var inspectedFormat: Format? = null
    private var published: Float? = null
    @Volatile private var mediaItemVersion = 0
    private var sampledVersion = -1
    /** Main-thread notification; the renderer owns and resets the actual estimator. */
    fun onMediaItemChanged() { mediaItemVersion++ }
    override fun onVideoFrameAboutToBeRendered(ptsUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        val identity = if (inspectedFormat === format) previousFormat
            else FrameRateVideoIdentity.of(format.frameRate, format.width, format.height)
        inspectedFormat = format
        val version = mediaItemVersion
        if (sampledVersion != version || previousFormat != identity) {
            previousFormat = identity
            sampledVersion = version
            estimator.reset()
            published = null
        }
        if (!enabled()) return
        if (standardFrameRate(format.frameRate.toDouble()) != null) return
        val rate = estimator.add(ptsUs) ?: return
        if (rate != published) { published = rate; onEstimate(rate) }
    }
}

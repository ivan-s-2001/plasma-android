package app.plasmatv.tv.playback

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Display
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.core.model.source.VideoCodec

/**
 * What this TV reports it can show and decode, for the auto-pick rule «поддерживается ТВ» (8.10).
 * It is the platform's declaration, not a playback test: a format still has to be confirmed on the
 * device (09-quality.md). Software video decoders (FFmpeg experiment) are not counted.
 * Blocking (codec list): call off the main thread.
 */
fun probeTvCapabilities(context: Context): TvCapabilities {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder }
    fun decodes(mime: String) = decoders.any { info -> info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
    fun hevcMain10() = decoders.any { info ->
        info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) } &&
            runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).profileLevels.any {
                it.profile == CodecProfileLevel.HEVCProfileMain10 || it.profile == CodecProfileLevel.HEVCProfileMain10HDR10
            } }.getOrDefault(false)
    }
    val codecs = buildSet {
        if (decodes(MediaFormat.MIMETYPE_VIDEO_AVC)) add(VideoCodec.H264)
        if (decodes(MediaFormat.MIMETYPE_VIDEO_HEVC)) add(VideoCodec.HEVC)
        // Literal: MediaFormat.MIMETYPE_VIDEO_AV1 is API 29, minSdk is 28.
        if (decodes("video/av01")) add(VideoCodec.AV1)
    }
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val hdrTypes = display?.let(::displayHdrTypes).orEmpty()
    // The screen must accept the signal and a decoder must produce it.
    val ranges = buildSet {
        if (Display.HdrCapabilities.HDR_TYPE_HDR10 in hdrTypes && hevcMain10()) add(DynamicRange.HDR10)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes && hevcMain10()) {
            add(DynamicRange.HDR10_PLUS)
        }
        if (Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes && decodes(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION)) {
            add(DynamicRange.DOLBY_VISION)
        }
    }
    return TvCapabilities(ranges, codecs)
}

private fun displayHdrTypes(display: Display): Set<Int> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) display.mode.supportedHdrTypes.toSet()
    else legacyHdrTypes(display)

@Suppress("DEPRECATION") // Display.getHdrCapabilities: the only source before API 34.
private fun legacyHdrTypes(display: Display): Set<Int> = display.hdrCapabilities?.supportedHdrTypes?.toSet().orEmpty()

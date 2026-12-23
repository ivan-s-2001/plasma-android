package app.plasmatv.tv.playback

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary as SoftwareVideoLibrary

/**
 * Two independent FFmpeg builds (owner decision 2026-11-17):
 * - audio: io.put:media3-ffmpeg-decoder, before the system audio renderer;
 * - video: MPEG-4 Part 2 at SD resolutions uses FFmpeg first, since MediaCodec can silently corrupt
 *   XviD ASP (GMC/QPel). Other formats prefer MediaCodec and can fall back to software.
 * nextlib's own audio/subtitle renderers are never registered.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackRenderers(
    context: Context,
    private val systemAudio: Boolean,
    excludedVideoDecoders: Set<String> = emptySet(),
    private val preferSoftwareMpeg4: Boolean = true,
    private val audioAdjustments: PlaybackAudioAdjustments = PlaybackAudioAdjustments(),
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setMediaCodecSelector { mime, secure, tunneling ->
            filterVideoDecoders(
                mime,
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling),
                excludedVideoDecoders,
            )
        }
    }

    override fun buildAudioSink(
        context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
        .setAudioProcessors(arrayOf(audioAdjustments.pcmGainProcessor()))
        .build()

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
        eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        val index = out.size
        super.buildAudioRenderers(context, EXTENSION_RENDERER_MODE_OFF, mediaCodecSelector,
            enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        if (!systemAudio && FfmpegLibrary.isAvailable()) {
            out.add(index, FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
        }
    }

    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        val hardwareIndex = out.size
        super.buildVideoRenderers(context, EXTENSION_RENDERER_MODE_OFF, mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        out.add(SoftwareAv1Renderer(allowedVideoJoiningTimeMs, eventHandler, eventListener,
            MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY, 1920, 1080))
        if (isSoftwareVideoAvailable()) {
            fun softwareVideo(preferred: Boolean) = XvidVideoRenderer(
                FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener,
                    MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                preferred,
            )
            if (preferSoftwareMpeg4 && softwareVideoSupports(MimeTypes.VIDEO_MP4V)) {
                out.add(hardwareIndex, softwareVideo(preferred = true))
            }
            out.add(softwareVideo(preferred = false))
        }
        for (index in hardwareIndex until out.size) {
            out[index] = audioAdjustments.synchronize(out[index])
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun filterVideoDecoders(
    mime: String,
    decoders: List<MediaCodecInfo>,
    excludedVideoDecoders: Set<String>,
): List<MediaCodecInfo> = decoders.filter { info ->
    val excluded = mime.startsWith("video/") && info.name in excludedVideoDecoders
    // System software MPEG-4 decoder is only designed for 352×288 and crashes on larger frames.
    val softwareMpeg4 = mime == MimeTypes.VIDEO_MP4V && !info.hardwareAccelerated
    !excluded && !softwareMpeg4
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun softwareVideoRendererAccepts(format: Format, preferred: Boolean): Boolean {
    if (isAboveFullHd(format)) return false
    val isSdMpeg4 = format.sampleMimeType == MimeTypes.VIDEO_MP4V &&
        format.width in 1..1024 && format.height in 1..576 && format.drmInitData == null
    val softwareAv1TooLarge = format.sampleMimeType == MimeTypes.VIDEO_AV1 &&
        (format.width > 1920 || format.height > 1080)
    return (!preferred || isSdMpeg4) && !softwareAv1TooLarge
}

@androidx.annotation.OptIn(UnstableApi::class)
private class XvidVideoRenderer(
    renderer: Renderer,
    private val preferred: Boolean,
) : ForwardingRenderer(renderer) {
    override fun getCapabilities(): RendererCapabilities {
        val delegate = super.getCapabilities()
        return object : RendererCapabilities by delegate {
            override fun supportsFormat(format: Format): Int =
                if (softwareVideoRendererAccepts(format, preferred)) delegate.supportsFormat(format)
                else RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        }
    }
}

/** Loads nextlib's native libraries on first call; false when an ABI/library is missing. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun isSoftwareVideoAvailable(): Boolean = SoftwareVideoLibrary.isAvailable()

@androidx.annotation.OptIn(UnstableApi::class)
internal fun softwareVideoSupports(mime: String): Boolean =
    isSoftwareVideoAvailable() && SoftwareVideoLibrary.supportsFormat(mime)

internal const val SOFTWARE_VIDEO_RENDERER = "FfmpegVideoRenderer"

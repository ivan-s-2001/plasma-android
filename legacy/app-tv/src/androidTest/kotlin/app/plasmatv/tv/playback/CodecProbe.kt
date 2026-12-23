package app.plasmatv.tv.playback

import android.app.Instrumentation
import android.app.Activity
import android.media.MediaCodecList
import android.os.Bundle
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Format
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException

/** No stream opened: test the native library actually shipped for this device ABI. */
@androidx.annotation.OptIn(UnstableApi::class)
class CodecProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            check(FfmpegLibrary.isAvailable())
            val formats = listOf("audio/mp4a-latm", "audio/ac3", "audio/eac3", "audio/vnd.dts", "audio/true-hd")
            formats.forEach { check(FfmpegLibrary.supportsFormat(it)) { "Missing decoder: $it" } }
            check(!FfmpegLibrary.supportsFormat("video/hevc"))
            val audioFailure = ExoPlaybackException.createForRenderer(
                IllegalStateException("https://private.invalid/?token=DO_NOT_PRINT"), "FfmpegAudioRenderer", 1,
                Format.Builder().setSampleMimeType("audio/ac3").setChannelCount(6).setSampleRate(48000).build(),
                C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED)
            check(canFallbackAudio(audioFailure, false))
            check(!canFallbackAudio(audioFailure, true))
            val details = playbackFailureDetails(audioFailure, "ffmpeg-ac3", null)
            check(details.contains("Аудиодекодер") && details.contains("48000"))
            check(!details.contains("private") && !details.contains("DO_NOT_PRINT"))
            val videoFailure = ExoPlaybackException.createForRenderer(
                IllegalStateException("private"), "MediaCodecVideoRenderer", 0,
                Format.Builder().setSampleMimeType("video/hevc").setWidth(640).setHeight(360).build(),
                C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED)
            check(!canFallbackAudio(videoFailure, false))
            check(playbackFailureDetails(videoFailure, null, "c2.goldfish.hevc.decoder").contains("Видеодекодер"))
            result.putString("stream", "FFmpeg ${FfmpegLibrary.getVersion()}: ${formats.joinToString()}\n" +
                MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder && it.supportedTypes.contains("video/hevc") }.joinToString { it.name })
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "Codec probe failed: ${e.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}

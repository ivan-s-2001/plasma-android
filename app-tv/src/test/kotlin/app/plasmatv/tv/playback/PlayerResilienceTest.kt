package app.plasmatv.tv.playback

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.upstream.Loader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerResilienceTest {
    private val context: Context = ContextWrapper(null)

    private fun codecInfo(name: String, mime: String, hardware: Boolean): MediaCodecInfo =
        MediaCodecInfo.newInstance(
            name, mime, mime, null,
            hardware,
            !hardware,
            false,
            false,
            false,
        )

    private fun videoFormat(mime: String, width: Int, height: Int, fps: Float = 24f): Format =
        Format.Builder()
            .setSampleMimeType(mime)
            .setWidth(width)
            .setHeight(height)
            .setFrameRate(fps)
            .build()

    private fun videoRendererError(
        format: Format,
        rendererName: String = "MediaCodecVideoRenderer",
        errorCode: Int = PlaybackException.ERROR_CODE_DECODING_FAILED,
        cause: Throwable = RuntimeException("decoder failed"),
    ): ExoPlaybackException = ExoPlaybackException.createForRenderer(
        cause,
        rendererName,
        0,
        format,
        C.FORMAT_HANDLED,
        false,
        errorCode,
    )

    private fun httpError(statusCode: Int): PlaybackException {
        val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            IOException::class.java,
            Map::class.java,
            DataSpec::class.java,
            ByteArray::class.java,
        )
        val http = ctor.newInstance(
            statusCode,
            null,
            IOException("http $statusCode"),
            emptyMap<String, List<String>>(),
            null,
            ByteArray(0),
        )
        return ExoPlaybackException.createForSource(http, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    private fun parsingError(code: Int = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED): PlaybackException =
        ExoPlaybackException.createForSource(IOException("bad container"), code)

    private fun unexpectedLoaderError(): PlaybackException =
        ExoPlaybackException.createForSource(
            Loader.UnexpectedLoaderException(IllegalStateException("corrupt header")),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )

    private fun playerRuntimeError(
        code: Int = PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        cause: RuntimeException = IllegalStateException("internal error"),
    ): ExoPlaybackException = ExoPlaybackException.createForUnexpected(cause, code)

    @Test fun `startup garbage retries up to 3 times with growing delay then stops`() {
        val recovery = PlaybackRecovery(clockMs = { 0L })
        val errors = listOf(
            parsingError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED),
            httpError(416),
            unexpectedLoaderError(),
            parsingError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED),
        )
        assertEquals(RecoveryAction.StartupRetry(1, 2_000L), recovery.nextAction(errors[0], started = false))
        assertEquals(RecoveryAction.StartupRetry(2, 4_000L), recovery.nextAction(errors[1], started = false))
        assertEquals(RecoveryAction.StartupRetry(3, 6_000L), recovery.nextAction(errors[2], started = false))
        // 4th attempt exceeds limit -> normal error shown to the user.
        assertNull(recovery.nextAction(errors[3], started = false))
    }

    @Test fun `startup retry also matches IO_READ_POSITION_OUT_OF_RANGE and never retries 404`() {
        val recovery = PlaybackRecovery(clockMs = { 0L })
        val rangeErr = ExoPlaybackException.createForSource(
            IOException("eof"),
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        )
        assertEquals(RecoveryAction.StartupRetry(1, 2_000L), recovery.nextAction(rangeErr, started = false))
        // Permanent missing file (404) is never retried as startup garbage.
        assertNull(recovery.nextAction(httpError(404), started = false))
        // Startup garbage retry does not trigger after the first frame.
        assertNull(recovery.nextAction(httpError(416), started = true))
    }

    @Test fun `mid-playback restart fires once and resets after more than 60 s of virtual time`() = runTest {
        val recovery = PlaybackRecovery(clockMs = { testScheduler.currentTime })
        val err = playerRuntimeError()

        // First mid-playback failure triggers 1 rebuild.
        assertEquals(RecoveryAction.MidPlaybackRestart, recovery.nextAction(err, started = true))
        // Second failure before first frame or within 60 s is not restarted again.
        assertNull(recovery.nextAction(err, started = true))

        // Rebuilt player renders its first frame at t = 1_000 ms.
        advanceTimeBy(1_000L)
        recovery.onFirstFrame()

        // Exactly 60 s later: still within the 60 s window (> 60 s required).
        advanceTimeBy(PlaybackRecovery.RESTART_HELPED_MS)
        assertNull(recovery.nextAction(err, started = true))

        // 1 ms past 60 s: counter resets, another restart is allowed.
        advanceTimeBy(1L)
        assertEquals(RecoveryAction.MidPlaybackRestart, recovery.nextAction(err, started = true))
        assertNull(recovery.nextAction(err, started = true))
    }

    @Test fun `mid-playback restart covers hardware 4K decoder failure after first frame only`() {
        val recovery = PlaybackRecovery(clockMs = { 0L })
        val uhd = videoFormat(MimeTypes.VIDEO_H265, 3840, 2160)
        val hd = videoFormat(MimeTypes.VIDEO_H265, 1920, 1080)
        val hw4kErr = videoRendererError(uhd, rendererName = "MediaCodecVideoRenderer")
        val sw4kErr = videoRendererError(uhd, rendererName = SOFTWARE_VIDEO_RENDERER)
        val hwHdErr = videoRendererError(hd, rendererName = "MediaCodecVideoRenderer")

        // Before first frame: no mid-playback restart.
        assertNull(recovery.nextAction(hw4kErr, started = false))
        // 1080p decoder failure uses decoder fallback, not mid-playback rebuild.
        assertNull(recovery.nextAction(hwHdErr, started = true))
        // Software renderer failure is not restarted.
        assertNull(recovery.nextAction(sw4kErr, started = true))
        // Hardware 4K decoder stumble after first frame gets 1 rebuild.
        assertEquals(RecoveryAction.MidPlaybackRestart, recovery.nextAction(hw4kErr, started = true))
        assertNull(recovery.nextAction(hw4kErr, started = true))
    }

    @Test fun `cancelling during retry delay prevents scheduled restart from firing`() = runTest {
        val recovery = PlaybackRecovery(clockMs = { testScheduler.currentTime })
        var fired = 0
        val action = recovery.nextAction(httpError(416), started = false) as RecoveryAction.StartupRetry
        recovery.schedule(this, action.delayMs) { fired++ }

        advanceTimeBy(action.delayMs / 2)
        runCurrent()
        assertEquals(0, fired)

        // Simulates exit / episode switch / release switch calling stop().
        recovery.cancelPending()
        advanceTimeBy(action.delayMs * 5)
        runCurrent()
        assertEquals(0, fired)
    }

    @Test fun `cancelling session scope during retry delay prevents scheduled restart from firing`() = runTest {
        val sessionScope = TestScope(testScheduler)
        val recovery = PlaybackRecovery(clockMs = { testScheduler.currentTime })
        var fired = 0
        recovery.schedule(sessionScope, 4_000L) { fired++ }

        advanceTimeBy(2_000L)
        sessionScope.cancel()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, fired)
    }

    @Test fun `StuckPlayerException is not treated as video decoder failure or mid-playback restart`() {
        val stuck = StuckPlayerException(StuckPlayerException.STUCK_BUFFERING_NOT_LOADING, 600_000)
        val rendererWrapped = videoRendererError(
            format = videoFormat(MimeTypes.VIDEO_H265, 3840, 2160),
            cause = stuck,
        )
        val unexpectedWrapped = playerRuntimeError(
            code = PlaybackException.ERROR_CODE_UNSPECIFIED,
            cause = stuck,
        )
        assertTrue(isStuckPlayerError(rendererWrapped))
        assertFalse(isVideoDecoderFailure(rendererWrapped))
        assertFalse(isMidPlaybackRestartableError(rendererWrapped))
        assertFalse(isMidPlaybackRestartableError(unexpectedWrapped))
    }

    @Test fun `4K does not fall back to software FFmpeg or software MediaCodec`() {
        val uhd = videoFormat(MimeTypes.VIDEO_H265, 3840, 2160, 60f)
        val hd = videoFormat(MimeTypes.VIDEO_H265, 1920, 1088, 24f)
        val hwPrimary = codecInfo("c2.vendor.hevc.decoder", MimeTypes.VIDEO_H265, hardware = true)
        val hwSecondary = codecInfo("omx.vendor.hevc.decoder", MimeTypes.VIDEO_H265, hardware = true)
        val swMediaCodec = codecInfo("c2.android.hevc.decoder", MimeTypes.VIDEO_H265, hardware = false)

        // Software FFmpeg renderer rejects > 1920x1088 and accepts <= 1920x1088.
        assertFalse(softwareVideoRendererAccepts(uhd, preferred = false))
        assertFalse(softwareVideoRendererAccepts(videoFormat(MimeTypes.VIDEO_H264, 1920, 1089), preferred = false))
        assertTrue(softwareVideoRendererAccepts(hd, preferred = false))

        // 4K failure with only software MediaCodec + software FFmpeg -> no fallback.
        val err4k = videoRendererError(uhd)
        assertNull(
            videoFallbackDecoder(
                context = context,
                error = err4k,
                activeDecoder = hwPrimary.name,
                used = false,
                decoderInfos = { listOf(hwPrimary, swMediaCodec) },
                formatSupported = { _, _ -> true },
                softwareSupports = { true },
            ),
        )

        // 4K failure with another hardware decoder -> fallback allowed.
        assertEquals(
            hwPrimary.name,
            videoFallbackDecoder(
                context = context,
                error = err4k,
                activeDecoder = hwPrimary.name,
                used = false,
                decoderInfos = { listOf(hwPrimary, hwSecondary) },
                formatSupported = { _, _ -> true },
                softwareSupports = { true },
            ),
        )

        // 1080p failure with no other MediaCodec -> software FFmpeg fallback still works.
        val errHd = videoRendererError(hd)
        assertEquals(
            hwPrimary.name,
            videoFallbackDecoder(
                context = context,
                error = errHd,
                activeDecoder = hwPrimary.name,
                used = false,
                decoderInfos = { listOf(hwPrimary) },
                formatSupported = { _, _ -> false },
                softwareSupports = { true },
            ),
        )
    }

    @Test fun `unsupported 4K hardware capability produces clear 4K failure message`() {
        val uhd = videoFormat(MimeTypes.VIDEO_H265, 3840, 2160, 60f)
        val hw = codecInfo("c2.vendor.hevc.decoder", MimeTypes.VIDEO_H265, hardware = true)
        val sw = codecInfo("c2.android.hevc.decoder", MimeTypes.VIDEO_H265, hardware = false)
        val err4k = videoRendererError(uhd)

        // Hardware decoder does not support 4K@60 (even if software decoder claims to) -> unsupported4k = true.
        assertTrue(
            is4kUnsupportedOnHardware(
                error = err4k,
                decoderInfos = { listOf(hw, sw) },
                sizeAndRateSupported = { info, _, _, _ -> !info.hardwareAccelerated },
            ),
        )
        // Hardware decoder supports 4K@60 -> unsupported4k = false.
        assertFalse(
            is4kUnsupportedOnHardware(
                error = err4k,
                decoderInfos = { listOf(hw) },
                sizeAndRateSupported = { _, _, _, _ -> true },
            ),
        )

        val failure = playbackFailure(err4k.errorCode, null, "details", unsupported4k = true)
        assertTrue(failure.title.contains("4K"))
        assertTrue(failure.message.contains("1080p"))
        assertEquals(PlaybackErrorAction.SOURCES, failure.action)
    }

    @Test fun `MPEG-4 selector keeps only hardware decoders and respects exclusions`() {
        val hwMpeg4 = codecInfo("c2.vendor.mpeg4.decoder", MimeTypes.VIDEO_MP4V, hardware = true)
        val swMpeg4 = codecInfo("c2.android.mpeg4.decoder", MimeTypes.VIDEO_MP4V, hardware = false)
        val hwAvc = codecInfo("c2.vendor.avc.decoder", MimeTypes.VIDEO_H264, hardware = true)
        val swAvc = codecInfo("c2.android.avc.decoder", MimeTypes.VIDEO_H264, hardware = false)

        assertEquals(
            listOf(hwMpeg4),
            filterVideoDecoders(MimeTypes.VIDEO_MP4V, listOf(hwMpeg4, swMpeg4), emptySet()),
        )
        assertEquals(
            emptyList<MediaCodecInfo>(),
            filterVideoDecoders(MimeTypes.VIDEO_MP4V, listOf(hwMpeg4, swMpeg4), setOf(hwMpeg4.name)),
        )
        // Other video codecs keep software MediaCodec entries as before.
        assertEquals(
            listOf(hwAvc, swAvc),
            filterVideoDecoders(MimeTypes.VIDEO_H264, listOf(hwAvc, swAvc), emptySet()),
        )
    }
}

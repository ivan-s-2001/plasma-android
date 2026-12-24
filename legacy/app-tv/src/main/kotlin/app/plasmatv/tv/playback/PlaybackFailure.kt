package app.plasmatv.tv.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.upstream.Loader
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun safeCodecToken(value: String?): String = value
    ?.takeIf { it.length <= 120 && it.matches(Regex("[a-zA-Z0-9_.+/-]+")) } ?: "unknown"

@androidx.annotation.OptIn(UnstableApi::class)
internal fun isAudioFailure(error: PlaybackException): Boolean =
    (error as? ExoPlaybackException)?.let {
        it.type == ExoPlaybackException.TYPE_RENDERER && MimeTypes.getTrackType(it.rendererFormat?.sampleMimeType) == C.TRACK_TYPE_AUDIO
    } == true

@androidx.annotation.OptIn(UnstableApi::class)
internal fun canFallbackAudio(error: PlaybackException, systemAudio: Boolean): Boolean =
    !systemAudio && isAudioFailure(error) && (error as? ExoPlaybackException)?.rendererName == "FfmpegAudioRenderer"

/** Only typed fields; never exception messages, format.toString(), track IDs or labels. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun playbackFailureDetails(error: PlaybackException, audioDecoder: String?, videoDecoder: String?, text: UiText? = null): String {
    val exo = error as? ExoPlaybackException
    val kind = when (MimeTypes.getTrackType(exo?.rendererFormat?.sampleMimeType)) {
        C.TRACK_TYPE_AUDIO -> text?.invoke(R.string.player_err_kind_audio) ?: "Аудиодекодер"
        C.TRACK_TYPE_VIDEO -> text?.invoke(R.string.player_err_kind_video) ?: "Видеодекодер"
        else -> text?.invoke(R.string.player_err_kind_player) ?: "Плеер"
    }
    val causes = generateSequence(error as Throwable?) { it.cause }.take(8).toList()
    val codec = causes.filterIsInstance<MediaCodecDecoderException>().firstOrNull()
    val init = causes.filterIsInstance<DecoderInitializationException>().firstOrNull()
    val decoder = codec?.codecInfo?.name ?: init?.codecInfo?.name ?: when (MimeTypes.getTrackType(exo?.rendererFormat?.sampleMimeType)) {
        C.TRACK_TYPE_AUDIO -> audioDecoder
        C.TRACK_TYPE_VIDEO -> videoDecoder
        else -> null
    }
    val f = exo?.rendererFormat
    return listOfNotNull(
        text?.invoke(R.string.player_err_details_code, kind, error.errorCode) ?: "$kind · код ${error.errorCode}", exo?.rendererName?.let(::safeCodecToken), decoder?.let(::safeCodecToken),
        f?.let {
            text?.invoke(R.string.player_err_details_format, safeCodecToken(it.sampleMimeType), safeCodecToken(it.codecs), it.width, it.height, it.channelCount, it.sampleRate, exo.rendererFormatSupport)
                ?: "${safeCodecToken(it.sampleMimeType)} · ${safeCodecToken(it.codecs)} · ${it.width}×${it.height} · ${it.channelCount} кан. · ${it.sampleRate} Гц · support=${exo.rendererFormatSupport}"
        },
        f?.colorInfo?.let { "color=${it.colorSpace}/${it.colorRange}/${it.colorTransfer}" },
        (codec?.diagnosticInfo ?: init?.diagnosticInfo)?.let { "codec=${safeCodecToken(it)}" },
    ).joinToString("\n")
}

/** Full HD bounds including 16 px macroblock alignment (1920×1088); anything larger is treated as 4K/UHD. */
internal const val FULL_HD_MAX_WIDTH = 1920
internal const val FULL_HD_MAX_HEIGHT = 1088

internal fun isAboveFullHd(width: Int, height: Int): Boolean =
    width > FULL_HD_MAX_WIDTH || height > FULL_HD_MAX_HEIGHT

@androidx.annotation.OptIn(UnstableApi::class)
internal fun isAboveFullHd(format: Format?): Boolean =
    format != null && isAboveFullHd(format.width, format.height)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun isStuckPlayerError(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }.take(8).any { it is StuckPlayerException }

@androidx.annotation.OptIn(UnstableApi::class)
internal fun isVideoDecoderFailure(error: ExoPlaybackException?): Boolean =
    error != null &&
        !isStuckPlayerError(error) &&
        error.type == ExoPlaybackException.TYPE_RENDERER &&
        MimeTypes.getTrackType(error.rendererFormat?.sampleMimeType) == C.TRACK_TYPE_VIDEO &&
        error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        )

private val STARTUP_RETRY_CODES = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
)

private val PLAYER_RESTART_CODES = setOf(
    PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
    PlaybackException.ERROR_CODE_UNSPECIFIED,
)

/**
 * Container/range/loader errors before the first frame that [StreamLoadPolicy] does not retry:
 * TorrServer can briefly serve wrong bytes while preparing a torrent file.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun isStartupRetryableError(error: PlaybackException): Boolean =
    error.errorCode in STARTUP_RETRY_CODES ||
        (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpStatusOf(error) == 416) ||
        generateSequence(error as Throwable?) { it.cause }.take(8).any { it is Loader.UnexpectedLoaderException }

/**
 * Transient mid-playback errors (after the first frame) worth one in-place player rebuild:
 * a player-level runtime failure (`rendererFormat == null`) or a 4K hardware decoder stumble.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun isMidPlaybackRestartableError(error: PlaybackException): Boolean {
    if (isStuckPlayerError(error)) return false
    val exo = error as? ExoPlaybackException
    val playerFailure = exo?.rendererFormat == null && error.errorCode in PLAYER_RESTART_CODES
    val hardware4kFailure = isVideoDecoderFailure(exo) &&
        exo?.rendererName != SOFTWARE_VIDEO_RENDERER &&
        isAboveFullHd(exo?.rendererFormat)
    return playerFailure || hardware4kFailure
}

internal sealed interface RecoveryAction {
    data class StartupRetry(val attempt: Int, val delayMs: Long) : RecoveryAction
    data object MidPlaybackRestart : RecoveryAction
}

/**
 * Tracks bounded recovery budgets for one playback session and cancels pending retry delays
 * when the session stops, closes, or switches to another episode/release.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackRecovery(
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private var startupRetries = 0
    private var midPlaybackRestarts = 0
    private var restartedAtMs: Long? = null
    private var pendingJob: Job? = null

    fun onFirstFrame() {
        startupRetries = 0
        if (midPlaybackRestarts > 0 && restartedAtMs == null) {
            restartedAtMs = clockMs()
        }
    }

    fun nextAction(error: PlaybackException, started: Boolean): RecoveryAction? {
        val since = restartedAtMs
        if (since != null && clockMs() - since > RESTART_HELPED_MS) {
            midPlaybackRestarts = 0
            restartedAtMs = null
        }
        if (!started && isStartupRetryableError(error) && startupRetries < MAX_STARTUP_RETRIES) {
            startupRetries++
            return RecoveryAction.StartupRetry(startupRetries, startupRetries * STARTUP_RETRY_BASE_DELAY_MS)
        }
        if (started && isMidPlaybackRestartableError(error) && midPlaybackRestarts < MAX_MID_PLAYBACK_RESTARTS) {
            midPlaybackRestarts++
            restartedAtMs = null
            return RecoveryAction.MidPlaybackRestart
        }
        return null
    }

    fun schedule(scope: CoroutineScope, delayMs: Long, action: () -> Unit) {
        pendingJob?.cancel()
        pendingJob = scope.launch {
            if (delayMs > 0) delay(delayMs)
            action()
        }
    }

    fun cancelPending() {
        pendingJob?.cancel()
        pendingJob = null
    }

    fun resetOnUserRetry() {
        cancelPending()
        startupRetries = 0
        midPlaybackRestarts = 0
        restartedAtMs = null
    }

    companion object {
        const val MAX_STARTUP_RETRIES = 3
        const val STARTUP_RETRY_BASE_DELAY_MS = 2_000L
        const val MAX_MID_PLAYBACK_RESTARTS = 1
        const val RESTART_HELPED_MS = 60_000L
    }
}

/** Runtime video failure: retry only once, and only with a decoder supporting the real format:
 * another MediaCodec or, after a MediaCodec failure on <=1080p, the software FFmpeg renderer (nextlib).
 * 4K (> 1920×1088) never falls back to software decoding. A failure of the software renderer itself
 * is final. DRM/tunneled playback is outside this route. No codec names are inferred from file names.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun videoFallbackDecoder(
    context: android.content.Context,
    error: PlaybackException,
    activeDecoder: String?,
    used: Boolean,
    decoderInfos: (String) -> List<MediaCodecInfo> = { mime ->
        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false)
    },
    formatSupported: (MediaCodecInfo, Format) -> Boolean = { info, format -> info.isFormatSupported(context, format) },
    softwareSupports: (String) -> Boolean = ::softwareVideoSupports,
): String? {
    val exo = error as? ExoPlaybackException ?: return null
    val format = exo.rendererFormat ?: return null
    if (used || !isVideoDecoderFailure(exo) || exo.rendererName == SOFTWARE_VIDEO_RENDERER ||
        format.drmInitData != null) return null
    val failed = generateSequence(error as Throwable?) { it.cause }.take(8)
        .filterIsInstance<MediaCodecDecoderException>().firstOrNull()?.codecInfo?.name ?: activeDecoder ?: return null
    val mime = format.sampleMimeType ?: return null
    val aboveFullHd = isAboveFullHd(format)
    val otherCodec = try {
        decoderInfos(mime).any { info ->
            info.name != failed && (!aboveFullHd || info.hardwareAccelerated) && formatSupported(info, format)
        }
    } catch (_: MediaCodecUtil.DecoderQueryException) { false }
    return failed.takeIf { otherCodec || (!aboveFullHd && softwareSupports(mime)) }
}

/**
 * Checked only after a hardware video decoder fails on a 4K (> 1920×1088) stream:
 * some TVs under-report capabilities yet play 4K, so we never reject before an actual failure.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun is4kUnsupportedOnHardware(
    error: PlaybackException,
    decoderInfos: (String) -> List<MediaCodecInfo> = { mime ->
        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false)
    },
    sizeAndRateSupported: (MediaCodecInfo, Int, Int, Double) -> Boolean = { info, width, height, rate ->
        info.isVideoSizeAndRateSupported(width, height, rate)
    },
): Boolean {
    val exo = error as? ExoPlaybackException ?: return false
    if (!isVideoDecoderFailure(exo)) return false
    val format = exo.rendererFormat ?: return false
    if (!isAboveFullHd(format)) return false
    val mime = format.sampleMimeType ?: return false
    val rate = if (format.frameRate > 0f) format.frameRate.toDouble() else Format.NO_VALUE.toDouble()
    val decoders = try {
        decoderInfos(mime)
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        return false
    }
    return decoders.none { it.hardwareAccelerated && sizeAndRateSupported(it, format.width, format.height, rate) }
}

/** The action that actually helps; it gets the initial focus on the error screen. */
enum class PlaybackErrorAction { OTHER_FILE, SOURCES, RETRY }

/** Error screen content: [details] are typed diagnostic fields shown only on request. */
data class PlaybackFailure(val title: String, val message: String, val code: Int, val action: PlaybackErrorAction, val details: String)

private val DECODING_CODES = setOf(
    PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)

internal fun playbackFailure(
    code: Int,
    httpStatus: Int?,
    details: String,
    text: UiText? = null,
    unsupported4k: Boolean = false,
    embedded: Boolean = false,
): PlaybackFailure {
    if (unsupported4k) {
        return PlaybackFailure(
            title = text?.invoke(R.string.player_err_title_4k_unsupported) ?: "Устройство не поддерживает 4K",
            message = text?.invoke(R.string.player_err_msg_4k_unsupported)
                ?: "Аппаратный декодер не поддерживает это разрешение или частоту кадров. Выберите раздачу в 1080p.",
            code = code,
            action = PlaybackErrorAction.SOURCES,
            details = details,
        )
    }
    val gone = code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpStatus in setOf(404, 410, 416)
    val action = when {
        code in DECODING_CODES -> PlaybackErrorAction.OTHER_FILE
        gone -> PlaybackErrorAction.SOURCES
        else -> PlaybackErrorAction.RETRY
    }
    val title = when {
        code in DECODING_CODES -> text?.invoke(R.string.player_err_title_decoding) ?: "Это видео не воспроизводится на этом устройстве"
        gone -> text?.invoke(R.string.player_err_title_gone) ?: "Файл больше не доступен"
        code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpStatus in setOf(401, 403) ->
            if (embedded) text?.invoke(R.string.player_err_title_embedded_auth) ?: "Доступ к потоку отклонён"
            else text?.invoke(R.string.player_err_title_auth) ?: "TorrServer не пустил к потоку"
        code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpStatus in 500..599 ->
            if (embedded) text?.invoke(R.string.player_err_title_embedded_unavailable) ?: "Встроенный движок временно не отвечает"
            else text?.invoke(R.string.player_err_title_unavailable) ?: "TorrServer временно не отвечает"
        code in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) ->
            text?.invoke(R.string.player_err_title_network) ?: "Поток прервался"
        else -> text?.invoke(R.string.player_err_title_generic) ?: "Воспроизведение остановлено"
    }
    return PlaybackFailure(title, playbackErrorMessage(code, httpStatus, text, embedded), code, action, details)
}

// Only stable codes cross the UI boundary, never exception messages/URLs/headers.
internal fun playbackErrorMessage(
    code: Int,
    httpStatus: Int? = null,
    text: UiText? = null,
    embedded: Boolean = false,
): String = when (code) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (httpStatus) {
        401, 403 -> if (embedded) text?.invoke(R.string.player_err_msg_embedded_auth)
            ?: "Встроенный движок отклонил доступ к потоку. Откройте раздачу заново."
        else text?.invoke(R.string.player_err_msg_auth) ?: "TorrServer не пустил к потоку. Проверьте логин и пароль в настройках."
        404, 410, 416 -> if (embedded) text?.invoke(R.string.player_err_msg_embedded_gone)
            ?: "Файл больше не доступен. Откройте раздачу заново."
        else text?.invoke(R.string.player_err_msg_gone) ?: "Файл больше не доступен на TorrServer. Откройте раздачу заново."
        in 500..599 -> if (embedded) text?.invoke(R.string.player_err_msg_embedded_server, httpStatus ?: 500)
            ?: "Встроенный движок временно не отвечает (код $httpStatus). Попробуйте ещё раз."
        else text?.invoke(R.string.player_err_msg_server, httpStatus ?: 500)
            ?: "TorrServer временно не отвечает (код $httpStatus). Повторите через минуту."
        else -> if (embedded) text?.invoke(R.string.player_err_msg_embedded_rejected)
            ?: "Встроенный движок отклонил запрос. Откройте раздачу заново."
        else text?.invoke(R.string.player_err_msg_rejected) ?: "Сервер отклонил поток. Проверьте доступ и настройки TorrServer."
    }
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
        if (embedded) text?.invoke(R.string.player_err_msg_embedded_network)
            ?: "Не удалось прочитать видео. Проверьте сеть и доступность пиров."
        else text?.invoke(R.string.player_err_msg_network) ?: "Не удалось прочитать видео. Проверьте сеть, TorrServer и доступность пиров."
    in DECODING_CODES -> text?.invoke(R.string.player_err_msg_decoding) ?: "Устройство не смогло воспроизвести этот формат. Выберите другой файл или раздачу."
    else -> text?.invoke(R.string.player_err_msg_generic, code)
        ?: "Воспроизведение остановлено из-за ошибки (код $code). Попробуйте ещё раз или выберите другой файл."
}

/** App-owned diagnostic: extraction finished, but the file contains no video stream. */
internal const val NO_VIDEO = 1_000_001

internal fun missingVideoFailure(playbackReady: Boolean, trackTypes: List<Int>, text: UiText? = null): PlaybackFailure? =
    if (playbackReady && C.TRACK_TYPE_VIDEO !in trackTypes)
        PlaybackFailure(
            text?.invoke(R.string.player_err_title_no_video) ?: "В файле нет видео",
            text?.invoke(R.string.player_err_msg_no_video) ?: "Выберите другую раздачу или вернитесь к выбору файла.",
            NO_VIDEO, PlaybackErrorAction.SOURCES,
            text?.invoke(R.string.player_err_details_no_video) ?: "Видеодорожка отсутствует",
        )
    else null

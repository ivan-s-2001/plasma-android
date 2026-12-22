package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Torrent streams stall and recover: TorrServer may answer slowly or briefly fail while peers
 * come and go. Network errors and 5xx are retried with backoff for ~40 s before the error is
 * shown; client errors (401/403/416…) fail at once, retrying cannot fix them.
 */
@UnstableApi
internal class StreamLoadPolicy(private val remoteStream: Boolean = false) : DefaultLoadErrorHandlingPolicy(MAX_RETRIES) {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val code = (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        // Give the session poller time to verify and restore a lost remote registration.
        if (remoteStream && code == 404 && info.errorCount <= 3) return 2_000L
        if (code != null && code in 400..499 && code != 408 && code != 429) return C.TIME_UNSET
        val base = super.getRetryDelayMsFor(info)
        return if (base == C.TIME_UNSET) base else minOf(retryDelayMs(info.errorCount), MAX_DELAY_MS)
    }

    companion object {
        const val MAX_RETRIES = 10
        const val MAX_DELAY_MS = 6_000L
        /** 1, 2, 3 … 6 s: about 40 s over all retries. */
        fun retryDelayMs(errorCount: Int): Long = errorCount.coerceAtLeast(1) * 1_000L
    }
}

/** HTTP status of a stream failure, a plain number safe to show; null for other errors. */
internal fun httpStatusOf(error: Throwable?): Int? =
    generateSequence(error) { it.cause }.take(8).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

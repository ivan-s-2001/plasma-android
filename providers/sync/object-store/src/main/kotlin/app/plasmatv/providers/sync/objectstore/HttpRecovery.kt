package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import java.io.IOException
import java.time.ZonedDateTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** A pause the service asked for (Retry-After). Shared by one provider: nothing is sent before it ends. */
class Throttle(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var until: Long? = null
    @get:Synchronized val remainingMs get() = until?.let { maxOf(0L, it - clock()) } ?: 0L
    val blocked get() = remainingMs > 0
    @Synchronized fun block(ms: Long) {
        val next = clock() + ms
        if (until?.let { next - it > 0 } != false) until = next
    }
}

/** What a storage adapter needs from an HTTP response; the adapter reads the body within its own limits. */
class HttpReply(val code: Int, val body: ByteArray, val location: String?, val retryAfter: String?) {
    val successful get() = code in 200..299
}

/** Seconds or an HTTP date; capped so a broken header cannot stop sync for days. */
fun retryAfterMillis(value: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val raw = value?.trim() ?: return null
    val ms = raw.toLongOrNull()?.coerceIn(0, MAX_PAUSE_MS / 1000)?.times(1000) ?: try {
        ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs
    } catch (_: DateTimeParseException) { return null }
    return ms.coerceIn(0, MAX_PAUSE_MS)
}

/**
 * One request with its two recoveries: a single token refresh on 401 and the pause of 429/503. A pause is
 * recorded before it is waited, so a cancelled caller leaves it in force for the next one.
 * [token] is null for a request that must not carry the credential; [send] gets the bearer value to attach.
 */
suspend fun sendRecovering(
    token: AccessToken?,
    throttle: Throttle,
    wait: suspend (Long) -> Unit,
    send: suspend (credential: String?) -> HttpReply,
): HttpReply {
    var refreshed = false
    var pauses = 0
    try {
        while (true) {
            // A short pause is waited out here; a long one is left to the scheduler.
            val pending = throttle.remainingMs
            if (pending > MAX_WAIT_MS) throw SyncFailure(SyncError.QUOTA)
            if (pending > 0) wait(pending)
            val used = token?.current()
            // An overlapping request may have lengthened the pause during the wait or the token refresh.
            if (throttle.blocked) continue
            val reply = send(used)
            when {
                reply.code == 401 && used != null -> {
                    if (!token.rejected(used, terminal = refreshed) || refreshed) throw SyncFailure(SyncError.AUTHORIZATION)
                    refreshed = true
                }
                reply.code == 429 || (reply.code == 503 && reply.retryAfter != null) -> {
                    val pause = retryAfterMillis(reply.retryAfter) ?: throw SyncFailure(SyncError.QUOTA)
                    throttle.block(pause)
                    if (pause > MAX_WAIT_MS || ++pauses > MAX_PAUSES) throw SyncFailure(SyncError.QUOTA)
                }
                else -> return reply
            }
        }
    } catch (e: OAuthFailure) { throw e.asSyncFailure() }
}

/** Retry once with the same address and a create-only request after an ambiguous I/O failure. */
suspend fun <T> retryLostUpload(send: suspend () -> T): T = try {
    send()
} catch (_: IOException) {
    currentCoroutineContext().ensureActive()
    send()
}

private const val MAX_WAIT_MS = 20_000L
private const val MAX_PAUSES = 2
private const val MAX_PAUSE_MS = 3_600_000L

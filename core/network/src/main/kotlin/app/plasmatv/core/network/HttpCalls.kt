package app.plasmatv.core.network

import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.coroutines.executeAsync

/**
 * Executes [request] and hands the open [Response] to [block] on [ioDispatcher]; the response is
 * always closed afterwards. Awaiting headers and closing even an undelivered response also run
 * on [ioDispatcher], since closing an unread body can perform network I/O.
 *
 * Cancelling the calling coroutine cancels the HTTP call both while waiting for headers and while
 * [block] is reading the body; such failures surface as [CancellationException], never as
 * [IOException]. Other I/O failures are rethrown unchanged for the caller to map.
 */
suspend fun <T> OkHttpClient.execute(
    request: Request,
    ioDispatcher: CoroutineDispatcher,
    block: (Response) -> T,
): T = coroutineScope {
    val call = newCall(request)
    // Cancellation checks below use this scope's own context: its job is marked cancelled
    // strictly before this scope's children, so a read interrupted by the hook's call.cancel()
    // always sees cancellation here. The withContext job running the read can observe the
    // interrupted read before its own cancellation arrives and would let the failure escape
    // as an ordinary IOException.
    val context = currentCoroutineContext()
    val cancelHook = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { call.cancel() }
    }
    try {
        // executeAsync can close an undelivered response in its cancellation handler.
        // Keep that continuation, body consumption and response.use on IO, including close.
        withContext(ioDispatcher) {
            val response = try {
                call.executeAsync()
            } catch (e: IOException) {
                context.ensureActive()
                throw e
            }
            response.use {
                try {
                    block(it)
                } catch (e: IOException) {
                    // OkHttp also cancels the call on its own timeout. Only coroutine
                    // cancellation should replace the original I/O error.
                    context.ensureActive()
                    throw e
                }
            }
        }
    } finally {
        cancelHook.cancel()
    }
}

class BodyTooLargeException(val limitBytes: Long) : IOException("response body exceeds $limitBytes bytes")

/** Reads the whole body as UTF-8, failing with [BodyTooLargeException] above [maxBytes]. */
fun Response.readUtf8Limited(maxBytes: Long): String {
    if (body.contentLength() > maxBytes) throw BodyTooLargeException(maxBytes)
    val source = body.source()
    if (source.request(maxBytes + 1)) throw BodyTooLargeException(maxBytes)
    return source.buffer.readUtf8()
}

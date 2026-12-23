package app.plasmatv.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response

/** Fixed labels only. Never pass a request, provider key, response, or exception to the log sink. */
class NetworkCounters(@Volatile var log: ((String) -> Unit)? = null) {
    enum class Operation {
        CATALOG_DETAILS, CATALOG_IMDB_ID, CATALOG_EPISODES, CATALOG_GENRES, CATALOG_COLLECTION,
        CATALOG_SECTION, CATALOG_DISCOVER, CATALOG_SEARCH, CATALOG_SUGGESTIONS,
        TORRENT_SEARCH, TORRSERVER_STATS, HTTP,
    }

    enum class Outcome { HIT, MISS, JOIN, STALE, ERROR, CANCEL }

    data class Label(val operation: Operation, val outcome: Outcome)
    data class Totals(val count: Long, val durationMs: Long)

    private val totals = ConcurrentHashMap<Label, Totals>()

    fun snapshot(): Map<Label, Totals> = totals.toMap()

    fun record(operation: Operation, outcome: Outcome, startedNs: Long) {
        val durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
        totals.compute(Label(operation, outcome)) { _, previous ->
            Totals((previous?.count ?: 0) + 1, (previous?.durationMs ?: 0) + durationMs)
        }
        log?.invoke("${operation.name.lowercase()} ${outcome.name.lowercase()} ${durationMs}ms")
    }

    suspend fun <T> measure(
        operation: Operation,
        outcome: (T) -> Outcome = { Outcome.MISS },
        run: suspend () -> T,
    ): T {
        val started = System.nanoTime()
        val result = try {
            run()
        } catch (e: CancellationException) {
            record(operation, Outcome.CANCEL, started)
            throw e
        } catch (e: Throwable) {
            record(operation, Outcome.ERROR, started)
            throw e
        }
        record(operation, outcome(result), started)
        return result
    }

    val httpEvents = EventListener.Factory {
        object : EventListener() {
            private var started = 0L
            private var status = 0
            private var cached = false

            override fun callStart(call: Call) {
                started = System.nanoTime()
            }

            override fun responseHeadersEnd(call: Call, response: Response) {
                status = response.code
            }

            override fun cacheHit(call: Call, response: Response) {
                cached = true
                status = response.code
            }

            override fun callEnd(call: Call) {
                val outcome = when {
                    status >= 400 -> Outcome.ERROR
                    cached -> Outcome.HIT
                    else -> Outcome.MISS
                }
                record(Operation.HTTP, outcome, started)
            }

            override fun callFailed(call: Call, ioe: IOException) {
                val outcome = if (call.isCanceled() && ioe !is InterruptedIOException) Outcome.CANCEL
                    else Outcome.ERROR
                record(Operation.HTTP, outcome, started)
            }
        }
    }

    companion object {
        val shared = NetworkCounters()
    }
}

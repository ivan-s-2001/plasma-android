package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import kotlinx.coroutines.CancellationException
import java.time.Clock

/** One bounded, credential-bound circuit per provider instance (configuration changes create a new instance). */
internal class ProviderCooldown(private val clock: Clock) {
    private var epoch = 0L
    private var retryAt = 0L
    private var lastError: CatalogError? = null
    private var failures = 0
    private var probing = false

    private data class Attempt(val epoch: Long, val probe: Boolean)

    @Synchronized
    private fun begin(): Attempt {
        val error = lastError
        if (error == null || retryAt == 0L) return Attempt(epoch, false)
        val now = clock.millis()
        if (now < retryAt || probing) {
            val current = if (error is CatalogError.RateLimited)
                CatalogError.RateLimited(((retryAt - now).coerceAtLeast(0L) + 999L) / 1000L) else error
            throw CatalogException(current)
        }
        probing = true
        return Attempt(epoch, true)
    }

    @Synchronized
    private fun succeed(attempt: Attempt) {
        if (attempt.epoch != epoch) return
        failures = 0
        retryAt = 0
        lastError = null
        probing = false
    }

    @Synchronized
    private fun fail(attempt: Attempt, error: CatalogError) {
        if (attempt.epoch != epoch) return
        val immediate = (error is CatalogError.Unauthorized || error is CatalogError.SourceUnauthorized) || error is CatalogError.RateLimited ||
            error is CatalogError.HttpError && error.httpCode in setOf(401, 403, 429)
        val transient = error is CatalogError.Timeout || error is CatalogError.Unreachable ||
            error is CatalogError.HttpError && error.httpCode >= 500
        if (!immediate && !transient) {
            succeed(attempt)
            return
        }
        failures = (failures + 1).coerceAtMost(6)
        lastError = error
        if (immediate || failures >= 2 || attempt.probe) {
            val delay = when (error) {
                is CatalogError.Unauthorized, is CatalogError.SourceUnauthorized -> 120_000L
                is CatalogError.RateLimited -> (error.retryAfterSeconds ?: 60L).coerceIn(5L, 900L) * 1000L
                else -> (15_000L shl (failures - 1)).coerceAtMost(120_000L)
            }
            retryAt = clock.millis() + delay
            epoch++
        }
        probing = false
    }

    @Synchronized
    private fun cancelled(attempt: Attempt) {
        if (attempt.epoch == epoch && attempt.probe) probing = false
    }

    suspend fun <T> run(block: suspend () -> T): T {
        val attempt = begin()
        try {
            return block().also { succeed(attempt) }
        } catch (e: CatalogException) {
            fail(attempt, e.error)
            throw e
        } catch (e: CancellationException) {
            cancelled(attempt)
            throw e
        } catch (e: Throwable) {
            cancelled(attempt)
            throw e
        }
    }
}

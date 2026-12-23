package app.plasmatv.remote.server

import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Persist only the SHA-256 of the bearer cookie; never the bearer or CSRF value. */
@Serializable
data class StoredSession(val deviceId: String, val tokenHash: String, val displayName: String,
                         val createdAtMs: Long, val lastAccessMs: Long)

interface SessionStore {
    suspend fun read(): List<StoredSession>
    /** Atomic replacement, DEVICE-only, excluded from backup/sync/export. */
    suspend fun write(sessions: List<StoredSession>)
}

/** Sensitive values intentionally have no generated toString(). */
class Pairing internal constructor(val token: String, val code: String, val expiresAtMs: Long)
class Paired internal constructor(val cookie: String, val csrfToken: String, val session: StoredSession)

class Sessions(private val store: SessionStore, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private var pairing: Pairing? = null
    private var failures = 0
    private val attempts = mutableMapOf<String, Pair<Long, Int>>()
    suspend fun openPairing(): Pairing = lock.withLock { newPairing() }
    private fun newPairing(): Pairing = Pairing(randomToken(), "%06d".format(java.util.Locale.ROOT, random.nextInt(1_000_000)), now() + RemoteLimits.PAIR_TTL)
        .also { pairing = it; failures = 0 }
    suspend fun currentPairing(): Pairing? = lock.withLock { pairing?.takeIf { now() < it.expiresAtMs } }
    class PairFailure(val limited: Boolean) : Exception()
    suspend fun pair(token: String?, code: String?, address: String, userAgent: String, existingCookie: String? = null): Paired = lock.withLock {
        val existing = authenticateLocked(existingCookie)
        if (existing != null) return@withLock Paired(existingCookie!!, csrf(existingCookie), existing)
        val time = now()
        attempts.entries.removeAll { time - it.value.first >= 60_000 }
        val attempt = attempts[address] ?: (time to 0)
        if (attempt.second >= 8 || attempts.size >= 256 && address !in attempts) throw PairFailure(true)
        attempts[address] = attempt.first to attempt.second + 1
        val p = pairing?.takeIf { time < it.expiresAtMs } ?: throw PairFailure(false)
        if (!(token != null && same(token, p.token) || code != null && same(code, p.code))) {
            if (++failures >= 8) newPairing()
            throw PairFailure(false)
        }
        val cookie = randomToken()
        val name = when {
            "iPhone" in userAgent -> "iPhone"
            "iPad" in userAgent -> "iPad"
            "Android" in userAgent -> "Android"
            else -> "Phone"
        } + when {
            "Edg" in userAgent -> " · Edge"
            "Chrome" in userAgent -> " · Chrome"
            "Safari" in userAgent -> " · Safari"
            "Firefox" in userAgent -> " · Firefox"
            else -> " · Browser"
        }
        val session = StoredSession(UUID.randomUUID().toString(), digest(cookie), name, time, time)
        store.write(store.read().filter { time - it.lastAccessMs < RemoteLimits.SESSION_TTL } + session)
        pairing = null
        Paired(cookie, csrf(cookie), session)
    }
    suspend fun authenticate(cookie: String?): StoredSession? = lock.withLock { authenticateLocked(cookie) }
    private suspend fun authenticateLocked(cookie: String?): StoredSession? {
        if (cookie == null || cookie.length !in 32..128) return null
        val time = now()
        val all = store.read()
        val alive = all.filter { time >= it.lastAccessMs && time - it.lastAccessMs < RemoteLimits.SESSION_TTL }
        val found = alive.firstOrNull { same(it.tokenHash, digest(cookie)) }
        return if (found != null) {
            val renewed = found.copy(lastAccessMs = time)
            store.write(alive.map { if (it.deviceId == renewed.deviceId) renewed else it })
            renewed
        } else { if (alive != all) store.write(alive); null }
    }
    suspend fun devices(): List<StoredSession> = lock.withLock { store.read().filter { now() - it.lastAccessMs < RemoteLimits.SESSION_TTL } }
    /** Records that the device was connected just now. Unknown, revoked and expired sessions stay untouched. */
    suspend fun touch(deviceId: String) = lock.withLock {
        val time = now()
        val all = store.read()
        fun live(it: StoredSession) = it.deviceId == deviceId && time >= it.lastAccessMs &&
            time - it.lastAccessMs < RemoteLimits.SESSION_TTL
        if (all.any(::live)) store.write(all.map { if (live(it)) it.copy(lastAccessMs = time) else it })
    }
    suspend fun revoke(id: String) = lock.withLock { store.write(store.read().filterNot { it.deviceId == id }) }
    suspend fun clear() = lock.withLock { store.write(emptyList()); pairing = null; attempts.clear() }
}

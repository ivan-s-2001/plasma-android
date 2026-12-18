package app.plasmatv.remote.server

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object RemoteLimits {
    const val SESSION_TTL = 30L * 24 * 60 * 60 * 1000
    const val PAIR_TTL = 120_000L
    const val BODY_BYTES = 16 * 1024
    const val SOCKETS = 8
    const val DEDUP_TTL = 600_000L
    const val COOKIE = "plasma_remote"
}

internal val random = SecureRandom()
internal fun randomToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
internal fun digest(value: String): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
internal fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
internal fun csrf(cookie: String) = digest("csrf:$cookie")

/** Never uses DNS, proxy headers or hostname suffixes to grant LAN access. */
class LanPolicy(private val debug: Boolean, private val addresses: () -> Set<String>, private val port: () -> Int) {
    fun privateClient(address: String): Boolean {
        val octets = address.split('.').map { it.toIntOrNull() ?: return false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        val (a, b) = octets
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || debug && a == 127
    }
    fun authority(host: String?, origin: String?): Boolean {
        if (host == null || host !in addresses().map { "$it:${port()}" }) return false
        if (origin == null) return true
        return try {
            val uri = URI(origin)
            uri.scheme == "http" && uri.rawAuthority == host && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.orEmpty().isEmpty()
        } catch (_: Exception) { false }
    }
}

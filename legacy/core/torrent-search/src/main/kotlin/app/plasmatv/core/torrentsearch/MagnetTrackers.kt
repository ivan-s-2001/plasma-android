package app.plasmatv.core.torrentsearch

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

private val trackerCredentials = setOf(
    "passkey", "uk", "authkey", "pk", "key", "apikey", "trackerkey",
    "torrentpass", "token", "authtoken", "auth", "accesstoken", "accesskey", "userkey",
)
private val keyAfterAnnounce = Regex("""(?i)(/(?:ann|announce(?:\.php)?))/[a-f0-9]{32,}(?=/|$)""")
private val keyBeforeAnnounce = Regex("""(?i)/[a-f0-9]{32,}(?=/announce(?:\.php)?(?:/|$))""")

/** Rewrite only tracker entries that contain a credential, preserving the rest of the magnet verbatim. */
fun stripTrackerCredentials(magnet: String): String {
    val query = magnet.indexOf('?')
    if (query < 0) return magnet
    val fragment = magnet.indexOf('#', query).let { if (it < 0) magnet.length else it }
    val trackers = magnet.substring(query + 1, fragment).split('&').joinToString("&") { entry ->
        val key = entry.substringBefore('=')
        if (!decode(key).equals("tr", ignoreCase = true) || '=' !in entry) return@joinToString entry
        val tracker = decode(entry.substringAfter('=')) ?: return@joinToString entry
        val cleaned = stripAnnounceCredentials(tracker)
        if (cleaned == tracker) entry else "$key=${URLEncoder.encode(cleaned, "UTF-8")}"
    }
    return magnet.substring(0, query + 1) + trackers + magnet.substring(fragment)
}

private fun stripAnnounceCredentials(tracker: String): String {
    val uri = try { URI(tracker) } catch (_: java.net.URISyntaxException) { return tracker }
    val authority = uri.rawAuthority ?: return tracker
    val path = uri.rawPath ?: return tracker
    val cleanPath = keyBeforeAnnounce.replace(keyAfterAnnounce.replace(path) { it.groupValues[1] }, "")
    val query = uri.rawQuery
    val cleanQuery = query?.split('&')?.filterNot { parameter ->
        val key = decode(parameter.substringBefore('='))?.lowercase()?.replace("-", "")?.replace("_", "")
        key in trackerCredentials
    }?.joinToString("&")
    if (path == cleanPath && query == cleanQuery) return tracker
    return buildString {
        append(uri.scheme).append("://").append(authority).append(cleanPath)
        if (!cleanQuery.isNullOrEmpty()) append('?').append(cleanQuery)
        uri.rawFragment?.let { append('#').append(it) }
    }
}

private fun decode(value: String): String? =
    try { URLDecoder.decode(value, "UTF-8") } catch (_: IllegalArgumentException) { null }

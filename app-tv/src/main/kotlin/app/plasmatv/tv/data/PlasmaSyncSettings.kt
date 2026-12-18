package app.plasmatv.tv.data

import app.plasmatv.providers.sync.plasmasync.PlasmaSyncClient
import app.plasmatv.core.sync.SyncFailure
import java.net.InetAddress
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Main-unsafe for HTTP hostnames (DNS). Transport repeats the cleartext address check on every connection. */
internal fun cleanPlasmaSyncAddress(raw: String, resolveHttp: Boolean = true): String? {
    val text = raw.trim()
    if (text.isEmpty()) return ""
    if (text.any { it.isWhitespace() || it.isISOControl() } || '\\' in text) return null
    val url = text.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    if (url.scheme == "http" && resolveHttp) {
        val checked = try { PlasmaSyncClient.httpConnectionUrl(url) } catch (_: SyncFailure) { return null }
        val addresses = try { InetAddress.getAllByName(checked.host) } catch (_: java.net.UnknownHostException) { return null }
        if (addresses.isEmpty() || addresses.any { !PlasmaSyncClient.privateAddress(it) }) return null
    }
    return url.toString()
}

internal fun cleanPlasmaSyncName(raw: String?): String? = raw
    ?.takeUnless { it.any(Char::isISOControl) }
    ?.trim()?.take(60)?.takeIf(String::isNotEmpty)

/** The name from discovery belongs to the selected URL, which may sync in a separate event. */
internal fun plasmaSyncName(value: JsonElement?, url: String): String? {
    val record = value as? JsonObject ?: return null
    fun text(key: String) = (record[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    if (url.isEmpty() || text("url") != url) return null
    return cleanPlasmaSyncName(text("name"))
}

internal data class PlasmaServerAddress(val url: String, val name: String?)

/**
 * The server this TV shows and offers: the address of its token, else the one it signed in with last, else
 * the shared hint. [authenticated] is null while signed out.
 */
internal fun plasmaServerOfThisTv(authenticated: String?, own: PlasmaServerAddress, shared: PlasmaServerAddress): PlasmaServerAddress {
    val url = authenticated ?: own.url.ifEmpty { shared.url }
    return PlasmaServerAddress(url, own.name.takeIf { url == own.url } ?: shared.name.takeIf { url == shared.url })
}

internal fun AppSettings.plasmaServer(authenticated: String?): PlasmaServerAddress = plasmaServerOfThisTv(authenticated,
    PlasmaServerAddress(plasmaSyncDeviceUrl, plasmaSyncDeviceServerName), PlasmaServerAddress(plasmaSyncUrl, plasmaSyncName))

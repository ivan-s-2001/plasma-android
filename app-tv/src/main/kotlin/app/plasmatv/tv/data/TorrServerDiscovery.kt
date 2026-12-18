package app.plasmatv.tv.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A TorrServer announced in the local network. Discovery is not authorization. */
data class DiscoveredServer(val name: String, val url: String, val version: String?)

/**
 * Finds TorrServer instances via DNS-SD `_torrserver._tcp` (TorrServer «Bonjour» setting, TXT
 * `version`/`path`). Guest Wi-Fi or client isolation can hide servers: manual entry stays.
 */
class TorrServerDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    @Suppress("DEPRECATION") // resolveService: the API 34 replacement does not exist on API 28.
    suspend fun discover(durationMs: Long = 6_000): List<DiscoveredServer> = withContext(Dispatchers.Main) {
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val started = CompletableDeferred<Boolean>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { started.complete(true) }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { started.complete(false) }
            override fun onServiceFound(info: NsdServiceInfo) { found.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        val results = linkedMapOf<String, DiscoveredServer>()
        try {
            if (withTimeoutOrNull(3_000) { started.await() } != true) return@withContext emptyList()
            coroutineScope {
                // NsdManager resolves one service at a time on older Android: sequential queue.
                val worker = launch {
                    for (info in found) resolve(info)?.let { results[it.url] = it }
                }
                delay(durationMs)
                found.close()
                withTimeoutOrNull(3_000) { worker.join() } ?: worker.cancel()
            }
            results.values.toList()
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): DiscoveredServer? = withTimeoutOrNull(3_000) {
        val done = CompletableDeferred<NsdServiceInfo?>()
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.complete(null) }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { done.complete(serviceInfo) }
            })
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return@withTimeoutOrNull null }
        val resolved = done.await() ?: return@withTimeoutOrNull null
        val host = resolved.host ?: return@withTimeoutOrNull null
        val txt = resolved.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) }
        DiscoveredServer(
            name = resolved.serviceName.take(60),
            url = serverUrl(host, resolved.port, txt["path"]) ?: return@withTimeoutOrNull null,
            version = txt["version"]?.take(40),
        )
    }

    companion object {
        const val SERVICE_TYPE = "_torrserver._tcp"

        fun serverUrl(host: InetAddress, port: Int, path: String?): String? {
            if (port !in 1..65535 || host.isLoopbackAddress) return null
            val address = when (host) {
                is Inet4Address -> host.hostAddress
                is Inet6Address -> "[" + host.hostAddress.substringBefore('%') + "]"
                else -> return null
            }
            val cleanPath = path.orEmpty().trim().trim('/').takeIf { p -> p.all { it.isLetterOrDigit() || it in "-._~/" } }.orEmpty()
            return "http://$address:$port/" + if (cleanPath.isEmpty()) "" else "$cleanPath/"
        }
    }
}

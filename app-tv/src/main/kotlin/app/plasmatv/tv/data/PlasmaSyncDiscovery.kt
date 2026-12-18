package app.plasmatv.tv.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncClient
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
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

/** A Plasma Sync announced in the local network. Discovery is not authorization. */
data class DiscoveredPlasmaSyncServer(val name: String, val url: String, val version: String?)

/**
 * Finds Plasma Sync instances via DNS-SD `_plasma-sync._tcp` (discovery never grants access). Guest Wi-Fi or client isolation can hide servers: manual entry stays.
 */
class PlasmaSyncDiscovery(context: Context, private val check: suspend (String) -> PlasmaSyncServer) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    @Suppress("DEPRECATION") // resolveService: the API 34 replacement does not exist on API 28.
    suspend fun discover(durationMs: Long = 6_000): List<DiscoveredPlasmaSyncServer> = withContext(Dispatchers.Main) {
        val found = Channel<NsdServiceInfo>(64)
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
        val results = linkedMapOf<String, DiscoveredPlasmaSyncServer>()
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

    private suspend fun resolve(info: NsdServiceInfo): DiscoveredPlasmaSyncServer? {
        val resolved = withTimeoutOrNull(3_000) { resolveService(info) } ?: return null
        @Suppress("DEPRECATION")
        val host = resolved.host ?: return null
        val txt = resolved.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) }
        val url = serverUrl(host, resolved.port, txt["path"]) ?: return null
        return DiscoveredPlasmaSyncServer(
            name = cleanPlasmaSyncName(resolved.serviceName) ?: "Plasma Sync",
            url = url,
            version = plasmaSyncVersion(txt) { check(url) },
        )
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveService(info: NsdServiceInfo): NsdServiceInfo? {
        val done = CompletableDeferred<NsdServiceInfo?>()
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.complete(null) }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { done.complete(serviceInfo) }
            })
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        return done.await()
    }

    companion object {
        const val SERVICE_TYPE = "_plasma-sync._tcp"

        fun serverUrl(host: InetAddress, port: Int, path: String?): String? {
            if (port !in 1..65535 || !PlasmaSyncClient.privateAddress(host) || host.isLoopbackAddress) return null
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

internal suspend fun plasmaSyncVersion(txt: Map<String, String?>, check: suspend () -> PlasmaSyncServer): String? {
    txt["version"]?.takeIf { it.isNotBlank() }?.let { return it.take(40) }
    // The v1 responder advertises protocol and serverId. The build version lives in /v1/info.
    val advertisedId = txt["serverId"]?.takeIf { it.isNotBlank() } ?: return null
    val server = try {
        withTimeoutOrNull(1_000) { check() }
    } catch (_: SyncFailure) {
        null
    }
    return server?.takeIf { it.serverId == advertisedId }?.version?.takeIf { it.isNotBlank() }?.take(40)
}

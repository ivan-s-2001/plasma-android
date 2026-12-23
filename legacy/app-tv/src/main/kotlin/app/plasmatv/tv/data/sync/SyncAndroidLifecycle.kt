package app.plasmatv.tv.data.sync

import android.app.Activity
import app.plasmatv.core.sync.SyncRuntime
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle

/** Application callbacks only: navigation/Compose screens do not own sync jobs. */
class SyncAndroidLifecycle(private val application: Application, private val runtime: SyncRuntime) : AutoCloseable,
    Application.ActivityLifecycleCallbacks {
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            runtime.onNetworkChanged(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        }
        override fun onLost(network: Network) { runtime.onNetworkChanged(false) }
    }
    init {
        runtime.onNetworkChanged(false)
        runtime.start()
        application.registerActivityLifecycleCallbacks(this)
        connectivity.registerDefaultNetworkCallback(callback)
    }
    override fun onActivityResumed(activity: Activity) { runtime.onForeground() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
    override fun close() {
        application.unregisterActivityLifecycleCallbacks(this)
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        runtime.close()
    }
}

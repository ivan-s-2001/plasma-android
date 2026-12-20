package app.plasmatv.engine.embedded

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager

/**
 * One non-reference-counted Wi-Fi lock held while [EmbeddedEngineService] has at least one
 * active session, including the preparing phase before the player starts.
 */
internal interface EmbeddedWifiLock {
    fun acquire()
    fun release()
}

/**
 * System implementation for [EmbeddedEngineService]. The mode choice mirrors Media3 1.11.1
 * `WifiLockManager` (verified in the media3-common AAR of this project): it creates the lock with
 * [WifiManager.WIFI_MODE_FULL_LOW_LATENCY] unconditionally, calls `setReferenceCounted(false)`
 * and guards acquisition by the WAKE_LOCK permission and a null `WifiManager`.
 *
 * API 28 (minSdk): `WIFI_MODE_FULL_LOW_LATENCY` was added in API 29 and `WIFI_MODE_FULL` was
 * deprecated there as non-functional, so on API 28 devices the low-latency mode value is not
 * defined by the platform; Media3 passes it unconditionally and this lock does the same —
 * best effort on older platforms. API 34: `WIFI_MODE_FULL_HIGH_PERF` is deprecated there and is
 * automatically replaced with low latency, whose lock is only active while the device is
 * connected to an access point, the screen is on and the acquiring app is in the foreground.
 *
 * https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_LOW_LATENCY
 * https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL
 * https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_HIGH_PERF
 */
internal class SystemEmbeddedWifiLock(
    private val wifiManager: WifiManager?,
    private val wakeLockGranted: Boolean,
) : EmbeddedWifiLock {
    private var lock: WifiManager.WifiLock? = null

    override fun acquire() {
        if (!wakeLockGranted) return
        val manager = wifiManager ?: return
        val held = lock ?: manager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, TAG)
            .also { lock = it; it.setReferenceCounted(false) }
        if (!held.isHeld) held.acquire()
    }

    override fun release() {
        lock?.takeIf { it.isHeld }?.release()
    }

    private companion object {
        const val TAG = "PlasmaEngine:WifiLock"
    }
}

/** Resolves the system lock for the service: null-safe when Wi-Fi is unavailable on the device. */
internal fun systemEmbeddedWifiLock(context: Context): SystemEmbeddedWifiLock = SystemEmbeddedWifiLock(
    context.getSystemService(Context.WIFI_SERVICE) as? WifiManager,
    context.checkSelfPermission(Manifest.permission.WAKE_LOCK) == PackageManager.PERMISSION_GRANTED,
)
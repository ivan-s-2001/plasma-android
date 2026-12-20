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
 * `WifiLockManager` (verified in the media3-common AAR bytecode of this project: javap shows
 * `WifiManager.createWifiLock(WIFI_MODE_FULL_HIGH_PERF, "ExoPlayer:WifiLockManager")`
 * unconditionally), then `setReferenceCounted(false)` and guards acquisition by the WAKE_LOCK
 * permission and a null `WifiManager`.
 *
 * API levels (Android reference, WifiManager): `WIFI_MODE_FULL_HIGH_PERF` was added in API 12
 * and deprecated in API 34, where the platform automatically replaces it with
 * `WIFI_MODE_FULL_LOW_LATENCY` (active only while the device is connected to an access point,
 * the screen is on and the acquiring app is in the foreground). `WIFI_MODE_FULL_LOW_LATENCY`
 * was added only in API 29, so it does not exist at minSdk 28 — high perf is the mode that
 * works across the whole supported range, exactly as Media3 passes it.
 *
 * https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_HIGH_PERF
 * https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_LOW_LATENCY
 */
internal class SystemEmbeddedWifiLock(
    private val wifiManager: WifiManager?,
    private val wakeLockGranted: Boolean,
    private val lockMode: Int = WIFI_LOCK_MODE,
    private val createWifiLock: (Int) -> WifiManager.WifiLock? = { mode ->
        wifiManager?.createWifiLock(mode, WIFI_LOCK_TAG)
    },
) : EmbeddedWifiLock {
    private var lock: WifiManager.WifiLock? = null

    override fun acquire() {
        if (!wakeLockGranted) return
        val held = lock ?: createWifiLock(lockMode)?.also {
            lock = it
            it.setReferenceCounted(false)
        } ?: return
        if (!held.isHeld) held.acquire()
    }

    override fun release() {
        lock?.takeIf { it.isHeld }?.release()
    }
}

/**
 * `WIFI_MODE_FULL_HIGH_PERF` (3): verified against Media3 1.11.1 bytecode; exists since API 12,
 * so safe at minSdk 28, and the platform maps it to low latency on API 34+.
 */
@Suppress("DEPRECATION")
internal const val WIFI_LOCK_MODE = WifiManager.WIFI_MODE_FULL_HIGH_PERF

private const val WIFI_LOCK_TAG = "PlasmaEngine:WifiLock"

/** Resolves the system lock for the service: null-safe when Wi-Fi is unavailable on the device. */
internal fun systemEmbeddedWifiLock(context: Context): SystemEmbeddedWifiLock = SystemEmbeddedWifiLock(
    context.getSystemService(Context.WIFI_SERVICE) as? WifiManager,
    context.checkSelfPermission(Manifest.permission.WAKE_LOCK) == PackageManager.PERMISSION_GRANTED,
)
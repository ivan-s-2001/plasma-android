package app.plasmatv.engine.embedded

import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The system lock resolves a null `WifiManager` (devices without Wi-Fi) and skips acquisition
 * without the WAKE_LOCK permission; neither path may crash playback. The mode passed to
 * `createWifiLock` is asserted against the verified Media3 1.11.1 constant; the create/acquire/
 * release calls on a real `WifiManager` are covered by the emulator probe, not by JVM.
 */
@Suppress("DEPRECATION")
class EmbeddedWifiLockTest {
    @Test fun acquireAndReleaseWithoutWifiManagerDoNotCrash() {
        val lock = SystemEmbeddedWifiLock(wifiManager = null, wakeLockGranted = true)
        lock.acquire()
        lock.release()
        lock.acquire()
        lock.release()
    }

    @Test fun acquireWithoutWakeLockPermissionDoesNotCrash() {
        val lock = SystemEmbeddedWifiLock(wifiManager = null, wakeLockGranted = false)
        lock.acquire()
        lock.release()
    }

    @Test fun createWifiLockReceivesHighPerfMode() {
        val modes = mutableListOf<Int>()
        val lock = SystemEmbeddedWifiLock(
            wifiManager = null,
            wakeLockGranted = true,
            createWifiLock = { modes += it; null },
        )
        lock.acquire()
        assertEquals(listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF), modes)
    }

    @Test fun createWifiLockIsNotCalledWithoutPermission() {
        val modes = mutableListOf<Int>()
        val lock = SystemEmbeddedWifiLock(
            wifiManager = null,
            wakeLockGranted = false,
            createWifiLock = { modes += it; null },
        )
        lock.acquire()
        assertTrue("WAKE_LOCK permission must be checked before creating the lock", modes.isEmpty())
    }
}
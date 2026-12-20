package app.plasmatv.engine.embedded

import org.junit.Test

/**
 * The system lock resolves a null `WifiManager` (devices without Wi-Fi) and skips acquisition
 * without the WAKE_LOCK permission; neither path may crash playback. The create/acquire/release
 * calls themselves need a real `WifiManager` and are covered by the emulator probe, not by JVM.
 */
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
}
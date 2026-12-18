package app.plasmatv.tv.data.sync

/**
 * Sync diagnostics for logcat, tag `PlasmaSync`: phases, error categories and timings only —
 * never tokens, codes, account data or URLs. android.util.Log is not mocked in JVM unit tests,
 * where these calls fail silently; on a device they land in logcat.
 */
internal object SyncLog {
    fun info(message: String) { runCatching { android.util.Log.i("PlasmaSync", message) } }
    fun warn(message: String) { runCatching { android.util.Log.w("PlasmaSync", message) } }

    /** Milliseconds for step timings; not a wall clock. */
    fun now(): Long = System.currentTimeMillis()
}

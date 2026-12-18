package app.plasmatv.core.sync

/**
 * Step diagnostics of the sync runtime, wired once by the application to logcat (tag `PlasmaSync`).
 * Content contract: route ids, step names, result categories and durations only — emitters must never
 * pass tokens, URLs, queries, account data or packet contents. Inert unless [sink] is set, so JVM
 * provider tests stay silent; a test can point the sink at a collector and must restore it afterwards.
 */
object SyncTrace {
    /** Application-set sink; messages are already sanitized by the emitters. */
    @Volatile var sink: ((String) -> Unit)? = null

    fun event(message: String) { sink?.invoke(message) }

    /** Milliseconds for step timings; not a wall clock. */
    fun now(): Long = System.currentTimeMillis()
}

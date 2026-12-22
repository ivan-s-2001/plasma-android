package app.plasmatv.engine.embedded

/**
 * Device settings of the built-in engine (decision 2026-12-07). The service reads them only when it
 * creates the native engine: a running engine keeps its values until its last session is closed.
 * The torrent profile is not a setting: the engine always runs the fixed Balanced configuration
 * (owner decision 2026-12-20).
 */
data class EmbeddedEngineOptions(
    val port: Int,
    val portMapping: Boolean,
    val memoryCacheMiB: Int = DEFAULT_MEMORY_MIB,
    /** Off, or on without a speed limit. */
    val upload: Boolean = true,
    /** Opt-in quota on a removable device; zero preserves RAM-only playback. */
    val usbCacheGiB: Int = 0,
) {
    init {
        require(memoryCacheMiB in MEMORY_CHOICES_MIB) { "Unsupported memory cache size" }
        require(usbCacheGiB in USB_CHOICES_GIB) { "Unsupported USB cache size" }
    }

    companion object {
        val MEMORY_CHOICES_MIB = listOf(128, 256, 512)
        const val DEFAULT_MEMORY_MIB = 256
        val USB_CHOICES_GIB = listOf(0, 5, 10, 20)
    }
}

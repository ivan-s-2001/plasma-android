package app.plasmatv.engine.embedded

/** libtorrent connection presets of nuvio-engine (35 / 120 / 200 connections). */
enum class EmbeddedTorrentProfile { SOFT, BALANCED, FAST }

/**
 * Device settings of the built-in engine (decision 2026-12-07). The service reads them only when it
 * creates the native engine: a running engine keeps its values until its last session is closed.
 */
data class EmbeddedEngineOptions(
    val port: Int,
    val portMapping: Boolean,
    val memoryCacheMiB: Int = DEFAULT_MEMORY_MIB,
    val profile: EmbeddedTorrentProfile = EmbeddedTorrentProfile.BALANCED,
    /** Off, or on without a speed limit. */
    val upload: Boolean = true,
) {
    init { require(memoryCacheMiB in MEMORY_CHOICES_MIB) { "Unsupported memory cache size" } }

    companion object {
        val MEMORY_CHOICES_MIB = listOf(128, 256, 512)
        const val DEFAULT_MEMORY_MIB = 256
    }
}

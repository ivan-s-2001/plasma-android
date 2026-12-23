package app.plasmatv.tv.data

import app.plasmatv.engine.embedded.EmbeddedEngineOptions

/**
 * «Параметры движка» of the built-in engine, DEVICE: RAM and the network belong to this TV.
 * The torrent profile is not a setting (owner decision 2026-12-20): the engine always runs
 * Balanced; a stored `torrent.profile` from older versions is ignored.
 */
data class EngineSettings(
    val cacheMiB: Int = EmbeddedEngineOptions.DEFAULT_MEMORY_MIB,
    val upload: Boolean = true,
) {
    fun options(port: Int, portMapping: Boolean) = EmbeddedEngineOptions(port, portMapping, cacheMiB, upload)

    companion object {
        /** A missing or unknown stored value falls back to its default. */
        fun read(plain: (SettingDefinition) -> String): EngineSettings {
            val defaults = EngineSettings()
            return EngineSettings(
                cacheMiB = plain(SettingKeys.ENGINE_CACHE).toIntOrNull()?.takeIf { it in EmbeddedEngineOptions.MEMORY_CHOICES_MIB }
                    ?: defaults.cacheMiB,
                upload = plain(SettingKeys.ENGINE_UPLOAD).toBooleanStrictOrNull() ?: defaults.upload,
            )
        }
    }
}

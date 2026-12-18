package app.plasmatv.tv.data

import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentProfile

/** «Параметры движка» of the built-in engine, DEVICE: RAM and the network belong to this TV. */
data class EngineSettings(
    val cacheMiB: Int = EmbeddedEngineOptions.DEFAULT_MEMORY_MIB,
    val profile: EmbeddedTorrentProfile = EmbeddedTorrentProfile.BALANCED,
    val upload: Boolean = true,
) {
    fun options(port: Int, portMapping: Boolean) = EmbeddedEngineOptions(port, portMapping, cacheMiB, profile, upload)

    companion object {
        /** A missing or unknown stored value falls back to its default. */
        fun read(plain: (SettingDefinition) -> String): EngineSettings {
            val defaults = EngineSettings()
            return EngineSettings(
                cacheMiB = plain(SettingKeys.ENGINE_CACHE).toIntOrNull()?.takeIf { it in EmbeddedEngineOptions.MEMORY_CHOICES_MIB }
                    ?: defaults.cacheMiB,
                profile = EmbeddedTorrentProfile.entries.firstOrNull { it.name == plain(SettingKeys.ENGINE_PROFILE) }
                    ?: defaults.profile,
                upload = plain(SettingKeys.ENGINE_UPLOAD).toBooleanStrictOrNull() ?: defaults.upload,
            )
        }
    }
}

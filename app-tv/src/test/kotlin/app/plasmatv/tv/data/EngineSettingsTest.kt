package app.plasmatv.tv.data

import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentProfile
import org.junit.Assert.*
import org.junit.Test

class EngineSettingsTest {
    private fun read(vararg stored: Pair<SettingDefinition, String>) = stored.toMap().let { values ->
        EngineSettings.read { values[it].orEmpty() }
    }

    @Test fun `nothing stored means 256 MiB, Balanced and upload on`() {
        assertEquals(EngineSettings(256, EmbeddedTorrentProfile.BALANCED, true), read())
        assertEquals(EmbeddedEngineOptions(51413, true, 256, EmbeddedTorrentProfile.BALANCED, true), read().options(51413, true))
    }

    @Test fun `every stored value reaches the engine options`() {
        for (size in listOf(128, 256, 512)) for (profile in EmbeddedTorrentProfile.entries) for (upload in listOf(true, false)) {
            val settings = read(SettingKeys.ENGINE_CACHE to "$size", SettingKeys.ENGINE_PROFILE to profile.name,
                SettingKeys.ENGINE_UPLOAD to "$upload")
            assertEquals(EmbeddedEngineOptions(6881, false, size, profile, upload), settings.options(6881, false))
        }
    }

    @Test fun `unknown values fall back to the defaults`() {
        assertEquals(EngineSettings(), read(SettingKeys.ENGINE_CACHE to "64", SettingKeys.ENGINE_PROFILE to "TURBO",
            SettingKeys.ENGINE_UPLOAD to "yes"))
    }

    @Test fun `engine settings stay on this device and are not edited from the phone`() {
        listOf(SettingKeys.ENGINE_CACHE, SettingKeys.ENGINE_PROFILE, SettingKeys.ENGINE_UPLOAD).forEach {
            assertEquals(SettingScope.DEVICE, it.scope)
            assertFalse(it.remoteWritable)
            assertTrue(it in SettingKeys.ALL)
        }
    }
}

package app.plasmatv.tv.data

import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.SyncStore
import app.plasmatv.core.sync.syncJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPickSettingsTest {
    @Test
    fun `defaults follow the settings mockup`() {
        val d = autoPickPreferences(emptyMap())
        assertEquals(AutoPickPreferences(), d)
        assertTrue(d.enabled)
        assertEquals(setOf(VideoResolution.FULL_HD), d.qualities)
        assertEquals(setOf(VoiceKind.DUB, VoiceKind.MVO), d.voices)
        assertEquals("ru", d.voiceLanguage)
        assertEquals(5, d.minSeeders)
        assertTrue(d.allowHdr)
    }

    @Test
    fun `translation language follows the interface language until the user picks one`() {
        fun interfaceIn(code: String) = SettingKeys.LANGUAGE.name to JsonPrimitive(code)
        assertEquals("en", autoPickPreferences(mapOf(interfaceIn("en-US"))).voiceLanguage)
        assertEquals("ru", autoPickPreferences(mapOf(interfaceIn("ru-RU"))).voiceLanguage)
        // Unknown or damaged interface language reads as Russian, like the interface itself.
        assertEquals("ru", autoPickPreferences(mapOf(interfaceIn("fr-FR"))).voiceLanguage)
        assertEquals("ru", autoPickPreferences(mapOf(SettingKeys.LANGUAGE.name to JsonArray(emptyList()))).voiceLanguage)
        // Only the language differs from the defaults: nothing else follows the interface.
        assertEquals(AutoPickPreferences(voiceLanguage = "en"), autoPickPreferences(mapOf(interfaceIn("en-US"))))
    }

    @Test
    fun `a chosen translation language survives any interface language`() {
        fun stored(voice: String, ui: String) = autoPickPreferences(mapOf(
            SettingKeys.AUTOPICK_LANGUAGE.name to sharedValue(SettingKeys.AUTOPICK_LANGUAGE, voice),
            SettingKeys.LANGUAGE.name to JsonPrimitive(ui),
        )).voiceLanguage
        assertEquals("ru", stored("ru", "en-US"))
        assertEquals("uk", stored("uk", "en-US"))
        assertEquals("en", stored("en", "ru-RU"))
        // Cleared choice: back to the interface language.
        assertEquals("en", autoPickPreferences(mapOf(SettingKeys.AUTOPICK_LANGUAGE.name to JsonPrimitive(""),
            SettingKeys.LANGUAGE.name to JsonPrimitive("en-US"))).voiceLanguage)
    }

    @Test
    fun `every preference is SHARED, typed, never secret, and registered in the sync schema`() {
        SettingKeys.AUTOPICK.forEach { def ->
            assertEquals(def.name, SettingScope.SHARED, def.scope)
            assertFalse(def.name, def.secret)
            assertFalse(def.name, def.address)
            assertTrue(def.name, def.name in SharedSchema.profileSettings)
            assertTrue(def.name, def in SettingKeys.ALL)
        }
    }

    @Test
    fun `shared set holds no secrets or logins`() {
        val shared = SettingKeys.ALL.filter { it.scope == SettingScope.SHARED }
        assertTrue(shared.none { it.secret })
        val forbidden = setOf(SettingKeys.TMDB_KEY, SettingKeys.TORRSERVER_USER, SettingKeys.TORRSERVER_PASSWORD,
            SettingKeys.JACRED.apiKey, SettingKeys.JACKETT.apiKey)
        assertTrue(shared.none { it in forbidden })
        assertTrue(SharedSchema.settings.none { "apiKey" in it || "password" in it || "user" in it || "credential" in it })
    }

    @Test
    fun `values round-trip through their shared JSON form`() {
        val stored = mapOf(
            SettingKeys.AUTOPICK_ENABLED to "false",
            SettingKeys.AUTOPICK_QUALITY to encodeList(emptyList()),
            SettingKeys.AUTOPICK_VOICES to encodeList(listOf("ORIGINAL", "DUB")),
            SettingKeys.AUTOPICK_LANGUAGE to "en",
            SettingKeys.AUTOPICK_MIN_SEEDERS to "12",
            SettingKeys.AUTOPICK_HDR to "false",
        ).mapKeys { it.key.name }.mapValues { (name, value) -> sharedValue(SettingKeys.AUTOPICK.first { it.name == name }, value) }
        assertEquals(JsonPrimitive(12), stored["autopick.minSeeders"])
        assertTrue(stored["autopick.voices"] is JsonArray)
        val p = autoPickPreferences(stored)
        assertEquals(AutoPickPreferences(false, emptySet(), setOf(VoiceKind.ORIGINAL, VoiceKind.DUB), "en", 12, false), p)
    }

    @Test
    fun `legacy strings and current arrays preserve selection with safe unknown handling`() {
        val key = SettingKeys.AUTOPICK_QUALITY.name
        assertEquals(setOf(VideoResolution.UHD_4K), autoPickPreferences(mapOf(key to JsonPrimitive("UHD_4K"))).qualities)
        assertTrue(autoPickPreferences(mapOf(key to JsonPrimitive("ANY"))).qualities.isEmpty())
        assertTrue(autoPickPreferences(mapOf(key to JsonArray(emptyList()))).qualities.isEmpty())
        assertEquals(setOf(VideoResolution.UHD_4K, VideoResolution.SD),
            autoPickPreferences(mapOf(key to JsonArray(listOf("SD", "FUTURE", "UHD_4K").map(::JsonPrimitive)))).qualities)
        assertEquals(setOf(VideoResolution.FULL_HD),
            autoPickPreferences(mapOf(key to JsonArray(listOf(JsonPrimitive("FUTURE"))))).qualities)
        assertEquals(setOf(VideoResolution.FULL_HD),
            autoPickPreferences(mapOf(key to JsonArray(listOf(JsonArray(emptyList()))))).qualities)
    }

    @Test
    fun `TV toggle preserves the SD choice hidden on the onboarding step and writes ordered names`() {
        val withSD = setOf(VideoResolution.SD)
        val changed = toggleQuality(withSD, VideoResolution.UHD_4K)
        assertEquals(listOf("UHD_4K", "SD"), qualityNames(changed))
        assertEquals(withSD, toggleQuality(changed, VideoResolution.UHD_4K))
        assertTrue(toggleQuality(withSD, VideoResolution.SD).isEmpty())
        assertTrue(toggleQuality(changed, null).isEmpty())
    }

    @Test
    fun `two devices exchange multiple resolutions and any through the profile sync register`() = runBlocking {
        class Device(id: String) : SyncStore {
            private var state = SyncState("quality-group", id, "generation")
            override suspend fun <T> transaction(block: (SyncState) -> T): T {
                val copy = syncJson.decodeFromString(SyncState.serializer(), syncJson.encodeToString(SyncState.serializer(), state))
                return block(copy).also { state = copy }
            }
        }

        val a = SyncCore(Device("tv-a"), clock = { 100L })
        val b = SyncCore(Device("tv-b"), clock = { 200L })
        val def = SettingKeys.AUTOPICK_QUALITY
        val address = Address("p/00000000-0000-4000-8000-000000000001/settings", def.name)
        val chosen = setOf(VideoResolution.UHD_4K, VideoResolution.SD)
        a.change(address, sharedValue(def, encodeList(qualityNames(chosen))))
        b.receive(a.packet("test"))
        val stored = b.snapshot().records.single { it.address == address }.value
        assertEquals(chosen, autoPickPreferences(mapOf(def.name to stored)).qualities)
        b.change(address, sharedValue(def, encodeList(emptyList())))
        a.receive(b.packet("test"))
        val cleared = a.snapshot().records.single { it.address == address }.value
        assertTrue(autoPickPreferences(mapOf(def.name to cleared)).qualities.isEmpty())
    }

    @Test
    fun `empty voice list means any voice, removal returns to default`() {
        assertEquals(emptySet<VoiceKind>(), autoPickPreferences(mapOf("autopick.voices" to sharedValue(SettingKeys.AUTOPICK_VOICES, encodeList(emptyList())))).voices)
        assertNull(sharedValue(SettingKeys.AUTOPICK_VOICES, ""))
    }

    @Test
    fun `damaged or unknown values fall back to defaults`() {
        val p = autoPickPreferences(mapOf(
            "autopick.quality" to JsonPrimitive("8K"),
            "autopick.minSeeders" to JsonPrimitive("many"),
            "autopick.voices" to JsonPrimitive("DUB"),
            "autopick.enabled" to JsonArray(emptyList()),
        ))
        assertEquals(AutoPickPreferences(), p)
        assertEquals(setOf(VoiceKind.DUB), autoPickPreferences(mapOf("autopick.voices" to JsonArray(listOf(JsonPrimitive("DUB"), JsonPrimitive("FUTURE"))))).voices)
    }
}

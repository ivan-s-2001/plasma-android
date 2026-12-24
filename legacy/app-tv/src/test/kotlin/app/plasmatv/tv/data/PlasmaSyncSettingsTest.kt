package app.plasmatv.tv.data

import app.plasmatv.core.sync.*
import app.plasmatv.tv.remote.settings.SettingsValidation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PlasmaSyncSettingsTest {
    @Test fun normalizationAndPrivateHttp() {
        assertEquals("https://example.org/", cleanPlasmaSyncAddress(" HTTPS://EXAMPLE.ORG:443 "))
        assertEquals("http://10.0.2.2:18081/", cleanPlasmaSyncAddress("http://10.0.2.2:18081"))
        listOf("127.0.0.1", "192.168.1.2", "172.16.0.1", "169.254.1.1", "[fd00::1]", "[::1]").forEach {
            assertNotNull(it, cleanPlasmaSyncAddress("http://$it"))
        }
        listOf("http://8.8.8.8", "http://172.32.0.1", "https://user:pass@example.org", "https://example.org/?key=x", "https://example.org/#x").forEach {
            assertNull(it, cleanPlasmaSyncAddress(it))
        }
        assertEquals("https://example.org/", SettingsValidation.validate(mapOf("sync.plasma.url" to JsonPrimitive("https://EXAMPLE.org"))).values.single())
    }

    @Test fun sharedSchemaContainsAddressAndDisplayNameWithoutCredentials() {
        assertTrue("sync.plasma.url" in SharedSchema.settings)
        assertTrue("sync.plasma.name" in SharedSchema.settings)
        assertFalse("sync.plasma.token" in SharedSchema.settings)
        assertFalse("sync.plasma.password" in SharedSchema.settings)
        assertEquals(JsonPrimitive("https://example.org/"), sharedValue(SettingKeys.PLASMA_URL, "https://example.org/"))
        assertEquals(SettingScope.SHARED, SettingKeys.PLASMA_URL.scope)
        assertEquals(SettingScope.SHARED, SettingKeys.PLASMA_NAME.scope)
        assertEquals(SettingScope.DEVICE, SettingKeys.PLASMA_TOKEN.scope)
    }

    @Test fun serverNameIsShownOnlyForTheAssociatedAddress() {
        val url = "http://192.168.1.2/"
        val name = JsonObject(mapOf("url" to JsonPrimitive(url), "name" to JsonPrimitive("Семейный сервер")))
        assertEquals("Семейный сервер", plasmaSyncName(name, url))
        assertNull(plasmaSyncName(name, "http://192.168.1.3/"))
        assertNull(plasmaSyncName(name, ""))
        assertNull(plasmaSyncName(null, url))
        assertNull(plasmaSyncName(JsonPrimitive("unexpected"), url))
        assertNull(cleanPlasmaSyncName("Family\nServer"))
    }

    @Test fun `a TV shows its own address, the shared one only before the first sign-in`() {
        val shared = PlasmaServerAddress("http://192.168.1.2/", "Дом")
        val none = PlasmaServerAddress("", null)
        val used = PlasmaServerAddress("https://sync.example.org/", null)
        assertEquals(shared, plasmaServerOfThisTv(null, none, shared))
        assertEquals(used, plasmaServerOfThisTv(null, used, shared))
        assertEquals(PlasmaServerAddress("http://10.0.0.5/", null), plasmaServerOfThisTv("http://10.0.0.5/", used, shared))
        val named = used.copy(name = "NAS")
        assertEquals(named, plasmaServerOfThisTv(named.url, named, shared))
    }
}

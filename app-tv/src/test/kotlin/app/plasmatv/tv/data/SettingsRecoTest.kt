package app.plasmatv.tv.data

import app.plasmatv.core.sync.SharedSchema
import org.junit.Assert.*
import org.junit.Test

class SettingsRecoTest {
    @Test fun `both recommendation settings are shared, plain and registered in the sync schema`() {
        SettingKeys.RECO.forEach { def ->
            assertEquals(def.name, SettingScope.SHARED, def.scope)
            assertFalse(def.secret)
            assertTrue(def.name in SharedSchema.settings)
            assertTrue(def in SettingKeys.ALL)
        }
        assertEquals("reco.useHistory", SettingKeys.RECO_USE_HISTORY.name)
        assertEquals("reco.resetAt", SettingKeys.RECO_RESET_AT.name)
    }

    @Test fun `reset time is stored as text so a millisecond stamp does not overflow`() {
        val json = sharedValue(SettingKeys.RECO_RESET_AT, "1800000000000")
        assertEquals("\"1800000000000\"", json.toString())
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), sharedValue(SettingKeys.RECO_USE_HISTORY, "false"))
    }
}

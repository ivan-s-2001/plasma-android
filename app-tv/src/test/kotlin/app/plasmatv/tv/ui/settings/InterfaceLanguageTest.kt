package app.plasmatv.tv.ui.settings

import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.tv.R
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SettingScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InterfaceLanguageTest {
    /** Решение 2026-11-25 (docs/30-profiles.md): язык принадлежит профилю, отдельной настройки ТВ нет. */
    @Test fun `the language the row changes belongs to the profile, not to the device`() {
        assertTrue(SettingKeys.LANGUAGE.name in SharedSchema.profileSettings)
        assertEquals(SettingScope.SHARED, SettingKeys.LANGUAGE.scope)
    }

    @Test fun `the sheet offers Russian and English, each in its own words`() {
        assertEquals(listOf("ru-RU", "en-US"), INTERFACE_LANGUAGES.map { it.code })
        assertEquals(listOf(R.string.profile_onb_lang_ru, R.string.profile_onb_lang_en), INTERFACE_LANGUAGES.map { it.name })
    }

    @Test fun `an unknown code shows Russian, as the interface itself does`() {
        assertEquals(R.string.profile_onb_lang_ru, interfaceLanguageName("ru-RU"))
        assertEquals(R.string.profile_onb_lang_en, interfaceLanguageName("en-US"))
        assertEquals(R.string.profile_onb_lang_ru, interfaceLanguageName("de-DE"))
    }

    @Test fun `choosing a language writes that code to the language key and nothing else`() {
        assertEquals(mapOf(SettingKeys.LANGUAGE to "en-US"), languageChange("en-US"))
        INTERFACE_LANGUAGES.forEach { assertEquals(mapOf(SettingKeys.LANGUAGE to it.code), languageChange(it.code)) }
    }

    @Test fun `the sheet's choice reaches save with the language key and the chosen code`() {
        val saved = mutableListOf<Map<app.plasmatv.tv.data.SettingDefinition, String>>()
        chooseLanguage({ saved += it }, "en-US")
        assertEquals(listOf(mapOf(SettingKeys.LANGUAGE to "en-US")), saved)
    }
}

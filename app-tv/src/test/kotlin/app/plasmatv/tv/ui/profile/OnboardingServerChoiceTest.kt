package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.data.SettingKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-ENGINE-3 (п. 1). При выбранном встроенном движке нажатие на найденный сервер и ввод адреса должны
 * писать ENGINE_MODE=external одним сохранением с адресом (карточка «Внешний TorrServer» отмечается, проба
 * идёт). При встроенном движке ни одна строка сервера не помечена выбранной. Отмена диалога и пароль режим
 * не меняют.
 */
class OnboardingServerChoiceTest {

    @Test fun `выбор сервера пишет адрес и внешний режим одним сохранением`() {
        val values = onboardingServerChoice("http://host:8090")
        assertEquals("http://host:8090", values[SettingKeys.TORRSERVER_URL])
        assertEquals("external", values[SettingKeys.ENGINE_MODE])
    }

    @Test fun `выбор сервера это ровно два ключа, адрес и режим`() {
        val values = onboardingServerChoice("http://host:8090")
        assertEquals(2, values.size)
        assertEquals(setOf(SettingKeys.TORRSERVER_URL, SettingKeys.ENGINE_MODE), values.keys)
    }

    @Test fun `при встроенном движке совпадающая строка сервера не выбрана`() {
        assertFalse(serverRowSelected(external = false, savedUrl = "http://host:8090", rowUrl = "http://host:8090"))
    }

    @Test fun `при внешнем движке совпадающая строка сервера выбрана`() {
        assertTrue(serverRowSelected(external = true, savedUrl = "http://host:8090", rowUrl = "http://host:8090"))
    }

    @Test fun `при внешнем движке несовпадающая строка сервера не выбрана`() {
        assertFalse(serverRowSelected(external = true, savedUrl = "http://other:8090", rowUrl = "http://host:8090"))
    }

    @Test fun `ручная подсказка без адреса не выбрана даже при внешнем движке`() {
        assertFalse(serverRowSelected(external = true, savedUrl = "http://host:8090", rowUrl = ""))
    }

    @Test fun `пароль не меняет режим движка`() {
        val values = onboardingPasswordChoice("tvuser", "tvpass")
        assertEquals("tvuser", values[SettingKeys.TORRSERVER_USER])
        assertEquals("tvpass", values[SettingKeys.TORRSERVER_PASSWORD])
        assertFalse(SettingKeys.ENGINE_MODE in values)
    }
}

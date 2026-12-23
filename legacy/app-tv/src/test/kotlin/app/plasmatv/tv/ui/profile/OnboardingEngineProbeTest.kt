package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ONB-ENGINE-2 (решение 2026-12-10, п. 2): проба панели шага 4 «Торрент-движок» относится только к
 * внешнему TorrServer. При встроенном движке ([AppSettings.engineMode] = embedded, режим по умолчанию)
 * проба отменяется — цели пробы нет; при внешнем движке с пустым адресом цели нет; при внешнем с
 * адресом цель строится по тем же правилам учётных данных, что [app.plasmatv.tv.di.AppContainer.torrServerTarget]
 * (в том числе повторный ввод пароля снимает имя). Возврат на встроенный отменяет пробу.
 */
class OnboardingEngineProbeTest {
    private fun settings(
        url: String = "",
        user: String = "",
        password: String = "",
        engineMode: String = "embedded",
        needsReentry: Boolean = false,
    ) = AppSettings(
        tmdbKey = "",
        catalogAdapter = "",
        searchEndpoints = emptyMap(),
        lastSearchAdapter = "",
        torrServerUrl = url,
        torrServerUser = user,
        torrServerPassword = password,
        engineMode = engineMode,
        torrServerPasswordNeedsReentry = needsReentry,
    )

    @Test fun `встроенный движок отменяет пробу даже с адресом`() {
        assertNull(onboardingProbeTarget(settings(url = "http://host:8090", engineMode = "embedded")))
    }

    @Test fun `нет настроек — проба отменена`() {
        assertNull(onboardingProbeTarget(null))
    }

    @Test fun `внешний движок с пустым адресом — проба отменена`() {
        assertNull(onboardingProbeTarget(settings(engineMode = "external")))
    }

    @Test fun `внешний движок с адресом — цель пробы`() {
        val target = onboardingProbeTarget(settings(url = "http://host:8090", engineMode = "external"))
        assertNotNull(target)
        assertEquals("http://host:8090", target!!.url)
    }

    @Test fun `учётные данные внешнего следуют правилам torrServerTarget`() {
        val target = onboardingProbeTarget(
            settings(url = "http://host:8090", user = "tvuser", password = "tvpass", engineMode = "external"),
        )
        assertNotNull(target)
        assertEquals("tvuser", target!!.user)
        assertEquals("tvpass", target.password)
    }

    @Test fun `повторный ввод пароля снимает имя`() {
        val target = onboardingProbeTarget(
            settings(url = "http://host:8090", user = "tvuser", password = "tvpass", engineMode = "external", needsReentry = true),
        )
        assertNotNull(target)
        assertNull(target!!.user)
        assertEquals("tvpass", target.password)
    }

    @Test fun `пустые учётные данные внешнего — null`() {
        val target = onboardingProbeTarget(settings(url = "http://host:8090", engineMode = "external"))
        assertNotNull(target)
        assertNull(target!!.user)
        assertNull(target.password)
    }
}
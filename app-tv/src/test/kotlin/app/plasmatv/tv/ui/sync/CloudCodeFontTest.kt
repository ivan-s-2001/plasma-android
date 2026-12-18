package app.plasmatv.tv.ui.sync

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P4, пункт 5 (18-design-system.md 8.6, mockup settings-sync-signin.html): код входа набран
 * моноширинно и без лигатур («x» не превращается в «×», «l» не похожа на «I»); кольцо у строки
 * «Ждём подтверждения», как в макете.
 */
class CloudCodeFontTest {
    private fun source(path: String): String {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return File(dir, path).readText()
    }

    @Test fun `the device code is monospace without ligatures`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt")
        assertTrue("код моноширинный", src.contains("FontFamily.Monospace"))
        assertTrue("лигатуры выключены", src.contains("\\\"liga\\\" 0"))
    }

    @Test fun `the waiting row carries the ring of the mockup`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt")
        // SPINNER-COMPONENT: кольцо — общий WaitingSpinner из :ui:design, статичный (27-ui-performance).
        assertTrue("кольцо у «Ждём подтверждения» (общий спиннер)", src.contains("WaitingSpinner(spinning = false)"))
        // A48: строка ожидания говорит ресурсом profile_onb_signin_expires; кольцо стоит рядом с ней.
        assertTrue("кольцо в строке ожидания", src.indexOf("WaitingSpinner(spinning = false)") > src.indexOf("profile_onb_signin_expires"))
    }
}
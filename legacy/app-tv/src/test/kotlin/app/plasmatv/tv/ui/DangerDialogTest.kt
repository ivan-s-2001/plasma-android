package app.plasmatv.tv.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P4, пункт 1 (18-design-system.md 8.15, dialog-clear-history.html / dialog-reset-reco.html):
 * один компонент опасного диалога — карточка `radiusLg`, danger-иконка рядом с заголовком,
 * красное разрушающее действие, «Отмена» в фокусе, Back отменяет, единственное затемнение `bg` 70 %.
 * Компонент живёт в `:ui:design`; история и настройки используют его, копий по экранам нет.
 */
class DangerDialogTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): File = File(repoRoot(), path)

    /** Текст функции по паритету скобок; null — функции нет. */
    private fun functionText(src: String, signature: String): String? {
        val start = src.indexOf(signature)
        if (start < 0) return null
        var depth = 0
        var began = false
        for (i in start until src.length) {
            when (src[i]) {
                '{' -> { depth++; began = true }
                '}' -> { depth--; if (began && depth == 0) return src.substring(start, i + 1) }
            }
        }
        return null
    }

    @Test fun `design holds the one danger dialog`() {
        val src = source("ui/design/src/main/kotlin/app/plasmatv/design/States.kt").readText()
        val dialog = functionText(src, "fun DangerDialog(")
        assertTrue(":ui:design имеет DangerDialog", dialog != null)
        val body = dialog!!
        assertTrue("карточка radiusLg", body.contains("PlasmaShape.Lg"))
        assertTrue("ширина из токена", body.contains("PlasmaSize.Dialog"))
        assertTrue("danger-иконка и красное действие", body.contains("PlasmaColors.Danger"))
        assertTrue("единственное затемнение bg 70 %", body.contains("PlasmaScrim.DialogDim"))
        assertTrue("«Отмена» получает фокус", body.contains("RequestFocusOnShow"))
        assertTrue("Back отменяет без destructive callback", body.contains("onDismissRequest = onCancel"))
        assertTrue("подтверждение остаётся отдельным действием", body.contains("onClick = onConfirm"))
        assertTrue("без анимации окна", body.contains("setWindowAnimations(0)"))
    }

    @Test fun `history clear and reco reset use the one component`() {
        val history = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/history/HistoryScreen.kt").readText()
        assertTrue("История использует DangerDialog", history.contains("DangerDialog("))
        assertFalse("диалог очистки не остаётся StateBlock поверх затемнения",
            history.contains("StateBlock(\"Очистить историю?\""))
        val iface = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/InterfaceSection.kt").readText()
        assertTrue("Настройки используют DangerDialog", iface.contains("DangerDialog("))
        assertFalse("копия DialogCard убрана", iface.contains("DialogCard(text(R.string.settings_reco_reset_title)"))
    }

    @Test fun `no second danger-dialog implementation in app-tv`() {
        val disconnect = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncDisconnectDialog.kt").readText()
        assertFalse("в app-tv нет своей реализации DangerDialog", disconnect.contains("fun DangerDialog("))
        val params = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt").readText()
        assertFalse("диалог сброса TorrServer делегирует компоненту", params.contains("setDimAmount"))
    }

    @Test fun `history dialog strings exist in both languages`() {
        val cyrillic = Regex("[А-Яа-яЁё]")
        fun read(folder: String): Map<String, String> {
            val dir = File(repoRoot(), "app-tv/src/main/res/$folder")
            val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            val out = mutableMapOf<String, String>()
            for (file in dir.listFiles { f -> f.name == "strings.xml" }.orEmpty()) {
                val root = parser.parse(file).documentElement
                for (i in 0 until root.childNodes.length) {
                    val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
                    out[node.getAttribute("name")] = node.textContent
                }
            }
            return out
        }
        val ru = read("values"); val en = read("values-en")
        val keys = listOf("history_clear_title", "history_clear_body", "history_clear_confirm", "history_clear_cancel")
        for (key in keys) {
            assertTrue("нет строки $key в русском", ru.containsKey(key))
            assertTrue("нет строки $key в английском", en.containsKey(key))
            assertTrue("$key по-русски с кириллицей", cyrillic.containsMatchIn(ru.getValue(key)))
            assertFalse("$key по-английски без кириллицы", cyrillic.containsMatchIn(en.getValue(key)))
        }
    }
}

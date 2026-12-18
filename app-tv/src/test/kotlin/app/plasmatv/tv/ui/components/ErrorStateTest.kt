package app.plasmatv.tv.ui.components

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.engine.embedded.EmbeddedEngineException
import app.plasmatv.tv.ui.toUserMessage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P4, пункт 2 (18-design-system.md 8.14, state-torrserver-error.html / state-releases-error.html):
 * состояние ошибки сохраняет меню (rail остаётся), иконка следует причине (сервер — TorrServer и
 * встроенный движок, лупа — поиск, киноплашка — каталог), кнопки в порядке макета
 * «Повторить · Найти в сети · Настройки», пустой адрес — «не указан», а не «недоступен».
 */
class ErrorStateTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): File = File(repoRoot(), path)

    @Test fun `the icon of the error state follows the cause`() {
        assertEquals(PlasmaIcon.Server, TorrentEngineException(TorrentEngineError.Unreachable).toUserMessage().icon)
        assertEquals(PlasmaIcon.Server, EmbeddedEngineException(TorrentEngineError.Timeout).toUserMessage().icon)
        assertEquals(PlasmaIcon.Find, TorrentSearchException(TorrentSearchError.Unreachable).toUserMessage().icon)
        assertEquals(PlasmaIcon.Catalog, CatalogException(CatalogError.Unreachable).toUserMessage().icon)
    }

    @Test fun `ErrorView offers the network search and takes the icon from the message`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/components/States.kt").readText()
        assertTrue("«Найти в сети» — действие состояния ошибки", src.contains("onDiscover"))
        assertTrue("иконка берётся из сообщения", src.contains("shown.icon"))
    }

    @Test fun `the sources error keeps the rail, the mockup buttons and the content centre`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt").readText()
        val rail = src.lineSequence().first { it.contains("val showRail") }
        assertTrue("меню остаётся на ошибке", rail.contains("TorrentSelectionState.Failed"))
        assertTrue("поиск в сети доступен только для внешнего TorrServer", src.contains("settings?.engineMode == \"external\""))
        assertTrue("ошибка автоподбора предлагает следующую раздачу", src.contains("offer?.onNext"))
        assertTrue("ошибка автоподбора позволяет открыть список раздач", src.contains("offer?.onAll"))
        assertTrue("кнопки ошибки раздачи локализованы", src.contains("rel_next_source"))
        assertTrue("ошибка центрируется в области контента", src.contains("PlasmaSpace.ContentStart"))
    }

    @Test fun `discovery sheet strings exist in both languages`() {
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
        for (key in listOf("settings_discovered_title", "settings_discovered_empty")) {
            assertTrue("нет строки $key в русском", ru.containsKey(key))
            assertTrue("нет строки $key в английском", en.containsKey(key))
            assertTrue("$key по-русски с кириллицей", cyrillic.containsMatchIn(ru.getValue(key)))
            assertFalse("$key по-английски без кириллицы", cyrillic.containsMatchIn(en.getValue(key)))
        }
    }
}

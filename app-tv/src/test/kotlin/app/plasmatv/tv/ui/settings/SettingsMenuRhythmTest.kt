package app.plasmatv.tv.ui.settings

import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.tv.R
import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P2 3: every row of the section list is one line, so the rhythm is 44 dp + the hairline gap whatever the status
 * («Торрент-движок» + «Не настроен» used to take two lines and crowd the row). The real width of the words is measured
 * with the app's own Inter files (semibold 15 sp title, medium 12 sp status) against the row of the real 280 dp menu.
 */
class SettingsMenuRhythmTest {
    private val context = FontRenderContext(null, true, true)

    private fun font(name: String, size: Float): Font {
        val file = listOf("../ui/design/src/main/res/font/$name.ttf", "ui/design/src/main/res/font/$name.ttf").map(::File).first { it.isFile }
        return Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(size)
    }

    private fun width(text: String, font: Font) = font.getStringBounds(text, context).width

    private fun strings(folder: String): Map<String, String> {
        val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return dir.listFiles { f -> f.extension == "xml" }.orEmpty().flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    private fun nameOf(id: Int): String = R.string::class.java.fields.first { it.getInt(null) == id }.name

    /** What the status of the row can say (`menuStatus`); the profile count and the version are short numbers. */
    private val statuses: Map<Section, List<Int>> = mapOf(
        Section.CATALOG to listOf(R.string.settings_status_key_own, R.string.settings_status_key_app, R.string.settings_status_key_missing),
        Section.SEARCH to listOf(R.string.settings_status_search_auto),
        Section.TMDB_PROXY to listOf(R.string.settings_status_tmdb_proxy_custom),
        Section.TORRSERVER to listOf(R.string.torrent_engine_embedded, R.string.settings_status_not_configured,
            R.string.settings_status_checking, R.string.settings_status_connected, R.string.settings_status_no_link),
        Section.SYNC to listOf(R.string.settings_status_sync_sign_in, R.string.settings_status_sync_on),
    )

    private fun fits(folder: String): List<String> {
        val words = strings("values").plus(strings(folder))
        val title = font("inter_semibold", 15f); val status = font("inter_medium", 12f)
        // Row 280 dp, 16 dp padding both sides, icon 20 dp and 12 dp after it; 8 dp, the dot, 8 dp before a status.
        val row = PlasmaSize.SettingsMenu.value - 2 * PlasmaSpace.x4.value - PlasmaSize.Icon.value - PlasmaSpace.x3.value
        val beforeStatus = PlasmaSpace.x2.value + PlasmaSize.StatusDot.value + PlasmaSpace.x2.value
        val misses = mutableListOf<String>()
        for (section in Section.entries) {
            val name = words.getValue(nameOf(section.title))
            val states = statuses[section].orEmpty().map { words.getValue(nameOf(it)) }.ifEmpty { listOf(null) }
            for (state in states) {
                val need = width(name, title) + (state?.let { beforeStatus + width(it, status) } ?: 0.0)
                if (need > row) misses += "«$name» + «${state ?: "—"}»: ${"%.0f".format(need)} dp на ${"%.0f".format(row)} dp"
            }
        }
        return misses
    }

    @Test fun `every pair of title and status fits one line in Russian`() = assertEquals(emptyList<String>(), fits("values"))

    @Test fun `every pair of title and status fits one line in English`() = assertEquals(emptyList<String>(), fits("values-en"))

    @Test fun `the title of a row cannot take a second line`() {
        val source = listOf("src/main/kotlin", "app-tv/src/main/kotlin").map(::File).first { it.isDirectory }
        val design = listOf("../ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt", "ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt")
            .map(::File).first { it.isFile }.readText()
        val item = design.substringAfter("fun SettingsNavItem(").substringBefore("\n}\n")
        assertTrue("SettingsNavItem: the title must be maxLines = 1", Regex("""Text\(title,[^\n]*maxLines = 1""").containsMatchIn(item))
        assertTrue(source.isDirectory)
    }
}

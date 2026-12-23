package app.plasmatv.tv.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A58-POLISH leftover → A59-P2: the catalog filters, the search and the releases screen speak the language of the profile.
 * There is no Compose test on the JVM here, so (1) the sources of these screens hold no Russian text of their own — it lives in
 * resources, and (2) the English resources have no Cyrillic and every Russian string has its English one. What the screens
 * show from elsewhere stays as it comes: error texts of `UserMessage`, voice kinds of `core:model`, titles from trackers and TMDB.
 */
class ProfileLanguageScreensTest {
    private val screens = listOf(
        "catalog/BrowseScreens.kt", "catalog/BrowseViewModels.kt", "catalog/SearchScreen.kt", "catalog/SubgenreTabs.kt",
        "catalog/VoiceSession.kt",
        "sources/SourcesScreen.kt", "sources/ReleaseFilters.kt", "sources/ReleaseFilterPanel.kt", "sources/SearchSourceSheet.kt",
    )
    private val cyrillic = Regex("[А-Яа-яЁё]")

    private fun source(path: String): File =
        listOf("src/main/kotlin/app/plasmatv/tv/ui/$path", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/$path").map(::File).first { it.isFile }

    @Test fun `screen sources hold no Russian text of their own`() {
        val offenders = screens.flatMap { path ->
            source(path).readLines().withIndex().filter { (_, line) ->
                val code = line.trimStart()
                !code.startsWith("//") && !code.startsWith("*") && !code.startsWith("/*") && cyrillic.containsMatchIn(line.substringBefore(" // "))
            }.map { (index, _) -> "$path:${index + 1}" }
        }
        assertEquals("Russian literals: $offenders", emptyList<String>(), offenders)
    }

    private fun read(folder: String): Map<String, String> {
        val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val out = mutableMapOf<String, String>()
        for (file in dir.listFiles { f -> f.name == "strings_browse.xml" }.orEmpty()) {
            val root = parser.parse(file).documentElement
            for (i in 0 until root.childNodes.length) {
                val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
                out[node.getAttribute("name")] = node.textContent
            }
        }
        return out
    }

    @Test fun `every Russian string has an English one without Cyrillic`() {
        val ru = read("values"); val en = read("values-en")
        assertTrue("no strings read", ru.size > 100)
        assertEquals("keys differ", ru.keys, en.keys)
        for ((key, text) in en) assertFalse("$key in English has Cyrillic: $text", cyrillic.containsMatchIn(text))
        for ((key, text) in ru) assertTrue("$key in Russian has no Cyrillic: $text", cyrillic.containsMatchIn(text))
    }
}

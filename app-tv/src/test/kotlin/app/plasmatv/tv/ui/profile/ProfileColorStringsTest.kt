package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.ProfileColor
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

/**
 * N7 (приёмка A34, docs/checks/a34-onboarding): круги цвета на шаге 3 описываются для экранного
 * диктора именем на языке интерфейса, а не англ. ключом палитры. На каждое значение [ProfileColor]
 * должна быть своя строка в обоих языковых файлах; строки читаются как в
 * [app.plasmatv.tv.remote.settings.TvStrings].
 */
class ProfileColorStringsTest {
    private fun read(folder: String): Map<String, String> {
        val files = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
            .listFiles { file -> file.extension == "xml" }.orEmpty()
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return files.flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    private val russian = read("values")
    private val englishOnly = read("values-en")
    private val cyrillic = Regex("[А-Яа-яЁё]")

    private fun colorKey(color: ProfileColor) = "profile_color_${color.name}"

    @Test fun `each color has a screen reader name in both languages`() {
        for (color in ProfileColor.entries) {
            val key = colorKey(color)
            val ru = russian[key]
            val en = englishOnly[key]
            assertNotNull("нет строки $key в values/", ru)
            assertNotNull("нет перевода $key в values-en/", en)
            assertTrue("$key по-русски должен содержать кириллицу", cyrillic.containsMatchIn(ru!!))
            assertTrue("$key по-английски не должен содержать кириллицу", !cyrillic.containsMatchIn(en!!))
            assertTrue("$key не должен быть пустым", ru.isNotBlank() && en.isNotBlank())
        }
    }

    @Test fun `color strings cover the palette exactly`() {
        val expected = ProfileColor.entries.map(::colorKey).toSet()
        assertEquals(expected, russian.keys.filter { it.startsWith("profile_color_") }.toSet())
        assertEquals(expected, englishOnly.keys.filter { it.startsWith("profile_color_") }.toSet())
    }
}

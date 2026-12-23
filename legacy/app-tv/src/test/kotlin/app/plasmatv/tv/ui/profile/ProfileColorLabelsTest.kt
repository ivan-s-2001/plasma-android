package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.tv.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX-2 (п.5, REV-ONB-2 F5; N7): восемь кругов цвета на шаге 3 описываются для экранного диктора
 * именем на языке интерфейса ([colorName]), а не англ. ключом палитры. [ProfileColorSemanticsTest]
 * читал только привязку в исходнике, [ProfileColorStringsTest] — только ресурсы XML; ни один не
 * вычислял фактическую подпись. Здесь [colorName] вызывается для всех восьми цветов в RU и EN и
 * падает, если функция локализации вернёт ключ палитры (color.name) вместо локализованного имени.
 *
 * [colorName] принимает resolver (Int)->String, поэтому подпись вычисляется без Android: id строки
 * сопоставляется с её именем через reflection [R.string] (как [app.plasmatv.tv.remote.settings.TvStrings]),
 * имя — со значением из XML обеих локалей.
 */
class ProfileColorLabelsTest {

    private val names: Map<Int, String> by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }
    private val russian by lazy { read("values") }
    // Как на устройстве: строка без перевода берётся из базового файла.
    private val english by lazy { russian + read("values-en") }
    private val cyrillic = Regex("[А-Яа-яЁё]")

    private fun read(folder: String): Map<String, String> {
        val files = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
            .listFiles { file -> file.extension == "xml" }.orEmpty()
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return files.flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    private fun resolver(strings: Map<String, String>): (Int) -> String = { id -> strings.getValue(names.getValue(id)) }

    @Test fun `все восемь подписей цвета вычисляются в RU и EN и не равны ключу палитры`() {
        val ru = resolver(russian)
        val en = resolver(english)
        for (color in ProfileColor.entries) {
            val key = "profile_color_${color.name}"
            val ruLabel = colorName(color, ru)
            val enLabel = colorName(color, en)
            assertEquals("RU подпись $color должна брать строку $key", russian.getValue(key), ruLabel)
            assertEquals("EN подпись $color должна брать перевод $key", english.getValue(key), enLabel)
            assertNotEquals("RU подпись $color не должна быть ключом палитры", color.name, ruLabel)
            assertNotEquals("EN подпись $color не должна быть ключом палитры", color.name, enLabel)
            assertTrue("RU подпись $color содержит кириллицу", cyrillic.containsMatchIn(ruLabel))
            assertTrue("EN подпись $color не содержит кириллицу", !cyrillic.containsMatchIn(enLabel))
        }
    }
}
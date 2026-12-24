package app.plasmatv.tv.ui.update

import java.io.File
import java.time.ZoneOffset
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update dialog speaks the language of the profile: every string exists in Russian and English. */
class UpdateDialogTextTest {
    private fun strings(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$dir/update_strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { nodes.item(it).attributes.getNamedItem("name").nodeValue to nodes.item(it).textContent }
    }

    @Test fun `Russian and English have the same keys and arguments`() {
        val ru = strings("values")
        val en = strings("values-en")
        assertEquals(ru.keys, en.keys)
        val argument = Regex("%\\d\\$[sd]")
        ru.forEach { (key, value) -> assertEquals(key, argument.findAll(value).map { it.value }.toList(),
            argument.findAll(en.getValue(key)).map { it.value }.toList()) }
    }

    @Test fun `English strings are English`() {
        strings("values-en").forEach { (key, value) -> assertFalse("$key: $value", value.any { it in 'а'..'я' || it in 'А'..'Я' }) }
    }

    @Test fun `the date of the release follows the language`() {
        assertEquals("5 декабря", releaseDay("2026-12-05T10:00:00Z", "ru-RU", ZoneOffset.UTC))
        assertEquals("December 5", releaseDay("2026-12-05T10:00:00Z", "en-US", ZoneOffset.UTC))
        assertNull(releaseDay(null, "en-US", ZoneOffset.UTC))
        assertNull(releaseDay("yesterday", "ru-RU", ZoneOffset.UTC))
    }

    @Test fun `megabytes use the decimal mark of the language`() {
        assertEquals("12,5", megabytes(12_500_000, "ru-RU"))
        assertEquals("12.5", megabytes(12_500_000, "en-US"))
        assertTrue(megabytes(0, "en-US").startsWith("0"))
    }
}

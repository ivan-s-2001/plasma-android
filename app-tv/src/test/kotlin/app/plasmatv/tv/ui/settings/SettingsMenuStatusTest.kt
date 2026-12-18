package app.plasmatv.tv.ui.settings

import app.plasmatv.design.StatusLevel
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.TmdbCredentials
import java.io.File
import java.time.LocalTime
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A59-P2 2: the section list says how many profiles there are and in which state each section is (`settings.html`: «3», «● Подключён», «● Включена»). */
class SettingsMenuStatusTest {
    private val settings = AppSettings("", "", emptyMap(), "", "", "", "")
    private val credentials = TmdbCredentials("app-key")
    private val text: (Int) -> String = { "#$it" }

    private fun status(section: Section, s: AppSettings = settings, probe: Probe = Probe.NotConfigured, profiles: Int = 1) =
        menuStatus(section, s, probe, credentials, profiles, text)

    @Test fun `profiles show their count without a dot`() {
        assertEquals("3" to null, status(Section.PROFILES, profiles = 3))
        assertEquals("1" to null, status(Section.PROFILES, profiles = 1))
    }

    @Test fun `profiles without a loaded list show no count`() {
        assertEquals(null to null, status(Section.PROFILES, profiles = 0))
    }

    @Test fun `an external server that answers is connected with a green dot`() {
        val external = settings.copy(engineMode = "external", torrServerUrl = "http://203.0.113.20:8090")
        assertEquals("#${R.string.settings_status_connected}" to StatusLevel.Ok,
            status(Section.TORRSERVER, external, Probe.Ok("TorrServer", LocalTime.NOON)))
        assertEquals("#${R.string.settings_status_not_configured}" to StatusLevel.Warning,
            status(Section.TORRSERVER, external, Probe.NotConfigured))
    }

    @Test fun `the embedded engine names itself`() {
        assertEquals("#${R.string.torrent_engine_embedded}" to null, status(Section.TORRSERVER, settings, Probe.Checking))
    }

    @Test fun `catalog says whose key works`() {
        assertEquals("#${R.string.settings_status_key_app}" to null, status(Section.CATALOG))
        assertEquals("#${R.string.settings_status_key_own}" to null, status(Section.CATALOG, settings.copy(tmdbKey = "k")))
        val none = menuStatus(Section.CATALOG, settings, Probe.NotConfigured, TmdbCredentials(""), 1, text)
        assertEquals("#${R.string.settings_status_key_missing}" to StatusLevel.Error, none)
    }

    @Test fun `sync row uses its own words and levels`() {
        assertEquals("#${R.string.settings_status_sync_sign_in}" to StatusLevel.Warning, syncMenuStatus(true, true, text))
        assertEquals("#${R.string.settings_status_sync_on}" to StatusLevel.Ok, syncMenuStatus(true, false, text))
        assertEquals(null to null, syncMenuStatus(false, false, text))
    }

    // ---- strings in both languages

    private fun read(folder: String): Map<String, String> {
        val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return dir.listFiles { f -> f.extension == "xml" }.orEmpty().flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    @Test fun `every menu word exists in both languages and English has no Cyrillic`() {
        val ru = read("values"); val en = read("values-en")
        val cyrillic = Regex("[А-Яа-яЁё]")
        val keys = ru.keys.filter { it.startsWith("settings_status_") || it.startsWith("settings_section_") }
        assertTrue("no menu strings found", keys.size >= 12)
        for (key in keys) {
            assertNotNull("нет перевода $key в values-en/", en[key])
            assertTrue("$key по-русски должен содержать кириллицу", cyrillic.containsMatchIn(ru.getValue(key)))
            assertFalse("$key по-английски содержит кириллицу: ${en[key]}", cyrillic.containsMatchIn(en.getValue(key)))
        }
    }
}

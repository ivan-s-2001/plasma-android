package app.plasmatv.tv.ui.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P2 5: every page of the section list opens with the same H2 (`SettingsPage` / `SettingsPageTitle`, ДС 8.5), in all of
 * its modes, and a nested page writes its crumb with that component, not with a string of its own. There is no Compose test
 * on the JVM here, so the test reads the sources, like [HomeUiLanguageTest].
 */
class SettingsPageHeaderTest {
    private val folder = listOf("src/main/kotlin/app/plasmatv/tv/ui/settings", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings")
        .map(::File).first { it.isDirectory }

    /** The text of the composable [name] of [file]: from its `fun` to the closing brace in column zero. */
    private fun body(file: String, name: String): String {
        val text = File(folder, file).readText()
        val start = Regex("""fun (?:ColumnScope\.)?$name\(""").find(text)?.range?.first ?: error("нет функции $name в $file")
        return text.substring(start).substringBefore("\n}\n")
    }

    private val pages = listOf(
        "SettingsScreen.kt" to "CatalogSection", "SettingsScreen.kt" to "TorrServerSection",
        "TmdbSourcesSection.kt" to "TmdbSourcesSection",
        "SearchServersSection.kt" to "SearchServersSection", "SyncSettings.kt" to "SyncSettings",
        "RemoteSection.kt" to "RemoteSection", "InterfaceSection.kt" to "InterfaceSection",
        "AboutSection.kt" to "AboutSection", "PlaybackSection.kt" to "PlaybackSection",
    )

    @Test fun `every page starts with the shared H2`() {
        val without = pages.filter { (file, name) ->
            val text = body(file, name)
            "SettingsPage(" !in text && "SettingsPageTitle(" !in text
        }.map { it.second }
        assertEquals("pages with a heading of their own: $without", emptyList<String>(), without)
    }

    @Test fun `a nested page writes its crumb with the shared component`() {
        val offenders = folder.listFiles { f -> f.extension == "kt" }.orEmpty().filter { file ->
            file.readLines().any { "Text(\"Поиск раздач ›" in it }
        }.map { it.name }
        assertTrue("crumbs written as a string: $offenders", offenders.isEmpty())
    }

    @Test fun `a panel keeps the row height of panels, not the 52 dp of the page that opened it`() {
        val panels = listOf("../ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt", "ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt")
            .map(::File).first { it.isFile }.readText()
        assertTrue(Regex("""LocalSettingRowHeight provides PlasmaSize\.SettingRow""").containsMatchIn(panels))
    }
}

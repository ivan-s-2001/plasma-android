package app.plasmatv.tv.ui.settings

import app.plasmatv.design.PlasmaSize
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Right panels of Settings share one width (18-design-system.md 8.5/8.15): a token, never a number in the screen. */
class SettingsSheetWidthTest {
    private fun sources(vararg folders: String): List<File> = folders.flatMap { folder ->
        val root = listOf("src/main/kotlin/app/plasmatv/tv/$folder", "app-tv/src/main/kotlin/app/plasmatv/tv/$folder")
            .map(::File).first { it.isDirectory }
        root.walkTopDown().filter { it.extension == "kt" }.toList()
    }

    @Test fun `no settings, sync or sources screen sets a sheet width by number`() {
        val literal = Regex("""\bwidth\s*=\s*\d+(\.\d+)?\.dp""")
        val offenders = sources("ui/settings", "ui/sync", "ui/sources").filter { file -> file.readLines().any(literal::containsMatchIn) }
            .map { it.name }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `the server picker opened from Settings has the settings width`() {
        val call = File(sources("ui/settings").first().parentFile, "SearchServersSection.kt").readText()
            .substringAfter("SearchSourceSheet(").substringBefore("\n    }\n")
        assertTrue("SearchSourceSheet in Settings must pass width = PlasmaSize.SettingsSheet", "width = PlasmaSize.SettingsSheet" in call)
    }

    @Test fun `the address dialog is lifted over the on-screen keyboard`() {
        val field = File(sources("ui/settings").first().parentFile, "SettingsScreen.kt").readText().substringAfter("internal fun SettingField(")
        assertTrue("SettingField: the editor must sit above the keyboard (imePadding)", "imePadding()" in field)
    }

    @Test fun `the settings sheet is the design system 320 dp`() {
        assertEquals(PlasmaSize.Sheet, PlasmaSize.SettingsSheet)
        assertTrue(PlasmaSize.SettingsSheet.value == 320f)
    }
}

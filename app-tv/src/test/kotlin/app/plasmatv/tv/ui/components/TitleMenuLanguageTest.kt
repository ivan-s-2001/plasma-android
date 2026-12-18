package app.plasmatv.tv.ui.components

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** A58-POLISH-FIX F1: the title menu lines follow the profile language (docs/30), not Russian literals. */
class TitleMenuLanguageTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val keys = listOf("continue", "mark_watched", "unmark_watched", "open", "favorite", "unfavorite", "remove_from_history",
        "reset_progress", "remove_from_row", "reset_watch_status", "reset_watch_title", "reset_watch_body", "reset_error")

    @Test fun `title menu source has no Russian literals`() {
        val source = File("src/main/kotlin/app/plasmatv/tv/ui/components/TitleMenu.kt")
        assertTrue(source.isFile)
        val offenders = source.readLines().withIndex().filter { (_, l) ->
            val t = l.trimStart()
            !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") && cyrillic.containsMatchIn(l)
        }
        assertTrue("TitleMenu has Russian literals: ${offenders.map { it.index + 1 }}", offenders.isEmpty())
    }

    @Test fun `every menu line has a Russian and an English string, English without Cyrillic`() {
        for (key in keys) {
            val ru = File("src/main/res/values/profile_strings.xml").readText()
            val en = File("src/main/res/values-en/profile_strings.xml").readText()
            assertTrue("ru title_menu_$key", "name=\"title_menu_$key\"" in ru)
            val line = Regex("name=\"title_menu_$key\">([^<]*)<").find(en)
            assertTrue("en title_menu_$key", line != null)
            assertTrue("en title_menu_$key has Cyrillic", !cyrillic.containsMatchIn(line!!.groupValues[1]))
        }
    }
}

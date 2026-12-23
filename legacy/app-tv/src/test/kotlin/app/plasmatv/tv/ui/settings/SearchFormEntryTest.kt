package app.plasmatv.tv.ui.settings

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV-A59-P2 F3 (mutation M1 survived the table test). There is no Compose test on the JVM, so the wiring of the open
 * «Add / Edit server» form is pinned in the source: Back closes the form and gives the focus back to the control that opened it,
 * and the first field of the form is the target of Right from the section list (the page's `first` requester), whichever way
 * the form came to be open.
 */
class SearchFormEntryTest {
    private val source = listOf("src/main/kotlin", "app-tv/src/main/kotlin").map { File("$it/app/plasmatv/tv/ui/settings/SearchServersSection.kt") }
        .first { it.isFile }.readText()

    @Test fun `Back from the open form closes it instead of leaving it open behind the menu`() {
        assertTrue("no BackHandler for the open form",
            Regex("""BackHandler\(\s*adding\s*\|\|\s*editing\s*\)""").containsMatchIn(source))
    }

    @Test fun `the address field of the form is the target of Right from the menu`() {
        val form = source.substringAfter("private fun SearchServerForm(")
        assertTrue("form does not take the entry requester", form.substringBefore(")\n{").contains("entry: FocusRequester") ||
            form.take(400).contains("entry: FocusRequester"))
        assertTrue("address field is not wired to the entry requester",
            Regex("""Modifier\.focusRequester\(entry\)\.focusRequester\(addressFocus\)""").containsMatchIn(form))
    }
}

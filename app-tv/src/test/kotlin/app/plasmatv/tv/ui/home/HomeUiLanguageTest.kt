package app.plasmatv.tv.ui.home

import java.io.File
import org.junit.Test
import org.junit.Assert.assertTrue

/**
 * A58-EMU: on tv34 (system locale en-US, profile language ru) the retry tile of a row said «Could not load / Retry»
 * while the rest of the screen was Russian: `stringResource` follows the system locale, the screen follows the
 * profile language (`rememberProfileText`, docs/30). There is no Compose or Robolectric test on the JVM here, so the
 * test guards the source: the home screen must not read strings through `stringResource`.
 */
class HomeUiLanguageTest {
    @Test fun `home screen text follows the profile language, not the system locale`() {
        val source = File("src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        assertTrue("run from the app-tv module directory: ${source.absolutePath}", source.isFile)
        val offenders = source.readLines().withIndex().filter { (_, line) -> "stringResource(" in line && !line.trimStart().startsWith("import") }
        assertTrue("HomeScreen reads system-locale strings: ${offenders.map { it.index + 1 }}", offenders.isEmpty())
    }

    @Test fun `home screen has no hardcoded Russian text`() {
        val source = File("src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        val cyrillic = Regex("[А-Яа-яЁё]")
        val offenders = source.readLines().withIndex().filter { (_, line) ->
            val trimmed = line.trimStart()
            !trimmed.startsWith("//") && !trimmed.startsWith("*") && !trimmed.startsWith("/*") &&
                cyrillic.containsMatchIn(line.substringBefore(" // "))
        }
        assertTrue("HomeScreen has Russian literals (use profile strings): ${offenders.map { it.index + 1 }}", offenders.isEmpty())
    }

    /** A58-POLISH: error texts and titles of rows made by the app are worded when drawn, in the language of the profile. */
    @Test fun `home screen words messages and app row titles in the profile language`() {
        val source = File("src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt").readText()
        for (raw in listOf("message.text", "refreshError.text", "moreError?.text", "Text(row.section.title")) {
            assertTrue("HomeScreen draws `$raw` as it is", raw !in source)
        }
        assertTrue("localized(" in source && "rowTitle(" in source)
    }
}

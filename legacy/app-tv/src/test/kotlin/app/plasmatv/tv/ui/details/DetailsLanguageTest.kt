package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.ui.components.formatRuntime
import app.plasmatv.tv.ui.components.metaLine
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A58-POLISH: the movie / series screen follows the profile language (docs/30). There is no Compose test on the JVM here:
 * the formats are checked as functions, the screens as sources (no Russian literal, no system-locale `stringResource`).
 */
class DetailsLanguageTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val day = LocalDate.of(2011, 4, 17)

    @Test fun `episode caption and runtime in English`() {
        assertEquals("1 h 2 min · 17 Apr 2011", episodeCaption(62, day, "en-US"))
        assertEquals("56 min", episodeCaption(56, null, "en-US"))
        assertEquals("2 h", formatRuntime(120, "en-US"))
        assertEquals("2 ч", formatRuntime(120))
        assertEquals("1 ч 2 мин · 17 апр. 2011", episodeCaption(62, day))
    }

    @Test fun `premiere date follows the language`() {
        assertEquals("17 апреля 2011", premiereDate(day, "ru-RU"))
        assertEquals("April 17, 2011", premiereDate(day, "en-US"))
    }

    @Test fun `crew roles of the catalog are named in the language of the profile`() {
        assertEquals(CrewRole.DIRECTOR, crewRole("Режиссёр"))
        assertEquals(CrewRole.DIRECTOR, crewRole("Director"))
        assertEquals(CrewRole.WRITER, crewRole("Сценарий"))
        assertEquals(CrewRole.COMPOSER, crewRole("Композитор"))
        assertEquals(CrewRole.CINEMATOGRAPHER, crewRole("Оператор"))
        assertEquals(null, crewRole("Neo"))
    }

    @Test fun `meta line takes the runtime in the language`() {
        val item = MediaSummary(MediaId("tmdb", MediaType.MOVIE, "1"), "T", null, 2014, null, listOf("Drama"), null, Artwork(null, null))
        assertEquals("Movie · Drama · 2 h · 2014", item.metaLine(120, "Movie", "Series", "en-US"))
        assertEquals("Фильм · Drama · 2 ч · 2014", item.metaLine(120, app.plasmatv.tv.ui.TestStrings.ru(app.plasmatv.tv.R.string.home_type_movie),
            app.plasmatv.tv.ui.TestStrings.ru(app.plasmatv.tv.R.string.home_type_series), "ru-RU"))
    }

    @Test fun `details screen sources have no Russian literals and no system-locale strings`() {
        val dir = File("src/main/kotlin/app/plasmatv/tv/ui/details")
        assertTrue("run from the app-tv module directory: ${dir.absolutePath}", dir.isDirectory)
        for (name in listOf("DetailsScreen.kt", "DetailsDescription.kt", "EpisodeLabels.kt")) {
            val lines = File(dir, name).readLines().withIndex().filter { (_, line) ->
                val trimmed = line.trimStart()
                !trimmed.startsWith("//") && !trimmed.startsWith("*") && !trimmed.startsWith("/*")
            }
            val russian = lines.filter { (_, line) -> cyrillic.containsMatchIn(line.substringBefore(" // ")) }
            assertTrue("$name has Russian literals (use profile strings): ${russian.map { it.index + 1 }}", russian.isEmpty())
            val system = lines.filter { (_, line) -> "stringResource(" in line && !line.trimStart().startsWith("import") }
            assertTrue("$name reads system-locale strings: ${system.map { it.index + 1 }}", system.isEmpty())
        }
        val source = File(dir, "DetailsScreen.kt").readText()
        for (raw in listOf("message.text", ".short }", "removePrefix(")) assertTrue("DetailsScreen: `$raw`", raw !in source)
    }
}

package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.components.formatSize
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.navigation.PlayerOrigin
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/**
 * REV-A59-P2 F4: with the English profile everything the releases screen makes up by itself is English — tags of a row,
 * the size, «no seeds», the voice kinds of the filter, the hint under the preparing screen. Titles, studios and trackers
 * come from the server and stay as they are. M3 (a forced Russian text in `SourcesScreen`) is caught by the source check.
 */
class ReleaseScreenLanguageTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
    private fun bare() = SourceCandidate(
        ProviderId("fixture"), hash.hex, "Some Movie 2020 1080p", listOf("tracker"), TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
        null, null, 0, 0, Instant.EPOCH, null, null, emptySet(), null, null,
        emptyList(), emptyList(), emptySet(), emptySet(), null,
    )

    private fun tags(source: SourceCandidate, text: UiText) = releaseTags(source, releasePresentation(source, null, text), text = text)

    @Test fun `a release with no bitrate, voice and seeds is in English without Cyrillic`() {
        val tags = tags(bare(), TestStrings.en)
        assertTrue(tags.toString(), tags.none { cyrillic.containsMatchIn(it) })
        assertTrue(tags.toString(), "Bitrate unknown" in tags && "Voice not stated" in tags)
        assertEquals("No seeds", noSeedersLabel(TestStrings.en))
        assertFalse(cyrillic.containsMatchIn(formatSize(1_500_000_000L, TestStrings.en)))
        assertFalse(cyrillic.containsMatchIn(formatSize(null, TestStrings.en)))
    }

    @Test fun `the Russian profile keeps the Russian words`() {
        val tags = tags(bare(), TestStrings.ru)
        assertTrue(tags.toString(), "Битрейт неизвестен" in tags && "Озвучка не указана" in tags)
        assertEquals("Нет сидов", noSeedersLabel(TestStrings.ru))
        assertEquals("1,4 ГБ", formatSize(1_500_000_000L, TestStrings.ru))
    }

    @Test fun `voice kinds of a release and of the filter follow the profile`() {
        val dubbed = bare().copy(voices = listOf("Дубляж", "LostFilm"), audioLanguages = listOf("rus"))
        val en = releasePresentation(dubbed, null, TestStrings.en)
        assertTrue(en.voiceFilters.toString(), "Dub" in en.voiceFilters && "LostFilm" in en.voiceFilters)
        val ru = releasePresentation(dubbed, null, TestStrings.ru)
        assertTrue("Дубляж" in ru.voiceFilters)
        val bitrate = bare().copy(videoBitrateBps = Detected(4_800_000L, AttributeSource.PROVIDER))
        assertEquals("Video 4.8 Mbit/s", releasePresentation(bitrate, null, TestStrings.en).bitrate)
        assertEquals("Видео 4,8 Мбит/с", releasePresentation(bitrate, null, TestStrings.ru).bitrate)
    }

    @Test fun `the hint under the preparing screen follows the profile`() {
        val hint = cancelHint(TorrentSelectionState.Opening(bare()), null, false, PlayerLaunch(PlayerOrigin.Releases), TestStrings.en)
        assertFalse(hint, cyrillic.containsMatchIn(hint))
        assertTrue(hint, hint.startsWith("Back"))
    }

    private fun source(path: String) = listOf("src/main/kotlin/app/plasmatv/tv/ui/$path", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/$path")
        .map(::File).first { it.isFile }.readLines()

    @Test fun `texts of the releases screen are not forced into a language and hold no Russian literals`() {
        val forced = Regex("""rememberProfileText\(\s*["\w.]""")
        val offenders = listOf("sources/SourcesScreen.kt", "sources/ReleasePresentation.kt", "sources/SourcesBack.kt").flatMap { path ->
            source(path).withIndex().filter { (_, line) ->
                val code = line.trimStart()
                !code.startsWith("//") && !code.startsWith("*") && !code.startsWith("/*") && !code.contains("Regex(") &&
                    (forced.containsMatchIn(line) || cyrillic.containsMatchIn(line.substringBefore(" // ")))
            }.map { (i, _) -> "$path:${i + 1}" }
        }
        assertEquals("forced language or Russian literals: $offenders", emptyList<String>(), offenders)
        assertFalse("ReleaseRow of the design module holds Russian text", listOf("ui/design", "../ui/design").map { File("$it/src/main/kotlin/app/plasmatv/design/ReleaseRow.kt") }
            .first { it.isFile }.readText().let(cyrillic::containsMatchIn))
    }
}

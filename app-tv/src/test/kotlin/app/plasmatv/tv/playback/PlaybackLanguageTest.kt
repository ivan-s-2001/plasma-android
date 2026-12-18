package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.torrent.TorrentState
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A59-P2: player UI screens, preparing splash, track labels, audio status and failure messages follow the profile language.
 * English profile produces no Cyrillic on these screens.
 */
class PlaybackLanguageTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val uiFiles = listOf(
        "PlaybackScreen.kt",
        "PlaybackChoicePanel.kt",
        "PlayerPreparing.kt",
        "ExternalPlayer.kt",
        "PlaybackController.kt",
        "PlaybackSession.kt",
    )

    private fun source(name: String): File = listOf(
        "src/main/kotlin/app/plasmatv/tv/playback/$name",
        "app-tv/src/main/kotlin/app/plasmatv/tv/playback/$name",
    ).map(::File).first { it.isFile }

    @Test fun `player UI files hold no Russian string literals`() {
        val offenders = uiFiles.flatMap { name ->
            source(name).readLines().withIndex().filter { (_, line) ->
                val code = line.trimStart()
                !code.startsWith("//") && !code.startsWith("*") && !code.startsWith("/*") &&
                    "\"" in code.substringBefore(" // ") &&
                    "text?." !in code &&
                    "state.phase ==" !in code &&
                    cyrillic.containsMatchIn(line.substringBefore(" // "))
            }.map { (i, _) -> "$name:${i + 1}" }
        }
        assertEquals("Russian literals in player UI: $offenders", emptyList<String>(), offenders)
    }

    private fun readPlayerStrings(folder: String): Map<String, String> {
        val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
        val file = File(dir, "strings_player.xml")
        if (!file.isFile) return emptyMap()
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val root = parser.parse(file).documentElement
        val out = mutableMapOf<String, String>()
        for (i in 0 until root.childNodes.length) {
            val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
            val name = node.getAttribute("name")
            if (name.isNotBlank()) out[name] = node.textContent
        }
        return out
    }

    @Test fun `player UI files read strings through the profile, not system resources`() {
        // stringResource reads the system locale; an EN profile with a RU system language would get Russian text (REV-A59-P5 F2).
        val offenders = uiFiles.flatMap { name ->
            source(name).readLines().withIndex()
                .filter { (_, line) -> !line.trimStart().startsWith("//") && "stringResource(" in line }
                .map { (i, _) -> "$name:${i + 1}" }
        }
        assertEquals("system stringResource in player UI: $offenders", emptyList<String>(), offenders)
    }

    @Test fun `external chooser carries the localized title, not null`() {
        // REV-A59-P5 F6/M3: a strings-only test misses a chooser launched without the profile title.
        val code = source("ExternalPlayer.kt").readText()
        assertTrue("chooser title should be the profile string", "player_external_chooser" in code)
        assertTrue("Intent.createChooser should receive chooserTitle, not null",
            Regex("""Intent\.createChooser\(\w+,\s*chooserTitle\)""").containsMatchIn(code))
        assertTrue("the launch should pass chooserTitle into resolveAnyVideo",
            "resolveAnyVideo(context, url, handle.mimeType, chooserTitle)" in code)
    }

    @Test fun `every Russian player string has an English one without Cyrillic`() {
        val ru = readPlayerStrings("values")
        val en = readPlayerStrings("values-en")
        assertTrue("strings_player.xml should exist and have strings", ru.size > 30)
        assertEquals("player string keys differ", ru.keys, en.keys)
        for ((key, text) in en) assertFalse("$key in English has Cyrillic: $text", cyrillic.containsMatchIn(text))
        for ((key, text) in ru) assertTrue("$key in Russian has no Cyrillic: $text", cyrillic.containsMatchIn(text))
    }

    @Test fun `preparing stats, track rules and errors have no Cyrillic in English`() {
        val stats = TorrentStats(TorrentState.WORKING, 10, 5, 3, 2_500_000.0, 15_000_000L)
        val statTexts = preparingStatItems(stats, TestStrings.en).map { it.text } +
            playbackStatItems(5_000L, stats, TestStrings.en).map { it.text }
        assertTrue(statTexts.toString(), statTexts.isNotEmpty() && statTexts.none { cyrillic.containsMatchIn(it) })
        assertFalse(cyrillic.containsMatchIn(prepareStage(PreparePhase.BUFFERING, 0.5f, TestStrings.en)))

        val track = TrackOption(TrackKind.AUDIO, 0, 0, "en", "Original", "audio/ac3", 6, true, false, false, false, sampleRate = 48_000)
        assertFalse(cyrillic.containsMatchIn(TrackRules.shortName(track, TestStrings.en)))
        assertFalse(cyrillic.containsMatchIn(TrackRules.details(track, TestStrings.en).orEmpty()))

        val status = audioTrackStatus(true, listOf(AudioTrackInfo("audio/ac3", null, 6, false, false)), TestStrings.en)!!
        assertFalse(status, cyrillic.containsMatchIn(status))

        val failure = playbackFailure(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED, null, "codec", TestStrings.en)
        assertFalse(failure.title, cyrillic.containsMatchIn(failure.title))
        assertFalse(failure.message, cyrillic.containsMatchIn(failure.message))
    }

    @Test fun `only external stream failures refer to TorrServer`() {
        val badHttp = androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        val network = androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        val errors = listOf(401, 403, 404, 410, 416, 429, 503).map { badHttp to it } + (network to null)
        for (text in listOf(null, TestStrings.ru, TestStrings.en)) {
            for ((code, status) in errors) {
                val embedded = playbackFailure(code, status, "", text, embedded = true)
                val external = playbackFailure(code, status, "", text)
                assertFalse(embedded.title + embedded.message, "TorrServer" in embedded.title + embedded.message)
                assertTrue(external.title + external.message, "TorrServer" in external.title + external.message)
                assertEquals(external.action, embedded.action)
            }
        }
    }

    @Test fun `failure details, switch labels and sizes have no Cyrillic in English`() {
        val error = androidx.media3.common.PlaybackException("x", null, androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED)
        val details = playbackFailureDetails(error, null, null, TestStrings.en)
        assertFalse(details, cyrillic.containsMatchIn(details))
        assertTrue(details, cyrillic.containsMatchIn(playbackFailureDetails(error, null, null, TestStrings.ru)))
        val noVideo = missingVideoFailure(true, listOf(1), TestStrings.en)!!
        assertFalse(noVideo.toString(), cyrillic.containsMatchIn(noVideo.title + noVideo.message + noVideo.details))
        assertFalse(cyrillic.containsMatchIn(EpisodeRef(MediaId.tmdb(MediaType.SERIES, 1L), 2, 5).shortLabel(TestStrings.en)))
        assertEquals("S2 E5", EpisodeRef(MediaId.tmdb(MediaType.SERIES, 1L), 2, 5).shortLabel(TestStrings.en))
        assertFalse(cyrillic.containsMatchIn(app.plasmatv.tv.ui.components.formatSize(1_500_000_000L, TestStrings.en)))
        assertFalse(cyrillic.containsMatchIn(app.plasmatv.tv.ui.components.formatSize(null, TestStrings.en)))
    }
}

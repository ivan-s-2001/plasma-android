package app.plasmatv.tv.ui

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.engine.embedded.EmbeddedEngineException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A58-POLISH: error texts of the view models follow the profile language (docs/30); Russian stays the default. */
class UserMessagesLanguageTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val catalog = listOf(CatalogError.NotConfigured, CatalogError.Unsupported, CatalogError.Unauthorized, CatalogError.NotFound,
        CatalogError.RateLimited(5), CatalogError.HttpError(503), CatalogError.Unreachable, CatalogError.Timeout, CatalogError.InvalidResponse("x"))
        .map { CatalogException(it) }
    private val search = listOf(TorrentSearchError.NotConfigured, TorrentSearchError.Unauthorized(401), TorrentSearchError.RateLimited(null),
        TorrentSearchError.HttpError(404), TorrentSearchError.Unreachable, TorrentSearchError.Timeout, TorrentSearchError.InvalidResponse("x"))
        .map { TorrentSearchException(it) }
    private val engineErrors = listOf(TorrentEngineError.Unreachable, TorrentEngineError.Timeout, TorrentEngineError.Unauthorized(401),
        TorrentEngineError.HttpError(500), TorrentEngineError.InvalidResponse("x"), TorrentEngineError.Rejected, TorrentEngineError.UnsupportedLocator,
        TorrentEngineError.MetadataTimeout, TorrentEngineError.FileNotFound(TorrentFileId(1)), TorrentEngineError.UnsupportedVersion("1.2"),
        TorrentEngineError.SessionClosed)
    private val all: List<Throwable> = catalog + search + engineErrors.map { TorrentEngineException(it) } +
        engineErrors.map { EmbeddedEngineException(it) } + IllegalStateException("x")

    private fun UserMessage.words() = listOfNotNull(text, title, settingsLabel)

    @Test fun `english profile gets English texts for every error`() {
        for (e in all) {
            val message = e.toUserMessage("en-US")
            assertTrue("$e -> ${message.words()}", message.words().none { cyrillic.containsMatchIn(it) })
            assertTrue("$e has no text", message.text.isNotBlank())
        }
    }

    /** A58-POLISH-FIX F3: the body of a foreign `/echo` answer is never shown; only a fixed explanation is. */
    @Test fun `raw server answer never reaches the user text`() {
        val raw = "upstream proxy error TRACE_MARKER"
        for (language in listOf("en-US", "ru-RU")) {
            val message = TorrentEngineException(TorrentEngineError.UnsupportedVersion(raw)).toUserMessage(language)
            assertTrue("$language: ${message.words()}", message.words().none { "TRACE_MARKER" in it || "upstream" in it })
        }
        assertEquals("TorrServer version is not supported: MatriX is required.",
            TorrentEngineException(TorrentEngineError.UnsupportedVersion(raw)).toUserMessage("en-US").text)
    }

    @Test fun `Russian is the default and keeps its texts`() {
        assertEquals("Каталог недоступен. Проверьте подключение к интернету.", CatalogException(CatalogError.Unreachable).toUserMessage().text)
        assertEquals("Каталог недоступен. Проверьте подключение к интернету.", CatalogException(CatalogError.Unreachable).toUserMessage("de-DE").text)
        assertEquals("Catalog unavailable", CatalogException(CatalogError.Unreachable).toUserMessage("en-US").title)
        assertTrue(CatalogException(CatalogError.Unreachable).toUserMessage("en-US").offline)
    }

    @Test fun `a message made in one language is shown in the language of the profile`() {
        for (e in all) {
            val russian = e.toUserMessage()
            assertEquals("$e", e.toUserMessage("en-US"), russian.localized("en-US"))
            assertEquals("$e", russian, russian.localized("ru-RU"))
        }
        val stale = CatalogError.Timeout.toStaleCatalogMessage()
        assertTrue(stale.text.startsWith("Показаны устаревшие данные."))
        val staleEn = stale.localized("en-US")
        assertTrue(staleEn.text, staleEn.text.startsWith("Showing outdated data. "))
        assertTrue(staleEn.words().none { cyrillic.containsMatchIn(it) })
        assertEquals("Catalog data is outdated", staleEn.title)
    }

    @Test fun `a named TorrServer is localized too`() {
        val named = TorrentEngineException(TorrentEngineError.Unreachable).toUserMessage().namingServer("203.0.113.20:8090")
        assertTrue(named.text.startsWith("203.0.113.20:8090 недоступен."))
        val en = named.localized("en-US")
        assertTrue(en.text, en.text.startsWith("203.0.113.20:8090 is unavailable."))
        assertTrue(en.words().none { cyrillic.containsMatchIn(it) })
        val direct = TorrentEngineException(TorrentEngineError.Unreachable).toUserMessage("en-US").namingServer("203.0.113.20:8090")
        assertEquals(direct.copy(cause = null), en.copy(cause = null))
    }

    @Test fun `a message written by hand has no cause and stays as it is`() {
        val own = UserMessage("Своё сообщение")
        assertEquals(own, own.localized("en-US"))
    }
}

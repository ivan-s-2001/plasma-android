package app.plasmatv.tv.ui

import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.engine.embedded.EmbeddedEngineException
import org.junit.Assert.*
import org.junit.Test

class UserMessagesTest {
    private val unreachable = TorrentEngineException(TorrentEngineError.Unreachable).toUserMessage()

    @Test fun `unreachable TorrServer is named by host and port only`() {
        assertTrue(unreachable.namingServer("http://user:pw@203.0.113.20:8090/ts?x=1").text.startsWith("203.0.113.20:8090 недоступен."))
        assertTrue(unreachable.namingServer("203.0.113.20:8090").text.startsWith("203.0.113.20:8090 недоступен."))
        assertFalse(unreachable.namingServer("http://user:pw@203.0.113.20:8090/ts?x=1").text.contains("pw"))
    }

    @Test fun `an unset address reads as not set, and other messages stay as they are`() {
        // A59-P4 2 (8.14, state-torrserver-error.html): with no address the server is not set, not unreachable.
        val named = unreachable.namingServer("")
        assertTrue(named.text, named.text.startsWith("TorrServer не указан."))
        assertFalse(named.text.contains("недоступен"))
        assertEquals("TorrServer не указан", named.title)
        val english = TorrentEngineException(TorrentEngineError.Unreachable).toUserMessage("en-US")
        assertTrue(english.namingServer("").text.startsWith("TorrServer is not set."))
        assertEquals("TorrServer not set", english.namingServer("").title)
        val other = TorrentEngineException(TorrentEngineError.MetadataTimeout).toUserMessage()
        assertEquals(other, other.namingServer("203.0.113.20:8090"))
    }

    @Test fun `embedded engine errors explain the failure without referring to TorrServer`() {
        val expectedTexts = mapOf(
            TorrentEngineError.MetadataTimeout to "Сведения о файлах не пришли: возможно, у раздачи нет пиров. Выберите другую.",
            TorrentEngineError.Unreachable to "Попробуйте открыть раздачу снова.",
            TorrentEngineError.Timeout to "Встроенный движок не ответил вовремя. Попробуйте ещё раз.",
            TorrentEngineError.Rejected to "Встроенный движок отклонил раздачу или файл .torrent недоступен.",
            TorrentEngineError.SessionClosed to "Откройте раздачу снова.",
        )
        for ((error, expectedText) in expectedTexts) {
            val message = EmbeddedEngineException(error).toUserMessage()
            assertEquals(error.toString(), expectedText, message.text)
            assertNull(error.toString(), message.settingsLabel)
        }
    }
}

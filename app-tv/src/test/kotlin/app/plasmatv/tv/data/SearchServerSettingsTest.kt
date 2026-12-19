package app.plasmatv.tv.data

import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import org.junit.Assert.*
import org.junit.Test

class SearchServerSettingsTest {
    private val defaults = SearchServerSettings()

    @Test fun `moves update positions and preserve identity`() {
        val first = defaults.servers.first()
        val moved = defaults.move(first.id, 1)
        assertEquals(first.id, moved.servers[1].id)
        assertEquals(1, moved.servers[1].position)
        assertEquals(defaults, moved.move(first.id, -1))
        assertEquals(defaults, defaults.move(first.id, -1))
    }

    @Test fun `disabling pinned server returns to auto`() {
        val first = defaults.servers.first()
        val pinned = defaults.copy(mode = SearchMode.Pinned(first.id))
        assertEquals(SearchMode.Auto, pinned.setEnabled(first.id, false).mode)
        assertFalse(pinned.setEnabled(first.id, false).servers.first().enabled)
        assertEquals(pinned.mode, pinned.setEnabled(defaults.servers.last().id, false).mode)
    }

    @Test fun `restore preserves own positions and enables builtins in original order`() {
        val own = ownServer(SearchServerId.own(), "https://search.example", SearchServerType.JACKETT)
        val edited = defaults.prepend(listOf(own)).move(own.id, 1)
            .move(defaults.servers.last().id, -1).setEnabled(defaults.servers.first().id, false)
        val restored = edited.restoreBuiltins()
        assertEquals(own.id, restored.servers.last().id)
        assertEquals(defaults.servers.map { it.id }, restored.servers.filter { it.isBuiltin }.map { it.id })
        assertTrue(restored.servers.filter { it.isBuiltin }.all { it.enabled })
        assertEquals(edited, edited.removeOwn(defaults.servers.first().id))
    }

    @Test fun `address normalization permits home HTTP and strips credentials`() {
        assertEquals("http://192.168.1.10:9117", cleanSearchAddress(" 192.168.1.10:9117/ "))
        assertEquals("https://jackett.local/base", cleanSearchAddress("https://u:0000@jackett.local/base/?apikey=0000"))
        assertNull(cleanSearchAddress(" "))
        assertNull(cleanSearchAddress("ftp://jackett.local"))
    }
}

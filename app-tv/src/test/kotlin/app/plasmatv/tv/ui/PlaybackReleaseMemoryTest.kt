package app.plasmatv.tv.ui

import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TorrentSearchProvider
import app.plasmatv.core.model.source.TorrentSearchQuery
import app.plasmatv.core.torrentsearch.SearchEndpoint
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackReleaseMemoryTest {
    private val servers = BuiltinSearchServers.all
    private val a = servers[0]
    private val b = servers[1]
    private val providerA = provider("a")
    private val providerB = provider("b")

    private fun provider(name: String) = object : TorrentSearchProvider {
        override val id = ProviderId(name)
        override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> = emptyList()
    }

    private fun endpoint(server: app.plasmatv.core.model.source.SearchServer, provider: TorrentSearchProvider) =
        SearchEndpoint(server, provider) { error("Unexpected probe") }

    private fun release(title: String): SourceCandidate {
        val hash = checkNotNull(InfoHash.parse("0000000000000000000000000000000000000001"))
        return SourceCandidate(ProviderId("fixture"), title, title, emptyList(),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
            Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)
    }

    @Test fun `previous releases come back only for the same key`() {
        val memory = PlaybackReleaseMemory()
        val all = listOf(endpoint(a, providerA), endpoint(b, providerB))
        val keyA = playbackReleaseKeyOf(a.id.value, all)
        val keyB = playbackReleaseKeyOf(b.id.value, all)
        val keyAuto = playbackReleaseKeyOf("auto", all)
        val found = listOf(release("A"))
        memory.remember(keyA, found)
        assertEquals(found, memory.previous(keyA))
        assertNull(memory.previous(keyB))
        assertNull(memory.previous(keyAuto))
    }

    @Test fun `the newest search replaces the remembered one`() {
        val memory = PlaybackReleaseMemory()
        val all = listOf(endpoint(a, providerA), endpoint(b, providerB))
        val keyA = playbackReleaseKeyOf(a.id.value, all)
        val keyB = playbackReleaseKeyOf(b.id.value, all)
        memory.remember(keyA, listOf(release("A")))
        memory.remember(keyB, listOf(release("B")))
        assertNull(memory.previous(keyA))
        assertEquals(listOf(release("B")), memory.previous(keyB))
    }

    @Test fun `a changed provider or address gives another key`() {
        val before = playbackReleaseKeyOf("auto", listOf(endpoint(a, providerA)))
        val otherProvider = playbackReleaseKeyOf("auto", listOf(endpoint(a, providerB)))
        val otherAddress = playbackReleaseKeyOf("auto", listOf(endpoint(a.copy(baseUrl = "https://moved.example/"), providerA)))
        assertNotEquals(before, otherProvider)
        assertNotEquals(before, otherAddress)
        val memory = PlaybackReleaseMemory()
        memory.remember(before, listOf(release("A")))
        assertNull(memory.previous(otherProvider))
        assertNull(memory.previous(otherAddress))
    }

    @Test fun `key lists only enabled servers of the chosen source`() {
        val all = listOf(endpoint(a, providerA), endpoint(b.copy(enabled = false), providerB), endpoint(servers[2], provider("c")))
        assertEquals(listOf(a, servers[2]), playbackReleaseKeyOf("auto", all).endpoints.map { it.first })
        assertEquals(listOf(a), playbackReleaseKeyOf(a.id.value, all).endpoints.map { it.first })
        assertEquals(emptyList<Any>(), playbackReleaseKeyOf(b.id.value, all).endpoints)
    }

    @Test fun `turning on another server changes the auto key`() {
        val off = listOf(endpoint(a, providerA), endpoint(b.copy(enabled = false), providerB))
        val on = listOf(endpoint(a, providerA), endpoint(b, providerB))
        assertNotEquals(playbackReleaseKeyOf("auto", off), playbackReleaseKeyOf("auto", on))
    }
}

package app.plasmatv.tv.data

import app.plasmatv.core.model.source.SearchServerGroup
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.tv.data.services.ManifestHost
import app.plasmatv.tv.data.services.ManifestJacredServer
import app.plasmatv.tv.data.services.ServiceManifest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in JacRed list comes from the verified manifest (owner 2026-12-19), not hardcoded code. */
class ManifestJacredServersTest {
    private val manifest = ServiceManifest(
        issuedMs = 0L,
        tmdbApi = listOf(ManifestHost("api.example", "https://api.example/3/")),
        tmdbImage = listOf(ManifestHost("img.example", "https://img.example/t/p/")),
        jacred = listOf(
            ManifestJacredServer("builtin.a", "a.example", "https://a.example/", "A", enabled = false, position = 0),
            ManifestJacredServer("builtin.b", "b.example", "https://b.example/", "B", position = 1),
        ),
    )

    @Test fun `the manifest list maps to built-in servers`() {
        val servers = manifest.jacredServers()
        assertEquals(listOf(SearchServerId("builtin.a"), SearchServerId("builtin.b")), servers.map { it.id })
        assertEquals(SearchServerType.JACRED, servers.first().type)
        assertTrue(servers.all { it.isBuiltin })
        assertEquals(SearchServerGroup.A, servers[0].group)
        assertEquals(SearchServerGroup.B, servers[1].group)
        assertFalse(servers[0].enabled)
        assertTrue(servers[1].enabled)
        assertEquals(listOf(0, 1), servers.map { it.position })
    }

    @Test fun `shared values resolve against the manifest built-ins`() {
        val shared = """{"own":[],"order":["builtin.a","builtin.b"],"disabled":["builtin.a"],"pinned":null}"""
        val settings = sharedSearchServers(Json.parseToJsonElement(shared), manifest.jacredServers())
        assertEquals(listOf("builtin.a", "builtin.b"), settings.servers.map { it.id.value })
        assertFalse(settings.servers[0].enabled)
        assertTrue(settings.servers[1].enabled)
    }

    @Test fun `restore uses the manifest list and survives a shorter one`() {
        val defaults = SearchServerSettings()
        val edited = defaults.prepend(listOf(ownServer(SearchServerId.own(), "https://own.example", SearchServerType.JACKETT)))
        val restored = edited.restoreBuiltins(manifest.jacredServers())
        // The built-in list is exactly the manifest list; the own server follows.
        assertEquals(manifest.jacredServers().map { it.id }, restored.servers.filter { it.isBuiltin }.map { it.id })
        assertEquals(manifest.jacredServers().size + 1, restored.servers.size) // 2 manifest built-ins + the own server
        val short = edited.restoreBuiltins(manifest.jacredServers().take(1))
        assertEquals(manifest.jacredServers().take(1).map { it.id }, short.servers.filter { it.isBuiltin }.map { it.id })
    }
}

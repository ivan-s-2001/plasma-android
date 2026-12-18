package app.plasmatv.core.model.source

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchServerTest {
    @Test fun `APK built-ins have fixed IDs order groups and HTTPS addresses`() {
        val hosts = listOf("jac-red.ru", "jac.red", "jr.maxvol.pro", "crab.rip", "jacred.su", "jac.black", "ru.jac.black")
        val servers = BuiltinSearchServers.all
        assertEquals(7, servers.size)
        assertEquals(hosts, servers.map { it.name })
        assertEquals(hosts.map { "builtin.$it" }, servers.map { it.id.value })
        assertEquals(hosts.map { "https://$it/" }, servers.map { it.baseUrl })
        assertEquals((0..6).toList(), servers.map { it.position })
        assertEquals(List(5) { SearchServerGroup.A } + List(2) { SearchServerGroup.B }, servers.map { it.group })
        assertTrue(servers.all { it.isBuiltin && it.enabled && it.type == SearchServerType.JACRED })
    }

    @Test fun `own ID is a UUID and survives an address edit`() {
        val id = SearchServerId.own()
        assertEquals(id.value, UUID.fromString(id.value).toString())
        assertNotEquals(id, SearchServerId.own())
        val server = SearchServer(id, "Own", "http://old.example", SearchServerType.JACKETT,
            false, SearchServerGroup.OWN, true, 0)
        assertEquals(id, server.copy(baseUrl = "https://new.example").id)
    }
}

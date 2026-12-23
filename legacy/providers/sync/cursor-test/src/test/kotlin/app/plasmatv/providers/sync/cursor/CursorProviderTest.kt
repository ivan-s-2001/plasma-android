package app.plasmatv.providers.sync.cursor

import app.plasmatv.core.sync.*
import app.plasmatv.sync.testing.TestDevice
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic server exposes a revision and a paginated feed with server-issued continuation tokens. */
private class Server {
    data class Entry(val next: String, val bytes: ByteArray)
    val feed = mutableListOf<Entry>()
    val blocks = mutableMapOf<String, List<ByteArray>>()
    val proposals = mutableMapOf<String, RemoteCut>()
    var head: RemoteCut? = null
    fun push(bytes: ByteArray) { feed += Entry(UUID.randomUUID().toString(), bytes) }
    fun pull(cursor: String?): Entry? {
        val offset = cursor?.let { token -> feed.indexOfFirst { it.next == token }.also { require(it >= 0) } + 1 } ?: 0
        return feed.getOrNull(offset)
    }
}

private class CursorDestination(private val server: Server) : SyncDestination {
    var cursor: String? = null
    var loseAck = false
    var interruptPull = false
    override suspend fun inspect() = server.head?.copy(version = server.feed.lastOrNull()?.next ?: server.head!!.publication)
    override suspend fun block(cut: RemoteCut, index: Int) = server.blocks.getValue(cut.publication)[index]
    override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) {
        if (cut.version == cut.publication) return
        var received = 0
        for (entry in server.feed) {
            receive(entry.bytes)
            progress(++received, null)
            if (entry.next == cut.version) return
        }
        throw SyncFailure(SyncError.STALE_CHOICE)
    }
    override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
        val token = UUID.randomUUID().toString()
        val blocks = publication.writeBlocks { it }
        server.blocks[token] = blocks
        server.proposals[token] = RemoteCut(publication.group, publication.generation, publication.parent,
            blocks.size, emptySet(), token, token)
        return token
    }
    override suspend fun commit(expectedVersion: String?, staged: String) {
        if (server.head?.publication == staged) return
        if (inspect()?.version != expectedVersion) throw SyncFailure(SyncError.STALE_CHOICE)
        server.head = server.proposals.getValue(staged)
        server.feed.clear()
    }
    override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
        override val id = routeId
        override suspend fun exchange(): ExchangeResult {
            val cut = inspect() ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
            port.reconcile(cut)
            val outgoing = port.nextBatch(cut.generation)
            if (outgoing != null) {
                server.push(outgoing.bytes)
                if (loseAck) throw IOException()
                port.confirmStored(outgoing.receipt)
            }
            var count = 0
            while (true) {
                val entry = server.pull(cursor) ?: break
                port.receive(entry.bytes)
                if (interruptPull) throw IOException()
                cursor = entry.next
                count++
            }
            return ExchangeResult(id, deliveryScope, if (outgoing == null) 0 else 1, count, morePending = outgoing != null)
        }
    }
}

class CursorProviderTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun independentQueuesReplayAndDestinationReplacement() = runBlocking {
        val server = Server()
        val transport = CursorDestination(server)
        var a = TestDevice(this, temp.newFolder(), "a")
        val b = TestDevice(this, temp.newFolder(), "b")
        try {
            val primary = a.open("one", "primary", transport)
            assertNull(primary.connect())
            val secondary = a.open("two", "secondary", CursorDestination(Server()))
            assertNull(secondary.connect())
            val read = CursorDestination(server)
            val join = b.open("reader", "primary", read)
            // An empty device joins the existing dataset without any question or code.
            assertNull(join.connect())
            val event = a.core.change(Address("favorites", "movie"), JsonPrimitive(true))
            val batch = a.ports.getValue("two").nextBatch()!!
            try { a.ports.getValue("one").confirmStored(batch.receipt); fail() }
            catch (e: SyncFailure) { assertEquals(SyncError.STALE_CHOICE, e.reason) }
            assertNull(exchangeOne(a.workers.getValue("two")).error)
            // Repeated confirmation from the original, still valid binding is idempotent.
            a.ports.getValue("two").confirmStored(batch.receipt)
            val oldPort = a.ports.getValue("one")
            val old = oldPort.nextBatch()!!
            transport.loseAck = true
            assertEquals(SyncError.OFFLINE, exchangeOne(a.workers.getValue("one")).error)
            assertNotNull(oldPort.nextBatch())
            assertNull(a.ports.getValue("two").nextBatch())
            a.runtime.shutdown()
            a = a.reopen(this)
            val reconnect = a.open("one", "primary", CursorDestination(server))
            assertTrue(reconnect.restore())
            assertNull(exchangeOne(a.workers.getValue("one")).error)
            assertEquals(2, server.feed.size)
            val active = a.ports.getValue("one")
            a.core.change(Address("favorites", "other"), JsonPrimitive(true))
            val obsolete = active.nextBatch()!!
            val replace = a.open("one", "another-account", CursorDestination(Server()))
            assertNull(replace.connect())
            for (port in listOf(active, a.ports.getValue("one"))) {
                try { port.confirmStored(obsolete.receipt); fail() } catch (e: SyncFailure) { assertEquals(SyncError.STALE_CHOICE, e.reason) }
            }
            try { oldPort.confirmStored(old.receipt); fail() } catch (e: SyncFailure) { assertEquals(SyncError.STALE_CHOICE, e.reason) }
            a.runtime.shutdown()
            read.interruptPull = true
            assertEquals(SyncError.OFFLINE, exchangeOne(b.workers.getValue("reader")).error)
            assertNull(read.cursor)
            read.interruptPull = false
            assertNull(exchangeOne(b.workers.getValue("reader")).error)
            assertEquals(event, b.core.snapshot().records.single())
            assertEquals(server.feed.last().next, read.cursor)
        } finally { a.runtime.shutdown(); b.runtime.shutdown() }
    }

    /** Owner rule 2026-11-23: no codes, no approvals. A question only when both sides hold user data. */
    @Test fun connectAsksOnlyWhenBothSidesHoldData() = runBlocking {
        val server = Server()
        val a = TestDevice(this, temp.newFolder(), "a")
        val b = TestDevice(this, temp.newFolder(), "b")
        val c = TestDevice(this, temp.newFolder(), "c")
        try {
            a.core.change(Address("favorites", "from-a"), JsonPrimitive(true))
            val first = a.open("drive", "account", CursorDestination(server))
            assertNull(first.connect()) // empty cloud: this TV's data are published
            b.core.change(Address("settings", "ui.reducedMotion"), JsonPrimitive(true)) // imported defaults only
            assertNull(b.open("drive", "account", CursorDestination(server)).connect())
            assertEquals(setOf("from-a"), b.core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity }.toSet())
            assertNull(b.open("drive", "account", CursorDestination(server)).connect()) // re-login resumes silently
            c.core.change(Address("favorites", "from-c"), JsonPrimitive(true))
            val third = c.open("drive", "account", CursorDestination(server))
            val choice = third.connect()
            assertNotNull(choice)
            assertTrue(choice!!.cloudExists)
            third.confirm(choice, useRemote = true)
            assertEquals(listOf("from-a"), c.core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
        } finally { a.runtime.shutdown(); b.runtime.shutdown(); c.runtime.shutdown() }
    }
}

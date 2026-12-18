package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.sync.testing.TestDevice
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The real provider, dataset and core over a synthetic Graph: no Microsoft account. */
class OneDriveDatasetTest {
    @get:Rule val temp = TemporaryFolder()

    private class Cloud(val server: MockWebServer, val graph: FakeGraph) {
        suspend fun provider(): OneDriveProvider {
            val vault = MemoryVault(OAuthGrant("client", "credential", "access", "refresh", Long.MAX_VALUE))
            return OneDriveProvider(OkHttpClient(), "client", vault, authority = server.url("/"), graph = graph.api)
                .also { it.restore() }
        }
        suspend fun destination() = provider().destination("credential")
    }
    private fun cloud(block: suspend CoroutineScope.(Cloud) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val graph = FakeGraph(server)
            server.dispatcher = graph
            block(Cloud(server, graph))
        }
    }
    private suspend fun TestDevice.edit(id: String) = core.change(Address("favorites", id), JsonPrimitive(true))
    private suspend fun TestDevice.favorites() = core.snapshot().records
        .filter { it.address.section == "favorites" && it.action == "put" }.map { it.address.entity }.toSet()
    private suspend fun TestDevice.drain(route: String) {
        do { val result = workers.getValue(route).exchange(); assertNull(result.error) } while (result.morePending)
    }

    @Test fun secondTvReceivesDataAfterTheSenderIsGone() = cloud { cloud ->
        val first = TestDevice(this, temp.newFolder(), "first")
        val second = TestDevice(this, temp.newFolder(), "second")
        try {
            first.edit("before")
            assertNull(first.open("onedrive", "account", cloud.destination()).connect())
            first.edit("after")
            first.drain("onedrive")
            first.runtime.shutdown()
            // A TV without user data takes the stored set silently, including later device publications.
            assertNull(second.open("onedrive", "account", cloud.destination()).connect())
            second.drain("onedrive")
            assertEquals(setOf("before", "after"), second.favorites())
            assertTrue(cloud.graph.folders.keys.containsAll(listOf("b2-heads", "b2-first")))
            assertFalse(cloud.graph.folders.keys.any { it.startsWith("plasma-packet-v2-") })
        } finally { second.runtime.shutdown() }
    }

    @Test fun bothSidesWithDataAskAndEitherAnswerReplacesTheOther() = cloud { cloud ->
        val owner = TestDevice(this, temp.newFolder(), "owner")
        val keeps = TestDevice(this, temp.newFolder(), "keeps")
        val takes = TestDevice(this, temp.newFolder(), "takes")
        try {
            owner.edit("cloud")
            val ownerRoute = owner.open("onedrive", "account", cloud.destination())
            assertNull(ownerRoute.connect())

            takes.edit("local-1")
            val takeRoute = takes.open("onedrive", "account", cloud.destination())
            val takeChoice = checkNotNull(takeRoute.connect())
            assertEquals(setOf("local-1"), takes.favorites())
            takeRoute.confirm(takeChoice, useRemote = true)
            assertEquals(setOf("cloud"), takes.favorites())

            keeps.edit("local-2")
            val keepRoute = keeps.open("onedrive", "account", cloud.destination())
            keepRoute.confirm(checkNotNull(keepRoute.connect()), useRemote = false)
            // Owner decision 2026-12-10 (variant C): «keep this TV's data» on a NON-EMPTY cloud
            // moves the cloud to a NEW GROUP (the switching TV's local group). The owner now sees a
            // foreign group: its worker asks (INITIAL_CHOICE_REQUIRED) — no silent replacement.
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, owner.workers.getValue("onedrive").exchange().error)
            // The owner answers: take the cloud; the chosen set replaces the owner's set.
            ownerRoute.confirm(checkNotNull(ownerRoute.preview()), useRemote = true)
            owner.drain("onedrive")
            assertEquals(setOf("local-2"), owner.favorites())
        } finally { listOf(owner, keeps, takes).forEach { it.runtime.shutdown() } }
    }

    @Test fun aLinkedEmptyTvStillAsksWhenAnotherTvSwitchesGroups() = cloud { cloud ->
        val first = TestDevice(this, temp.newFolder(), "first")
        val second = TestDevice(this, temp.newFolder(), "second")
        try {
            val firstRoute = first.open("onedrive", "account", cloud.destination())
            assertNull(firstRoute.connect())
            val secondRoute = second.open("onedrive", "account", cloud.destination())
            assertNull(secondRoute.connect())
            val previous = second.core.datasetIdentity()
            first.edit("first-favorite")
            first.drain("onedrive")
            firstRoute.confirm(firstRoute.preview(), useRemote = false)

            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, second.workers.getValue("onedrive").exchange().error)
            assertFalse(secondRoute.acceptForeignGroupIfProven())
            val prompt = requireNotNull(secondRoute.connect())
            assertEquals(previous, second.core.datasetIdentity())
            assertTrue(second.favorites().isEmpty())
            secondRoute.confirm(prompt, useRemote = true)
            assertEquals(setOf("first-favorite"), second.favorites())
            assertEquals(first.core.datasetIdentity(), second.core.datasetIdentity())
        } finally { listOf(first, second).forEach { it.runtime.shutdown() } }
    }

    @Test fun outageKeepsItsOwnQueueWhileAnotherRouteDelivers() = cloud { cloud ->
        val device = TestDevice(this, temp.newFolder(), "tv")
        val other = FakeStorage()
        try {
            assertNull(device.open("onedrive", "account", cloud.destination()).connect())
            assertNull(device.open("second", "other", other.dataset()).connect())
            device.edit("both")
            cloud.graph.intercept = { request -> reply(code = 503).takeIf { request.method == "PUT" } }
            assertEquals(SyncError.OFFLINE, device.workers.getValue("onedrive").exchange().error)
            val delivered = device.workers.getValue("second").exchange()
            assertNull(delivered.error)
            assertEquals(1, delivered.uploaded)
            cloud.graph.intercept = { null }
            val recovered = device.workers.getValue("onedrive").exchange()
            assertNull(recovered.error)
            assertEquals(1, recovered.uploaded)
            assertEquals(0, device.workers.getValue("onedrive").exchange().uploaded)
            val fresh = TestDevice(this, temp.newFolder(), "fresh")
            try {
                assertNull(fresh.open("onedrive", "account", cloud.destination()).connect())
                assertEquals(setOf("both"), fresh.favorites())
            } finally { fresh.runtime.shutdown() }
        } finally { device.runtime.shutdown() }
    }

    private class FakeStorage {
        private val folders = mutableMapOf<String, LinkedHashMap<String, ByteArray>>()
        fun objects(name: String) = object : ObjectStorage {
            private val files get() = folders.getOrPut(name) { linkedMapOf() }
            override suspend fun list() = files.keys.toList()
            override suspend fun get(id: String) = files.getValue(id)
            override suspend fun put(name: String, bytes: ByteArray) = random().also { files[it] = bytes }
            override suspend fun delete(id: String) { files.remove(id) }
        }
        fun dataset() = CloudFolderDestination(::objects, {})
    }
}

package app.plasmatv.providers.sync.yandexdisk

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

/** The real provider, dataset and core over a synthetic Disk: no Yandex account. */
class YandexDiskDatasetTest {
    @get:Rule val temp = TemporaryFolder()

    private class Cloud(val server: MockWebServer, val disk: FakeDisk) {
        suspend fun destination(): SyncDestination {
            val vault = MemoryVault(OAuthGrant("client", "credential", "access", "refresh", Long.MAX_VALUE))
            return YandexDiskProvider(OkHttpClient(), "client", "secret", vault, MemoryFile(), "Plasma TV",
                authority = server.url("/"), disk = disk.api).also { it.restore() }.destination("credential")
        }
    }
    private fun cloud(block: suspend CoroutineScope.(Cloud) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val disk = FakeDisk(server)
            server.dispatcher = disk
            block(Cloud(server, disk))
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
            assertNull(first.open("yandex", "account", cloud.destination()).connect())
            first.edit("after")
            first.drain("yandex")
            first.runtime.shutdown()
            // A TV without user data takes the stored set silently, including later device publications.
            assertNull(second.open("yandex", "account", cloud.destination()).connect())
            second.drain("yandex")
            assertEquals(setOf("before", "after"), second.favorites())
            assertTrue(cloud.disk.folders.keys.containsAll(listOf("b2-heads", "b2-first")))
            assertFalse(cloud.disk.folders.keys.any { it.startsWith("plasma-packet-v2-") })
        } finally { second.runtime.shutdown() }
    }

    @Test fun bothSidesWithDataAskAndEitherAnswerReplacesTheOther() = cloud { cloud ->
        val owner = TestDevice(this, temp.newFolder(), "owner")
        val keeps = TestDevice(this, temp.newFolder(), "keeps")
        val takes = TestDevice(this, temp.newFolder(), "takes")
        try {
            owner.edit("cloud")
            val ownerRoute = owner.open("yandex", "account", cloud.destination())
            assertNull(ownerRoute.connect())

            takes.edit("local-1")
            val takeRoute = takes.open("yandex", "account", cloud.destination())
            val takeChoice = checkNotNull(takeRoute.connect())
            assertEquals(setOf("local-1"), takes.favorites())
            takeRoute.confirm(takeChoice, useRemote = true)
            assertEquals(setOf("cloud"), takes.favorites())

            keeps.edit("local-2")
            val keepRoute = keeps.open("yandex", "account", cloud.destination())
            keepRoute.confirm(checkNotNull(keepRoute.connect()), useRemote = false)
            // Owner decision 2026-12-10 (variant C): «keep this TV's data» on a NON-EMPTY cloud
            // moves the cloud to a NEW GROUP (the switching TV's local group). The owner now sees a
            // foreign group: its worker asks (INITIAL_CHOICE_REQUIRED) — no silent replacement.
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, owner.workers.getValue("yandex").exchange().error)
            // The owner answers: take the cloud; the chosen set replaces the owner's set.
            ownerRoute.confirm(checkNotNull(ownerRoute.preview()), useRemote = true)
            owner.drain("yandex")
            assertEquals(setOf("local-2"), owner.favorites())
        } finally { listOf(owner, keeps, takes).forEach { it.runtime.shutdown() } }
    }

    @Test fun outageKeepsItsOwnQueueWhileAnotherRouteDelivers() = cloud { cloud ->
        val device = TestDevice(this, temp.newFolder(), "tv")
        val other = FakeStorage()
        try {
            assertNull(device.open("yandex", "account", cloud.destination()).connect())
            assertNull(device.open("second", "other", other.dataset()).connect())
            device.edit("both")
            cloud.disk.intercept = { request -> reply(code = 503).takeIf { request.method == "PUT" } }
            assertEquals(SyncError.OFFLINE, device.workers.getValue("yandex").exchange().error)
            val delivered = device.workers.getValue("second").exchange()
            assertNull(delivered.error)
            assertEquals(1, delivered.uploaded)
            cloud.disk.intercept = { null }
            val recovered = device.workers.getValue("yandex").exchange()
            assertNull(recovered.error)
            assertEquals(1, recovered.uploaded)
            assertEquals(0, device.workers.getValue("yandex").exchange().uploaded)
            val fresh = TestDevice(this, temp.newFolder(), "fresh")
            try {
                assertNull(fresh.open("yandex", "account", cloud.destination()).connect())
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

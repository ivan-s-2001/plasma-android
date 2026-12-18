package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.*
import app.plasmatv.sync.testing.TestDevice
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okio.ByteString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlasmaSyncDatasetTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun competingPublicationsOnlyCommitTheFirstHead() = runBlocking {
        MockWebServer().use { server ->
            val responses = DatasetResponses(server)
            val first = TestDevice(this, temp.newFolder(), "first")
            val second = TestDevice(this, temp.newFolder(), "second")
            try {
                val firstDataset = responses.destination()
                val secondDataset = responses.destination()
                val staged = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val delayed = object : SyncDestination by secondDataset {
                    override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String =
                        secondDataset.stage(publication, progress).also { staged.complete(Unit); resume.await() }
                }
                val firstRoute = first.open("plasma-sync", "s", manual(firstDataset))
                val secondRoute = second.open("plasma-sync", "s", manual(delayed))
                val firstChoice = firstRoute.preview()
                val secondChoice = secondRoute.preview()
                val losingIdentity = second.core.datasetIdentity()
                withTimeout(10_000) {
                    val competing = async {
                        expectFailure(SyncError.STALE_CHOICE) { secondRoute.confirm(secondChoice, useRemote = false) }
                    }
                    staged.await()
                    firstRoute.confirm(firstChoice, useRemote = false)
                    val winner = firstDataset.inspect()!!
                    resume.complete(Unit)
                    competing.await()
                    println("COMPETING revisions=${responses.commitRevisions()} bodies=${responses.commitBodies().map { it.toString().take(80) }}")
                    assertEquals("first", winner.group)
                    assertEquals(winner, secondDataset.inspect())
                    assertEquals(losingIdentity, second.core.datasetIdentity())
                    assertFalse(second.workers.containsKey("plasma-sync"))
                    assertEquals(listOf(7L, 7L), responses.commitRevisions())
                }
            } finally {
                first.runtime.shutdown()
                second.runtime.shutdown()
            }
        }
    }

    /** Решение владельца 2026-12-10 (вариант C) + контракт PS-GROUP: смена набора на Plasma Sync
      *  публикуется ПОТОМКОМ (parent = текущая голова) в новой группе. Сервер по новому контракту
      *  (parent == head + CAS, group может отличаться) принимает смену: облако переходит в новую
      *  группу, данные ТВ остаются, связь в силе, пустой ТВ молча берёт переведённый набор. */
    @Test fun theNewPlasmaContractAcceptsTheNewGroupSwitchAsADescendant() = runBlocking {
        MockWebServer().use { server ->
            val responses = DatasetResponses(server, newGroupContract = true)
            val seed = TestDevice(this, temp.newFolder(), "cloud-home")
            val tv1 = TestDevice(this, temp.newFolder(), "tv-home")
            val receiver = TestDevice(this, temp.newFolder(), "receiver")
            try {
                assertNull(seed.open("plasma-sync", "s", manual(responses.destination())).connect())
                val seedGeneration = requireNotNull(responses.destination().inspect()).generation

                tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
                val tv1Route = tv1.open("plasma-sync", "s", manual(responses.destination()))
                val choice = checkNotNull(tv1Route.connect())
                tv1Route.confirm(choice, useRemote = false)

                val head = requireNotNull(responses.destination().inspect())
                assertEquals("the cloud moved to the new group", "tv-home", head.group)
                assertEquals("the switch is a descendant of the old head", seedGeneration, head.parent)
                assertEquals("the local group switched", "tv-home", tv1.core.datasetIdentity().first)
                assertTrue("the TV kept its data",
                    tv1.core.snapshot().records.any { it.address.entity == "tv1-title" })
                // Пустой ТВ молча берёт переведённый набор — данные доехали до облака.
                assertNull(receiver.open("plasma-sync", "s", manual(responses.destination())).connect())
                assertTrue("the switched set is served by the cloud",
                    receiver.core.snapshot().records.any { it.address.entity == "tv1-title" })
            } finally {
                seed.runtime.shutdown(); tv1.runtime.shutdown(); receiver.runtime.shutdown()
            }
        }
    }

    /** Решение владельца 2026-12-10 (вариант C): СТАРЫЙ сервер Plasma Sync отвергает смену в новую
      *  группу (потомок с чужой group — ErrGenerationConflict, 409). Локальные данные и связь целы,
      *  облако не тронуто; намерение остаётся в ссылке — повтор даёт тот же конфликт (без цикла и без
      *  молчаливой замены). Подсказка «обновить сервер» и статус FAILED с «Повторить» — уровень UI. */
    @Test fun theOldPlasmaContractRefusesTheNewGroupSwitchAndKeepsDataAndLink() = runBlocking {
        MockWebServer().use { server ->
            val responses = DatasetResponses(server) // старый контракт (по умолчанию)
            val seed = TestDevice(this, temp.newFolder(), "cloud-home")
            val tv1 = TestDevice(this, temp.newFolder(), "tv-home")
            try {
                assertNull(seed.open("plasma-sync", "s", manual(responses.destination())).connect())
                val seedGeneration = requireNotNull(responses.destination().inspect()).generation

                tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
                val tv1Route = tv1.open("plasma-sync", "s", manual(responses.destination()))
                val choice = checkNotNull(tv1Route.connect())
                expectFailure(SyncError.GENERATION_CONFLICT) { tv1Route.confirm(choice, useRemote = false) }

                assertEquals("the local group is unchanged", "tv-home", tv1.core.datasetIdentity().first)
                assertEquals("the local generation is unchanged", "initial-tv-home", tv1.core.datasetIdentity().second)
                assertTrue("the TV kept its data",
                    tv1.core.snapshot().records.any { it.address.entity == "tv1-title" })
                val head = requireNotNull(responses.destination().inspect())
                assertEquals("the cloud still serves the old group", "cloud-home", head.group)
                assertEquals("the cloud head is unchanged", seedGeneration, head.generation)
                val rejectedCommits = responses.commitBodies().size
                // Restart exposes the saved failure. The explicit retry owns the next attempt.
                expectFailure(SyncError.GENERATION_CONFLICT) {
                    tv1.open("plasma-sync", "s", manual(responses.destination())).restore()
                }
                assertEquals("restoring a rejected intent does not send another commit", rejectedCommits,
                    responses.commitBodies().size)
                expectFailure(SyncError.GENERATION_CONFLICT) { tv1Route.answerGroup(head.group, useRemote = false) }
                assertEquals(rejectedCommits + 1, responses.commitBodies().size)
                assertEquals("the retry kept the local generation", "initial-tv-home", tv1.core.datasetIdentity().second)
                assertTrue("the retry kept the data",
                    tv1.core.snapshot().records.any { it.address.entity == "tv1-title" })

                tv1Route.answerGroup(head.group, useRemote = true)
                val commits = responses.commitBodies()
                assertEquals("only the chosen server direction was sent", rejectedCommits + 2, commits.size)
                assertNotEquals("the alternative used a different staging", commits[rejectedCommits]["staging"], commits.last()["staging"])
                assertEquals(head.group, tv1.core.datasetIdentity().first)
                assertTrue(tv1Route.linked())
            } finally {
                seed.runtime.shutdown(); tv1.runtime.shutdown()
            }
        }
    }

    @Test fun lostCommitAckIsRecoveredAfterRestartUsingTheSameStaging() = runBlocking {
        MockWebServer().use { server ->
            val responses = DatasetResponses(server, dropFirstCommitAck = true)
            var device = TestDevice(this, temp.newFolder(), "sender")
            try {
                val selected = device.core.change(Address("favorites", "before"), JsonPrimitive(true))
                val route = device.open("plasma-sync", "s", manual(responses.destination()))
                val choice = route.preview()
                expectFailure(SyncError.OFFLINE) { route.confirm(choice, useRemote = false) }
                val later = device.core.change(Address("favorites", "after"), JsonPrimitive(true))
                device.runtime.shutdown()
                device = device.reopen(this)
                assertTrue(device.open("plasma-sync", "s", manual(responses.destination())).restore())
                val commits = responses.commitBodies()
                assertEquals(2, commits.size)
                assertEquals(commits[0]["staging"], commits[1]["staging"])
                assertEquals(commits[0]["blockCount"], commits[1]["blockCount"])
                assertEquals(setOf(selected.id, later.id), device.core.snapshot().records.map { it.id }.toSet())
                val port = device.ports.getValue("plasma-sync")
                val batch = syncJson.decodeFromString<Packet>(port.nextBatch()!!.bytes.decodeToString())
                assertEquals(listOf(later.id), batch.events.map { it.id })
            } finally {
                device.runtime.shutdown()
            }
        }
    }

    @Test fun interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence() = runBlocking {
        MockWebServer().use { server ->
            val responses = DatasetResponses(server)
            val device = TestDevice(this, temp.newFolder(), "receiver")
            val stored = MemoryPacketCursorStore()
            var interruptSave = true
            val cursors = object : PacketCursorStore by stored {
                override suspend fun save(serverId: String, cursor: PacketCursor) {
                    if (interruptSave) throw IOException("interrupted cursor write")
                    stored.save(serverId, cursor)
                }
            }
            try {
                assertNull(device.open("plasma-sync", "s", manual(responses.destination(cursors))).connect())
                val cut = responses.destination().inspect()!!
                val event = Event("peer:1", cut.generation, Address("favorites", "movie"),
                    Stamp(0, ""), Stamp(1, "peer"), value = JsonPrimitive(true))
                responses.addPacket(Packet(group = cut.group, generation = cut.generation, events = listOf(event)))
                val worker = device.workers.getValue("plasma-sync")
                assertEquals(SyncError.OFFLINE, worker.exchange().error)
                assertNull(stored.load("s"))
                interruptSave = false
                assertEquals(1, worker.exchange().downloaded)
                val seq = cut.version.toLong() + 1
                assertEquals(PacketCursor(cut.generation, seq), stored.load("s"))
                assertEquals(0, worker.exchange().downloaded)
                assertEquals(listOf("0", "0", seq.toString()), responses.packetQueries().map { it.queryParameter("after") })
                assertTrue(responses.packetQueries().all { it.queryParameter("excludeOwn") == "true" })
                assertEquals(1, device.core.snapshot().records.count { it.id == event.id })
            } finally {
                device.runtime.shutdown()
            }
        }
    }

    @Test fun packetBeyondCutIsRejectedBeforeDelivery() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.reply("""{"protocols":[1]}""")
            server.reply("""{"serverId":"s","items":[{"seq":3,"packet":{}}],"next":null}""")
            val dataset = PlasmaSyncDataset(syncClient(server), "s", MemoryPacketCursorStore())
            val cut = RemoteCut("group", "gen", null, 1, emptySet(), "2", "")
            expectFailure(SyncError.INVALID_DATA) {
                dataset.readPackets(cut) { fail("Packet beyond the inspected revision reached the receiver") }
            }
        }
    }

    @Test fun generationCannotInjectQueryDelimitersIntoPacketRequest() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.reply("""{"protocols":[1]}""")
            server.reply("""{"serverId":"s","items":[],"next":null}""")
            val dataset = PlasmaSyncDataset(syncClient(server), "s", MemoryPacketCursorStore())
            val cut = RemoteCut("group", "gen?after=10", null, 1, emptySet(), "2", "")
            expectFailure(SyncError.INVALID_DATA) { dataset.readPackets(cut) { fail() } }
            assertEquals(0, server.requestCount)
        }
    }

    private fun manual(destination: SyncDestination) = object : SyncDestination by destination {
        override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider {
            val worker = destination.connect(routeId, port, wake)
            return object : SyncProvider by worker { override val requiresNetwork = true }
        }
    }

    private class DatasetResponses(private val server: MockWebServer, private var dropFirstCommitAck: Boolean = false,
        private val newGroupContract: Boolean = false) : Dispatcher() {
        private var revision = 7L
        private var head: JsonElement = JsonNull
        private val stagings = linkedMapOf<String, JsonObject>()
        private val blocks = mutableMapOf<String, ByteString>()
        private val commits = mutableListOf<JsonObject>()
        private val queries = mutableListOf<HttpUrl>()
        private val packets = linkedMapOf<Long, JsonElement>()

        init {
            server.dispatcher = this
            server.start()
        }

        fun destination(cursors: PacketCursorStore = MemoryPacketCursorStore()): PlasmaSyncDataset {
            val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
            return PlasmaSyncDataset(PlasmaSyncClient(http, server.url("/").toString(), { UUID.randomUUID().toString() }), "s", cursors)
        }

        @Synchronized fun commitBodies() = commits.toList()
        fun commitRevisions() = commitBodies().map { it.getValue("expectedRevision").jsonPrimitive.long }
        @Synchronized fun packetQueries() = queries.toList()
        @Synchronized fun addPacket(packet: Packet) {
            packets[++revision] = syncJson.encodeToJsonElement(Packet.serializer(), packet)
        }

        @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.pathSegments
            return when {
                path == listOf("v1", "info") -> json("""{"protocols":[1]}""")
                path == listOf("v1", "dataset") -> cut()
                path == listOf("v1", "stagings") -> {
                    val stage = "stage-${stagings.size}"
                    stagings[stage] = request.jsonBody()
                    json("""{"serverId":"s","staging":"$stage"}""")
                }
                path == listOf("v1", "dataset", "head") -> publish(request.jsonBody())
                path.getOrNull(3) == "blocks" -> when (request.method) {
                    "PUT" -> { blocks[request.url.encodedPath] = request.body!!; json("{}") }
                    "GET" -> MockResponse.Builder().body(okio.Buffer().write(blocks.getValue(request.url.encodedPath))).build()
                    else -> MockResponse(405)
                }
                path.getOrNull(3) == "packets" -> {
                    queries += request.url
                    val after = request.url.queryParameter("after")!!.toLong()
                    val upTo = request.url.queryParameter("upTo")!!.toLong()
                    val items = packets.filterKeys { it in (after + 1)..upTo }.map { (seq, packet) ->
                        obj("seq" to JsonPrimitive(seq), "packet" to packet)
                    }
                    json("""{"serverId":"s","items":${JsonArray(items)},"next":null}""")
                }
                else -> MockResponse(404)
            }
        }

        private fun publish(commit: JsonObject): MockResponse {
            commits += commit
            val stage = commit.getValue("staging")
            val current = head as? JsonObject
            if (current?.get("staging") == stage && current["blockCount"] == commit["blockCount"]) return cut()
            if (commit.getValue("expectedRevision").jsonPrimitive.long != revision)
                return json("""{"code":"revision_mismatch"}""", 412)
            // Step 4 of the server contract (repository.go Commit): the parent must continue the
            // current head; a first publication requires an empty server and no parent. The OLD
            // contract also requires the SAME group. The PS-GROUP contract (separate server task)
            // lets the group differ when parent == head and the CAS passed.
            val stagingBody = stagings.getValue(stage.jsonPrimitive.content)
            val parent = stagingBody["parent"].stringOrNull()
            if (current == null) {
                if (parent != null) return json("""{"code":"generation_conflict"}""", 409)
            } else {
                val parentOk = parent == current["generation"].stringOrNull()
                val groupOk = newGroupContract || stagingBody["group"].stringOrNull() == current["group"].stringOrNull()
                if (!parentOk || !groupOk) return json("""{"code":"generation_conflict"}""", 409)
            }
            head = JsonObject(stagingBody + mapOf(
                "staging" to stage, "blockCount" to commit.getValue("blockCount"), "ancestors" to JsonArray(emptyList())))
            revision++
            if (dropFirstCommitAck) {
                dropFirstCommitAck = false
                return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            }
            return cut()
        }

        private fun JsonElement?.stringOrNull(): String? = this?.takeUnless { it == JsonNull }?.jsonPrimitive?.content

        private fun cut() = json("""{"serverId":"s","revision":$revision,"head":$head}""")
        private fun json(body: String, status: Int = 200) = MockResponse.Builder().code(status).body(body).build()
        private fun RecordedRequest.jsonBody() = syncJson.parseToJsonElement(body!!.utf8()).jsonObject
    }
}

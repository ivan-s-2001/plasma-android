package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureTimeMillis

class ProductB2ReliabilityTest {
    @Test fun `production B2 converges on every TV and both independent clouds`() = runBlocking {
        val onlySeed = System.getenv("PLASMA_SYNC_SIM_PRODUCT_SEED")?.toInt()
        val seeds = onlySeed?.let { it..it } ?: (0 until SEED_COUNT)
        var permittedLosses = 0
        val elapsed = measureTimeMillis {
            for (seed in seeds) {
                val simulation = Simulation(seed)
                val product = ProductB2System(this, simulation)
                try {
                    product.start()
                    simulation.run(product)
                    product.verify()
                    permittedLosses += simulation.oracle.permittedLosses()
                } catch (e: Exception) {
                    throw AssertionError(simulation.trace(), e)
                } catch (e: AssertionError) {
                    throw AssertionError(simulation.trace(), e)
                } finally {
                    product.close()
                }
            }
        }
        println("Product B2 seeds=${seeds.count()} elapsedMs=$elapsed permittedUnsentBeforeReinstall=$permittedLosses")
    }
}

private class ProductB2System(private val scope: CoroutineScope, private val sim: Simulation) : Simulation.System {
    private val devices = mutableMapOf<Int, Device>()
    private val schedule = Random(sim.seed xor 0x1c4a)
    private var active: Simulation.Tv? = null
    private var interleaving = false

    private val clouds = cloudNames.associateWith { cloud ->
        FakeCloud({ sim.step }, sim::putFault, before = { _, file -> cloudCheckpoint(cloud, file, true) },
            after = { _, file -> cloudCheckpoint(cloud, file, false) },
            stored = { _, bytes ->
                val physicalCopy = object : ObjectStorage {
                    override suspend fun get(id: String) = bytes
                    override suspend fun list() = error("oracle reads only the written object")
                    override suspend fun put(name: String, bytes: ByteArray) = error("read-only")
                    override suspend fun delete(id: String) = error("read-only")
                }
                val stored = CloudFileWire.read(physicalCopy, "written")
                stored.records.forEach { sim.oracle.sent(it.changed.version()) }
            }, note = { sim.note("$cloud $it") })
    }

    private class Disk(device: String) : SyncStore {
        val state = SyncState(GROUP, device, GENERATION)
        override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
    }

    private inner class Device(val disk: Disk, clock: () -> Long) {
        val core = SyncCore(disk, clock = clock)
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        }).apply { onNetworkChanged(false) }
        val ports = mutableMapOf<String, CloudRegisterPort>()
        val exchanges = mutableMapOf<String, CloudPublications>()

        suspend fun connect(cloud: String) {
            val links = mutableMapOf<String, String>()
            val destination = object : SyncDestination {
                override val fileGroups = true
                override suspend fun inspect() = RemoteCut(GROUP, GENERATION, null, 1, emptySet(), "sim", "sim")
                override suspend fun block(cut: RemoteCut, index: Int) = error("same group")
                override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit,
                    receive: suspend (ByteArray) -> Unit) = error("B2")
                override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit) =
                    error("same group")
                override suspend fun commit(expectedVersion: String?, staged: String) = error("same group")
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider {
                    val bound = port.cloudRegisters()
                    ports[cloud] = object : CloudRegisterPort by bound {
                        override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long): Long {
                            return bound.reserve(expected, visibleNumber).also { killPoint("after reservation") }
                        }
                    }
                    return object : SyncProvider {
                        override val id = routeId
                        override suspend fun exchange() = error("run by the simulator")
                    }
                }
            }
            val connections = SyncConnections(runtime, object : ProviderLinkStore {
                override suspend fun read(providerId: String) = links[providerId]
                override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }, mapOf("sim" to { destination }))
            check(connections.open("sim", cloud, cloud).connect() == null)
        }

        suspend fun exchange(cloud: String, readOnly: Boolean = false) {
            if (cloud !in ports) connect(cloud)
            val engine = exchanges.getOrPut(cloud) {
                CloudPublications(GROUP, disk.state.device, clouds.getValue(cloud), ports.getValue(cloud))
            }
            engine.exchange(readOnly = readOnly)
        }

        fun values() = disk.state.records.associate { event ->
            event.address.entity to SavedEdit(Edit(event.address.entity, event.value?.jsonPrimitive?.contentOrNull),
                event.changed.version())
        }
    }

    fun start() {
        sim.tvs.forEach { tv -> devices[tv.slot] = Device(Disk(tv.id)) { sim.clock(tv) } }
    }

    private fun killPoint(where: String) {
        if (sim.chance(340)) {
            sim.note("${active?.id} process died at $where")
            throw ProcessKilled()
        }
    }

    private suspend fun cloudCheckpoint(cloud: String, file: String, before: Boolean) {
        killPoint("$cloud ${if (before) "before" else "after"} I/O $file")
        val tv = active ?: return
        if (!before || interleaving || !sim.racing || schedule.nextInt(300) != 0) return
        val peers = sim.tvs.filter { it.slot != tv.slot && sim.online(it) }
        if (peers.isEmpty()) return
        interleaving = true
        try { exchange(peers.random(schedule), cloud) } finally { interleaving = false }
    }

    private suspend fun on(tv: Simulation.Tv, action: suspend (Device) -> Unit) {
        val previous = active
        active = tv
        try {
            action(devices.getValue(tv.slot))
        } catch (_: ProcessKilled) {
            restart(tv, reinstall = false)
        } catch (failure: SyncFailure) {
            sim.note("${tv.id} exchange ${failure.reason}")
            if (!sim.racing) throw failure
        } finally {
            active = previous
        }
    }

    override suspend fun edit(tv: Simulation.Tv, edit: Edit) = on(tv) { device ->
        killPoint("before edit")
        val event = device.core.change(Address("favorites", edit.key), edit.value?.let(::JsonPrimitive),
            delete = edit.value == null)
        sim.oracle.save(SavedEdit(edit, event.changed.version()))
        killPoint("after edit")
    }

    override suspend fun exchange(tv: Simulation.Tv, cloud: String) = on(tv) { it.exchange(cloud) }

    override suspend fun restart(tv: Simulation.Tv, reinstall: Boolean) {
        val old = devices.getValue(tv.slot)
        if (reinstall) {
            old.runtime.shutdown()
            devices[tv.slot] = Device(Disk(tv.id)) { sim.clock(tv) }
        } else {
            old.exchanges.clear()
        }
    }

    suspend fun verify() {
        val expected = sim.oracle.expected()
        for (device in devices.values) assertEquals(device.disk.state.device, expected, device.values())
        for (cloud in cloudNames) {
            val fresh = Device(Disk("observer")) { 1 }
            try {
                fresh.exchange(cloud, readOnly = true)
                assertEquals(cloud, expected, fresh.values())
            } finally {
                fresh.runtime.shutdown()
            }
        }
    }

    suspend fun close() {
        devices.values.forEach { it.runtime.shutdown() }
    }

    private fun Stamp.version() = Version(timeMs, device)

    private companion object {
        const val GROUP = "simulation"
        const val GENERATION = "sim-group"
    }
}

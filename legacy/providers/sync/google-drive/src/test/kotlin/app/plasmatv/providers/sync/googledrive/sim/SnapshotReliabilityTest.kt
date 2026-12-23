package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random
import kotlin.system.measureTimeMillis

class SnapshotReliabilityTest {
    @Test fun `both clouds and every TV converge to the independent operation history`() = runBlocking {
        checkConvergence(b2 = false)
    }

    @Test fun `both clouds and every TV converge using deltas`() = runBlocking {
        checkConvergence(b2 = true)
    }

    private suspend fun checkConvergence(b2: Boolean) {
        val scheme = if (b2) "B2" else "B"
        val onlySeed = System.getenv("PLASMA_SYNC_SIM_${scheme}_SEED")?.toInt()
        val seeds = onlySeed?.let { it..it } ?: (0 until SEED_COUNT)
        var permittedLosses = 0
        var collected = 0
        val elapsed = measureTimeMillis {
            for (seed in seeds) {
                val simulation = Simulation(seed)
                val system = SnapshotSystem(simulation, b2)
                try {
                    simulation.run(system)
                    system.verify()
                    permittedLosses += simulation.oracle.permittedLosses()
                    collected += system.collected
                } catch (e: Exception) {
                    throw AssertionError(simulation.trace(), e)
                } catch (e: AssertionError) {
                    throw AssertionError(simulation.trace(), e)
                }
            }
        }
        println("$scheme seeds=${seeds.count()} elapsedMs=$elapsed permittedUnsentBeforeReinstall=$permittedLosses orphanFilesRemoved=$collected")
    }
}

private class SnapshotSystem(private val sim: Simulation, private val b2: Boolean) : Simulation.System {
    private data class Process(val id: String, val disk: SnapshotDevice.Disk, val device: SnapshotDevice)
    private val wire = SnapshotWire()
    private val schedule = Random(sim.seed xor 0x1c4a)
    private val retired = mutableSetOf<String>()
    private val machines = sim.tvs.associate { it.slot to machine(it, SnapshotDevice.Disk()) }.toMutableMap()
    private var active: Simulation.Tv? = null
    private var interleaving = false
    var collected = 0
        private set

    private val clouds = cloudNames.associateWith { name ->
        FakeCloud({ sim.step }, sim::putFault, before = { _, file -> cloudCheckpoint(name, file, true) },
            after = { _, file -> cloudCheckpoint(name, file, false) },
            stored = { _, bytes ->
                val records = checkNotNull(wire.decode(bytes)) { "A writer published unreadable bytes" }.records
                for (record in records) sim.oracle.sent(record.version)
            }, note = { sim.note("$name $it") },
            integrity = if (b2 && name == cloudNames.first()) ({ FakeCloud.Integrity.of(it) }) else null)
    }

    private fun machine(tv: Simulation.Tv, disk: SnapshotDevice.Disk): Process {
        val device = SnapshotDevice(tv.id, disk, wire, checkpoint = { killPoint("local state") },
            localSave = { record -> sim.oracle.save(record.saved()) }, b2 = b2)
        return Process(tv.id, disk, device)
    }

    private fun Register.saved() = SavedEdit(Edit(key, value?.jsonPrimitive?.contentOrNull), version)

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

    private suspend fun on(tv: Simulation.Tv, operation: suspend (SnapshotDevice) -> Unit) {
        val previous = active
        active = tv
        try {
            operation(machines.getValue(tv.slot).device)
        } catch (_: ProcessKilled) {
            restart(tv, reinstall = false)
        } catch (e: SyncFailure) {
            sim.note("${tv.id} cloud operation ${e.reason}")
            if (!sim.racing) throw e
        } finally {
            active = previous
        }
    }

    override suspend fun edit(tv: Simulation.Tv, edit: Edit) = on(tv) { it.edit(edit) }

    override suspend fun exchange(tv: Simulation.Tv, cloud: String) = on(tv) {
        it.exchange(cloud, clouds.getValue(cloud))
    }

    override suspend fun maintain(tv: Simulation.Tv, cloud: String) = on(tv) {
        if (retired.isEmpty()) return@on
        val storage = clouds.getValue(cloud)
        collected += it.collectRetired(cloud, storage, retired)
    }

    override suspend fun restart(tv: Simulation.Tv, reinstall: Boolean) {
        val old = machines.getValue(tv.slot)
        if (reinstall) retired += old.id
        machines[tv.slot] = machine(tv, if (reinstall) SnapshotDevice.Disk() else old.disk)
    }

    suspend fun verify() {
        val expected = sim.oracle.expected()
        for ((_, machine) in machines) {
            compare(machine.id, expected, machine.device.records().mapValues { it.value.saved() })
        }
        for ((id, cloud) in clouds) {
            // A fresh reader checks each cloud in isolation, with no local fallback or memory from the other one.
            val fresh = SnapshotDevice("observer", wire = wire, b2 = b2)
            fresh.readOnly(id, cloud)
            compare(id, expected, fresh.records().mapValues { it.value.saved() })
        }
    }

    private fun compare(place: String, expected: Map<String, SavedEdit>, actual: Map<String, SavedEdit>) {
        val key = (expected.keys + actual.keys).firstOrNull { expected[it] != actual[it] } ?: return
        assertEquals("$place $key", expected[key], actual[key])
    }
}

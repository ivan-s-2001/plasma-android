package app.plasmatv.providers.sync.googledrive.sim

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlin.random.Random

internal const val SEED_COUNT = 10_000
internal val cloudNames = listOf("drive", "onedrive")

@Serializable
internal data class Version(val counter: Long, val device: String) : Comparable<Version> {
    override fun compareTo(other: Version) = compareValuesBy(this, other, Version::counter, Version::device)
}

internal data class Edit(val key: String, val value: String?)
internal data class SavedEdit(val edit: Edit, val version: Version)

internal class Oracle {
    private val saved = mutableListOf<SavedEdit>()
    private val sent = mutableSetOf<Version>()
    private val erased = mutableSetOf<String>()

    fun save(edit: SavedEdit) { saved += edit }
    fun sent(version: Version) { sent += version }
    fun erase(device: String) { erased += device }

    private fun erasedBeforeSend(edit: SavedEdit) = edit.version.device in erased && edit.version !in sent

    fun permittedLosses() = saved.count(::erasedBeforeSend)

    fun expected(): Map<String, SavedEdit> = saved.filterNot(::erasedBeforeSend).groupBy { it.edit.key }
        .mapValues { (_, edits) -> edits.maxBy { it.version } }
}

internal class ProcessKilled : CancellationException("simulated process death")

internal class Simulation(val seed: Int, private val chaos: Boolean = true) {
    private val workload = Random(seed)
    private val failures = Random(seed xor 0x12458)
    private val journal = ArrayDeque<String>()
    val oracle = Oracle()
    val tvs = List(workload.nextInt(2, 5)) { Tv(it, workload.nextLong(-300_000, 300_001)) }
    var step = 0
        private set
    private var quiet = false
    val racing get() = chaos && !quiet

    class Tv(val slot: Int, var offset: Long) {
        private var installs = 0
        var offlineUntil = 0
        val id get() = "tv$slot-$installs"
        fun reinstall() { installs++ }
    }

    fun note(message: String) {
        if (journal.size == 30) journal.removeFirst()
        journal.addLast("$step $message")
    }

    fun trace() = "seed=$seed\n" + journal.joinToString("\n")
    fun clock(tv: Tv) = 1_700_000_000_000L + step * 180_000L + tv.offset
    fun online(tv: Tv) = quiet || step >= tv.offlineUntil
    fun chance(oneIn: Int) = racing && failures.nextInt(oneIn) == 0

    fun putFault(): PutFault = if (!racing) PutFault.None else when (failures.nextInt(100)) {
        0 -> PutFault.Denied
        1 -> PutFault.Interrupted
        2 -> PutFault.LostReply
        3, 4 -> PutFault.Hidden(failures.nextInt(1, 13))
        5 -> PutFault.Duplicate
        else -> PutFault.None
    }

    interface System {
        suspend fun edit(tv: Tv, edit: Edit)
        suspend fun exchange(tv: Tv, cloud: String)
        suspend fun maintain(tv: Tv, cloud: String) {}
        suspend fun restart(tv: Tv, reinstall: Boolean)
    }

    suspend fun run(system: System) {
        repeat(workload.nextInt(190, 221)) {
            step++
            val tv = tvs.random(workload)
            val cloud = if (workload.nextInt(5) != 0) cloudNames[0] else cloudNames[1]
            val key = "title-${workload.nextInt(20)}"
            when (workload.nextInt(100)) {
                in 0..1 -> {
                    tv.offset += workload.nextLong(-7_200_000, 1_800_001)
                    note("${tv.id} clock offset=${tv.offset}")
                }
                2 -> if (chaos) {
                    tv.offlineUntil = step + workload.nextInt(18, 61)
                    note("${tv.id} offline until ${tv.offlineUntil}")
                }
                3 -> if (chaos) {
                    note("${tv.id} restart")
                    system.restart(tv, reinstall = false)
                }
                4 -> if (chaos) {
                    note("${tv.id} reinstall")
                    oracle.erase(tv.id)
                    tv.reinstall()
                    system.restart(tv, reinstall = true)
                }
                in 5..12 -> if (online(tv)) system.maintain(tv, cloud)
                else -> {
                    val edit = Edit(key, if (workload.nextInt(5) == 0) null else "value-$step")
                    note("${tv.id} ${edit.key}=${edit.value ?: "DELETE"}")
                    system.edit(tv, edit)
                    if (online(tv)) system.exchange(tv, cloud)
                }
            }
        }
        quiet = true
        step += 100
        repeat(5) {
            for (tv in tvs) for (cloud in cloudNames) system.exchange(tv, cloud)
            step++
        }
    }
}

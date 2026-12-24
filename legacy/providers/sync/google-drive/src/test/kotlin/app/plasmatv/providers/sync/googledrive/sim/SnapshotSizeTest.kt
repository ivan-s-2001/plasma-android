package app.plasmatv.providers.sync.googledrive.sim

import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToLong
import kotlin.random.Random

class SnapshotSizeTest {
    @Test fun `measure a full library and three minute exchanges on three TVs`() = runBlocking {
        val fixture = library()
        val snapshot = DeviceSnapshot(deviceIds.first(), 1, fixture)
        val plain = SnapshotWire().encode(snapshot)
        val gzip = SnapshotWire(gzip = true).encode(snapshot)
        assertEquals(snapshot, SnapshotWire().decode(plain))
        assertEquals(snapshot, SnapshotWire(gzip = true).decode(gzip))
        println("library records=${fixture.size} json=${plain.size} gzip=${gzip.size}")
        for (compressed in listOf(false, true)) measure(fixture, compressed)
    }

    @Test fun `compare steady B and B2 traffic at both edit rates`() = runBlocking {
        val fixture = library()
        for (roundsPerEdit in listOf(1, 20)) {
            measureSteady(fixture, roundsPerEdit)
            for (limit in listOf(4, 8, 16, 32, 64)) {
                measureSteady(fixture, roundsPerEdit, limit)
            }
            for (limit in listOf(8, 16, 32)) {
                measureSteady(fixture, roundsPerEdit, limit, receipt = true)
            }
        }
    }

    private data class RoundCost(val bytes: Long, val calls: Map<Operation, Int>, val files: Int)

    private suspend fun measureSteady(
        fixture: List<Register>,
        roundsPerEdit: Int,
        limit: Int? = null,
        receipt: Boolean = false,
    ) {
        val b2 = limit != null
        val devices = seededDevices(fixture, SnapshotWire(gzip = true), b2, limit ?: 0)
        val counters = cloudNames.associateWith { FakeCloud.Traffic() }
        val clouds = counters.mapValues { (_, traffic) ->
            FakeCloud(traffic = traffic, integrity = if (receipt) ({ FakeCloud.Integrity.of(it) }) else null)
        }
        val progress = fixture.first { "/progress/" in it.key && it.value?.jsonObject?.get("finished") == JsonPrimitive(false) }

        suspend fun round(index: Int, edit: Boolean): List<RoundCost> {
            val author = index % devices.size
            val order = devices.drop(author) + devices.take(author)
            if (edit) changePosition(order.first(), progress, 310_000 + index * 1_000L)
            counters.values.forEach { it.reset() }
            return clouds.map { (id, cloud) ->
                for (device in order) device.exchange(id, cloud)
                val traffic = counters.getValue(id)
                RoundCost(traffic.totalBytes, traffic.calls.toMap(), cloud.size)
            }
        }

        round(index = 0, edit = false)
        val warmup = if (limit == null) 3 else devices.size * (limit + 2)
        repeat(warmup) { round(it, edit = true) }
        round(index = 0, edit = false)

        val categories = mutableMapOf<String, MutableList<List<RoundCost>>>()
        val measured = devices.size * ((limit ?: 0) + 1)
        var bytes = 0L
        var bytesBoth = 0L
        repeat(measured) { editIndex ->
            val edit = round(warmup + editIndex, edit = true)
            val category = when {
                !b2 -> "edit"
                edit.first().calls.getOrDefault(Operation.DELETE, 0) > 0 -> "compact"
                else -> "delta"
            }
            assertTrue(edit.all { cost -> cost.calls[Operation.PUT] == if (b2) 1 else 3 })
            categories.getOrPut(category) { mutableListOf() }.add(edit)
            bytes += edit.first().bytes
            bytesBoth += edit.sumOf { it.bytes }
            var stableIdle: List<RoundCost>? = null
            repeat(roundsPerEdit - 1) { idleIndex ->
                // Verify the complete first idle stretch. Later stretches reuse the second
                // measured round once the immutable-file caches have caught up.
                val idle = if (editIndex == 0 || idleIndex < 2) round(index = 0, edit = false)
                    else checkNotNull(stableIdle)
                if (idleIndex == 1) stableIdle = idle
                if (idleIndex > 1 && editIndex == 0) assertEquals(stableIdle, idle)
                assertTrue(idle.none { cost -> Operation.PUT in cost.calls })
                categories.getOrPut("idle") { mutableListOf() }.add(idle)
                bytes += idle.first().bytes
                bytesBoth += idle.sumOf { it.bytes }
            }
        }
        if (b2) assertEquals(devices.size, categories["compact"]?.size)
        val interval = roundsPerEdit * 3
        val files = categories.values.flatten().flatten().map { it.files }
        val rounds = measured * roundsPerEdit
        val label = "scheme=${if (b2) "B2" else "B"} intervalMin=$interval limit=$limit receipt=$receipt"
        println("$label files=${files.min()}..${files.max()} " +
            "meanRound=${(bytes.toDouble() / rounds).roundToLong()} meanHour=${(20.0 * bytes / rounds).roundToLong()} " +
            "meanHourBoth=${(20.0 * bytesBoth / rounds).roundToLong()}")
        for ((category, pairs) in categories) {
            val perCloud = pairs.flatten()
            val together = pairs.map { group -> group.sumOf { it.bytes } }
            val calls = perCloud.map { it.calls }.distinct()
            println("$label $category perCloud=${perCloud.minOf { it.bytes }}..${perCloud.maxOf { it.bytes }} " +
                "both=${together.min()}..${together.max()} calls=$calls")
        }
    }

    private suspend fun measure(fixture: List<Register>, compressed: Boolean) {
        val wire = SnapshotWire(gzip = compressed)
        val devices = seededDevices(fixture, wire)
        val counters = cloudNames.associateWith { FakeCloud.Traffic() }
        val clouds = counters.mapValues { (_, traffic) -> FakeCloud(traffic = traffic) }

        suspend fun exchange(order: List<SnapshotDevice>) {
            for ((id, cloud) in clouds) for (device in order) device.exchange(id, cloud)
        }

        val progress = fixture.first { "/progress/" in it.key && it.value?.jsonObject?.get("finished") == JsonPrimitive(false) }
        exchange(devices)
        repeat(2) {
            changePosition(devices.first(), progress, 310_000 + it * 180_000L)
            exchange(devices)
        }
        exchange(devices) // Refresh the immutable-file caches after the last reader republishes.
        counters.values.forEach { it.reset() }
        exchange(devices)
        for ((id, traffic) in counters) println("gzip=$compressed cloud=$id idle $traffic")

        for (round in 0..2) {
            counters.values.forEach { it.reset() }
            val order = devices.drop(round) + devices.take(round)
            changePosition(order.first(), progress, 670_000 + round * 180_000L)
            exchange(order)
            for ((id, traffic) in counters) {
                assertEquals(3, traffic.calls[Operation.PUT])
                assertEquals(3, traffic.calls[Operation.LIST])
                assertEquals(3, traffic.calls[Operation.DELETE])
                println("gzip=$compressed cloud=$id round=${round + 1} $traffic")
            }
        }
    }

    private fun seededDevices(
        fixture: List<Register>,
        wire: SnapshotWire,
        b2: Boolean = false,
        limit: Int = 0,
    ): List<SnapshotDevice> = deviceIds.map { id ->
        val disk = SnapshotDevice.Disk().apply {
            clock = fixture.maxOf { it.version.counter }
            records.putAll(fixture.associateBy { it.key })
            revision = 1
        }
        SnapshotDevice(id, disk, wire, b2 = b2, maxDeltas = limit)
    }

    private suspend fun changePosition(device: SnapshotDevice, progress: Register, position: Long) {
        val fields = requireNotNull(progress.value).jsonObject
        device.edit(progress.key, JsonObject(fields + ("positionMs" to JsonPrimitive(position))))
    }

    internal fun library(): List<Register> {
        val random = Random(13)
        fun uuid() = UUID(random.nextLong(), random.nextLong()).toString()
        fun hex() = buildString { repeat(40) { append("0123456789abcdef"[random.nextInt(16)]) } }
        val profiles = List(5) { uuid() }
        val names = listOf("Гостиная", "Профиль 1", "Анна", "Дети", "Семейный")
        val records = mutableListOf<Register>()
        fun add(key: String, value: JsonElement?) {
            records += Register(key, value, Version(13_001L + records.size, deviceIds[records.size % deviceIds.size]))
        }
        for ((index, profile) in profiles.withIndex()) {
            add("profiles/$profile", buildJsonObject {
                put("name", names[index])
                put("color", listOf("teal", "rose", "cyan", "amber", "blue")[index])
                put("createdAt", 1_755_000_000_000L + index * 30_000)
                put("schemaVersion", 1)
            })
            add("p/$profile/settings/autopick.quality", JsonPrimitive("FULL_HD"))
            add("p/$profile/settings/autopick.minSeeders", JsonPrimitive(5))
            add("p/$profile/settings/autopick.allowHdr", JsonPrimitive(true))
            add("p/$profile/settings/ui.language", JsonPrimitive("ru-RU"))
            add("p/$profile/settings/reco.useHistory", JsonPrimitive(true))
        }

        val films = listOf("Северная дорога", "Линия горизонта", "Тени над городом", "Ночной поезд",
            "Последний марш", "Долгая зима", "Город без улиц", "Под открытым небом", "Время ветра", "След от звезды")
        val regions = listOf("Алтай", "Камчатка", "Мурманск", "Сахалин", "Байкал", "Урал", "Карелия",
            "Кавказ", "Прибалтика", "Волга", "Сибирь", "Крым", "Дальний Восток", "Заполярье", "Саяны")
        repeat(3_000) { i ->
            val movie = i % 3 == 0
            val title = films[i % films.size] + " · " + regions[(i / films.size) % regions.size]
            val season = (i / 12) % 6 + 1
            val episode = i % 12 + 1
            val media = if (movie) "tmdb:movie:${90_000 + i}" else "tmdb:tv:${47_000 + i / 12}:$season:$episode"
            val hash = hex()
            val source = "btih:$hash:$episode"
            val duration = if (movie) random.nextLong(5_400_000, 9_000_001) else random.nextLong(1_500_000, 3_600_001)
            add("p/${profiles[i % profiles.size]}/progress/$media/$source", buildJsonObject {
                put("source", source)
                put("positionMs", if (i % 4 == 0) duration else random.nextLong(duration))
                put("durationMs", duration)
                put("finished", i % 4 == 0)
                put("generation", i % 3)
                put("session", uuid())
                put("sequence", random.nextLong(40, 400))
                put("filePath", if (movie) "$title.${2000 + i % 26}.1080p.BDRip.mkv"
                    else "$title/S$season/${title.replace(' ', '.')}.S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}.1080p.WEB-DL.mkv")
                put("title", title)
                put("magnet", "magnet:?xt=urn:btih:$hash")
            })
        }

        repeat(500) { i -> add("p/${profiles[i % 5]}/favorites/tmdb:movie:${83_000 + i}", JsonPrimitive(true)) }
        repeat(300) { i -> add("p/${profiles[i % 5]}/favorites/tmdb:movie:${81_000 + i}", null) }
        add("settings/ui.reducedMotion", JsonPrimitive(false))
        return records.sortedBy { it.key }
    }

    private companion object {
        val deviceIds = Random(31).let { random -> List(3) { UUID(random.nextLong(), random.nextLong()).toString() } }
    }
}

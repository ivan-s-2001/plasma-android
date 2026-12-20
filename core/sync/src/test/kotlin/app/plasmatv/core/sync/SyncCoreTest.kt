package app.plasmatv.core.sync

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SyncCoreTest {
    @Test fun localVersionAdvancesPastReceivedVersionWithClockRollback() = runBlocking {
        val address = Address("favorites", "tmdb:movie:9")
        val one = core(Store("one"), 1000)
        val disk = Store("two")
        val incoming = one.change(address, JsonPrimitive(true))
        pull(core(disk, 2), one)
        val later = core(disk, 1).change(address, null, delete = true)
        assertEquals(incoming.changed.timeMs + 1, later.changed.timeMs)
        assertEquals(later, core(disk, 1).snapshot().records.single())
    }

    @Test fun plasmaAddressAndNameTravelOverIndependentRoutesAndDelete() = runBlocking {
        val a = core(Store("a"), 10); val b = core(Store("b"), 20); val c = core(Store("c"), 30)
        val address = Address("settings", "sync.plasma.url")
        val name = Address("settings", "sync.plasma.name")
        val url = JsonPrimitive("http://10.0.2.2:18081/")
        val display = JsonObject(mapOf("url" to url, "name" to JsonPrimitive("Семейный сервер")))
        a.changeAll(mapOf(address to url, name to display))
        pull(b, a, "google-drive")
        pull(c, b, "cursor-test")
        assertEquals(mapOf(address to url, name to display), c.snapshot().records.associate { it.address to it.value })
        c.changeAll(mapOf(address to null, name to null), delete = true)
        pull(b, c, "cursor-test")
        pull(a, b, "google-drive")
        assertTrue(a.snapshot().records.none { it.action == "put" })
    }
    @Test fun tmdbProxySyncsAndDeletes() = runBlocking {
        val a = core(Store("a"), 10); val b = core(Store("b"), 20)
        val address = Address("settings", "tmdb.proxyUrl")
        a.change(address, JsonPrimitive("https://proxy.example/base/"))
        pull(b, a)
        assertEquals(JsonPrimitive("https://proxy.example/base/"), b.snapshot().records.single().value)
        b.change(address, null, delete = true)
        pull(a, b)
        assertTrue(a.snapshot().records.none { it.action == "put" })
    }

    @Test fun tmdbSettingsRemainReadableOnThe110ClientDuringMixedVersionSync() = runBlocking {
        // 1.1.0 (7b39ab76) and 1.1.1 share the same core implementation. For settings,
        // 1.1.0 accepts the legacy proxy register but lacks the two new TMDB fields.
        val legacySchema = Schema { event ->
            SharedSchema.supports(event) &&
                (event.address.section != "settings" || event.address.entity !in setOf("tmdb.sources", "tmdb.imageUrl"))
        }
        val oldTv = Store("tv-110")
        val newTv = Store("tv-111")
        val legacy = SyncCore(oldTv, legacySchema, clock = { 100L })
        val modern = core(newTv, 200L)
        val legacyAddress = Address("settings", "tmdb.proxyUrl")
        val recordAddress = Address("settings", "tmdb.sources")
        val original = JsonPrimitive("https://legacy-tv.example/3/")
        val chosen = syncJson.decodeFromString<JsonObject>(
            """{"version":1,"mode":"CHOSEN","customSources":[{"id":"own:1","kind":"DATA","baseUrl":"https://new-tv.example/"}],"selectedByKind":{"DATA":"own:1","IMAGE":"official:IMAGE"}}"""
        )

        legacy.change(legacyAddress, original)
        modern.cloudPort("drive").merge(legacy.cloudPort("drive").records(emptyMap()))
        assertEquals(original, modern.nonProgressRecords().single { it.address == legacyAddress }.value)

        val modernEvent = modern.change(recordAddress, chosen)
        legacy.cloudPort("drive").merge(modern.cloudPort("drive").records(emptyMap()))
        assertEquals(original, legacy.nonProgressRecords().single { it.address == legacyAddress }.value)
        assertEquals(listOf(modernEvent), legacy.snapshot().unapplied)
        assertTrue(legacy.cloudPort("drive").records(emptyMap()).single { it.address == recordAddress }.opaque)

        // The cursor exchange also accepts the newer record without applying it on 1.1.0.
        val updatedMode = JsonObject(chosen + ("mode" to JsonPrimitive("DIRECT")))
        val cursorEvent = modern.change(recordAddress, updatedMode)
        pull(legacy, modern, "cursor")
        assertEquals(setOf(modernEvent, cursorEvent), legacy.snapshot().unapplied.toSet())
        val edited = JsonPrimitive("https://edited-on-110.example/3/")
        legacy.change(legacyAddress, edited)
        pull(modern, legacy, "cursor")
        val modernRecords = modern.nonProgressRecords().associate { it.address to it.value }
        assertEquals(edited, modernRecords[legacyAddress])
        assertEquals(updatedMode, modernRecords[recordAddress])

        // An incompatible full replacement has a handled error and leaves the old TV's records intact.
        val before = legacy.snapshot()
        failure(SyncError.UPDATE_REQUIRED) { legacy.replaceLocal(modern.snapshot(), before) }
        assertEquals(edited, legacy.nonProgressRecords().single { it.address == legacyAddress }.value)
        assertEquals(setOf(modernEvent, cursorEvent), legacy.snapshot().unapplied.toSet())

        val upgraded = core(oldTv, 300L)
        assertEquals(2, upgraded.replayUnknown())
        assertEquals(modernRecords, upgraded.nonProgressRecords().associate { it.address to it.value })
    }

    private class Store(device: String) : SyncStore {
        var state = SyncState("group", device, "g0")
        override suspend fun <T> transaction(block: (SyncState) -> T): T {
            val copy = syncJson.decodeFromString(SyncState.serializer(), syncJson.encodeToString(SyncState.serializer(), state))
            val result = block(copy); state = copy; return result
        }
    }
    private val progress = Address("progress", "tmdb:movie:1", source = "btih:hash/1")
    private val favorite = Address("favorites", "tmdb:movie:2")

    @Test fun localProgressCoalescesUntilOfferedToAnyRouteOrSnapshot() = runBlocking {
        val store = Store("a")
        var now = 100L
        val core = SyncCore(store, clock = { now })
        fun event(id: Int) = Event("checkpoint-$id", "g0", progress, Stamp(Long.MIN_VALUE, ""), Stamp(id.toLong(), "a"), value = JsonPrimitive(id))
        (1..10).forEach { core.captureLocalProgress(event(it)) }
        assertEquals(setOf(event(10).id), store.state.seen)
        assertTrue(core.packet("first").events.isEmpty())
        now = 180_000
        assertTrue(core.packet("first").events.isEmpty())
        now++
        val inFlight = core.packet("first")
        core.captureLocalProgress(event(11))
        assertEquals(listOf(event(10)), core.packet("second").events)
        core.acknowledge("first", inFlight.generation, Receipt(setOf(event(10).id)))
        core.captureLocalProgress(event(12))
        val captured = core.snapshot()
        core.captureLocalProgress(event(13))
        assertEquals(listOf(event(12)), core.packet("first").events)
        assertEquals(listOf(event(12)), captured.records)
        assertEquals(listOf(event(10), event(12)), core.packet("third").events)
    }

    @Test fun continuousProgressOffersLatestPositionEveryThreeMinutes() = runBlocking {
        val store = Store("a")
        var now = 1_000_000L
        val core = SyncCore(store, clock = { now })
        repeat(25) { tick ->
            val checkpoint = Event("tick-$tick", "g0", progress, Stamp(Long.MIN_VALUE, ""),
                Stamp(now, "a"), value = JsonPrimitive(tick))
            core.captureLocalProgress(checkpoint)
            val packet = core.packet("out")
            val expected = if (tick != 0 && tick % 12 == 0) listOf(checkpoint) else emptyList()
            assertEquals("Tick $tick", expected, packet.events)
            core.acknowledge("out", packet.generation, Receipt(packet.events.map { it.id }.toSet()))
            now += 15_000
        }
    }
    private fun core(s: Store, time: Long) = SyncCore(s, clock = { time })
    private suspend fun pull(to: SyncCore, from: SyncCore, route: String = "other-provider") {
        val p = from.packet(route); val ack = to.receive(p); from.acknowledge(route, p.generation, ack)
    }
    private suspend fun failure(error: SyncError, action: suspend () -> Unit) {
        try { action(); fail("Expected $error") } catch (e: SyncFailure) { assertEquals(error, e.reason) }
    }
    @Test fun legacyAndProfileAddressShareOneRegisterAndKeepEventIdentity() = runBlocking {
        val a = Store("a"); val b = Store("b")
        val old = core(a, 10).change(progress, JsonPrimitive(12))
        val modern = progress.copy(section = profileSection(LEGACY_PROFILE_ID, "progress"))
        val other = progress.copy(section = profileSection("00000000-0000-4000-8000-000000000002", "progress"))
        val ca = core(a, 12); val cb = core(b, 14)
        pull(cb, ca)
        assertEquals(old, cb.snapshot().records.single())
        cb.change(modern, JsonPrimitive(30))
        cb.change(other, JsonPrimitive(60))
        pull(ca, cb)
        assertEquals(setOf(modern, other), ca.snapshot().records.map { it.address }.toSet())
        core(a, 20).clear(modern.section)
        pull(cb, ca)
        assertEquals(other, cb.snapshot().records.single().address)
        core(b, 30).change(progress, JsonPrimitive(10))
        pull(ca, cb)
        assertEquals(2, ca.snapshot().records.size)
    }

    @Test fun profileDeletionReplicatesInOneMutationAndWinsAgainstConcurrentRename() = runBlocking {
        val a = Store("a"); val b = Store("b")
        val id = "00000000-0000-4000-8000-000000000002"
        val profile = Address("profiles", id)
        val favorite = Address(profileSection(id, "favorites"), "tmdb:movie:1")
        core(a, 2).changeAll(mapOf(profile to JsonPrimitive("First name"), favorite to JsonPrimitive(true)))
        pull(core(b, 3), core(a, 2))
        val late = Address(profileSection(id, "favorites"), "tmdb:movie:2")
        core(b, 9).change(profile, JsonPrimitive("Concurrent rename"))
        core(b, 9).change(late, JsonPrimitive(true))
        core(a, 5).changeAll(mapOf(profile to null, favorite to null), delete = true)
        pull(core(b, 10), core(a, 11))
        pull(core(a, 10), core(b, 11))
        assertEquals(core(a, 12).snapshot().records.toSet(), core(b, 12).snapshot().records.toSet())
        assertTrue(core(b, 12).snapshot().records.all { it.action == "delete" })
        assertEquals(listOf(profile), core(b, 12).prepareCompaction().records.map { it.address })
    }

    @Test fun timestampsBeatPositionAndSnapshotDateAndOnlyReplaceConflict() = runBlocking {
        val a = Store("a"); val b = Store("b")
        val ca = core(a, 100); val cb = core(b, 200)
        ca.change(progress, JsonPrimitive(900))
        val writtenFavorite = ca.change(favorite, JsonPrimitive(true))
        cb.change(progress, JsonPrimitive(100))
        pull(ca, cb); pull(cb, ca)
        assertEquals(a.state.records.toSet(), b.state.records.toSet())
        assertEquals(JsonPrimitive(100), a.state.records.first { it.address == progress }.value)
        assertEquals(2, a.state.records.size)
        assertEquals(101L, writtenFavorite.changed.timeMs)
        assertEquals(writtenFavorite, core(a, 9000).snapshot().records.first { it.address == favorite })
    }
    @Test fun equalTimestampUsesDeviceIdRegardlessOfOrder() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 10); val cb = core(b, 10)
        ca.change(progress, JsonPrimitive(1)); cb.change(progress, JsonPrimitive(2))
        pull(ca, cb); pull(cb, ca)
        assertEquals(JsonPrimitive(2), a.state.records.single().value)
        assertEquals(a.state.records, b.state.records)
    }
    @Test fun duplicateAcrossTwoRoutesAndRelayKeepsIdentity() = runBlocking {
        val a = Store("a"); val b = Store("b"); val c = Store("c")
        val ca = core(a, 1); val cb = core(b, 2); val cc = core(c, 3)
        val event = ca.change(favorite, JsonPrimitive(true))
        pull(cb, ca, "other-provider/b/out"); pull(cb, ca, "google/account/out"); pull(cc, cb)
        assertEquals(setOf(event.id), c.state.seen)
        assertEquals(1, b.state.journal.size)
        assertTrue(ca.packet("other-provider/b/out").events.isEmpty())
        assertEquals(1, ca.packet("other-provider/other/out").events.size)
    }
    @Test fun sparseDeliveryDoesNotLoseEarlierEvents() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 5); val cb = core(b, 6)
        val first = ca.change(favorite, JsonPrimitive(true))
        val last = ca.change(progress, JsonPrimitive(10))
        val packet = ca.packet("drive")
        cb.receive(packet.copy(events = listOf(last)))
        cb.receive(packet.copy(events = listOf(first)))
        assertEquals(2, b.state.records.size)
    }
    @Test fun deletionAndLaterExplicitAdd() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        ca.change(favorite, JsonPrimitive(true)); val old = ca.packet("old")
        pull(cb, ca)
        cb.change(favorite, null, delete = true); pull(ca, cb)
        ca.receive(old)
        assertEquals("delete", a.state.records.single().action)
        core(a, 3).change(favorite, JsonPrimitive(true)); pull(cb, ca)
        assertEquals("put", b.state.records.single().action)
    }
    @Test fun sectionClearBlocksStaleDeviceButAllowsNewActions() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        ca.change(progress, JsonPrimitive(12)); pull(cb, ca)
        cb.clear("progress"); pull(ca, cb)
        assertTrue(a.state.records.isEmpty())
        core(a, 3).change(progress, JsonPrimitive(1)); pull(cb, ca)
        assertEquals(JsonPrimitive(1), b.state.records.single().value)
    }
    @Test fun receiveUnknownIsDurableButNotAppliedThenReplayed() = runBlocking {
        val a = Store("a"); val ca = core(a, 1)
        val unknown = Event("future", "g0", Address("future", "x"), Stamp(Long.MIN_VALUE, ""), Stamp(2, "b"), "futureAction", JsonPrimitive(8))
        val packet = Packet(group = "group", generation = "g0", events = listOf(unknown))
        val ack = ca.receive(packet)
        assertEquals(setOf("future"), ack.received); assertTrue(ack.applied.isEmpty())
        assertEquals(1, ca.snapshot().unapplied.size)
        assertEquals(1, SyncCore(a, Schema { true }).replayUnknown())
        assertEquals(JsonPrimitive(8), a.state.records.single().value)
    }
    @Test fun unknownLimitAndIncompatibleFormatNeverDeleteReceivedData() = runBlocking {
        val a = Store("a"); val ca = core(a, 1)
        ca.change(favorite, JsonPrimitive(true))
        val unknown = Event("f", "g0", Address("future", "x"), Stamp(0, ""), Stamp(2, "b"))
        val packet = Packet(group = "group", generation = "g0", events = listOf(unknown))
        failure(SyncError.PENDING_LIMIT) { SyncCore(a, pendingLimit = 1).receive(packet) }
        assertEquals(1, a.state.records.size); assertTrue(a.state.pending.isEmpty())
        ca.receive(packet)
        failure(SyncError.UPDATE_REQUIRED) { ca.receive(packet.copy(format = 2)) }
        assertEquals(1, a.state.pending.size)
    }
    @Test fun overwriteLocalDropsOutgoingQueueWithoutGeneratingChanges() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        ca.change(favorite, JsonPrimitive(true)); cb.change(progress, JsonPrimitive(7))
        ca.replaceLocal(cb.snapshot(), ca.snapshot())
        assertEquals(b.state.records, a.state.records)
        assertTrue(ca.packet("drive").events.isEmpty())
    }
    /** Решение владельца 2026-12-10 (вариант C, пункт 1): свёртка — новое поколение в той же group —
     *  никогда не спрашивает и никогда не теряет неотправленное. Неподтверждённые события переносятся
     *  в новое поколение с теми же ID и timestamp (обычный merge, как later в commitPublication) и
     *  после установки повторно предлагаются облаку. */
    @Test fun aFoldCarriesUnsentChangesIntoTheNewGeneration() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        val unsent = cb.change(favorite, JsonPrimitive(true)) // нет receipt ни у одного маршрута
        val fold = ca.prepareReplacement() // снимок ТВ1 не покрывает изменение ТВ2
        assertFalse(fold.coveredIds.contains(unsent.id))
        cb.acceptReplacement(fold, cb.snapshot(), "drive")
        assertEquals("the fold generation is local", fold.generation, cb.snapshot().generation)
        assertTrue("the unsent change survived the fold",
            cb.snapshot().records.any { it.address == favorite && it.value == JsonPrimitive(true) })
        assertTrue("the unsent change is re-offered to the cloud",
            cb.packet("drive").events.any { it.id == unsent.id })
    }
    /** Уточнение владельца 2026-12-10: переносится ТОЛЬКО то, что не подтверждено маршрутом этого
     *  облака. Подтверждённое этому маршруту событие уже в облаке и не отправляется заново (срез
     *  свёртки убирает tombstones и устаревший progress — повторная отправка истории зациклила бы
     *  обмен). Подтверждённое только в другом облаке этому ещё не отправлено — переносится.
     *  Вторая потеря закрывается у источника: отправитель перечитывает голову перед подтверждением,
     *  сворачивающий — журналы старого поколения перед удалением. */
    @Test fun aFoldCarriesOnlyWhatThisRouteHasNotReceived() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        val ackedHere = cb.change(favorite, JsonPrimitive(true))
        cb.acknowledge("drive", cb.snapshot().generation, Receipt(setOf(ackedHere.id)))
        val ackedElsewhere = cb.change(progress, JsonPrimitive(5))
        cb.acknowledge("onedrive", cb.snapshot().generation, Receipt(setOf(ackedElsewhere.id)))
        val fold = ca.prepareReplacement()
        assertFalse("the fold snapshot covers neither event", fold.coveredIds.contains(ackedHere.id))
        cb.acceptReplacement(fold, cb.snapshot(), "drive")
        assertTrue("acked to this route: not re-sent",
            cb.packet("drive").events.none { it.id == ackedHere.id })
        assertTrue("acked only to another cloud: carried and re-offered",
            cb.packet("drive").events.any { it.id == ackedElsewhere.id })
    }
    /** Риск (решение владельца 2026-12-10): свёртка убирает tombstones, поэтому перенесённый старый
     *  put может вернуть удалённое. Текущее поведение документируется тестом; это решение владельца —
     *  не исправляется. Переносится собственный put, не подтверждённый этому маршруту. */
    @Test fun aCarriedOldPutCanResurrectATombstonedAddress() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        val put = cb.change(favorite, JsonPrimitive(true)) // собственный put ТВ2, не отправлен
        ca.change(favorite, null, delete = true) // ТВ1 удаляет X (tombstone); ТВ2 об удалении не знает
        val fold = ca.prepareCompaction() // свёртка убирает tombstone: снимок не содержит X
        assertFalse("the compacted snapshot drops the tombstone", fold.coveredIds.contains(put.id))
        cb.acceptReplacement(fold, cb.snapshot(), "drive")
        assertTrue("documented risk: the carried old put resurrects the deleted address",
            cb.snapshot().records.any { it.address == favorite && it.action == "put" })
    }
    /** Зеркало риска (уточнение 2026-12-10): подтверждённый этому маршруту put + удаление + свёртка —
     *  запись НЕ воскресает: подтверждённое событие не переносится и не отправляется заново. */
    @Test fun anAckedPutDoesNotResurrectAfterCompaction() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        val put = cb.change(favorite, JsonPrimitive(true))
        cb.acknowledge("drive", cb.snapshot().generation, Receipt(setOf(put.id))) // это облако получило put
        ca.change(favorite, null, delete = true) // ТВ1 удаляет X; ТВ2 об удалении не знает
        val fold = ca.prepareCompaction() // свёртка убирает tombstone: снимок не содержит X
        assertFalse("the compacted snapshot drops the tombstone", fold.coveredIds.contains(put.id))
        cb.acceptReplacement(fold, cb.snapshot(), "drive")
        assertTrue("the acked put is not re-sent, the address stays deleted",
            cb.snapshot().records.none { it.address == favorite && it.action == "put" })
    }
    /** Уточнение 2026-12-10: после 10 свёрток объём журнала не растёт — перенос и повторная отправка
     *  bounded, подтверждённые события не копятся. */
    @Test fun tenFoldsDoNotGrowTheJournal() = runBlocking {
        val a = Store("a"); val b = Store("b")
        var now = 1L
        val ca = SyncCore(a, clock = { now }); val cb = SyncCore(b, clock = { now })
        repeat(10) { i ->
            now++
            ca.change(favorite, JsonPrimitive(i)) // изменение ТВ1
            cb.change(progress, JsonPrimitive(i)) // собственное изменение ТВ2 (не отправлено)
            pull(cb, ca, "drive") // ТВ2 получает изменение ТВ1 (без receipt своего маршрута)
            val fold = ca.prepareCompaction()
            ca.commitReplacement(fold, ca.snapshot(), compaction = true)
            cb.acceptReplacement(fold, cb.snapshot(), "drive")
            val out = cb.packet("drive") // перенесённое уходит в новое поколение
            cb.acknowledge("drive", out.generation, Receipt(out.events.map { it.id }.toSet()))
            pull(ca, cb, "drive")
        }
        assertTrue("the journal stays bounded across ten folds: ${b.state.journal.size}",
            b.state.journal.size <= 2)
    }
    /** Решение владельца 2026-12-10 (вторая потеря, перечитывание сворачивающего): события старого
     *  журнала, которых нет в принятый срез, сливаются обычным merge в новое поколение — те же ID и
     *  timestamp, дубликаты гасятся по ID, повторное перечитывание не дублирует. Пакет другой group —
     *  не свёртка, пропускается. */
    @Test fun mergeSupersededMergesUnknownEventsWithoutDuplicates() = runBlocking {
        val a = Store("a"); val ca = core(a, 1)
        val known = ca.change(favorite, JsonPrimitive(true)) // уже в срезе — не сливается повторно
        val fold = ca.prepareCompaction()
        ca.commitReplacement(fold, ca.snapshot(), compaction = true)
        fun packet(group: String, events: List<Event>) = syncJson.encodeToString(Packet.serializer(),
            Packet(group = group, generation = fold.generation, events = events)).toByteArray()
        ca.mergeSuperseded(packet("foreign-group", listOf(Event("foreign-event", fold.generation,
            Address("watched", "x"), Stamp(1, "sim-tv2"), Stamp(1, "sim-tv2")))))
        assertTrue("a different-group packet is not a fold: skipped",
            ca.snapshot().records.none { it.address.entity == "x" })
        val superseded = listOf(
            Event("superseded-event", fold.generation, Address("watched", "tv2-title"),
                Stamp(5, "sim-tv2"), Stamp(5, "sim-tv2")),
            known.copy(generation = fold.generation)) // covered: гасится по ID
        ca.mergeSuperseded(packet(a.state.group, superseded))
        assertTrue("the unknown event merged with its ID and timestamp",
            ca.snapshot().records.any { it.address.entity == "tv2-title" && it.sectionVersion == Stamp(5, "sim-tv2") })
        assertEquals("the covered event is not duplicated", 1,
            ca.snapshot().records.count { it.address == favorite })
        assertTrue("the merged event is re-offered to the cloud",
            ca.packet("drive").events.any { it.id == "superseded-event" })
        ca.mergeSuperseded(packet(a.state.group, superseded)) // повторное перечитывание
        assertEquals("a second re-read does not duplicate", 1,
            ca.snapshot().records.count { it.address.entity == "tv2-title" })
    }
    /** Уточнение 2026-12-10: confirm(useRemote) для ТВ, уже бывшего в group этого облака, — та же
     *  свёртка: неподтверждённые события маршрута переносятся в новое поколение. */
    @Test fun aRemoteWinForATvAlreadyInTheGroupCarriesItsUnsent() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        val unsent = cb.change(favorite, JsonPrimitive(true))
        val selected = ca.prepareReplacement() // новое поколение той же group
        cb.switchGroup(selected, cb.snapshot(), "tv2", "drive")
        assertEquals(selected.generation, cb.snapshot().generation)
        assertTrue("the unsent change carried into the new generation",
            cb.packet("tv2/out").events.any { it.id == unsent.id })
    }
    /** ТВ, впервые входящий в group облака, заменяет свой набор (переноса нет). */
    @Test fun aRemoteWinForATvJoiningTheGroupReplacesItsSet() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        cb.change(favorite, JsonPrimitive(true))
        val selected = ca.prepareReplacement().copy(group = "another-group")
        cb.switchGroup(selected, cb.snapshot(), "tv2", "drive")
        assertEquals("another-group", cb.snapshot().group)
        assertTrue("joining replaces the local set: no carry",
            cb.snapshot().records.none { it.address == favorite })
    }
    @Test fun generationBarrierCompactionAndOldDevice() = runBlocking {
        val a = Store("a"); val b = Store("b"); val ca = core(a, 1); val cb = core(b, 2)
        ca.change(favorite, null, delete = true); val stale = ca.packet("stale")
        val before = ca.snapshot(); val compact = ca.prepareCompaction()
        ca.commitReplacement(compact, before, compaction = true)
        assertTrue(ca.snapshot().records.isEmpty())
        failure(SyncError.BOOTSTRAP_REQUIRED) { ca.receive(stale) }
        cb.acceptReplacement(compact, cb.snapshot(), "drive")
        assertEquals(a.state.generation, b.state.generation)
        failure(SyncError.BOOTSTRAP_REQUIRED) { cb.receive(stale) }
    }
    @Test fun choiceDetectsEditsWhileDialogOpen() = runBlocking {
        val a = Store("a"); val ca = core(a, 1); val before = ca.snapshot()
        ca.change(favorite, JsonPrimitive(true))
        failure(SyncError.STALE_CHOICE) { ca.replaceLocal(before, before) }
        assertEquals(1, a.state.records.size)
    }
    @Test fun processDeathAndInterruptedTransactionKeepDurableState() = runBlocking {
        val file = Files.createTempDirectory("sync-test").resolve("state.json").toFile()
        try {
            val store = FileSyncStore(file, { SyncState("group", "a", "g0") })
            val ca = SyncCore(store, clock = { 1 })
            val event = ca.change(favorite, JsonPrimitive(true))
            val packet = ca.packet("other-provider")
            try { store.transaction { it.records.clear(); error("interrupted") } } catch (_: IllegalStateException) { }
            val restarted = SyncCore(FileSyncStore(file, { error("Must load existing state") }))
            assertEquals(event, restarted.snapshot().records.single())
            assertEquals(packet.events, restarted.packet("other-provider").events)
            restarted.acknowledge("other-provider", "g0", Receipt(setOf(event.id), setOf(event.id)))
            val again = SyncCore(FileSyncStore(file, { error("must load") }))
            assertTrue(again.packet("other-provider").events.isEmpty())
            assertEquals(1, again.packet("drive").events.size)
        } finally { file.parentFile.deleteRecursively() }
    }
    @Test fun joiningRemoteGroupKeepsDeviceIdentity() = runBlocking {
        val a = Store("a"); val remote = core(Store("b"), 2).snapshot().copy(group = "remote")
        val ca = core(a, 1)
        ca.change(favorite, JsonPrimitive(true))
        ca.joinRemoteGroup(remote, ca.snapshot())
        assertEquals("remote", a.state.group); assertEquals("a", a.state.device)
        assertTrue(ca.packet("provider-switched").events.isEmpty())
    }
}

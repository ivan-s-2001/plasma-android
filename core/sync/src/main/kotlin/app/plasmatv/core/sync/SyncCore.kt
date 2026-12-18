package app.plasmatv.core.sync

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement

/** A transaction must durably commit ALL state, or none, before returning. Never perform network I/O here. */
interface SyncReadView {
    val group: String
    val generation: String
    val records: List<Event>
    val routeEpochs: Map<String, String>
}

interface SyncStore {
    suspend fun <T> transaction(block: (SyncState) -> T): T
    suspend fun <T> read(block: (SyncReadView) -> T): T = transaction(block)
    /** Read-only access to persisted sync state and journal. Copy data needed after the block returns. */
    suspend fun <T> inspect(block: (SyncState) -> T): T = transaction(block)
}

/** Core API is owned by the application; transports only receive [SyncRoutePort]. */
class SyncCore(
    private val store: SyncStore,
    private val schema: Schema = SharedSchema,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val pendingLimit: Int = MAX_PENDING_BYTES,
) {
    internal suspend fun hasDestination(group: String) = store.transaction { group in it.publishedGroups }

    /** Owner decision 2026-12-10: whether the journal holds an event with a body that no route received
      *  yet — a dataset replacement would delete it without trace. */
    suspend fun hasUnsent(): Boolean = store.transaction { it.eventLog.hasUnsent() }

    /** Owner decision 2026-12-10 (8b, пер-маршрут): whether the journal holds an event THIS route has
      *  not received yet. An event confirmed only by another cloud was not sent here and counts as
      *  unsent for this route; an event confirmed here is already in this cloud. Gates the silent
      *  acceptance of a foreign-group head for THIS cloud's route ([RouteConnection.acceptForeignGroupIfProven]):
      *  the check and the replacement stay atomic — a local write in between fails the replacement's
      *  expected-snapshot comparison ([SyncError.STALE_CHOICE]), so nothing is erased without an answer. */
    suspend fun hasUnsentTo(route: String): Boolean = store.transaction { it.eventLog.journalNotAckedTo(route).isNotEmpty() }

    internal suspend fun bind(id: String, destination: String, group: String,
        file: Boolean = false, active: () -> Boolean = { true }): SyncCore {
        val epoch = newId()
        store.transaction { state ->
            remember(state, id, destination, group)
            state.routeEpochs[id] = epoch
            if (file) state.fileRoutes += id else state.fileRoutes -= id
        }
        val guarded = object : SyncStore {
            private fun checkBinding(state: SyncReadView) {
                if (!active() || state.routeEpochs[id] != epoch || state.group != group) throw SyncFailure(SyncError.STALE_CHOICE)
            }
            override suspend fun <T> read(block: (SyncReadView) -> T) = store.read { state ->
                checkBinding(state)
                block(state)
            }
            override suspend fun <T> transaction(block: (SyncState) -> T) = store.transaction { state ->
                checkBinding(state)
                block(state)
            }
            override suspend fun <T> inspect(block: (SyncState) -> T) = store.inspect { state ->
                checkBinding(state)
                block(state)
            }
        }
        return SyncCore(guarded, schema, clock, newId, pendingLimit)
    }

    /** Called within the same local transaction as the enabled link. */
    internal suspend fun recordDestination(id: String, destination: String, group: String) =
        store.transaction { state ->
            remember(state, id, destination, group)
            state.routeEpochs.remove(id)
        }

    private fun remember(state: SyncState, id: String, destination: String, group: String) {
        if (state.group != group) throw SyncFailure(SyncError.STALE_CHOICE)
        if (state.destinations[id] != destination) {
            state.eventLog.forgetRoute("$id/out")
            state.cloudFolders.remove(id)
        }
        state.destinations[id] = destination
        state.publishedGroups += group
    }

    internal suspend fun unbind(id: String) = store.transaction { it.routeEpochs.remove(id) }

    suspend fun change(address: Address, value: JsonElement?, delete: Boolean = false): Event =
        changeAll(mapOf(address to value), delete).single()

    /** One storage transaction, including when a mutation spans several outgoing packets. */
    suspend fun changeAll(values: Map<Address, JsonElement?>, delete: Boolean = false): List<Event> = store.transaction { s ->
        val stamp = if (values.isNotEmpty()) s.nextVersion(clock()) else null
        val events = values.map { (address, value) ->
            Event(newId(), s.generation, address, version(s, address.section),
                requireNotNull(stamp), if (delete) "delete" else "put", value)
                .also { require(schema.supports(it)) { "Not a registered shared field" } }
        }
        events.chunked(MAX_BATCH).forEach { validate(s, Packet(group = s.group, generation = s.generation, events = it)) }
        events.forEach { accept(s, it) }
        events
    }

    suspend fun clear(section: String): Event = store.transaction { s ->
        val stamp = s.nextVersion(clock())
        val e = Event(newId(), s.generation, Address(section, ""), stamp, stamp, "clear")
        require(schema.supports(e))
        accept(s, e)
        e
    }

    /** A durable local timestamp/value pair. It can be replaced only before exposure to another device. */
    suspend fun captureLocalProgress(event: Event) = store.transaction { s ->
        require(event.action == "put" && event.changed.device == s.device &&
            splitProfileSection(logical(event.address).section)?.second == "progress")
        validate(s, Packet(group = s.group, generation = s.generation, events = listOf(event)))
        check(!s.eventLog.contains(event.id))
        val address = logical(event.address)
        val previous = s.records.asSequence().filter { logical(it.address) == address }.maxByOrNull { it.changed }
        // Keep the start of the current window, or start the next one at the last offered position.
        val pendingSince = previous?.takeIf { it.changed.device == s.device }?.let {
            s.progressPendingSince[it.id] ?: it.changed.timeMs
        } ?: event.changed.timeMs
        accept(s, event)
        if (s.records.any { it.id == event.id }) {
            s.unpublishedProgress += event.id
            s.progressPendingSince[event.id] = pendingSince
        } else discardUnpublished(s, event.id)
    }

    /** Explicit receipt sets support gaps, relay, dual routes and retries after process death. */
    suspend fun packet(route: String): Packet = store.transaction { s ->
        val events = mutableListOf<Event>()
        var bytes = syncJson.encodeToString(Packet.serializer(), Packet(group = s.group, generation = s.generation, events = emptyList())).toByteArray().size
        val cutoff = dueBefore
        s.eventLog.forOutgoing(route, s.unpublishedProgress.size) { event ->
            if (heldProgress(s, event, cutoff)) return@forOutgoing true
            val next = syncJson.encodeToString(Event.serializer(), event).toByteArray().size + if (events.isEmpty()) 0 else 1
            if (bytes + next > MAX_PACKET_BYTES) {
                if (events.isEmpty()) throw SyncFailure(SyncError.QUOTA)
                return@forOutgoing false
            }
            events += event; bytes += next
            events.size < MAX_BATCH
        }
        events.forEach { s.removeProgressHold(it.id) }
        Packet(group = s.group, generation = s.generation, events = events)
    }

    suspend fun acknowledge(route: String, generation: String, receipt: Receipt) = store.transaction { s ->
        if (generation != s.generation) throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        require(receipt.applied.all { it in receipt.received })
        require(s.eventLog.containsAll(receipt.received))
        s.eventLog.acknowledge(route, receipt)
    }

    suspend fun receive(packet: Packet, storedOn: String? = null): Receipt = store.transaction { s ->
        validate(s, packet)
        val incoming = packet.events.filterNot { s.eventLog.contains(it.id) }
        if (incoming.distinctBy { it.id }.size != incoming.size) throw SyncFailure(SyncError.INVALID_DATA)
        // An ID is immutable, including when it returns by a different provider.
        packet.events.forEach { e ->
            val old = s.eventLog.event(e.id)
            if (old != null && old != e) throw SyncFailure(SyncError.INVALID_DATA)
        }
        val unknown = incoming.filterNot(schema::supports)
        if (unknown.isNotEmpty()) {
            val unknownBytes = (s.pending.values + unknown)
                .sumOf { syncJson.encodeToString(Event.serializer(), it).toByteArray().size.toLong() }
            if (unknownBytes > pendingLimit) throw SyncFailure(SyncError.PENDING_LIMIT)
        }
        incoming.forEach { accept(s, it) }
        val receipt = Receipt(packet.events.map { it.id }.toSet(), packet.events.filter { s.eventLog.applied(it.id) }.map { it.id }.toSet())
        storedOn?.let { s.eventLog.acknowledge(it, Receipt(receipt.received)) }
        receipt
    }

    suspend fun replayUnknown(): Int = store.transaction { s ->
        val understood = s.pending.values.filter(schema::supports)
        understood.forEach { e -> apply(s, e); s.eventLog.markApplied(e.id); s.pending.remove(e.id) }
        if (understood.isNotEmpty()) s.significantRevision++
        understood.size
    }

    suspend fun datasetIdentity(): Pair<String, String> = store.read { it.group to it.generation }

    internal suspend fun cloudDevice(): String = store.transaction { it.device }

    private val dueBefore get() = clock() - PROGRESS_PUBLICATION_MS

    private fun heldProgress(s: SyncState, event: Event, cutoff: Long) =
        event.id in s.unpublishedProgress && (s.progressPendingSince[event.id] ?: event.changed.timeMs) > cutoff

    private fun cloudWriterKey(s: SyncState, route: String, folder: String? = null) =
        syncJson.encodeToString(listOf(s.device, route, s.group) + listOfNotNull(folder))

    internal fun cloudPort(route: String, folder: String? = null): CloudRegisterPort = object : CloudRegisterPort {
        private val destination = route.removeSuffix("/out")
        private fun key(state: SyncState) = cloudWriterKey(state, route, folder)
        private fun state(s: SyncState): CloudWriterState = s.cloudWriters[key(s)] ?: CloudWriterState()
        override suspend fun writer() = store.inspect { state(it) }
        override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long) = store.transaction { s ->
            val old = state(s)
            val latest = maxOf(old.reserved, visibleNumber)
            if (old != expected || latest == Long.MAX_VALUE) throw SyncFailure(SyncError.STALE_CHOICE)
            (latest + 1).also { s.cloudWriters[key(s)] = old.copy(reserved = it) }
        }
        override suspend fun verify(expectedNumber: Long, state: CloudWriterState) {
            store.transaction { s ->
                if (state(s).reserved != expectedNumber || state.verified != expectedNumber || state.reserved != expectedNumber)
                    throw SyncFailure(SyncError.STALE_CHOICE)
                s.cloudWriters[key(s)] = state
            }
            if (state.full == expectedNumber) pruneCloudJournal()
        }
        override suspend fun needsSnapshot(ready: List<CloudRegister>): Boolean {
            val (writer, journal) = store.inspect { s ->
                state(s) to if (s.eventLog.hasAtLeastEvents(CLOUD_JOURNAL_LIMIT))
                    s.eventLog.journalAfter(emptySet()) else emptyList()
            }
            if (journal.isEmpty()) return false
            val published = writer.snapshotCoverage().associate { it.key to it.version }
            val planned = ready.associate { it.key to it.version }
            return journal.asSequence().filter { coveredBy(it, planned) && !coveredBy(it, published) }
                .take(CLOUD_JOURNAL_LIMIT).count() == CLOUD_JOURNAL_LIMIT
        }
        override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>): List<CloudRegister> {
            val (sections, ready, pending) = store.transaction { s ->
                if (folder != null) s.cloudFolders[destination] = folder
                val cutoff = dueBefore
                val ready = s.records.mapNotNull { event ->
                    if (heldProgress(s, event, cutoff)) {
                        // A full snapshot keeps the position already exposed by this cloud.
                        visible[cloudRecord(event).key]?.event
                            ?.takeIf { it.sectionVersion == event.sectionVersion && it.changed < event.changed }
                    } else {
                        s.removeProgressHold(event.id)
                        event
                    }
                }
                Triple(s.sections.toMap(), ready, s.pending.values.toList())
            }
            return cloudRegisters(sections, ready, pending)
        }
        override suspend fun merge(records: Collection<CloudRegister>) = mergeCloudRegisters(records)
    }

    private fun coveredBy(event: Event, coverage: Map<CloudRegisterKey, CloudRegisterVersion>): Boolean {
        val record = cloudRecord(event, opaque = !schema.supports(event))
        if (coverage[record.key]?.let { it >= record.version } == true) return true
        if (record.opaque) return false
        val section = coverage[CloudRegisterKey(Address(record.address.section, ""), "section")]?.section
        if (section != null && (section > event.sectionVersion || event.action == "clear" && section == event.sectionVersion))
            return true
        val profile = splitProfileSection(record.address.section)?.first ?: return false
        return event.action == "put" &&
            coverage[CloudRegisterKey(Address("profiles", profile), "record")]?.deletedProfile == true
    }

    private data class JournalCut(
        val group: String,
        val generation: String,
        val epochs: Map<String, String>,
        val snapshots: Map<String, List<CloudRegisterCoverage>>,
    )

    private fun journalCut(s: SyncState): JournalCut? {
        val files = s.routeEpochs.keys.intersect(s.fileRoutes)
        if (files.isEmpty()) return null
        val snapshots = files.associateWith {
            val folder = s.cloudFolders[it] ?: return null
            s.cloudWriters[cloudWriterKey(s, "$it/out", folder)]?.snapshotCoverage().orEmpty()
        }
        if (snapshots.values.any { it.isEmpty() }) return null
        return JournalCut(s.group, s.generation, s.routeEpochs.toMap(), snapshots)
    }

    private suspend fun pruneCloudJournal() {
        val (cut, events, unacked) = store.inspect { s ->
            val cut = journalCut(s) ?: return@inspect null
            val unacked = (cut.epochs.keys - cut.snapshots.keys).flatMapTo(hashSetOf()) { id ->
                s.eventLog.journalNotAckedTo("$id/out").map { it.id }
            }
            Triple(cut, s.eventLog.journalAfter(emptySet()), unacked + s.unpublishedProgress)
        } ?: return
        val snapshots = cut.snapshots.values.map { entries -> entries.associate { it.key to it.version } }
        val covered = events.asSequence().filter { event -> event.id !in unacked && snapshots.all { coveredBy(event, it) } }
            .mapTo(hashSetOf()) { it.id }
        if (covered.isEmpty()) return
        store.transaction { s ->
            // Bindings and the full snapshot in each cloud must still describe the same cut.
            if (journalCut(s) == cut) s.eventLog.discardCovered(covered)
        }
    }

    private data class MergeRevision(
        val group: String, val generation: String, val progress: Long, val significant: Long,
        val clock: Long?, val held: Set<String>,
    )

    private fun mergeRevision(s: SyncState) = MergeRevision(s.group, s.generation, s.progressRevision,
        s.significantRevision, s.versionClock, s.unpublishedProgress.toSet())

    internal suspend fun mergeCloudRegisters(records: Collection<CloudRegister>) {
        if (records.isEmpty()) return
        if (records.any { !it.valid() }) throw SyncFailure(SyncError.INVALID_DATA)
        val ordered = records.sortedBy { if (it.event == null) 0 else if (it.version.deletedProfile) 1 else 2 }
        while (true) {
            currentCoroutineContext().ensureActive()
            val (revision, working) = store.inspect { s ->
                mergeRevision(s) to SyncState(s.group, s.device, s.generation, sections = s.sections.toMutableMap(),
                    records = s.records.toMutableList(), pending = s.pending.toMutableMap(), versionClock = s.versionClock,
                    progressRevision = s.progressRevision, significantRevision = s.significantRevision,
                    unpublishedProgress = s.unpublishedProgress.toMutableSet(),
                    progressPendingSince = s.progressPendingSince.toMutableMap())
            }
            val candidates = cloudMergeCandidates(working, ordered)
            val fresh = if (candidates.isEmpty()) emptyList() else store.inspect { s ->
                if (mergeRevision(s) != revision) return@inspect null
                candidates.filterNot { event ->
                    if (!s.eventLog.contains(event.id)) return@filterNot false
                    val previous = s.eventLog.event(event.id)
                    if (previous != null && previous != event) throw SyncFailure(SyncError.INVALID_DATA)
                    true
                }
            } ?: continue

            var pendingBytes = if (fresh.any { !schema.supports(it) })
                working.pending.values.sumOf { syncJson.encodeToString(it).encodeToByteArray().size.toLong() } else 0
            for (event in fresh) {
                if (!schema.supports(event)) {
                    pendingBytes += syncJson.encodeToString(event).encodeToByteArray().size
                    if (pendingBytes > pendingLimit) throw SyncFailure(SyncError.PENDING_LIMIT)
                }
                accept(working, event)
            }

            if (fresh.isEmpty() && working.versionClock == revision.clock) return
            val discarded = revision.held - working.unpublishedProgress
            val saved = store.transaction { s ->
                if (mergeRevision(s) != revision) return@transaction false
                if (fresh.isNotEmpty()) {
                    discarded.forEach { s.removeProgressHold(it); discardUnpublished(s, it) }
                    working.journal.values.forEach { event ->
                        s.eventLog.append(event)
                        if (working.eventLog.applied(event.id)) s.eventLog.markApplied(event.id)
                    }
                    s.records.clear()
                    s.records.addAll(working.records)
                    s.sections.clear()
                    s.sections.putAll(working.sections)
                    s.pending.clear()
                    s.pending.putAll(working.pending)
                    s.progressRevision = working.progressRevision
                    s.significantRevision = working.significantRevision
                }
                s.versionClock = working.versionClock
                true
            }
            if (saved) return
        }
    }

    private fun cloudMergeCandidates(s: SyncState, ordered: List<CloudRegister>): List<Event> {
        val current = s.records.associateBy { it.id } + s.pending
        val winners = s.records.asSequence().map(::cloudRecord).groupingBy { it.key }
            .reduce { _, first, next -> if (first.version >= next.version) first else next }
        val events = linkedMapOf<String, Event>()
        for (record in ordered) {
            s.observeVersion(maxOf(record.sectionVersion.timeMs, record.changed.timeMs))
            val event = record.event?.copy(generation = s.generation) ?: run {
                if (record.sectionVersion <= version(s, record.address.section)) continue
                val bytes = syncJson.encodeToString(record).encodeToByteArray()
                Event("section-${UUID.nameUUIDFromBytes(bytes)}", s.generation, record.address,
                    record.sectionVersion, record.changed, "clear")
            }
            if (record.event != null && !record.opaque && record.address != logical(event.address) && schema === SharedSchema)
                throw SyncFailure(SyncError.INVALID_DATA)
            val sameId = current[event.id] ?: events[event.id]
            if (sameId != null) {
                if (sameId != event) throw SyncFailure(SyncError.INVALID_DATA)
                continue
            }
            if (!record.opaque && event.action != "clear" && schema.supports(event)) {
                if (event.sectionVersion < version(s, event.address.section)) continue
                if (winners[record.key]?.version?.let { it > record.version } == true) continue
                val owner = splitProfileSection(logical(event.address).section)?.first
                if (owner != null && schema === SharedSchema && event.action == "put" &&
                    winners[CloudRegisterKey(Address("profiles", owner), "record")]?.version?.deletedProfile == true) continue
            }
            events[event.id] = event
        }
        return events.values.toList()
    }

    /** Read projected registers for internal settings and favorites without exporting sync events. */
    suspend fun nonProgressRecords(): List<Event> = store.read { state ->
        state.records.filter { event ->
            val section = logical(event.address).section
            section != "progress" && splitProfileSection(section)?.second != "progress"
        }
    }

    /** Includes current Room drafts for a mutation spanning every register of a profile. */
    suspend fun registerAddresses(predicate: (Event) -> Boolean): List<Address> = store.transaction { state ->
        state.records.filter(predicate).map { it.address }
    }

    suspend fun snapshot(): Snapshot = store.transaction { s ->
        s.clearProgressHolds()
        snapshot(s)
    }

    /** Initial remote choice: CAS protects edits made while the choice dialog was open. No echoed local writes. */
    suspend fun replaceLocal(remote: Snapshot, expected: Snapshot) = store.transaction { s ->
        if (snapshot(s).copy(packedAtMs = expected.packedAtMs) != expected) throw SyncFailure(SyncError.STALE_CHOICE)
        install(s, remote)
    }

    /** Only after confirmed enrollment AND explicit remote-wins choice; provider switching never calls this. */
    suspend fun joinRemoteGroup(remote: Snapshot, expected: Snapshot) = store.transaction { s ->
        if (snapshot(s).copy(packedAtMs = expected.packedAtMs) != expected) throw SyncFailure(SyncError.STALE_CHOICE)
        if (s.group != remote.group) s.routeEpochs.clear()
        s.group = remote.group
        s.retired.clear()
        install(s, remote)
    }

    /** Confirmed remote-wins switch of the whole dataset (owner pipeline 2026-12-08): install the remote
     * set, move to its group and record the route binding — all in ONE transaction, so the local
     * history and the saved link never diverge, whatever interrupts the caller. Owner decision
     * 2026-12-10 (variant C): for a TV ALREADY in this cloud's group the choice is the same fold —
     * the events this route has not received carry into the new generation with their IDs and
     * timestamps; a TV joining the group replaces its set without a carry. */
    internal suspend fun switchGroup(remote: Snapshot, expected: Snapshot, routeId: String, destinationId: String) =
        store.transaction { s ->
            if (snapshot(s).copy(packedAtMs = expected.packedAtMs) != expected) throw SyncFailure(SyncError.STALE_CHOICE)
            val carry = if (s.group == remote.group) carryOver(s, "$routeId/out") else emptyList()
            if (s.group != remote.group) { s.routeEpochs.clear(); s.retired.clear(); s.group = remote.group }
            install(s, remote)
            carry.forEach { accept(s, it.copy(generation = remote.generation)) }
            remember(s, routeId, destinationId, remote.group)
            s.routeEpochs.remove(routeId)
        }

    /** Publish this exact snapshot durably before advancing. A fork requires a separately approved policy. */
    suspend fun prepareReplacement(): Snapshot = store.transaction { s ->
        s.clearProgressHolds()
        snapshot(s).copy(generation = newId(), parent = s.generation)
            .let { snap -> snap.copy(records = snap.records.map { it.copy(generation = snap.generation) },
                unapplied = snap.unapplied.map { it.copy(generation = snap.generation) }) }
    }

    suspend fun commitReplacement(published: Snapshot, expected: Snapshot, compaction: Boolean = false) = store.transaction { s ->
        if (snapshot(s).copy(packedAtMs = expected.packedAtMs) != expected || published.parent != s.generation)
            throw SyncFailure(SyncError.STALE_CHOICE)
        // Caller has durable publication proof; records may only represent the captured local set.
        if (published.records.map { it.copy(generation = expected.generation) } != (if (compaction) expected.records.filter(::keepAfterCompaction) else expected.records) ||
            published.unapplied.map { it.copy(generation = expected.generation) } != expected.unapplied ||
            published.sections != expected.sections || published.coveredIds != (if (compaction)
                (expected.records.filter(::keepAfterCompaction) + expected.unapplied).map { it.id }.toSet() else expected.coveredIds))
            throw SyncFailure(SyncError.INVALID_DATA)
        install(s, published)
    }

    /** The selected data were durably published. Preserve local edits made during upload. */
    internal suspend fun commitPublication(published: Snapshot, sourceGroup: String, sourceGeneration: String) = store.transaction { s ->
        val seen = s.eventLog.coveredIds() + currentEventIds(s)
        if (s.group != sourceGroup || s.generation != sourceGeneration || !seen.containsAll(published.coveredIds))
            throw SyncFailure(SyncError.STALE_CHOICE)
        val later = s.eventLog.journalAfter(published.coveredIds)
        if ((seen - published.coveredIds) != later.map { it.id }.toSet()) throw SyncFailure(SyncError.STALE_CHOICE)
        if (s.group != published.group) {
            s.routeEpochs.clear()
            s.group = published.group
            s.retired.clear()
        }
        install(s, published)
        later.forEach { accept(s, it.copy(generation = published.generation)) }
    }

    /** Owner decision 2026-12-10 (variant C): a generation transition always replaces the dataset.
     *  A FOLD — a new generation of the SAME group — never asks and never loses the journal. The
     *  events that carry into the new generation are THIS TV's OWN events that this route has not
     *  received yet ([SyncEventLog.journalNotAckedTo] filtered by [SyncState.device]): an event
     *  acked only by another cloud was not sent here and travels; an event acked here is already
     *  in the cloud and is NOT re-sent (the fold cut drops tombstones and stale progress, so
     *  re-sending covered history would loop and could resurrect deleted records). Received events
     *  of other TVs are not carried: they travel in the cut, and a packet that landed in the
     *  superseded journal after the folder read it is recovered at the source — the sender
     *  re-reads the head before acknowledging, the folder re-reads the superseded journals before
     *  removing them. Carried events keep their IDs and timestamps and merge normally (like
     *  `later` in commitPublication), in the SAME transaction as the install. A different-group
     *  head is not a fold: it never reaches here ([SyncRoutePort.reconcile] raises
     *  [SyncError.INITIAL_CHOICE_REQUIRED]). */
    suspend fun acceptReplacement(remote: Snapshot, expected: Snapshot, route: String) = store.transaction { s ->
        if (snapshot(s).copy(packedAtMs = expected.packedAtMs) != expected) throw SyncFailure(SyncError.STALE_CHOICE)
        val carry = carryOver(s, route)
        install(s, remote)
        carry.forEach { accept(s, it.copy(generation = remote.generation)) }
    }

    /** The fold carry (owner decision 2026-12-10): this TV's own events this route has not received. */
    private fun carryOver(s: SyncState, route: String): List<Event> =
        s.eventLog.journalNotAckedTo(route).filter { it.changed.device == s.device }

    /** Вторая потеря закрывается у источника (решение владельца 2026-12-10): сворачивающий после commit
     *  новой головы и до удаления журналов старого поколения перечитывает их. События, которых нет в
     *  принятый срез, сливаются обычным merge в новое поколение (те же ID и timestamp, дубликаты гасятся
     *  по ID) и повторно предлагаются облаку. Пакет другой group — не свёртка, пропускается. Прерывание
     *  между commit и удалением безопасно: любая последующая уборка тоже сначала перечитывает. */
    suspend fun mergeSuperseded(bytes: ByteArray) = store.transaction { s ->
        val packet = runCatching { syncJson.decodeFromString(Packet.serializer(), bytes.decodeToString()) }.getOrNull()
        if (packet != null && packet.format == 1 && packet.group == s.group) {
            packet.events.asSequence()
                .filter { it.id.isNotBlank() && it.changed.device.isNotBlank() }
                .distinctBy { it.id }
                .filterNot { s.eventLog.contains(it.id) }
                .forEach { accept(s, it.copy(generation = s.generation)) }
        }
    }

    /** Safe compaction: remove tombstones only at a new generation barrier; retain ALL opaque data. */
    suspend fun prepareCompaction(): Snapshot = prepareReplacement().let { snap ->
        val records = snap.records.filter(::keepAfterCompaction)
        snap.copy(records = records, coveredIds = (records + snap.unapplied).map { it.id }.toSet())
    }

    private fun keepAfterCompaction(event: Event) =
        event.action != "delete" || (schema === SharedSchema && event.address.section == "profiles")

    private fun snapshot(s: SyncState): Snapshot {
        val empty = Snapshot(group = s.group, generation = s.generation, parent = s.parent, packedAtMs = clock(),
            sections = s.sections.toMap(), records = emptyList(), unapplied = emptyList(), coveredIds = emptySet())
        var budget = MAX_SNAPSHOT_BYTES.toLong() - syncJson.encodeToString(Snapshot.serializer(), empty).toByteArray().size
        for (event in s.records.asSequence() + s.pending.values.asSequence()) {
            budget -= syncJson.encodeToString(Event.serializer(), event).toByteArray().size + 1
            if (budget < 0) throw SyncFailure(SyncError.QUOTA)
        }
        val current = currentEventIds(s)
        val journalIds = s.eventLog.coveredIds(budget)
        if ((current - journalIds).sumOf { it.encodeToByteArray().size.toLong() + 3 } +
            journalIds.sumOf { it.encodeToByteArray().size.toLong() + 3 } > budget) throw SyncFailure(SyncError.QUOTA)
        return empty.copy(records = s.records.toList(), unapplied = s.pending.values.toList(),
            coveredIds = journalIds + current)
    }

    private fun currentEventIds(s: SyncState) =
        (s.records.asSequence() + s.pending.values.asSequence()).map { it.id }.toSet()

    private fun install(s: SyncState, snap: Snapshot) {
        if (snap.format != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        if (snap.group != s.group) throw SyncFailure(SyncError.INVALID_DATA)
        if (snap.generation in s.retired) throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        // Unknown replacement semantics cannot safely replace the local set.
        if (snap.records.any { !schema.supports(it) }) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        if ((snap.records + snap.unapplied).any { it.generation != snap.generation } ||
            !(snap.records + snap.unapplied).all { it.id in snap.coveredIds }) throw SyncFailure(SyncError.INVALID_DATA)
        val opaqueBytes = snap.unapplied.sumOf { syncJson.encodeToString(Event.serializer(), it).toByteArray().size.toLong() }
        if (opaqueBytes > pendingLimit) throw SyncFailure(SyncError.PENDING_LIMIT)
        s.observeVersion((snap.records.asSequence() + snap.unapplied.asSequence())
            .maxOfOrNull { maxOf(it.changed.timeMs, it.sectionVersion.timeMs) } ?: Long.MIN_VALUE)
        s.observeVersion(snap.sections.values.maxOfOrNull { it.timeMs } ?: Long.MIN_VALUE)
        if (s.generation != snap.generation) s.retired += s.generation
        s.generation = snap.generation; s.parent = snap.parent
        s.sections.clear(); s.sections.putAll(snap.sections)
        s.records.clear(); s.records.addAll(snap.records)
        s.pending.clear(); s.clearProgressHolds()
        s.pending.putAll(snap.unapplied.associateBy { it.id })
        s.eventLog.reset(snap.coveredIds, s.pending.keys)
        s.significantRevision++
        // Received data are conveyed as a snapshot, never synthesized into new outgoing events.
    }

    private fun validate(s: SyncState, p: Packet) {
        if (p.format != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        if (p.group != s.group) throw SyncFailure(SyncError.INVALID_DATA)
        if (p.generation != s.generation) throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        if (p.events.size > MAX_BATCH || syncJson.encodeToString(Packet.serializer(), p).toByteArray().size > MAX_PACKET_BYTES ||
            p.events.any { it.generation != p.generation || it.id.isBlank() || it.changed.device.isBlank() })
            throw SyncFailure(SyncError.INVALID_DATA)
    }

    private fun logical(address: Address) = if (schema === SharedSchema) address.logical() else address

    private fun version(s: SyncState, section: String): Stamp {
        val logical = logical(Address(section, "")).section
        val legacy = splitProfileSection(logical)?.takeIf { it.first == LEGACY_PROFILE_ID }?.second
            ?.takeUnless { it == "settings" }
        return maxOf(s.sections[logical] ?: Stamp(Long.MIN_VALUE, ""),
            s.sections[legacy] ?: Stamp(Long.MIN_VALUE, ""))
    }
    private fun accept(s: SyncState, e: Event) {
        s.observeVersion(maxOf(e.changed.timeMs, e.sectionVersion.timeMs))
        s.eventLog.append(e)
        if ((e.address.section == "progress" || splitProfileSection(e.address.section)?.second == "progress") && e.action != "clear") s.progressRevision++ else s.significantRevision++
        if (schema.supports(e)) { apply(s, e); s.eventLog.markApplied(e.id) } else s.pending[e.id] = e
    }

    private fun discardUnpublished(s: SyncState, id: String) {
        s.eventLog.discard(id)
    }

    private fun apply(s: SyncState, e: Event) {
        val address = logical(e.address)
        val section = address.section
        val owner = splitProfileSection(section)?.first
        if (schema === SharedSchema && owner != null && e.action == "put" &&
            s.records.any { it.address == Address("profiles", owner) && it.action == "delete" }) return
        val currentVersion = version(s, section)
        if (e.sectionVersion < currentVersion) return
        if (e.sectionVersion > currentVersion) {
            s.sections[e.address.section] = e.sectionVersion
            s.records.removeAll {
                (logical(it.address).section == section).also { removed ->
                    if (removed && s.removeProgressHold(it.id)) discardUnpublished(s, it.id)
                }
            }
        }
        if (e.action == "clear") return
        val old = s.records.filter { logical(it.address) == address }.maxByOrNull { it.changed }
        if (section == "profiles" && old?.action == "delete" && e.action != "delete") return
        if (old == null || (section == "profiles" && e.action == "delete" && old.action != "delete") || e.changed > old.changed) {
            if (old != null && s.removeProgressHold(old.id)) discardUnpublished(s, old.id)
            s.records.removeAll { logical(it.address) == address }; s.records += e
            if (schema === SharedSchema && section == "profiles" && e.action == "delete") {
                s.records.removeAll {
                    (it.action == "put" && splitProfileSection(logical(it.address).section)?.first == address.entity)
                        .also { removed -> if (removed && s.removeProgressHold(it.id)) discardUnpublished(s, it.id) }
                }
            }
        } else if (e.changed == old.changed && e.id != old.id && e.value != old.value) {
            // A device must not emit two different values for one register in the same millisecond.
            throw SyncFailure(SyncError.INVALID_DATA)
        }
    }
}

private const val CLOUD_JOURNAL_LIMIT = 256

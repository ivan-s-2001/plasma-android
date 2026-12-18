package app.plasmatv.tv.data.history

import androidx.room.withTransaction
import app.plasmatv.core.sync.*
import java.util.UUID
import app.plasmatv.tv.data.profile.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal fun android.database.sqlite.SQLiteException.asSyncFailure() = SyncFailure(when (this) {
    is android.database.sqlite.SQLiteDatabaseLockedException,
    is android.database.sqlite.SQLiteTableLockedException,
    is android.database.sqlite.SQLiteFullException,
    is android.database.sqlite.SQLiteDiskIOException -> SyncError.TEMPORARY_FAILURE
    else -> SyncError.STORAGE
}).also { it.initCause(this) }

internal suspend fun <T> syncStorageIo(block: suspend () -> T): T = withContext(Dispatchers.IO) {
    try {
        block()
    } catch (e: android.database.sqlite.SQLiteException) {
        throw e.asSyncFailure()
    } catch (e: IllegalStateException) {
        val origin = e.stackTrace.firstOrNull()?.className.orEmpty()
        if (e is kotlinx.coroutines.CancellationException ||
            !(origin.startsWith("androidx.room.") || origin.startsWith("androidx.sqlite."))) throw e
        throw SyncFailure(SyncError.STORAGE).also { it.initCause(e) }
    }
}

/** Room WAL persists merge state, receipts, opaque inbox and materialized history atomically. */
class HistorySyncStore(private val db: HistoryDatabase) : SyncStore {
    private val eventLog = RoomSyncEventLog(db)

    override suspend fun <T> read(block: (SyncReadView) -> T): T = syncStorageIo {
        // Initialization and quarantine need a writer. Re-read under its lock in case another caller repaired it.
        val state = readableState()
        if (state != null) block(state) else transaction(block)
    }

    override suspend fun <T> inspect(block: (SyncState) -> T): T = syncStorageIo {
        val state = readableState()
        if (state == null || state.journal.isNotEmpty() || state.seen.isNotEmpty() || state.receipts.isNotEmpty()) {
            transaction(block)
        } else {
            state.eventLog = eventLog
            block(state)
        }
    }

    private suspend fun readableState(): SyncState? = try {
        db.dao().readableStateChunks()?.decodeSyncState()
    } catch (e: Exception) {
        if (!isStateReadFailure(e)) throw e
        null
    }

    override suspend fun <T> transaction(block: (SyncState) -> T): T = syncStorageIo {
        db.withTransaction {
            val dao = db.dao()
            val (raw, s) = readState(dao, eventLog)
            loadSharedState(dao, s, eventLog)
            val before = s.records.filter(::materialized)
            val generation = s.generation
            val progressRevision = s.progressRevision
            val significantRevision = s.significantRevision
            val result = block(s)
            if (s.generation != generation) rebuildHistory(dao, s) else projectHistoryChanges(dao, s, before)
            if (s.generation != generation && dao.meta(ONBOARDING_COMPLETE) != "1" && dao.profiles().isNotEmpty()) {
                val beforeIds = before.map { it.id }.toSet()
                if (s.records.any { materialized(it) && it.id !in beforeIds }) {
                    dao.putMeta(MetaEntity(ONBOARDING_RESTORED, "1"))
                }
            }
            dao.persistState(s, raw, significantRevision)
            updateRevisions(dao, s, progressRevision, significantRevision)
            result
        }
    }
}

/** Runs INSIDE the existing history write transaction; local writes never wait for any provider. */
internal suspend fun captureSharedChanges(dao: HistoryDao, log: RoomSyncEventLog, ops: List<PendingOp>, device: String, now: Long, flush: Boolean = false) {
    val (raw, s) = readState(dao, log)
    loadSharedState(dao, s, log)
    val before = s.records.filter(::materialized)
    val progressRevision = s.progressRevision
    val significantRevision = s.significantRevision
    for (op in ops) {
        captureLocalOp(s, op, device, now)
        if (flush && op.field == "progress") {
            val current = s.records.firstOrNull { it.matches(op.address()) }
            if (current != null && s.removeProgressHold(current.id)) s.significantRevision++
        }
    }
    projectHistoryChanges(dao, s, before, ops.map(PendingOp::address).toSet())
    dao.persistState(s, raw, significantRevision)
    updateRevisions(dao, s, progressRevision, significantRevision)
}

private fun PendingOp.address(): Address = Address(
    if (field == "episodeFile") field else profileSection(profileId, field), entityKey, source = subKey,
)

private suspend fun captureLocalOp(s: SyncState, op: PendingOp, device: String, now: Long) {
    val store = object : SyncStore { override suspend fun <T> transaction(block: (SyncState) -> T): T = block(s) }
    val core = SyncCore(store)
    val address = op.address()
    if (op.field != "episodeFile" && s.records.any {
            it.address == Address("profiles", op.profileId) && it.action == "delete"
        }) return
    val value = syncJson.parseToJsonElement(op.payload).jsonObject
    // Cache title and magnet URLs (which may contain tracker passkeys) NEVER leave the device.
    val shared = JsonObject(value.filterKeys { it != "magnet" && it != "title" })
    val action = if (op.field == "episodeFile" && shared["season"] == JsonNull) "delete" else "put"
    val previous = s.records.firstOrNull { it.matches(address) && it.changed == Stamp(now, device) }
    if (previous != null && previous.value == shared && previous.action == action) return
    val stamp = s.nextVersion(now, device)
    val e = Event(op.opId, s.generation, address, sectionVersion(s, address.section), stamp, action, shared)
    if (op.field == "progress") core.captureLocalProgress(e)
    else core.receive(Packet(group = s.group, generation = s.generation, events = listOf(e)))
}

private suspend fun updateRevisions(dao: HistoryDao, s: SyncState, progress: Long, significant: Long) {
    if (s.progressRevision != progress) dao.bumpRevision(PROGRESS_REVISION)
    if (s.significantRevision != significant) dao.bumpRevision(SIGNIFICANT_REVISION)
}

/**
 * Removes history inside the caller's Room transaction and records it for sync: [addresses] become
 * delete tombstones, or with [clearSection] the whole section is cleared (a newer section version).
 * Other devices drop the same rows; an older write arriving later cannot bring them back.
 */
internal suspend fun captureSharedRemoval(dao: HistoryDao, log: RoomSyncEventLog, addresses: List<Address>, clearSection: String?, device: String, now: Long) {
    if (addresses.isEmpty() && clearSection == null) return
    val (raw, s) = readState(dao, log)
    loadSharedState(dao, s, log)
    val before = s.records.filter(::materialized)
    val progressRevision = s.progressRevision
    val significantRevision = s.significantRevision
    val store = object : SyncStore { override suspend fun <T> transaction(block: (SyncState) -> T): T = block(s) }
    val core = SyncCore(store)
    val events = if (clearSection != null) {
        val stamp = s.nextVersion(now, device)
        listOf(Event(UUID.randomUUID().toString(), s.generation, Address(clearSection, ""), stamp, stamp, "clear"))
    } else addresses.map { address ->
        Event(UUID.randomUUID().toString(), s.generation, address, sectionVersion(s, address.section),
            s.nextVersion(now, device), "delete")
    }
    for (batch in events.chunked(app.plasmatv.core.sync.MAX_BATCH)) {
        core.receive(Packet(group = s.group, generation = s.generation, events = batch))
    }
    projectHistoryChanges(dao, s, before)
    dao.persistState(s, raw, significantRevision)
    updateRevisions(dao, s, progressRevision, significantRevision)
}

internal fun isStateReadFailure(e: Exception) = e is android.database.sqlite.SQLiteBlobTooBigException || e is kotlinx.serialization.SerializationException

private suspend fun readState(dao: HistoryDao, log: RoomSyncEventLog): Pair<List<ByteArray>, SyncState> {
    val raw = try {
        val chunks = dao.syncStateChunks()
        chunks.decodeSyncState()?.let { return chunks to it }
        chunks
    } catch (e: Exception) {
        if (!isStateReadFailure(e)) throw e
        val copy = dao.readRecoveryCopy()
        val recovery = if (copy == null) "no usable recovery copy, restoring local history and profiles only"
            else "restoring local history, profiles and shared registers"
        android.util.Log.w("HistorySync", "Quarantining unreadable sync state (${e.javaClass.simpleName}): $recovery. Sync providers require reconnection.")
        val restored = importHistory(dao)
        for (record in copy?.records.orEmpty()) {
            val event = record.copy(generation = restored.generation)
            restored.records += event
            restored.journal[event.id] = event
            restored.seen += event.id
            restored.applied += event.id
        }
        restored.sections.putAll(copy?.sections.orEmpty())
        dao.quarantineChunks()
        dao.unlinkSyncProviders()
        log.reset(emptySet(), emptySet())
        dao.bumpRevision(SIGNIFICANT_REVISION)
        return emptyList<ByteArray>() to restored
    }
    return raw to importHistory(dao)
}

private suspend fun loadSharedState(dao: HistoryDao, state: SyncState, log: RoomSyncEventLog) {
    log.attach(state)
    val drafts = dao.progressDrafts()
    for (draft in drafts) {
        val op = PendingOp(draft.opId, draft.entityKey, "progress", draft.payload,
            subKey = draft.sourceKey, profileId = draft.profileId)
        try {
            syncJson.decodeFromString(ProgressPayload.serializer(), draft.payload)
        } catch (e: kotlinx.serialization.SerializationException) {
            android.util.Log.w("HistorySync", "Discarding malformed position draft")
            continue
        }
        captureLocalOp(state, op, draft.deviceId, draft.changedAt)
    }
    if (drafts.isNotEmpty()) dao.clearProgressDrafts()
}

/** Non-destructive migration of current materialized values; never interprets legacy Lamport as a date. */
private suspend fun importHistory(dao: HistoryDao): SyncState {
    val device = dao.deviceId { UUID.randomUUID().toString() }
    val s = SyncState(UUID.randomUUID().toString(), device, UUID.randomUUID().toString())
    fun add(section: String, entity: String, source: String, at: Long, value: JsonElement) {
        val cleaned = if (splitProfileSection(section)?.second == "progress") JsonObject(value.jsonObject.filterKeys { it != "magnet" && it != "title" }) else value
        val e = Event(UUID.randomUUID().toString(), s.generation, Address(section, entity, source = source),
            Stamp(Long.MIN_VALUE, ""), Stamp(at, device), value = cleaned)
        s.records += e; s.journal[e.id] = e; s.seen += e.id; s.applied += e.id
        if (splitProfileSection(section)?.second == "progress") s.unpublishedProgress += e.id
    }
    dao.allProgress().forEach { p -> add(profileSection(p.profileId, "progress"), p.entityKey, p.sourceKey, p.updatedAtMs,
        syncJson.encodeToJsonElement(ProgressPayload.serializer(), ProgressPayload(p.sourceKey, p.positionMs, p.durationMs,
            p.finished, p.generation, p.sessionId, p.sequence, p.filePath))) }
    dao.allWatched().forEach { w -> add(profileSection(w.profileId, "watched"), w.entityKey, "", w.updatedAtMs,
        syncJson.encodeToJsonElement(WatchedPayload.serializer(), WatchedPayload(w.watched, w.generation))) }
    dao.allTracks().forEach { t -> add(profileSection(t.profileId, "tracks"), t.entityKey, "", t.updatedAtMs,
        syncJson.encodeToJsonElement(TracksPayload.serializer(), TracksPayload(t.audioLanguage, t.audioLabel, t.textLanguage, t.textLabel, t.textOff))) }
    dao.allMappings().forEach { e -> add("episodeFile", e.seriesKey, e.sourceKey, e.updatedAtMs,
        syncJson.encodeToJsonElement(EpisodeFilePayload.serializer(), EpisodeFilePayload(e.sourceKey, e.season, e.episode))) }
    dao.profiles().forEach { row ->
        val pin = row.pin?.let { syncJson.decodeFromString(PinVerifier.serializer(), it) }
        add("profiles", row.id, "", row.createdAt, ProfilePayload(row.name,
            app.plasmatv.core.model.profile.ProfileColor.valueOf(row.color), pin, row.createdAt).encode())
    }
    return s
}

internal const val RECOVERY_COUNT = "sync.recovery.v1.count"
@kotlinx.serialization.Serializable
private data class RecoveryCopy(val records: List<Event>, val sections: Map<String, Stamp>)

private suspend fun HistoryDao.readRecoveryCopy(): RecoveryCopy? {
    val count = meta(RECOVERY_COUNT)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    if (count == 0) return RecoveryCopy(emptyList(), emptyMap())
    val encoded = buildString {
        repeat(count) { append(meta("sync.recovery.v1.$it") ?: return null) }
    }
    return try {
        syncJson.decodeFromString<RecoveryCopy>(java.util.Base64.getDecoder().decode(encoded).decodeToString())
    } catch (_: IllegalArgumentException) {
        null
    }
}

private suspend fun HistoryDao.persistState(s: SyncState, previous: List<ByteArray>, significantBefore: Long) {
    writeSyncState(syncJson.encodeToString(SyncState.serializer(), s), previous)
    val oldCount = meta(RECOVERY_COUNT)?.toIntOrNull()?.takeIf { it >= 0 }
    if (oldCount != null && previous.isNotEmpty() && s.significantRevision == significantBefore) return
    val copy = RecoveryCopy(s.records.filterNot(::materialized), s.sections.filterKeys { section ->
        (splitProfileSection(section)?.second ?: section) !in setOf("profiles", "episodeFile", "progress", "watched", "tracks")
    })
    val parts = if (copy.records.isEmpty() && copy.sections.isEmpty()) emptyList() else
        java.util.Base64.getEncoder().encodeToString(syncJson.encodeToString(copy).encodeToByteArray()).chunked(128 * 1024)
    parts.forEachIndexed { index, part -> putMeta(MetaEntity("sync.recovery.v1.$index", part)) }
    for (index in parts.size until (oldCount ?: 0)) deleteRecoveryPart("sync.recovery.v1.$index")
    putMeta(MetaEntity(RECOVERY_COUNT, parts.size.toString()))
}

private fun materialized(event: Event) = when (event.address.section) {
    "profiles", "episodeFile" -> true
    else -> when (event.profileSection()?.second) {
        "progress", "watched", "tracks" -> true
        else -> false
    }
}

private fun Event.matches(address: Address): Boolean = this.address == address ||
    this.address.copy(section = profileSection()?.let { (id, name) -> profileSection(id, name) }
        ?: this.address.section) == address

private fun sectionVersion(s: SyncState, section: String): Stamp {
    val legacy = splitProfileSection(section)?.takeIf { it.first == LEGACY_PROFILE_ID }?.second
    return maxOf(s.sections[section] ?: Stamp(Long.MIN_VALUE, ""), s.sections[legacy] ?: Stamp(Long.MIN_VALUE, ""))
}

private fun Event.projectionAddress(): Address = profileSection()?.let { (id, section) ->
    address.copy(section = profileSection(id, section))
} ?: address

private fun List<Event>.byRegister(): Map<Address, Event> = buildMap {
    for (event in this@byRegister) {
        val key = event.projectionAddress()
        val current = get(key)
        if (current == null || current.changed < event.changed) put(key, event)
    }
}

private suspend fun projectHistoryChanges(dao: HistoryDao, s: SyncState, before: List<Event>,
    overwritten: Set<Address> = emptySet()) {
    val after = s.records.filter(::materialized)
    if (before == after && overwritten.isEmpty()) return
    if (before.filter { it.address.section == "profiles" } != after.filter { it.address.section == "profiles" }) {
        rebuildHistory(dao, s)
        return
    }
    val old = before.byRegister()
    val current = after.byRegister()
    val removedProfiles = after.asSequence().filter { it.address.section == "profiles" && it.action == "delete" }
        .map { it.address.entity }.toSet()
    val keys = (old.keys + current.keys).filterTo(overwritten.toMutableSet()) { old[it] != current[it] }
    val activeProfiles = dao.profiles().mapTo(mutableSetOf(), ProfileEntity::id)
    for (key in keys) {
        val event = current[key]?.takeIf { it.action == "put" && it.sectionVersion >= sectionVersion(s, key.section) }
        if (event == null) {
            deleteProjectedRow(dao, key)
        } else {
            val profile = event.profileSection()?.first ?: LEGACY_PROFILE_ID
            if (profile in removedProfiles || (profile != LEGACY_PROFILE_ID && profile !in activeProfiles)) {
                deleteProjectedRow(dao, key)
                continue
            }
            if (event.profileSection() != null && profile == LEGACY_PROFILE_ID && activeProfiles.add(profile)) {
                dao.putProfile(legacyProfile())
            }
            val cached = if (splitProfileSection(key.section)?.second == "progress") {
                dao.progress(key.entity, key.source, profile)
            } else null
            putProjectedRow(dao, event, cached)
        }
    }
}

private suspend fun deleteProjectedRow(dao: HistoryDao, key: Address) {
    val scoped = splitProfileSection(key.section)
    val profile = scoped?.first ?: LEGACY_PROFILE_ID
    when (scoped?.second ?: key.section) {
        "progress" -> dao.deleteProgressRow(profile, key.entity, key.source)
        "watched" -> dao.deleteWatchedRow(profile, key.entity)
        "tracks" -> dao.deleteTrackRow(profile, key.entity)
        "episodeFile" -> dao.deleteEpisodeFileRemote(key.entity, key.source)
    }
}

private suspend fun rebuildHistory(dao: HistoryDao, s: SyncState) {
    val profiles = s.records.filter { it.address.section == "profiles" }
    val rows = profiles.filter { it.action == "put" }.mapNotNull(Event::toProfileRow).toMutableList()
    val hasLegacy = s.records.any { it.profileSection()?.first == LEGACY_PROFILE_ID }
    if (profiles.none { it.address.entity == LEGACY_PROFILE_ID } && hasLegacy) rows += legacyProfile()
    val active = rows.map { it.id }.toSet()
    val removed = profiles.filter { it.action == "delete" }.map { it.address.entity }.toSet()
    dao.profiles().filter { it.id !in active }.forEach {
        dao.deleteProfile(it.id)
        dao.deleteProfileCache(it.id)
    }
    rows.forEach { if (dao.profile(it.id) != it) dao.putProfile(it) }

    val cached = dao.allProgress().associateBy { Triple(it.profileId, it.entityKey, it.sourceKey) }
    dao.clearProgress(); dao.clearWatched(); dao.clearTracks(); dao.clearMappings()
    val history = s.records.filter(::materialized).byRegister().values
    for (e in history.filter { it.action == "put" }) {
        val scoped = e.profileSection()
        val profileId = scoped?.first ?: LEGACY_PROFILE_ID
        if (scoped != null && (profileId in removed || (profileId !in active && profileId != LEGACY_PROFILE_ID))) continue
        if (scoped != null && e.sectionVersion < sectionVersion(s, profileSection(profileId, scoped.second))) continue
        putProjectedRow(dao, e, cached[Triple(profileId, e.address.entity, e.address.source)])
    }
}

private suspend fun putProjectedRow(dao: HistoryDao, e: Event, cache: ProgressEntity?) {
    val key = e.address.entity
    val scoped = e.profileSection()
    val profileId = scoped?.first ?: LEGACY_PROFILE_ID
    when (scoped?.second ?: e.address.section) {
            "progress" -> {
                val p = syncJson.decodeFromJsonElement(ProgressPayload.serializer(), e.value!!)
                dao.putProgressRemote(ProgressEntity(key, p.source, p.source.substringAfter("btih:").substringBefore('/'),
                    p.filePath, cache?.title, p.positionMs, p.durationMs, p.finished, p.generation, p.session, p.sequence,
                    e.changed.timeMs, cache?.magnet, profileId))
            }
            "watched" -> {
                val w = syncJson.decodeFromJsonElement(WatchedPayload.serializer(), e.value!!)
                dao.putWatchedRemote(WatchedEntity(key, w.watched, w.generation, e.changed.timeMs, profileId))
            }
            "tracks" -> {
                val t = syncJson.decodeFromJsonElement(TracksPayload.serializer(), e.value!!)
                dao.putTrackPreferenceRemote(TrackPreferenceEntity(key, t.audioLanguage, t.audioLabel, t.textLanguage, t.textLabel, t.textOff, e.changed.timeMs, profileId))
            }
            "episodeFile" -> {
                val m = syncJson.decodeFromJsonElement(EpisodeFilePayload.serializer(), e.value!!)
                if (m.season != null && m.episode != null) dao.putEpisodeFileRemote(EpisodeFileEntity(key, m.source, m.season, m.episode, e.changed.timeMs))
            }
    }
}

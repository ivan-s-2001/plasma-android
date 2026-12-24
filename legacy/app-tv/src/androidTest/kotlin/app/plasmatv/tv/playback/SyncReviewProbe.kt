package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.room.withTransaction
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SecretStore
import app.plasmatv.tv.data.SettingsRepository
import app.plasmatv.tv.data.SharedData
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.data.profile.CurrentProfile
import app.plasmatv.tv.data.profile.ONBOARDING_COMPLETE
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.data.profile.legacyProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Review probe REV-sync-state (2026-12-06). Not part of the product checks.
 *
 * phase=growth   — isolated DB: one progress tick per exchange with two routes (each tick followed by packet+ACK on
 *                  both routes, the cadence of a connected provider with progressBatchMs=15 s); reports rows and bytes per tick.
 * phase=bigrow   — REAL app DB (history.db): a 3 MB row triggers SQLiteBlobTooBigException at read time.
 * phase=oversize — REAL app DB: invalid JSON spread over normal-sized blocks triggers a decoding error.
 * phase=poison   — REAL app DB: stores a progress draft with an unparsable payload (every later transaction fails).
 * Run corruption phases only on an emulator and call `pm clear` before each.
 */
class SyncReviewProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        phase = arguments?.getString("phase") ?: "growth"
        ticks = arguments?.getString("ticks")?.toInt() ?: 4_000
        routeCount = arguments?.getString("routes")?.toInt() ?: 2
        onboarded = arguments?.getString("onboarded") == "true"
        start()
    }
    private var phase = "growth"
    private var ticks = 4_000
    private var routeCount = 2
    private var onboarded = false

    override fun onStart() {
        val result = Bundle()
        try {
            val report = runBlocking {
                when (phase) {
                    "growth" -> growth()
                    "pending" -> pendingState()
                    "forget" -> forgetRoute()
                    "bigsnap" -> bigSnapshot()
                    "oversize" -> corrupt { dao ->
                        SyncCore(HistorySyncStore(db(dao))).datasetIdentity()
                        dao.putWatchedRemote(WatchedEntity("tmdb:movie:41", true, 0, 100))
                        dao.writeSyncState("x".repeat(3_000_000))
                    }
                    "verifyRecovery" -> verifyRecovery()
                    "poison" -> corrupt { dao ->
                        dao.writeSyncState(syncJson.encodeToString(SyncState.serializer(), SyncState("g", dao.deviceId { "d" }, "gen")))
                        dao.putProgressDraft(ProgressDraft(LEGACY_PROFILE_ID, "tmdb:movie:1", "btih:abc/1", "op-1", "{not json", "d", 5))
                    }
                    "verifyPoison" -> verifyPoison()
                    // REV-FIX-SS-2 (2026-12-06): user data that lives only in the sync state, then state corruption.
                    "lossSeed" -> corrupt { dao ->
                        val core = SyncCore(HistorySyncStore(db(dao)))
                        core.change(Address(profileSection(LEGACY_PROFILE_ID, "favorites"), "tmdb:movie:41"), kotlinx.serialization.json.JsonPrimitive(true))
                        core.change(Address("settings", "torrserver.url"), kotlinx.serialization.json.JsonPrimitive("http://192.0.2.1:8090"))
                        dao.writeSyncState("x".repeat(3_000_000))
                    }
                    "lossVerify" -> lossVerify()
                    "bigrow" -> corrupt { dao ->
                        SyncCore(HistorySyncStore(db(dao))).datasetIdentity()
                        val sql = dbHandle!!.openHelper.writableDatabase
                        sql.execSQL("DELETE FROM sync_state_chunks")
                        sql.execSQL("INSERT INTO sync_state_chunks (chunkIndex, bytes) VALUES (0, zeroblob(3000000))")
                    }
                    "atomicTail" -> atomicTail()
                    "dbErrors" -> {
                        val temporary = listOf(android.database.sqlite.SQLiteFullException(),
                            android.database.sqlite.SQLiteDatabaseLockedException(),
                            android.database.sqlite.SQLiteTableLockedException(),
                            android.database.sqlite.SQLiteDiskIOException())
                        for (error in temporary) {
                            check(!isStateReadFailure(error))
                            check(error.asSyncFailure().reason == SyncError.TEMPORARY_FAILURE)
                        }
                        check(isStateReadFailure(android.database.sqlite.SQLiteBlobTooBigException()))
                        "temporary database failures classified for retry"
                    }
                    "legacyLoss" -> corrupt { seedLegacyLoss(it, onboarded) }
                    "sharedWrite" -> sharedWrite()
                    "verifyLegacy" -> withHistoryDatabase { verifyLegacy(it) }
                    "legacyProfileStartup" -> legacyProfileStartup()
                    "legacyLanguage" -> legacyLanguage()
                    "killsim" -> killSim()
                    "chunks" -> {
                        val db = HistoryDatabase.open(targetContext)
                        try {
                            db.openHelper.writableDatabase.query("SELECT chunkIndex, length(bytes) FROM sync_state_chunks ORDER BY chunkIndex").use { c ->
                                buildString { while (c.moveToNext()) append("[${c.getLong(0)}:${c.getLong(1)}] ") }.ifEmpty { "no chunks" }
                            } + " quarantined=" + db.dao().hasQuarantinedState()
                        } finally { db.close() }
                    }
                    "tail" -> {
                        // Does a position written with flush=true survive recovery?
                        val db = HistoryDatabase.open(targetContext)
                        try {
                            val movie = MediaId.tmdb(MediaType.MOVIE, 77)
                            val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
                            WatchHistory(db, Dispatchers.IO).record(ProgressUpdate(Viewing.Movie(movie), source, "p.mkv", "P", 4242, 100000, false, 0, "s", 1), flush = true)
                            val position = db.dao().progress(movie.key, source.value)?.positionMs
                            check(position == 4242L) { "position after flush write = $position" }
                            "position after flush write = $position"
                        } finally { db.close() }
                    }
                    else -> error("phase")
                }
            }
            result.putString("stream", "SyncReviewProbe[$phase]: $report\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "SyncReviewProbe[$phase] FAILED: ${e.javaClass.name}: ${e.message}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun seedLegacyLoss(dao: HistoryDao, onboarded: Boolean) {
        if (onboarded) {
            dao.putProfile(legacyProfile().copy(revision = "materialized"))
            dao.putWatchedRemote(WatchedEntity("tmdb:movie:41", true, 0, 100))
            dao.putMeta(MetaEntity(ONBOARDING_COMPLETE, "1"))
        }
        dao.putMeta(MetaEntity("sync.google-drive-link.v3", "stale"))
        dao.deleteRecoveryPart(RECOVERY_COUNT)
        dao.writeSyncState("undecodable")
    }

    private suspend fun sharedWrite(): String = withHistoryDatabase { db ->
        val shared = SharedData(db)
        val address = Address("settings", SettingKeys.REDUCED_MOTION.name)
        val value = JsonPrimitive(true)
        shared.set(address.section, address.entity, value)
        check(shared.core.nonProgressRecords().any { it.address == address && it.value == value && it.action == "put" })
        "shared write after legacy damage: ok"
    }

    private suspend fun verifyLegacy(db: HistoryDatabase): String {
        val dao = db.dao()
        db.openHelper.readableDatabase.query("SELECT bytes FROM sync_state_chunks WHERE chunkIndex < 0").use { rows ->
            check(rows.moveToFirst() && rows.getBlob(0).decodeToString() == "undecodable" && !rows.moveToNext())
        }
        check(dao.meta(RECOVERY_COUNT)?.toIntOrNull() != null)
        check(dao.meta("sync.google-drive-link.v3") == null)
        if (onboarded) {
            check(dao.watched("tmdb:movie:41")?.watched == true)
            check(SharedData(db).core.nonProgressRecords().any { it.address.entity == "tmdb:movie:41" })
            return "original block quarantined, watched history recovered, provider link removed"
        }
        return "original block quarantined, provider link removed"
    }

    private suspend fun legacyProfileStartup(): String = withHistoryDatabase("sync-legacy-profile-probe.db") { db ->
        seedLegacyLoss(db.dao(), onboarded = true)
        val current = CurrentProfile(initial = null)
        check(ProfileRepository(db, current).initialize())
        check(current.id.value == ProfileId(LEGACY_PROFILE_ID))
        check(db.dao().hasQuarantinedState())
        "initialize recovered the state and selected the existing local profile"
    }

    private suspend fun legacyLanguage(): String = withHistoryDatabase("sync-legacy-language-probe.db") { db ->
        seedLegacyLoss(db.dao(), onboarded = true)
        val id = ProfileId(LEGACY_PROFILE_ID)
        val settings = SettingsRepository(targetContext, SecretStore(), Dispatchers.IO, database = db)
        check(settings.language(id) == "ru-RU")
        check(db.dao().hasQuarantinedState())
        settings.setLanguage(id, "en-US")
        check(settings.language(id) == "en-US")
        "language recovered the state, returned ru-RU and read back en-US"
    }

    private suspend fun withHistoryDatabase(name: String? = null, block: suspend (HistoryDatabase) -> String): String {
        if (name != null) targetContext.deleteDatabase(name)
        val db = if (name == null) HistoryDatabase.open(targetContext) else HistoryDatabase.open(targetContext, name)
        try {
            return block(db)
        } finally {
            db.close()
            if (name != null) targetContext.deleteDatabase(name)
        }
    }

    private suspend fun atomicTail(): String {
        val name = "sync-quarantine-tail.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        try {
            SyncCore(HistorySyncStore(db)).datasetIdentity()
            val movie = MediaId.tmdb(MediaType.MOVIE, 77)
            val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
            db.withTransaction {
                db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state_chunks VALUES (0, zeroblob(3000000))")
            }
            WatchHistory(db, Dispatchers.IO).record(ProgressUpdate(Viewing.Movie(movie), source, "p.mkv", "P",
                4242, 100000, false, 0, "s", 1), flush = true)
            check(db.dao().hasQuarantinedState())
            check(db.dao().progress(movie.key, source.value)?.positionMs == 4242L)
            return "quarantine and final position committed in one write"
        } finally { db.close(); targetContext.deleteDatabase(name) }
    }

    private suspend fun verifyRecovery(): String {
        val db = HistoryDatabase.open(targetContext)
        try {
            check(db.dao().hasQuarantinedState())
            check(db.dao().watched("tmdb:movie:41")?.watched == true)
            check(SyncCore(HistorySyncStore(db)).nonProgressRecords().any { it.address.entity == "tmdb:movie:41" })
            return "quarantined blocks retained, watched history recovered"
        } finally { db.close() }
    }

    private suspend fun verifyPoison(): String {
        val db = HistoryDatabase.open(targetContext)
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            val movie = MediaId.tmdb(MediaType.MOVIE, 41)
            val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
            history.record(ProgressUpdate(Viewing.Movie(movie), source, "probe.mkv", "Probe", 12345, 100000, false, 0, "s", 1), flush = true)
            check(db.dao().progressDrafts().isEmpty())
            check(db.dao().progress(movie.key, source.value)?.positionMs == 12345L)
            return "poison discarded and new position persisted"
        } finally { db.close() }
    }

    private var dbHandle: HistoryDatabase? = null
    private fun db(@Suppress("UNUSED_PARAMETER") dao: HistoryDao) = dbHandle!!

    private suspend fun corrupt(block: suspend (HistoryDao) -> Unit): String {
        // Destroys the REAL history.db: refuse on anything but an emulator.
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish") || android.os.Build.FINGERPRINT.contains("generic")) { "emulator only" }
        val db = HistoryDatabase.open(targetContext)
        dbHandle = db
        try { db.withTransaction { block(db.dao()) } } finally { dbHandle = null }
        db.close()
        return "real history.db corrupted on purpose"
    }

    /** After quarantine: which shared records that exist ONLY in the sync state (favorites, settings) survived. */
    private suspend fun lossVerify(): String {
        val db = HistoryDatabase.open(targetContext)
        try {
            val records = SyncCore(HistorySyncStore(db)).nonProgressRecords()
            val fav = records.any { it.address.entity == "tmdb:movie:41" && it.action == "put" }
            val setting = records.any { it.address.entity == "torrserver.url" && it.action == "put" }
            check(db.dao().hasQuarantinedState()) { "not quarantined" }
            check(fav && setting) { "LOST after quarantine: favorite=$fav torrserverUrl=$setting records=${records.size}" }
            return "favorites and settings survived"
        } finally { db.close() }
    }

    /** Process killed between ticks: drafts must still reach a packet after the settle window, not before. */
    private suspend fun killSim(): String {
        val name = "sync-kill-probe.db"
        targetContext.deleteDatabase(name)
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
        fun viewing(position: Long, sequence: Long) = ProgressUpdate(Viewing.Movie(movie), source, "probe.mkv", "Probe",
            position, 100_000_000, false, 0, "s", sequence)
        var clock = 1_000_000L
        val first = HistoryDatabase.open(targetContext, name)
        try {
            val history = WatchHistory(first, Dispatchers.IO, clock = { clock += 15_000; clock })
            repeat(10) { history.record(viewing(60_000 + it * 15_000L, it + 1L)) }
            check(first.dao().progressDrafts().isNotEmpty()) { "expected a held draft" }
        } finally { first.close() } // no flush: the process "dies" here
        val last = clock
        val second = HistoryDatabase.open(targetContext, name)
        try {
            val early = SyncCore(HistorySyncStore(second), clock = { last + 44_999 }).packet("r/out").events
            val late = SyncCore(HistorySyncStore(second), clock = { last + 45_000 }).packet("r/out").events
            val lastPosition = second.dao().progress(movie.key, source.value)?.positionMs
            check(early.isEmpty() && late.size == 1)
            val sentPosition = syncJson.decodeFromJsonElement<ProgressPayload>(checkNotNull(late.single().value)).positionMs
            check(lastPosition == 195_000L && sentPosition == lastPosition)
            check(second.dao().progressDrafts().isEmpty())
            return "before 3 min: ${early.size} progress events; at 3 min: ${late.size}; local position=$lastPosition; drafts=0"
        } finally { second.close(); targetContext.deleteDatabase(name) }
    }

    /** A valid state near the 16 MiB opaque-inbox cap (events of a newer peer): cost of one ordinary transaction. */
    private suspend fun pendingState(): String {
        val name = "sync-pending-probe.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        try {
            val state = SyncState("g", "d", "gen")
            val stamp = Stamp(1, "x")
            val value = kotlinx.serialization.json.JsonPrimitive("v".repeat(4_000))
            repeat(3_800) { i ->
                val e = Event("pending-$i", state.generation, Address("future", "item-$i"), stamp, stamp, value = value)
                state.pending[e.id] = e
            }
            val json = syncJson.encodeToString(SyncState.serializer(), state)
            db.withTransaction { db.dao().writeSyncState(json) }
            val core = SyncCore(HistorySyncStore(db))
            val rt = Runtime.getRuntime()
            fun heapMb() = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
            val t0 = SystemClock.elapsedRealtime(); core.datasetIdentity(); val read = SystemClock.elapsedRealtime() - t0
            val t1 = SystemClock.elapsedRealtime(); core.packet("r/out"); val tx = SystemClock.elapsedRealtime() - t1
            val history = WatchHistory(db, Dispatchers.IO, clock = { 5 })
            val t2 = SystemClock.elapsedRealtime(); history.setWatched("tmdb:movie:9", true); val write = SystemClock.elapsedRealtime() - t2
            return "state_json_bytes=${json.length} heap_limit_mb=${rt.maxMemory() / 1_048_576} heap_used_mb=${heapMb()} read_ms=$read packet_tx_ms=$tx setWatched_ms=$write"
        } finally { db.close(); targetContext.deleteDatabase(name) }
    }

    /** Destination change must make every route event outgoing again: receipts AND the route head are dropped. */
    private suspend fun forgetRoute(): String {
        val name = "sync-forget-probe.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        try {
            val history = WatchHistory(db, Dispatchers.IO, clock = { 100 })
            for (i in 1..3) history.setWatched("tmdb:movie:$i", true)
            val core = SyncCore(HistorySyncStore(db))
            val first = core.packet("old-account/out")
            check(first.events.size == 3)
            val (firstEvent, gap, last) = first.events
            core.acknowledge("old-account/out", first.generation, Receipt(setOf(firstEvent.id, last.id)))
            check(core.packet("old-account/out").events == listOf(gap))
            check(core.packet("other-account/out") == first)
            core.acknowledge("old-account/out", first.generation, Receipt(setOf(gap.id)))
            check(core.packet("old-account/out").events.isEmpty())
            db.withTransaction { RoomSyncEventLog(db).forgetRoute("old-account/out") }
            val again = core.packet("old-account/out")
            check(again.events.map { it.id } == first.events.map { it.id }) { "after forgetRoute: ${again.events.size} of 3 events outgoing" }
            db.withTransaction {
                val log = RoomSyncEventLog(db)
                log.reset(setOf("covered"), emptySet())
                check(log.coveredIds() == setOf("covered"))
                first.events.forEach(log::append)
            }
            check(core.packet("old-account/out") == first)
            return "route heads, sparse ACK, forgetRoute and reset passed"
        } finally { db.close(); targetContext.deleteDatabase(name) }
    }

    /** Cost of the whole-log operations (snapshot, publication, replica ACK) with [ticks] ever-seen event IDs. */
    private suspend fun bigSnapshot(): String {
        val name = "sync-bigsnap-probe.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        try {
            val core = SyncCore(HistorySyncStore(db))
            core.datasetIdentity()
            db.withTransaction {
                db.openHelper.writableDatabase.compileStatement("INSERT INTO sync_events (eventId, event, applied) VALUES (?, NULL, 1)").use { insert ->
                    repeat(ticks) { i -> insert.bindString(1, java.util.UUID(i.toLong(), 0x4000_0000_0000_0000L or i.toLong()).toString()); insert.executeInsert() }
                }
            }
            val rt = Runtime.getRuntime()
            fun usedMb() = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
            var peak = 0L
            val t0 = SystemClock.elapsedRealtime()
            val snapshot = try {
                core.snapshot()
            } catch (e: SyncFailure) {
                check(ticks > 500_000 && e.reason == SyncError.QUOTA)
                return "events=$ticks QUOTA before snapshot allocation"
            }
            check(ticks <= 500_000)
            val snapMs = SystemClock.elapsedRealtime() - t0
            peak = maxOf(peak, usedMb())
            val t1 = SystemClock.elapsedRealtime()
            val blocks = try { SnapshotBlocks.write(snapshot) { it.size }.size.toString() } catch (e: SyncFailure) { "SyncFailure(${e.reason})" }
            val writeMs = SystemClock.elapsedRealtime() - t1
            peak = maxOf(peak, usedMb())
            val t2 = SystemClock.elapsedRealtime()
            core.acknowledge("replica/out", snapshot.generation, Receipt(snapshot.coveredIds))
            val ackMs = SystemClock.elapsedRealtime() - t2
            return "events=${snapshot.coveredIds.size} heap_limit_mb=${rt.maxMemory() / 1_048_576} heap_used_after_mb=$peak snapshot_ms=$snapMs " +
                "SnapshotBlocks.write=$blocks blocks in ${writeMs}ms replica_ack_ms=$ackMs"
        } finally { db.close(); targetContext.deleteDatabase(name) }
    }

    private suspend fun growth(): String {
        val name = "sync-growth-probe.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
        var clock = 1_000_000L
        fun viewing(position: Long, sequence: Long) = ProgressUpdate(Viewing.Movie(movie), source, "probe.mkv", "Probe",
            position, 100_000_000, false, 0, "s", sequence)
        try {
            val history = WatchHistory(db, Dispatchers.IO, clock = { clock += 15_000; clock })
            val core = SyncCore(HistorySyncStore(db), clock = { clock })
            val routes = listOf("google/out", "onedrive/out", "yandex/out").take(routeCount)
            history.record(viewing(60_000, 0))
            val sqlite = db.openHelper.writableDatabase
            fun count(table: String) = sqlite.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }
            val start = SystemClock.elapsedRealtime()
            repeat(ticks) { i ->
                val step = i + 1
                history.record(viewing(60_000 + step * 15_000L, step.toLong()))
                for (route in routes) {
                    val packet = core.packet(route)
                    check(packet.events.size == if (step % 12 == 0) 1 else 0) {
                        "tick $step, $route: ${packet.events.size} outgoing events"
                    }
                    core.acknowledge(route, packet.generation, Receipt(packet.events.map { it.id }.toSet()))
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            val events = count("sync_events"); val receipts = count("sync_receipts")
            sqlite.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            val file = targetContext.getDatabasePath(name)
            val size = file.length()
            val chunks = db.dao().syncStateChunks().sumOf { it.size }
            check(events == ticks / 12L + if (ticks % 12 == 0) 0 else 1)
            check(receipts == 0L)
            history.record(viewing(60_000 + (ticks + 1L) * 15_000L, ticks + 1L), flush = true)
            check(core.packet(routes.first()).events.any { splitProfileSection(it.address.section)?.second == "progress" })
            val snapshot = core.snapshot()
            val snapshotBytes = syncJson.encodeToString(Snapshot.serializer(), snapshot).toByteArray().size
            val drafts = db.dao().progressDrafts().size
            return "ticks=$ticks routes=${routes.size} sync_events=$events sync_receipts=$receipts drafts=$drafts " +
                "db_bytes=$size bytes_per_tick=${(size - EMPTY_DB_BYTES) / ticks} state_json_bytes=$chunks " +
                "snapshot_json_bytes=$snapshotBytes covered=${snapshot.coveredIds.size} ms_per_tick=${elapsed / ticks}"
        } finally {
            db.close(); targetContext.deleteDatabase(name)
        }
    }

    private companion object { const val EMPTY_DB_BYTES = 200_000L }
}

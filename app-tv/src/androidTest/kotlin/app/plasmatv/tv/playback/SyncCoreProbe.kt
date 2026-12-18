package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.history.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive

/** Isolated Room databases only. Does not touch the user's history, settings, or navigation. */
class SyncCoreProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            val loadReport = runBlocking {
                val context = targetContext
                val name = "sync-core-probe.db"
                context.deleteDatabase(name)
                var db = HistoryDatabase.open(context, name)
                val history = WatchHistory(db, Dispatchers.IO, clock = { 100 })
                history.setWatched("tmdb:movie:1", true)
                val core = SyncCore(HistorySyncStore(db))
                check(core.snapshot().records.single { it.address.section == profileSection(LEGACY_PROFILE_ID, "watched") }.changed.timeMs == 100L)
                val outgoing = core.packet("other-provider")
                check(outgoing.events.isNotEmpty())
                core.acknowledge("other-provider", outgoing.generation, Receipt(outgoing.events.map { it.id }.toSet()))
                db.close()
                db = HistoryDatabase.open(context, name)
                val restarted = SyncCore(HistorySyncStore(db))
                check(restarted.packet("other-provider").events.isEmpty())
                check(restarted.packet("google").events.isNotEmpty())
                restarted.change(Address("watched", "tmdb:movie:1"), null, delete = true)
                check(db.dao().watched("tmdb:movie:1") == null)
                check(restarted.snapshot().records.single { it.address.section == "watched" }.action == "delete")
                restarted.change(Address("favorites", "tmdb:movie:2"), JsonPrimitive(true))
                check(db.dao().watched("tmdb:movie:1") == null)
                db.close(); context.deleteDatabase(name)
                val memory = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).build()
                try {
                    WatchHistory(memory, Dispatchers.IO, clock = { 200 }).setWatched("tmdb:movie:3", false)
                    check(SyncCore(HistorySyncStore(memory)).snapshot().records.any { it.address.entity == "tmdb:movie:3" })
                } finally { memory.close() }
                historyWriteLoad()
            }
            result.putString("stream", "SyncCoreProbe: Room journal, restart, independent receipts, tombstone and projection PASS\n$loadReport\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "SyncCoreProbe FAILED: ${e.javaClass.simpleName}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun historyWriteLoad(): String {
        val name = "sync-history-load-probe.db"
        targetContext.deleteDatabase(name)
        val historyRows = 4_000
        val publishedEvents = 350_400
        val ticks = 1_000
        val state = SyncState("load-group", "load-device", "load-generation")
        val source = SourceKey("btih:0123456789abcdef0123456789abcdef01234567/1")
        val stamp = Stamp(1, state.device)
        val payload = syncJson.encodeToJsonElement(ProgressPayload.serializer(),
            ProgressPayload(source.value, 60_000, 100_000_000, false, 0, "old", 1, "probe.mkv"))
        fun published(index: Int): Event = Event("published-$index", state.generation,
            Address(profileSection(LEGACY_PROFILE_ID, "progress"), "tmdb:movie:${index % historyRows + 1}", source = source.value),
            Stamp(Long.MIN_VALUE, ""), Stamp(index + 1L, state.device), value = payload)
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        var clock = 2 * publishedEvents.toLong()
        fun viewing(position: Long, sequence: Long) = ProgressUpdate(Viewing.Movie(movie), source, "probe.mkv", "Probe",
            position, 100_000_000, false, 0, "new", sequence)
        try {
            val db = HistoryDatabase.open(targetContext, name)
            val samples = LongArray(ticks)
            try {
                db.withTransaction {
                    val sqlite = db.openHelper.writableDatabase
                    sqlite.compileStatement("INSERT INTO sync_events (eventId, event, applied) VALUES (?, ?, 1)").use { insert ->
                        repeat(publishedEvents) { index ->
                            val event = published(index)
                            insert.bindString(1, event.id)
                            insert.bindString(2, syncJson.encodeToString(Event.serializer(), event))
                            insert.executeInsert()
                            if (index >= publishedEvents - historyRows) state.records += event
                        }
                    }
                    sqlite.execSQL("INSERT INTO sync_receipts (route, eventId, applied) SELECT 'old-route', eventId, 1 FROM sync_events WHERE eventId != 'published-10'")
                    sqlite.execSQL("INSERT INTO sync_route_heads (route, sequence) VALUES ('old-route', 10)")
                    repeat(historyRows) { index ->
                        sqlite.execSQL("""
                            INSERT INTO playback_progress (profileId, entity_key, source_key, info_hash, file_path, position_ms, duration_ms,
                                finished, generation, session_id, sequence, updated_at_ms)
                            VALUES (?, ?, ?, '', 'probe.mkv', 60000, 100000000, 0, 0, 'old', 1, ?)
                        """.trimIndent(), arrayOf<Any>(LEGACY_PROFILE_ID, "tmdb:movie:${index + 1}", source.value, stamp.timeMs))
                    }
                    db.dao().putMeta(MetaEntity("device_id", state.device))
                    db.dao().writeSyncState(syncJson.encodeToString(SyncState.serializer(), state))
                }
                val raw = db.dao().readSyncState()
                val history = WatchHistory(db, Dispatchers.IO, clock = { ++clock })
                repeat(ticks) { i ->
                    val start = SystemClock.elapsedRealtimeNanos()
                    history.record(viewing(100_000 + i.toLong(), i + 1L))
                    samples[i] = SystemClock.elapsedRealtimeNanos() - start
                }
                check(db.dao().progressDrafts().size == 1)
                check(db.dao().readSyncState() == raw)
                check(db.dao().observeSyncRevisions().first().progress == ticks.toLong())
                check(db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM sync_events").use {
                    it.moveToFirst() && it.getInt(0) == publishedEvents
                })
            } finally { db.close() }

            val reopened = HistoryDatabase.open(targetContext, name)
            try {
                val dao = reopened.dao()
                check(dao.progress(movie.key, source.value)?.positionMs == 100_000L + ticks - 1)
                check(dao.progress("tmdb:movie:$historyRows", source.value)?.positionMs == 60_000L)
                val core = SyncCore(HistorySyncStore(reopened))
                val packetStart = SystemClock.elapsedRealtime()
                val packet = core.packet("old-route")
                val (missing, next) = packet.events
                check(packet.events.size == 2 && missing == published(10))
                check(next.value?.let { syncJson.decodeFromJsonElement(ProgressPayload.serializer(), it).positionMs } == 100_000L + ticks - 1)
                check(dao.progressDrafts().isEmpty())
                check(core.packet("old-route") == packet)
                core.acknowledge("old-route", packet.generation, Receipt(received = setOf(missing.id, next.id)))
                check(core.packet("old-route").events.isEmpty())
                check(core.packet("new-route").events.first() == published(0))
                val exchangeMs = SystemClock.elapsedRealtime() - packetStart
                val snapshot = core.snapshot()
                check(snapshot.coveredIds.size == publishedEvents + 1 && snapshot.records.size == historyRows)
                samples.sort()
                return "History load PASS: $historyRows sources, $publishedEvents published events, $ticks commits; " +
                    "p50=${samples[ticks / 2] / 1_000} us p95=${samples[ticks * 95 / 100] / 1_000} us; " +
                    "four bounded reads and ACK in $exchangeMs ms; full snapshot, one durable draft and unchanged journal before sync"
            } finally { reopened.close() }
        } finally {
            targetContext.deleteDatabase(name)
        }
    }
}

package app.plasmatv.tv.data.history

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.sqlite.db.SupportSQLiteDatabase
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.MAX_BATCH
import app.plasmatv.core.sync.Receipt
import app.plasmatv.core.sync.SyncEventLog
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.syncJson

@Entity(tableName = "sync_events", indices = [Index(value = ["eventId"], unique = true)])
internal data class SyncEventRow(
    @PrimaryKey(autoGenerate = true) val sequence: Long,
    val eventId: String,
    val event: String?,
    val applied: Boolean,
)

@Entity(tableName = "sync_receipts", primaryKeys = ["route", "eventId"])
internal data class SyncReceiptRow(val route: String, val eventId: String, val applied: Boolean)

@Entity(tableName = "sync_route_heads")
internal data class SyncRouteHeadRow(@PrimaryKey val route: String, val sequence: Long)

/** Synchronous SQL used only on the Room transaction thread, alongside the state and history rows. */
internal class RoomSyncEventLog(private val connection: () -> SupportSQLiteDatabase) : SyncEventLog {
    constructor(database: HistoryDatabase) : this({ database.openHelper.writableDatabase })
    private val db get() = connection()

    fun attach(state: SyncState) {
        if (state.seen.isNotEmpty() || state.journal.isNotEmpty() || state.receipts.isNotEmpty()) {
            val covered = state.seen - state.journal.keys
            db.compileStatement("INSERT INTO sync_events (eventId, event, applied) VALUES (?, ?, ?)").use { insert ->
                fun add(id: String, event: Event?) {
                    insert.bindString(1, id)
                    if (event == null) insert.bindNull(2) else insert.bindString(2, encode(event))
                    insert.bindLong(3, if (id in state.applied) 1 else 0)
                    insert.executeInsert()
                }
                for ((id, event) in state.journal) add(id, event)
                for (id in covered) add(id, null)
            }
            state.receipts.forEach(::acknowledge)
            state.journal.clear()
            state.seen.clear()
            state.applied.clear()
            state.receipts.clear()
        }
        state.eventLog = this
    }

    override fun contains(id: String): Boolean = db.query("SELECT 1 FROM sync_events WHERE eventId = ?", arrayOf(id))
        .use { it.moveToFirst() }

    override fun event(id: String): Event? = db.query("SELECT event FROM sync_events WHERE eventId = ?", arrayOf(id))
        .use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) decode(cursor.getString(0)) else null }

    override fun applied(id: String): Boolean = db.query("SELECT applied FROM sync_events WHERE eventId = ?", arrayOf(id))
        .use { it.moveToFirst() && it.getInt(0) != 0 }

    override fun append(event: Event) {
        db.execSQL("INSERT INTO sync_events (eventId, event, applied) VALUES (?, ?, 0)", arrayOf(event.id, encode(event)))
    }

    override fun markApplied(id: String) { db.execSQL("UPDATE sync_events SET applied = 1 WHERE eventId = ?", arrayOf(id)) }

    override fun discard(id: String) { db.execSQL("DELETE FROM sync_events WHERE eventId = ?", arrayOf(id)) }

    override fun discardCovered(ids: Set<String>) {
        for (batch in ids.asSequence().chunked(500)) {
            val slots = batch.joinToString { "?" }
            db.execSQL("DELETE FROM sync_receipts WHERE eventId IN ($slots)", batch.toTypedArray())
            db.execSQL("DELETE FROM sync_events WHERE eventId IN ($slots)", batch.toTypedArray())
        }
    }

    override fun hasAtLeastEvents(count: Int): Boolean = db.query(
        "SELECT 1 FROM sync_events WHERE event IS NOT NULL LIMIT 1 OFFSET ?",
        arrayOf(count - 1),
    ).use { it.moveToFirst() }

    override fun containsAll(ids: Set<String>): Boolean = ids.asSequence().chunked(500).all { batch ->
        val slots = batch.joinToString { "?" }
        db.query("SELECT COUNT(*) FROM sync_events WHERE eventId IN ($slots)", batch.toTypedArray()).use {
            it.moveToFirst() && it.getInt(0) == batch.size
        }
    }

    override fun acknowledge(route: String, receipt: Receipt) {
        if (receipt.received.isEmpty()) return
        val head = routeHead(route)
        for (batch in receipt.received.asSequence().chunked(500)) {
            val slots = batch.joinToString { "?" }
            db.execSQL("""
                INSERT OR IGNORE INTO sync_receipts (route, eventId, applied)
                SELECT ?, eventId, 0 FROM sync_events
                WHERE eventId IN ($slots) AND sequence > ? AND event IS NOT NULL
            """.trimIndent(), (listOf<Any>(route) + batch + head).toTypedArray())
        }
        for (batch in receipt.applied.asSequence().chunked(500)) {
            val slots = batch.joinToString { "?" }
            db.execSQL("UPDATE sync_receipts SET applied = 1 WHERE route = ? AND eventId IN ($slots)",
                (listOf(route) + batch).toTypedArray())
        }
        // Advance only up to the first real receipt gap. Sparse ACKs beyond it remain in the table.
        db.execSQL("""
            INSERT OR REPLACE INTO sync_route_heads (route, sequence)
            VALUES (?, MAX(?, COALESCE((
                SELECT e.sequence - 1 FROM sync_events AS e WHERE e.sequence > ? AND e.event IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM sync_receipts AS r WHERE r.route = ? AND r.eventId = e.eventId)
                ORDER BY e.sequence LIMIT 1
            ), (SELECT COALESCE(MAX(sequence), 0) FROM sync_events))))
        """.trimIndent(), arrayOf<Any>(route, head, head, route))
        db.execSQL("""
            DELETE FROM sync_receipts WHERE route = ? AND EXISTS (
                SELECT 1 FROM sync_events e WHERE e.eventId = sync_receipts.eventId AND e.sequence <= ?
            )
        """.trimIndent(), arrayOf<Any>(route, routeHead(route)))
    }

    override fun forgetRoute(route: String) {
        db.execSQL("DELETE FROM sync_receipts WHERE route = ?", arrayOf(route))
        db.execSQL("DELETE FROM sync_route_heads WHERE route = ?", arrayOf(route))
    }

    private fun routeHead(route: String): Long = db.query("SELECT sequence FROM sync_route_heads WHERE route = ?", arrayOf(route))
        .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    override fun forOutgoing(route: String, deferredCount: Int, consume: (Event) -> Boolean) {
        db.query("""
            SELECT e.event FROM sync_events AS e WHERE e.sequence > ? AND e.event IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM sync_receipts AS r WHERE r.route = ? AND r.eventId = e.eventId)
            ORDER BY e.sequence LIMIT ${MAX_BATCH.toLong() + deferredCount}
        """.trimIndent(), arrayOf<Any>(routeHead(route), route)).use { cursor ->
            while (cursor.moveToNext() && consume(decode(cursor.getString(0)))) { /* bounded by the core's packet budget */ }
        }
    }

    override fun coveredIds(byteBudget: Long): Set<String> {
        // Leave headroom for registers, decoded strings and snapshot encoding on the 192 MiB TV heap.
        val oversized = db.query("SELECT COUNT(*), COALESCE(SUM(length(CAST(eventId AS BLOB)) + 3), 0) FROM sync_events").use {
            it.moveToFirst()
            it.getLong(0) > 500_000 || it.getLong(1) > byteBudget
        }
        if (oversized) throw app.plasmatv.core.sync.SyncFailure(app.plasmatv.core.sync.SyncError.QUOTA)
        return db.query("SELECT eventId FROM sync_events ORDER BY sequence").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    override fun journalAfter(covered: Set<String>): List<Event> = db.query(
        "SELECT eventId, event FROM sync_events WHERE event IS NOT NULL ORDER BY sequence",
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) if (cursor.getString(0) !in covered) add(decode(cursor.getString(1))) }
    }

    override fun reset(covered: Set<String>, unapplied: Set<String>) {
        db.execSQL("DELETE FROM sync_events")
        db.execSQL("DELETE FROM sync_receipts")
        db.execSQL("DELETE FROM sync_route_heads")
        db.compileStatement("INSERT INTO sync_events (eventId, event, applied) VALUES (?, NULL, ?)").use { insert ->
            for (id in covered) {
                insert.bindString(1, id)
                insert.bindLong(2, if (id in unapplied) 0 else 1)
                insert.executeInsert()
            }
        }
    }

    /** An event is sent when a route received it: a receipt row beyond the route head, or a
     *  sequence the head already advanced past. Only body-bearing rows can be unsent. */
    override fun hasUnsent(): Boolean = db.query(
        "SELECT 1 FROM sync_events AS e WHERE e.event IS NOT NULL" +
            " AND NOT EXISTS (SELECT 1 FROM sync_receipts AS r WHERE r.eventId = e.eventId)" +
            " AND NOT EXISTS (SELECT 1 FROM sync_route_heads AS h WHERE e.sequence <= h.sequence) LIMIT 1",
        emptyArray(),
    ).use { it.moveToFirst() }

    /** Owner decision 2026-12-10 (variant C): the same per-route notion as [forOutgoing] —
     *  body-bearing events beyond the route head with no receipt row for that route. */
    override fun journalNotAckedTo(route: String): List<Event> = db.query(
        "SELECT event FROM sync_events AS e WHERE e.event IS NOT NULL AND e.sequence > ?" +
            " AND NOT EXISTS (SELECT 1 FROM sync_receipts AS r WHERE r.route = ? AND r.eventId = e.eventId)" +
            " ORDER BY e.sequence",
        arrayOf<Any>(routeHead(route), route),
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(decode(cursor.getString(0))) } }

    private fun encode(event: Event) = syncJson.encodeToString(Event.serializer(), event)
    private fun decode(event: String) = syncJson.decodeFromString(Event.serializer(), event)
}

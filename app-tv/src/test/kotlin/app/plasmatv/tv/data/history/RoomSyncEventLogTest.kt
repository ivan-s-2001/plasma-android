package app.plasmatv.tv.data.history

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import app.plasmatv.core.sync.*
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Test

class RoomSyncEventLogTest {
    @Test fun sparseReceiptsAdvanceOnlyOneRouteAndForgetRestoresDelivery() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { sql ->
            val db = androidSql(sql)
            db.execSQL("CREATE TABLE sync_events(sequence INTEGER PRIMARY KEY AUTOINCREMENT, eventId TEXT UNIQUE, event TEXT, applied INTEGER)")
            db.execSQL("CREATE TABLE sync_receipts(route TEXT, eventId TEXT, applied INTEGER, PRIMARY KEY(route,eventId))")
            db.execSQL("CREATE TABLE sync_route_heads(route TEXT PRIMARY KEY, sequence INTEGER)")
            val log = RoomSyncEventLog { db }
            val ids = listOf("one", "two", "three")
            for (id in ids) {
                val stamp = Stamp(1, "device")
                log.append(Event(id, "generation", Address("section", id), stamp, stamp))
            }
            assertEquals(true, log.containsAll(ids.toSet()))
            assertEquals(false, log.containsAll(setOf("one", "missing")))
            val quota = org.junit.Assert.assertThrows(SyncFailure::class.java) { log.coveredIds(1) }
            assertEquals(SyncError.QUOTA, quota.reason)
            fun outgoing(route: String) = buildList {
                log.forOutgoing(route, 0) { add(it.id); true }
            }
            log.acknowledge("a", Receipt(setOf("one", "three")))
            assertEquals(listOf("two"), outgoing("a"))
            assertEquals(ids, outgoing("b"))
            log.acknowledge("a", Receipt(setOf("two")))
            assertEquals(emptyList<String>(), outgoing("a"))
            sql.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM sync_receipts WHERE route = 'a'").use {
                    it.next()
                    assertEquals(0, it.getInt(1))
                }
            }
            log.forgetRoute("a")
            assertEquals(ids, outgoing("a"))
            log.acknowledge("b", Receipt(setOf("one", "three")))
            log.reset(emptySet(), emptySet())
            for (table in listOf("sync_events", "sync_receipts", "sync_route_heads")) {
                sql.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM $table").use { it.next(); assertEquals(0, it.getInt(1)) }
                }
            }
        }
    }

    @Test fun hasUnsentCountsOnlyBodiesNoActiveRouteReceived() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { sql ->
            val db = androidSql(sql)
            db.execSQL("CREATE TABLE sync_events(sequence INTEGER PRIMARY KEY AUTOINCREMENT, eventId TEXT UNIQUE, event TEXT, applied INTEGER)")
            db.execSQL("CREATE TABLE sync_receipts(route TEXT, eventId TEXT, applied INTEGER, PRIMARY KEY(route,eventId))")
            db.execSQL("CREATE TABLE sync_route_heads(route TEXT PRIMARY KEY, sequence INTEGER)")
            val log = RoomSyncEventLog { db }
            assertEquals(false, log.hasUnsent()) // пустой журнал
            val stamp = Stamp(1, "device")
            log.append(Event("one", "generation", Address("section", "one"), stamp, stamp))
            assertEquals(true, log.hasUnsent()) // тело есть, ни один маршрут не получил
            // Маршрут получил событие: receipt двинул голову, тело больше не «неотправленное».
            log.acknowledge("a", Receipt(setOf("one")))
            assertEquals(false, log.hasUnsent())
            // Новое тело появилось — оно не отправлено, пока какой-нибудь маршрут не получит его.
            log.append(Event("two", "generation", Address("section", "two"), stamp, stamp))
            assertEquals(true, log.hasUnsent())
            // Строки без тела (покрытые идентификаторы) никогда не считаются неотправленными.
            log.reset(setOf("covered"), emptySet())
            assertEquals(false, log.hasUnsent())
        }
    }

    @Test fun journalNotAckedToCarriesWhatOnlyAnotherRouteReceived() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { sql ->
            val db = androidSql(sql)
            db.execSQL("CREATE TABLE sync_events(sequence INTEGER PRIMARY KEY AUTOINCREMENT, eventId TEXT UNIQUE, event TEXT, applied INTEGER)")
            db.execSQL("CREATE TABLE sync_receipts(route TEXT, eventId TEXT, applied INTEGER, PRIMARY KEY(route,eventId))")
            db.execSQL("CREATE TABLE sync_route_heads(route TEXT PRIMARY KEY, sequence INTEGER)")
            val log = RoomSyncEventLog { db }
            val stamp = Stamp(1, "device")
            val ids = listOf("one", "two", "three")
            for (id in ids) log.append(Event(id, "generation", Address("section", id), stamp, stamp))
            fun notAcked(route: String) = log.journalNotAckedTo(route).map { it.id }
            // До любого подтверждения маршрут не получил ничего — переносятся все тела.
            assertEquals(ids, notAcked("a"))
            // Маршрут «a» получил one: оно уже в облаке этого маршрута и не переносится.
            log.acknowledge("a", Receipt(setOf("one")))
            assertEquals(listOf("two", "three"), notAcked("a"))
            // two подтверждено только в другом облаке «b»: маршруту «a» оно не отправлено,
            // значит свёртка «a» его переносит (решение 2026-12-10).
            log.acknowledge("b", Receipt(setOf("two")))
            assertEquals(listOf("two", "three"), notAcked("a"))
            // Самому «b» two переносить не нужно, а one и three оно ещё не получало.
            assertEquals(listOf("one", "three"), notAcked("b"))
            // Строки без тела (покрытые идентификаторы) никогда не переносятся.
            log.reset(setOf("covered"), emptySet())
            assertEquals(emptyList<String>(), notAcked("a"))
        }
    }

    @Test fun pruningRemovesCoveredBodiesAndReceiptsAcrossSqliteBatches() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { sql ->
            val db = androidSql(sql)
            db.execSQL("CREATE TABLE sync_events(sequence INTEGER PRIMARY KEY AUTOINCREMENT, eventId TEXT UNIQUE, event TEXT, applied INTEGER)")
            db.execSQL("CREATE TABLE sync_receipts(route TEXT, eventId TEXT, applied INTEGER, PRIMARY KEY(route,eventId))")
            db.execSQL("CREATE TABLE sync_route_heads(route TEXT PRIMARY KEY, sequence INTEGER)")
            val log = RoomSyncEventLog { db }
            val stamp = Stamp(1, "device")
            val all = (0..501).map { "event-$it" }
            all.forEach { log.append(Event(it, "generation", Address("section", it), stamp, stamp)) }
            val covered = all.drop(1).toSet()
            log.acknowledge("cloud", Receipt(covered))
            assertEquals(true, log.hasAtLeastEvents(502))
            log.discardCovered(covered)
            assertEquals(setOf(all.first()), log.coveredIds())
            assertEquals(false, log.hasAtLeastEvents(2))
            sql.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM sync_receipts").use {
                    it.next()
                    assertEquals(0, it.getInt(1))
                }
            }
        }
    }

    // Forward the small SupportSQLite surface used by the journal to real SQLite on the host JVM.
    private fun androidSql(sql: Connection): SupportSQLiteDatabase = proxy { method, args ->
        val statement = sql.prepareStatement(args[0] as String)
        (args.getOrNull(1) as? Array<*>)?.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
        when (method) {
            "execSQL" -> statement.use { it.execute(); null }
            "compileStatement" -> proxy<SupportSQLiteStatement> { name, args ->
                when (name) {
                    "bindString" -> { statement.setString(args[0] as Int, args[1] as String); null }
                    "bindLong" -> { statement.setLong(args[0] as Int, (args[1] as Number).toLong()); null }
                    "executeInsert" -> statement.executeUpdate().toLong()
                    "close" -> { statement.close(); null }
                    else -> error(name)
                }
            }
            "query" -> {
                val rows = statement.executeQuery()
                proxy<Cursor> { name, parameters ->
                    when (name) {
                        "moveToNext", "moveToFirst" -> rows.next()
                        "getInt" -> rows.getInt(1 + parameters[0] as Int)
                        "getLong" -> rows.getLong(1 + parameters[0] as Int)
                        "getString" -> rows.getString(1 + parameters[0] as Int)
                        "close" -> statement.close()
                        else -> error(name)
                    }
                }
            }
            else -> error(method)
        }
    }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T
}

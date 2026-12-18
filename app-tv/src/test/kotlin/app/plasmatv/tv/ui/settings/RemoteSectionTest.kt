package app.plasmatv.tv.ui.settings

import app.plasmatv.remote.server.SessionStore
import app.plasmatv.remote.server.Sessions
import app.plasmatv.remote.server.StoredSession
import app.plasmatv.tv.remote.RemoteDevice
import app.plasmatv.tv.remote.RemoteServerState
import app.plasmatv.tv.remote.RemoteServerStatus
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RemoteSectionTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val ru = Locale.forLanguageTag("ru-RU")
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2026, 11, 30, 10, 0)
    private fun device(created: Long, seen: Long) = RemoteDevice("id", "iPhone · Safari", created, seen)

    @Test fun `timer shows minutes and two digit seconds`() {
        assertEquals("2:00", pairingTime(120))
        assertEquals("4:32", pairingTime(272))
        assertEquals("0:05", pairingTime(5))
        assertEquals("0:00", pairingTime(-1))
    }

    @Test fun `code is split in halves and address loses the scheme`() {
        assertEquals("472 913", spacedCode("472913"))
        assertEquals("007 001", spacedCode("007001"))
        assertEquals("192.168.1.50:8095", shownAddress("http://192.168.1.50:8095"))
    }

    @Test fun `qr carries the address and the token only in the fragment`() {
        val url = pairingUrl("http://192.168.1.50:8095", "Ab-_9")
        assertEquals("http://192.168.1.50:8095/#pair=Ab-_9", url)
        val parsed = java.net.URI(url)
        assertEquals("pair=Ab-_9", parsed.fragment)
        assertEquals("/", parsed.path)
        assertNull(parsed.query)
        assertEquals(url, pairingUrl("http://192.168.1.50:8095/", "Ab-_9"))
    }

    @Test fun `online phone shows the day it was connected`() {
        val status = deviceStatus(device(at(2026, 11, 19, 12, 0), now - 3_600_000), true, now, zone, ru)
        assertEquals(DeviceStatus.Online("19 ноября"), status)
        assertEquals(DeviceStatus.Online("3 декабря 2025"),
            deviceStatus(device(at(2025, 12, 3, 12, 0), now), true, now, zone, ru))
    }

    @Test fun `offline phone shows when it was last seen`() {
        fun seen(time: Long) = deviceStatus(device(0, time), false, now, zone, ru)
        assertEquals(DeviceStatus.SeenYesterday("22:14"), seen(at(2026, 11, 29, 22, 14)))
        assertEquals(DeviceStatus.SeenToday("0:00"), seen(at(2026, 11, 30, 0, 0)))
        assertEquals(DeviceStatus.SeenYesterday("23:59"), seen(at(2026, 11, 29, 23, 59)))
        assertEquals(DeviceStatus.SeenOn("28 ноября", "9:05"), seen(at(2026, 11, 28, 9, 5)))
        assertEquals(DeviceStatus.SeenOn("31 декабря 2025", "18:30"), seen(at(2025, 12, 31, 18, 30)))
        assertEquals(DeviceStatus.SeenOn("28 November", "9:05"),
            deviceStatus(device(0, at(2026, 11, 28, 9, 5)), false, now, zone, Locale.forLanguageTag("en-US")))
    }

    @Test fun `focus after disconnect goes to the next row or to the switch`() {
        val ids = listOf("a", "b", "c")
        assertEquals("b", focusAfterRevoke(ids, "a"))
        assertEquals("c", focusAfterRevoke(ids, "b"))
        assertNull(focusAfterRevoke(ids, "c"))
        assertNull(focusAfterRevoke(listOf("a"), "a"))
        assertNull(focusAfterRevoke(ids, "gone"))
    }

    @Test fun `countdown does not change the view and no string form holds the code or token`() = runBlocking {
        val sessions = Sessions(object : SessionStore {
            override suspend fun read() = emptyList<StoredSession>()
            override suspend fun write(sessions: List<StoredSession>) = Unit
        })
        val pairing = sessions.openPairing()
        fun state(seconds: Long) = RemoteServerState(RemoteServerStatus.Listening, listOf("http://192.168.1.50:8095"),
            pairing, seconds, listOf(device(1, 2)), setOf("id"))
        val view = state(120).sectionView()
        assertEquals(view, state(119).sectionView())
        assertEquals(view.hashCode(), state(119).sectionView().hashCode())
        assertEquals(pairing.code, view.pairing!!.code)
        for (printed in listOf(state(120).toString(), view.toString(), view.pairing.toString(), pairing.toString())) {
            assertFalse(printed.contains(pairing.code))
            assertFalse(printed.contains(pairing.token))
        }
        sessions.openPairing().let { renewed ->
            assertNotEquals(view, RemoteServerState(RemoteServerStatus.Listening, listOf("http://192.168.1.50:8095"),
                renewed, 120, listOf(device(1, 2)), setOf("id")).sectionView())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `rapid presses end with the last value stored`() = runTest {
        val written = mutableListOf<Boolean>()
        val slow = CompletableDeferred<Unit>()
        val writer = LatestSwitchWriter(TestScope(StandardTestDispatcher(testScheduler))) {
            if (written.isEmpty()) slow.await()
            written += it
        }
        writer.request(true)
        runCurrent() // The first write is already running when more presses arrive.
        writer.request(false); writer.request(true); writer.request(false)
        assertEquals(false, writer.pending)
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(true, false), written)
        assertEquals(false, writer.pending)
        assertFalse(writer.failed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `failed write returns the switch to the stored value`() = runTest {
        var broken = true
        val writer = LatestSwitchWriter(TestScope(StandardTestDispatcher(testScheduler))) { if (broken) throw IOException("disk") }
        writer.request(true)
        advanceUntilIdle()
        assertNull(writer.pending)
        assertTrue(writer.failed)
        broken = false
        writer.request(true)
        assertFalse(writer.failed)
        advanceUntilIdle()
        assertEquals(true, writer.pending)
    }
}

package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncRateLimitFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
import app.plasmatv.tv.data.DiscoveredPlasmaSyncServer
import app.plasmatv.tv.data.sync.PlasmaSyncDevice
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOME = "http://192.0.2.10:8080/"
private val found = DiscoveredPlasmaSyncServer("Семейный сервер", HOME, "1.0.0")
private val thisTv = PlasmaSyncDevice("tv", "Гостиная", current = true, lastSeenMs = 1)
private val bedroom = PlasmaSyncDevice("bed", "Спальня", current = false, lastSeenMs = 2)
private val kids = PlasmaSyncDevice("kids", "Детская", current = false, lastSeenMs = null)

@OptIn(ExperimentalCoroutinesApi::class)
class PlasmaSyncFlowTest {
    private class FakeActions : PlasmaSyncActions {
        override var signedIn = false
        var saved = SavedPlasmaServer("", null, "Модель ТВ")
        var servers = CompletableDeferred(listOf(found))
        var checkError: Exception? = null
        var loginError: Exception? = null
        var loginHangs = false
        /** The server accepted the password and only linking the data failed. */
        var linkError: Exception? = null
        var choice: PendingChoice? = null
        var connectError: Exception? = null
        var devices = listOf(thisTv, bedroom, kids)
        var devicesError: Exception? = null
        var revokeError: Exception? = null
        val calls = mutableListOf<String>()
        var password: String? = null
        var cancelled = false

        /** Holds the panel on its loading step, as a slow settings read does. */
        var savedGate: CompletableDeferred<Unit>? = null
        override suspend fun saved(): SavedPlasmaServer { savedGate?.await(); return saved }
        override suspend fun discover() = servers.await()
        override suspend fun check(address: String): PlasmaSyncServer {
            calls += "check $address"
            checkError?.let { throw it }
            return PlasmaSyncServer("srv", "1.0.0", address)
        }
        override suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice? {
            calls += "login $address $serverName $deviceName"
            this.password = password
            if (loginHangs) try { awaitCancellation() } finally { cancelled = true }
            loginError?.let { throw it }
            signedIn = true
            linkError?.let { throw it }
            return choice
        }
        override suspend fun saveDeviceName(name: String) { calls += "name $name" }
        override suspend fun connect(): PendingChoice? {
            calls += "connect"
            connectError?.let { throw it }
            return choice
        }
        override suspend fun devices(): List<PlasmaSyncDevice> {
            // Like the provider, a 401 drops the grant.
            devicesError?.let { if ((it as? SyncFailure)?.reason == SyncError.AUTHORIZATION) signedIn = false; throw it }
            return devices
        }
        override suspend fun revoke(deviceId: String) {
            revokeError?.let { throw it }
            calls += "revoke $deviceId"
        }
        override suspend fun pause() { calls += "pause" }
        override suspend fun signOut() { calls += "signOut"; signedIn = false }
        override fun syncNow() { calls += "syncNow" }
    }

    private class Fixture(scope: TestScope) {
        val actions = FakeActions()
        var closed = 0
        val flow = PlasmaSyncFlow(scope.backgroundScope, actions) { closed++ }
        val state get() = flow.state.value
    }

    private fun scenario(block: suspend TestScope.(Fixture) -> Unit) = runTest(StandardTestDispatcher()) {
        block(Fixture(this))
    }

    /** Opens the panel, picks the discovered server and types a password. */
    private fun TestScope.typed(f: Fixture) {
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.choose(found)
        runCurrent()
        f.flow.setPassword("secret-word")
    }

    private fun TestScope.connectFailing(f: Fixture, error: Exception) {
        typed(f)
        f.actions.loginError = error
        f.flow.connect()
        runCurrent()
    }

    @Test fun `late search results do not move the focus`() = scenario { f ->
        f.actions.servers = CompletableDeferred()
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.SELECT, f.state.step)
        assertNull(f.state.servers)
        assertEquals(PlasmaFocus.Manual, f.state.focus)
        val revision = f.state.focusRevision
        f.actions.servers.complete(listOf(found))
        runCurrent()
        assertEquals(listOf(found), f.state.servers)
        assertEquals(revision, f.state.focusRevision)
    }

    @Test fun `a failed search is an empty list with manual entry`() = scenario { f ->
        f.actions.servers = CompletableDeferred<List<DiscoveredPlasmaSyncServer>>().also { it.completeExceptionally(IllegalStateException()) }
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(emptyList<DiscoveredPlasmaSyncServer>(), f.state.servers)
        assertEquals(PlasmaFocus.Manual, f.state.focus)
    }

    @Test fun `a chosen server is checked without the password`() = scenario { f ->
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.choose(found)
        runCurrent()
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.Reachable("1.0.0"), f.state.check)
        assertEquals(PlasmaFocus.Password, f.state.focus)
        assertEquals("Модель ТВ", f.state.deviceName)
        assertNull(f.actions.password)
    }

    @Test fun `success signs in, forgets the password and lists the devices`() = scenario { f ->
        typed(f)
        assertEquals(PlasmaFocus.Connect, f.state.focus)
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
        assertEquals(PlasmaFocus.Primary, f.state.focus)
        assertTrue(f.state.password.isEmpty)
        assertEquals("secret-word", f.actions.password)
        assertEquals(listOf(thisTv, bedroom, kids), f.state.devices)
        assertTrue(f.actions.calls.contains("login $HOME Семейный сервер Модель ТВ"))
    }

    @Test fun `the password never appears in a state description`() = scenario { f ->
        typed(f)
        assertFalse(f.state.toString().contains("secret-word"))
    }

    @Test fun `connect without a password only asks for it`() = scenario { f ->
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.choose(found)
        runCurrent()
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaFocus.Password, f.state.focus)
        assertFalse(f.actions.calls.any { it.startsWith("login") })
    }

    @Test fun `wrong password`() = scenario { f ->
        connectFailing(f, SyncFailure(SyncError.AUTHORIZATION))
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.PASSWORD), f.state.check)
        assertEquals(PasswordNote.REJECTED, f.state.passwordNote)
        assertTrue(f.state.password.isEmpty)
        assertEquals(PlasmaFocus.Password, f.state.focus)
        assertTrue(f.state.connectEnabled)
        f.flow.setPassword("another")
        assertEquals(PlasmaCheck.None, f.state.check)
    }

    @Test fun `unreachable server keeps the password and points at the check`() = scenario { f ->
        for (error in listOf(SyncError.OFFLINE, SyncError.TIMEOUT)) {
            connectFailing(f, SyncFailure(error))
            assertEquals(PlasmaCheck.Failed(PlasmaProblem.OFFLINE), f.state.check)
            assertEquals("secret-word", f.state.password.value)
            assertEquals(PlasmaFocus.Check, f.state.focus)
            assertTrue(f.state.connectEnabled && f.state.checkEnabled)
        }
    }

    @Test fun `public http blocks both buttons`() = scenario { f ->
        connectFailing(f, SyncFailure(SyncError.HTTPS_REQUIRED))
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.HTTPS_REQUIRED), f.state.check)
        assertEquals(PasswordNote.NOT_SENT, f.state.passwordNote)
        assertTrue(f.state.password.isEmpty)
        assertEquals(PlasmaFocus.Address, f.state.focus)
        assertFalse(f.state.connectEnabled || f.state.checkEnabled)
    }

    @Test fun `public http is refused already by the check`() = scenario { f ->
        f.actions.checkError = SyncFailure(SyncError.HTTPS_REQUIRED)
        f.flow.open(reauth = false)
        runCurrent()
        assertTrue(f.flow.enterAddress("http://sync.example.org"))
        runCurrent()
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.HTTPS_REQUIRED), f.state.check)
        assertEquals(PlasmaFocus.Address, f.state.focus)
        assertFalse(f.state.connectEnabled)
    }

    @Test fun `rate limit counts down and re-enables the buttons`() = scenario { f ->
        connectFailing(f, PlasmaSyncRateLimitFailure(272))
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.RATE_LIMIT), f.state.check)
        assertEquals(272L, f.state.retrySeconds)
        assertEquals(PasswordNote.EMPTY, f.state.passwordNote)
        assertTrue(f.state.password.isEmpty)
        assertEquals(PlasmaFocus.Address, f.state.focus)
        assertFalse(f.state.connectEnabled || f.state.checkEnabled)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(270L, f.state.retrySeconds)
        advanceTimeBy(270_000)
        runCurrent()
        assertEquals(0L, f.state.retrySeconds)
        assertEquals(PlasmaCheck.None, f.state.check)
        assertTrue(f.state.connectEnabled && f.state.checkEnabled)
    }

    @Test fun `a limit without Retry-After still ends`() = scenario { f ->
        connectFailing(f, PlasmaSyncRateLimitFailure(null))
        assertEquals(60L, f.state.retrySeconds)
    }

    @Test fun `incompatible protocol disables only connect`() = scenario { f ->
        connectFailing(f, SyncFailure(SyncError.UPDATE_REQUIRED))
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.UPDATE_REQUIRED), f.state.check)
        assertEquals(PasswordNote.NOT_SENT, f.state.passwordNote)
        assertEquals(PlasmaFocus.Check, f.state.focus)
        assertFalse(f.state.connectEnabled)
        assertTrue(f.state.checkEnabled)
    }

    @Test fun `other failures keep their own words`() = scenario { f ->
        val expected = mapOf(SyncError.INVALID_DATA to PlasmaProblem.NOT_PLASMA, SyncError.QUOTA to PlasmaProblem.SERVER_FULL,
            SyncError.STORAGE to PlasmaProblem.OTHER)
        for ((error, problem) in expected) {
            connectFailing(f, SyncFailure(error))
            assertEquals(PlasmaCheck.Failed(problem), f.state.check)
        }
    }

    @Test fun `a link failure after an accepted password is retried from the connected panel`() = scenario { f ->
        typed(f)
        f.actions.linkError = SyncFailure(SyncError.OFFLINE)
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
        assertEquals(PlasmaProblem.OFFLINE, f.state.problem)
        assertTrue(f.state.password.isEmpty)
        f.flow.enable()
        runCurrent()
        assertNull(f.state.problem)
    }

    @Test fun `back cancels a running sign-in`() = scenario { f ->
        typed(f)
        f.actions.loginHangs = true
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaCheck.Connecting, f.state.check)
        assertFalse(f.state.connectEnabled)
        f.flow.back()
        runCurrent()
        assertTrue(f.actions.cancelled)
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.None, f.state.check)
        assertEquals(PlasmaFocus.Connect, f.state.focus)
        assertEquals(0, f.closed)
    }

    @Test fun `back walks sign-in, server list, close`() = scenario { f ->
        typed(f)
        f.flow.back()
        assertEquals(PlasmaStep.SELECT, f.state.step)
        assertEquals(PlasmaFocus.Server(HOME), f.state.focus)
        assertTrue(f.state.password.isEmpty)
        f.flow.back()
        assertEquals(1, f.closed)
    }

    @Test fun `back returns to the row the user came from`() = scenario { f ->
        val second = DiscoveredPlasmaSyncServer("plasma-sync", "http://192.0.2.24:8080/", "1.0.0")
        f.actions.servers = CompletableDeferred(listOf(found, second))
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.choose(second)
        runCurrent()
        f.flow.back()
        assertEquals(PlasmaFocus.Server(second.url), f.state.focus)
        assertTrue(f.flow.enterAddress("nas.local:8080"))
        runCurrent()
        f.flow.back()
        assertEquals(PlasmaFocus.Manual, f.state.focus)
        // A server whose address was then retyped is no longer where the user is.
        f.flow.choose(second)
        runCurrent()
        assertTrue(f.flow.enterAddress("nas.local:8080"))
        f.flow.back()
        assertEquals(PlasmaFocus.Manual, f.state.focus)
        // Retyping the same address keeps the origin.
        f.flow.choose(second)
        runCurrent()
        assertTrue(f.flow.enterAddress(second.url))
        f.flow.back()
        assertEquals(PlasmaFocus.Server(second.url), f.state.focus)
    }

    @Test fun `closing the panel cancels the operation and forgets the password`() = scenario { f ->
        typed(f)
        f.actions.loginHangs = true
        f.flow.connect()
        runCurrent()
        f.flow.dispose()
        runCurrent()
        assertTrue(f.actions.cancelled)
        assertTrue(f.state.password.isEmpty)
    }

    @Test fun `data on both sides waits for the user`() = scenario { f ->
        val answers = mutableListOf<Boolean>()
        f.actions.choice = PendingChoice(10, 20) { answers += it }
        typed(f)
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaStep.CHOICE, f.state.step)
        assertTrue(answers.isEmpty())
        f.flow.choose(useServer = true)
        runCurrent()
        assertEquals(listOf(true), answers)
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
    }

    @Test fun `this TV's data can be kept`() = scenario { f ->
        val answers = mutableListOf<Boolean>()
        f.actions.choice = PendingChoice(null, 20) { answers += it }
        typed(f)
        f.flow.connect()
        runCurrent()
        f.flow.choose(useServer = false)
        runCurrent()
        assertEquals(listOf(false), answers)
    }

    @Test fun `leaving the choice answers nothing`() = scenario { f ->
        val answers = mutableListOf<Boolean>()
        f.actions.choice = PendingChoice(10, 20) { answers += it }
        typed(f)
        f.flow.connect()
        runCurrent()
        f.flow.back()
        runCurrent()
        assertTrue(answers.isEmpty())
        assertEquals(1, f.closed)
    }

    @Test fun `a stale choice is compared again`() = scenario { f ->
        f.actions.choice = PendingChoice(10, 20) { throw SyncFailure(SyncError.STALE_CHOICE) }
        typed(f)
        f.flow.connect()
        runCurrent()
        f.flow.choose(useServer = true)
        runCurrent()
        assertEquals(PlasmaStep.CHOICE, f.state.step)
        assertNull(f.state.choice)
        assertTrue(f.state.staleChoice)
        f.actions.choice = PendingChoice(11, 21) { }
        f.flow.enable()
        runCurrent()
        assertEquals(21L, f.state.choice?.remoteDateMs)
    }

    @Test fun `a failed answer keeps the choice`() = scenario { f ->
        f.actions.choice = PendingChoice(10, 20) { throw SyncFailure(SyncError.OFFLINE) }
        typed(f)
        f.flow.connect()
        runCurrent()
        f.flow.choose(useServer = true)
        runCurrent()
        assertEquals(PlasmaProblem.OFFLINE, f.state.problem)
        assertEquals(20L, f.state.choice?.remoteDateMs)
        assertFalse(f.state.busy)
    }

    /** REV-SYNC P1-5: отказ старого сервера (409 → GENERATION_CONFLICT) при ответе называет
      *  обновление, а не общую ошибку — сценарий онбординга не имеет корневого хоста, который
      *  выбрал бы новую строку; повтор доступен через «Включить синхронизацию». */
    @Test fun `the old server conflict at the choice asks for an update`() = scenario { f ->
        f.actions.choice = PendingChoice(10, 20) { throw SyncFailure(SyncError.GENERATION_CONFLICT) }
        typed(f)
        f.flow.connect()
        runCurrent()
        f.flow.choose(useServer = false)
        runCurrent()
        assertEquals(PlasmaProblem.UPDATE_REQUIRED, f.state.problem)
        assertNull("an invalid choice would hide the retry button", f.state.choice)
        assertFalse(f.state.busy)
        f.actions.connectError = SyncFailure(SyncError.GENERATION_CONFLICT)
        f.flow.enable()
        runCurrent()
        assertNull(f.state.choice)
        assertEquals(PlasmaProblem.UPDATE_REQUIRED, f.state.problem)
        f.actions.connectError = null
        f.actions.choice = null
        f.flow.enable()
        runCurrent()
        assertEquals(2, f.actions.calls.count { it == "connect" })
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
    }

    @Test fun `a signed in TV opens on the connected panel`() = scenario { f ->
        f.actions.signedIn = true
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
        assertEquals("Дом", f.state.serverName)
    }

    @Test fun `revoke moves the focus to a neighbour, then past the list`() = scenario { f ->
        f.actions.signedIn = true
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.revoke(bedroom)
        runCurrent()
        assertEquals(listOf(thisTv, kids), f.state.devices)
        assertEquals(PlasmaFocus.Device("kids"), f.state.focus)
        f.flow.revoke(kids)
        runCurrent()
        assertEquals(PlasmaFocus.Disconnect, f.state.focus)
        f.flow.revoke(thisTv)
        runCurrent()
        assertEquals(listOf("revoke bed", "revoke kids"), f.actions.calls)
    }

    @Test fun `a failed device list is told by the list itself, the panel gets no problem note above it`() = scenario { f ->
        f.actions.signedIn = true
        f.actions.devicesError = SyncFailure(SyncError.OFFLINE)
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
        assertEquals(emptyList<PlasmaSyncDevice>(), f.state.devices)
        assertEquals(PlasmaProblem.OFFLINE, f.state.devicesProblem)
        assertNull(f.state.problem)
        // Loading again clears it.
        f.actions.devicesError = null
        f.flow.open(reauth = false)
        runCurrent()
        assertNull(f.state.devicesProblem)
    }

    @Test fun `a failed revoke keeps the row focused`() = scenario { f ->
        f.actions.signedIn = true
        f.actions.revokeError = SyncFailure(SyncError.OFFLINE)
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.revoke(bedroom)
        runCurrent()
        assertEquals(PlasmaProblem.OFFLINE, f.state.problem)
        assertEquals(PlasmaFocus.Device("bed"), f.state.focus)
        assertEquals(3, f.state.devices?.size)
    }

    @Test fun `a token revoked while connected asks for the password`() = scenario { f ->
        f.actions.signedIn = true
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.actions.devicesError = SyncFailure(SyncError.AUTHORIZATION)
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.REVOKED), f.state.check)
        assertEquals(PlasmaFocus.Password, f.state.focus)
    }

    @Test fun `a revoke announced by the route moves an open panel to the password`() = scenario { f ->
        f.actions.signedIn = true
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.askSignOut()
        f.actions.signedIn = false
        f.flow.serverRevoked()
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.REVOKED), f.state.check)
        val revision = f.state.focusRevision
        f.flow.serverRevoked()
        assertEquals(revision, f.state.focusRevision)
    }

    @Test fun `unreadable settings leave manual entry working`() = scenario { f ->
        val broken = object : PlasmaSyncActions by f.actions {
            override suspend fun saved(): SavedPlasmaServer = throw java.io.IOException()
        }
        val flow = PlasmaSyncFlow(backgroundScope, broken) { }
        flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.SELECT, flow.state.value.step)
        assertTrue(flow.enterAddress("nas.local:8080"))
        flow.setPassword("secret-word")
        flow.connect()
        assertEquals(PlasmaFocus.DeviceName, flow.state.value.focus)
    }

    @Test fun `reopening after a revoke needs only the password`() = scenario { f ->
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.flow.open(reauth = true)
        runCurrent()
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.REVOKED), f.state.check)
        assertEquals(HOME, f.state.address)
        assertEquals(PlasmaFocus.Password, f.state.focus)
        assertTrue(f.state.revoked)
        f.flow.back()
        assertEquals(1, f.closed)
    }

    @Test fun `a revoked TV can sign out from the sign-in form`() = scenario { f ->
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.flow.open(reauth = true)
        runCurrent()
        assertTrue(f.state.revoked)
        f.flow.askSignOut()
        // The panel repeats the news on every step: it must not replace the question with the form.
        f.flow.serverRevoked()
        assertEquals(PlasmaStep.SIGN_OUT, f.state.step)
        f.flow.back()
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaFocus.SignOut, f.state.focus)
        f.flow.askSignOut()
        f.flow.signOut()
        runCurrent()
        assertEquals(listOf("signOut"), f.actions.calls)
        assertEquals(1, f.closed)
    }

    private fun TestScope.revokedForm(f: Fixture) {
        assertEquals(PlasmaStep.LOGIN, f.state.step)
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.REVOKED), f.state.check)
        assertEquals(HOME, f.state.address)
        assertTrue(f.state.revoked)
    }

    @Test fun `a revoke while the panel is opening still shows the sign-in form`() = scenario { f ->
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.actions.signedIn = true
        f.actions.savedGate = CompletableDeferred()
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.LOADING, f.state.step)
        f.actions.signedIn = false
        f.flow.serverRevoked()
        f.actions.savedGate!!.complete(Unit)
        runCurrent()
        revokedForm(f)
    }

    /** The panel may learn of the revoke only after it has already opened the server list. */
    @Test fun `a revoke heard after the server list opened moves to the sign-in form`() = scenario { f ->
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.flow.open(reauth = false)
        runCurrent()
        assertEquals(PlasmaStep.SELECT, f.state.step)
        f.flow.serverRevoked()
        runCurrent()
        revokedForm(f)
    }

    @Test fun `a revoke while choosing the data asks for the password again`() = scenario { f ->
        f.actions.saved = SavedPlasmaServer(HOME, "Дом", "ТВ")
        f.actions.choice = PendingChoice(null, null) { }
        f.flow.open(reauth = true)
        runCurrent()
        f.flow.setPassword("fixture-password")
        f.flow.connect()
        runCurrent()
        assertEquals(PlasmaStep.CHOICE, f.state.step)
        assertFalse(f.state.revoked)
        f.actions.signedIn = false
        f.flow.serverRevoked()
        revokedForm(f)
        assertNull(f.state.choice)
    }

    @Test fun `disconnect and sign out close the panel`() = scenario { f ->
        f.actions.signedIn = true
        f.flow.open(reauth = false)
        runCurrent()
        f.flow.pause()
        runCurrent()
        f.flow.askSignOut()
        assertEquals(PlasmaStep.SIGN_OUT, f.state.step)
        f.flow.back()
        assertEquals(PlasmaStep.CONNECTED, f.state.step)
        assertEquals(PlasmaFocus.SignOut, f.state.focus)
        f.flow.askSignOut()
        f.flow.signOut()
        runCurrent()
        assertEquals(listOf("pause", "signOut"), f.actions.calls)
        assertEquals(2, f.closed)
    }

    @Test fun `the device name is trimmed, saved and used`() = scenario { f ->
        typed(f)
        f.flow.setDeviceName("  Детская  ")
        runCurrent()
        f.flow.setDeviceName("   ")
        runCurrent()
        assertEquals("Детская", f.state.deviceName)
        assertEquals(PlasmaFocus.DeviceName, f.state.focus)
        f.flow.connect()
        runCurrent()
        assertTrue(f.actions.calls.contains("name Детская"))
        assertTrue(f.actions.calls.contains("login $HOME Семейный сервер Детская"))
    }

    @Test fun `another address drops the typed password`() = scenario { f ->
        typed(f)
        assertTrue(f.flow.enterAddress("nas.local:8080"))
        assertTrue(f.state.password.isEmpty)
        assertEquals("http://nas.local:8080/", f.state.address)
        assertNull(f.state.serverName)
        assertFalse(f.flow.enterAddress("not an address"))
    }

    @Test fun `typed addresses get a safe default scheme`() {
        assertEquals("http://192.168.1.8:8080/", plasmaAddress("192.168.1.8:8080"))
        assertEquals("http://100.64.0.1/", plasmaAddress("100.64.0.1"))
        assertEquals("http://100.127.255.254/", plasmaAddress("100.127.255.254"))
        assertEquals("https://100.63.255.255/", plasmaAddress("100.63.255.255"))
        assertEquals("https://100.128.0.0/", plasmaAddress("100.128.0.0"))
        assertEquals("http://10.0.2.2:8080/", plasmaAddress(" 10.0.2.2:8080 "))
        assertEquals("http://nas:8080/", plasmaAddress("nas:8080"))
        assertEquals("https://sync.example.org/", plasmaAddress("sync.example.org"))
        assertEquals("https://203.0.113.9/", plasmaAddress("203.0.113.9"))
        assertEquals("http://sync.example.org/", plasmaAddress("http://sync.example.org"))
        assertNull(plasmaAddress("user:pass@192.168.1.8"))
        assertNull(plasmaAddress("192.168.1.8?token=1"))
        assertNull(plasmaAddress(""))
    }

    @Test fun `the device name respects the server limit`() {
        val name = deviceName("я".repeat(200))!!
        assertTrue(name.toByteArray().size <= 256)
        assertEquals(128, name.length)
        assertNull(deviceName("\n "))
    }

    @Test fun `countdown and moments are worded like the mockups`() {
        assertEquals("4:32", countdownText(272))
        assertEquals("0:05", countdownText(5))
        assertEquals("1:00:00", countdownText(3600))
        val now = java.time.LocalDateTime.of(2026, 12, 7, 14, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        fun moment(minutesAgo: Long) = syncMoment(now - minutesAgo * 60_000, now, ZoneOffset.UTC)
        assertEquals(SyncMoment.Now, moment(0))
        assertEquals(SyncMoment.Minutes(2), moment(2))
        assertEquals(SyncMoment.Today("12:30"), moment(120))
        assertEquals(SyncMoment.Yesterday("21:40"), moment(16 * 60 + 50))
        assertEquals(SyncMoment.Date("05.12.2026 14:30"), moment(48 * 60))
    }

    @Test fun `the route summary words the states`() {
        assertTrue(plasmaRoute(false, SyncError.INITIAL_CHOICE_REQUIRED, null).needsChoice)
        assertEquals(PlasmaProblem.OFFLINE, plasmaRoute(false, SyncError.OFFLINE, null).problem)
        assertNull(plasmaRoute(true, null, null).problem)
    }
}

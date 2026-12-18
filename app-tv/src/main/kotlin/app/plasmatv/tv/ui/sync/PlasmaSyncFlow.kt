package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.core.sync.TransferProgress
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncClient
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncRateLimitFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
import app.plasmatv.tv.data.DiscoveredPlasmaSyncServer
import app.plasmatv.tv.data.sync.PlasmaSyncDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the panel needs from the application; every call is main-safe and cancellable. */
internal interface PlasmaSyncActions {
    val signedIn: Boolean
    val downloadProgress: StateFlow<TransferProgress?> get() = MutableStateFlow(null)
    suspend fun saved(): SavedPlasmaServer
    suspend fun discover(): List<DiscoveredPlasmaSyncServer>
    suspend fun check(address: String): PlasmaSyncServer
    /** Saves the address once the password is accepted; returns a choice only when both sides hold data. */
    suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice?
    suspend fun saveDeviceName(name: String)
    suspend fun connect(): PendingChoice?
    suspend fun devices(): List<PlasmaSyncDevice>
    suspend fun revoke(deviceId: String)
    suspend fun pause()
    suspend fun signOut()
    fun syncNow()
}

/** [address] and [name] of the shared settings; [deviceName] of this TV. */
internal data class SavedPlasmaServer(val address: String, val name: String?, val deviceName: String)

internal enum class PlasmaStep { LOADING, SELECT, LOGIN, CONNECTED, CHOICE, SIGN_OUT }

/** Every failure the panel words differently (18-design-system 8.12). */
internal enum class PlasmaProblem { PASSWORD, OFFLINE, HTTPS_REQUIRED, RATE_LIMIT, UPDATE_REQUIRED, NOT_PLASMA, SERVER_FULL, REVOKED, OTHER }

internal sealed interface PlasmaCheck {
    data object None : PlasmaCheck
    data object Checking : PlasmaCheck
    data class Reachable(val version: String) : PlasmaCheck
    data object Connecting : PlasmaCheck
    data class Failed(val problem: PlasmaProblem) : PlasmaCheck
}

/** Why the password row has no dots. */
internal enum class PasswordNote { EMPTY, REJECTED, NOT_SENT }

/** Held in memory only for one sign-in; never part of a log, a saved state or `toString()`. */
internal class Secret(val value: String) {
    val isEmpty get() = value.isEmpty()
    override fun toString() = "<secret>"
    companion object { val NONE = Secret("") }
}

internal sealed interface PlasmaFocus {
    data class Server(val url: String) : PlasmaFocus
    data object Manual : PlasmaFocus
    data object Address : PlasmaFocus
    data object Password : PlasmaFocus
    data object DeviceName : PlasmaFocus
    data object Connect : PlasmaFocus
    data object Check : PlasmaFocus
    data object Primary : PlasmaFocus
    data object Disconnect : PlasmaFocus
    data object SignOut : PlasmaFocus
    data class Device(val id: String) : PlasmaFocus
}

internal data class PlasmaUiState(
    val step: PlasmaStep = PlasmaStep.LOADING,
    /** Null while the network search runs. */
    val servers: List<DiscoveredPlasmaSyncServer>? = null,
    val address: String = "",
    val serverName: String? = null,
    val deviceName: String = "",
    val password: Secret = Secret.NONE,
    val passwordNote: PasswordNote = PasswordNote.EMPTY,
    val check: PlasmaCheck = PlasmaCheck.None,
    /** Seconds until the server accepts another attempt; 0 when it is not limiting. */
    val retrySeconds: Long = 0,
    val choice: PendingChoice? = null,
    val devices: List<PlasmaSyncDevice>? = null,
    /** The device list could not be read: told in the list's own area, so the actions below keep their place (A59-P1-FIX 4). */
    val devicesProblem: PlasmaProblem? = null,
    /** Failure of an action on a connected server or of the data choice. */
    val problem: PlasmaProblem? = null,
    val staleChoice: Boolean = false,
    val switchRejected: Boolean = false,
    /** The server rejected this TV and nobody has signed in since: the sign-in form also offers to sign out. */
    val revoked: Boolean = false,
    val busy: Boolean = false,
    val focus: PlasmaFocus = PlasmaFocus.Manual,
    /** Grows with every request to move the focus; arriving search results never change it. */
    val focusRevision: Int = 0,
) {
    val connectEnabled get() = !busy && retrySeconds == 0L && check != PlasmaCheck.Connecting &&
        check != PlasmaCheck.Failed(PlasmaProblem.HTTPS_REQUIRED) && check != PlasmaCheck.Failed(PlasmaProblem.UPDATE_REQUIRED)
    val checkEnabled get() = !busy && retrySeconds == 0L && check != PlasmaCheck.Connecting &&
        check != PlasmaCheck.Checking && check != PlasmaCheck.Failed(PlasmaProblem.HTTPS_REQUIRED)
}

/**
 * The Plasma Sync panel of Settings and onboarding: server → password → connected, with the shared data
 * choice in between. Owns at most one network operation; Back cancels it.
 */
internal class PlasmaSyncFlow(
    private val scope: CoroutineScope,
    private val actions: PlasmaSyncActions,
    private val close: () -> Unit,
) {
    private val mutableState = MutableStateFlow(PlasmaUiState())
    val state = mutableState.asStateFlow()
    private val current get() = mutableState.value

    private var operation: Job? = null
    private var search: Job? = null
    private var countdown: Job? = null
    private var opening: Job? = null
    private var deviceList: Job? = null
    /** The login step was reached from the server list, so Back returns there. */
    private var fromList = false
    /** The row of the list that led to the login step: Back returns the focus to it. */
    private var origin: PlasmaFocus = PlasmaFocus.Manual
    private var savedAddress = ""

    private fun change(block: PlasmaUiState.() -> PlasmaUiState) = mutableState.update(block)
    private fun PlasmaUiState.focused(target: PlasmaFocus) = copy(focus = target, focusRevision = focusRevision + 1)
    private fun focus(target: PlasmaFocus) = change { focused(target) }

    /** [reauth]: the server revoked this TV, so only the password is missing. */
    fun open(reauth: Boolean) {
        change { copy(revoked = reauth) }
        opening = scope.launch {
            val saved = try { actions.saved() }
            catch (e: CancellationException) { throw e }
            // The panel still works with a typed address and name.
            catch (_: Exception) { SavedPlasmaServer("", null, "") }
            savedAddress = saved.address
            change { copy(deviceName = saved.deviceName) }
            when {
                actions.signedIn -> {
                    change { copy(address = saved.address, serverName = saved.name) }
                    showConnected()
                }
                // Not `reauth`: the revoke may have arrived while the settings were being read.
                current.revoked && saved.address.isNotEmpty() -> {
                    fromList = false
                    change { copy(problem = null) }
                    showLogin(saved.address, saved.name)
                    change { copy(check = PlasmaCheck.Failed(PlasmaProblem.REVOKED)) }
                }
                else -> startSearch()
            }
        }
    }

    // Server list

    fun startSearch() {
        change { copy(step = PlasmaStep.SELECT, servers = null).focused(PlasmaFocus.Manual) }
        search?.cancel()
        search = scope.launch {
            val found = try { actions.discover() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
            // No focus request: late results must not take the focus from what the user is doing.
            change { copy(servers = found) }
        }
    }

    /** Prefill of the manual address editor. */
    fun knownAddress(): String = current.address.ifEmpty { savedAddress }

    fun choose(server: DiscoveredPlasmaSyncServer) {
        fromList = true
        origin = PlasmaFocus.Server(server.url)
        showLogin(server.url, server.name)
        check(keepFocus = true)
    }

    /** False when [input] cannot be an address; nothing changes then. */
    fun enterAddress(input: String): Boolean {
        val address = plasmaAddress(input) ?: return false
        if (current.step == PlasmaStep.SELECT) fromList = true
        if (current.step == PlasmaStep.SELECT || address != current.address) origin = PlasmaFocus.Manual
        val name = current.serverName.takeIf { address == current.address }
        showLogin(address, name)
        check(keepFocus = true)
        return true
    }

    private fun showLogin(address: String, name: String?) {
        stopOperation()
        search?.cancel()
        val other = address != current.address
        // The limit belongs to the server that set it.
        if (other) stopCountdown()
        change {
            copy(step = PlasmaStep.LOGIN, address = address, serverName = name, busy = false, problem = null,
                password = if (other) Secret.NONE else password,
                passwordNote = if (other) PasswordNote.EMPTY else passwordNote,
                check = if (retrySeconds > 0) PlasmaCheck.Failed(PlasmaProblem.RATE_LIMIT) else PlasmaCheck.None)
                .focused(if (retrySeconds > 0) PlasmaFocus.Address else PlasmaFocus.Password)
        }
    }

    // Sign-in

    fun setPassword(value: String) {
        change {
            copy(password = Secret(value), passwordNote = PasswordNote.EMPTY,
                check = if (check == PlasmaCheck.Failed(PlasmaProblem.PASSWORD) || check == PlasmaCheck.Failed(PlasmaProblem.REVOKED))
                    PlasmaCheck.None else check)
                .focused(if (value.isEmpty() || !connectEnabled) PlasmaFocus.Password else PlasmaFocus.Connect)
        }
    }

    fun setDeviceName(value: String) {
        val name = deviceName(value) ?: return focus(PlasmaFocus.DeviceName)
        change { copy(deviceName = name).focused(PlasmaFocus.DeviceName) }
        scope.launch {
            try { actions.saveDeviceName(name) }
            catch (e: CancellationException) { throw e }
            // The name is still used for this sign-in.
            catch (_: Exception) { }
        }
    }

    /** Asks the server who it is; the password is not sent. */
    fun check(keepFocus: Boolean = false) {
        if (current.retrySeconds > 0) return
        stopOperation()
        val address = current.address
        change { copy(check = PlasmaCheck.Checking) }
        operation = scope.launch {
            try {
                val server = actions.check(address)
                change { copy(check = PlasmaCheck.Reachable(server.version)) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed(problem(e, signingIn = false), e, keepFocus) }
        }
    }

    fun connect() {
        val before = current
        if (!before.connectEnabled) return
        if (before.deviceName.isEmpty()) return focus(PlasmaFocus.DeviceName)
        if (before.password.isEmpty) return focus(PlasmaFocus.Password)
        stopOperation()
        change { copy(check = PlasmaCheck.Connecting, passwordNote = PasswordNote.EMPTY) }
        operation = scope.launch {
            try {
                val choice = actions.login(before.address, before.serverName, before.password.value, before.deviceName)
                change { copy(password = Secret.NONE) }
                if (choice == null) showConnected() else showChoice(choice)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // The password was accepted and only the data could not be linked: retry from the connected panel.
                if (actions.signedIn) {
                    change { copy(password = Secret.NONE) }
                    showConnected(problem(e, signingIn = false))
                } else failed(problem(e, signingIn = true), e, keepFocus = false)
            }
        }
    }

    private fun failed(problem: PlasmaProblem, error: Exception, keepFocus: Boolean) {
        change {
            val forgotten = problem == PlasmaProblem.PASSWORD || problem == PlasmaProblem.HTTPS_REQUIRED ||
                problem == PlasmaProblem.UPDATE_REQUIRED || problem == PlasmaProblem.RATE_LIMIT
            val next = copy(check = PlasmaCheck.Failed(problem),
                password = if (forgotten) Secret.NONE else password,
                passwordNote = when (problem) {
                    PlasmaProblem.PASSWORD -> PasswordNote.REJECTED
                    PlasmaProblem.HTTPS_REQUIRED, PlasmaProblem.UPDATE_REQUIRED -> PasswordNote.NOT_SENT
                    else -> PasswordNote.EMPTY
                })
            val target = when (problem) {
                PlasmaProblem.PASSWORD -> PlasmaFocus.Password
                PlasmaProblem.HTTPS_REQUIRED, PlasmaProblem.RATE_LIMIT, PlasmaProblem.NOT_PLASMA -> PlasmaFocus.Address
                else -> PlasmaFocus.Check
            }
            // A check started by opening the step only moves the focus when the password cannot be used.
            val blocking = problem == PlasmaProblem.HTTPS_REQUIRED || problem == PlasmaProblem.UPDATE_REQUIRED ||
                problem == PlasmaProblem.RATE_LIMIT
            if (keepFocus && !blocking) next else next.focused(target)
        }
        if (problem == PlasmaProblem.RATE_LIMIT) startCountdown((error as? PlasmaSyncRateLimitFailure)?.retryAfterSeconds)
    }

    private fun startCountdown(seconds: Long?) {
        countdown?.cancel()
        val total = (seconds ?: DEFAULT_RETRY_SECONDS).coerceIn(1, MAX_RETRY_SECONDS)
        change { copy(retrySeconds = total) }
        countdown = scope.launch {
            for (left in total - 1 downTo 0) {
                delay(1000)
                change {
                    copy(retrySeconds = left,
                        check = if (left == 0L && check == PlasmaCheck.Failed(PlasmaProblem.RATE_LIMIT)) PlasmaCheck.None else check)
                }
            }
        }
    }

    private fun stopCountdown() {
        countdown?.cancel()
        change { copy(retrySeconds = 0) }
    }

    // Data choice, shared with the other providers

    private fun showChoice(choice: PendingChoice) = change {
        copy(step = PlasmaStep.CHOICE, revoked = false, choice = choice, busy = false, problem = null, staleChoice = false, switchRejected = false,
            check = PlasmaCheck.None)
    }

    fun choose(useServer: Boolean) {
        val choice = current.choice ?: return
        run({ choice.confirm(useServer); showConnected() }) { problem, error ->
            val reason = (error as? SyncFailure)?.reason
            val stale = reason == SyncError.STALE_CHOICE
            val rejected = reason == SyncError.GENERATION_CONFLICT
            change {
                copy(problem = problem, choice = if (stale || rejected) null else this.choice, staleChoice = stale,
                    switchRejected = rejected)
            }
        }
    }

    /** «Включить синхронизацию», «Выбрать данные» and the retry of a stale choice. */
    fun enable() {
        run({
            val choice = actions.connect()
            if (choice == null) showConnected() else showChoice(choice)
        }) { problem, error ->
            change { copy(problem = problem, switchRejected = (error as? SyncFailure)?.reason == SyncError.GENERATION_CONFLICT) }
        }
    }

    // Connected server

    private fun showConnected(problem: PlasmaProblem? = null) {
        change {
            copy(step = PlasmaStep.CONNECTED, revoked = false, problem = problem, choice = null, staleChoice = false,
                switchRejected = false, check = PlasmaCheck.None, busy = false, devicesProblem = null)
                .focused(PlasmaFocus.Primary)
        }
        // Its own job: a following action must not leave the list loading forever.
        deviceList?.cancel()
        deviceList = scope.launch { loadDevices() }
    }

    private suspend fun loadDevices() {
        try {
            val devices = actions.devices()
            change { copy(devices = devices, devicesProblem = null) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!actions.signedIn) return revoked()
            change { copy(devices = emptyList(), devicesProblem = problem(e, signingIn = false)) }
        }
    }

    /** The server revoked this TV while its panel was open, at whatever step it is. */
    fun serverRevoked() {
        // Already known: «Выйти на этом ТВ» asked from the sign-in form must stay open.
        if (current.revoked) return
        when (current.step) {
            // `open` is still reading the settings and takes it from here.
            PlasmaStep.LOADING -> change { copy(revoked = true) }
            // Opened as signed out before the news arrived.
            PlasmaStep.SELECT -> {
                search?.cancel()
                open(reauth = true)
            }
            PlasmaStep.CHOICE, PlasmaStep.CONNECTED, PlasmaStep.SIGN_OUT -> {
                stopOperation()
                deviceList?.cancel()
                revoked()
            }
            // The sign-in form is where it would lead.
            PlasmaStep.LOGIN -> Unit
        }
    }

    private fun revoked() {
        fromList = false
        change {
            copy(step = PlasmaStep.LOGIN, revoked = true, choice = null, devices = null, password = Secret.NONE, passwordNote = PasswordNote.EMPTY,
                busy = false, check = PlasmaCheck.Failed(PlasmaProblem.REVOKED)).focused(PlasmaFocus.Password)
        }
    }

    fun syncNow() {
        actions.syncNow()
        close()
    }

    fun revoke(device: PlasmaSyncDevice) {
        if (device.current) return
        run({
            actions.revoke(device.id)
            val left = current.devices.orEmpty()
            val index = left.indexOfFirst { it.id == device.id }
            val remaining = left.filterNot { it.id == device.id }
            // The row is gone: the neighbour takes the focus, or the row after the list.
            val neighbour = remaining.drop(index.coerceAtLeast(0)).firstOrNull { !it.current }
                ?: remaining.lastOrNull { !it.current }
            change {
                copy(devices = remaining).focused(neighbour?.let { PlasmaFocus.Device(it.id) } ?: PlasmaFocus.Disconnect)
            }
        }) { problem, _ ->
            if (!actions.signedIn) revoked()
            else change { copy(problem = problem).focused(PlasmaFocus.Device(device.id)) }
        }
    }

    /** After «Отмена» or Back of a confirmation the focus returns to the row that asked. */
    fun returnTo(target: PlasmaFocus) = focus(target)

    fun pause() = run({ actions.pause(); close() }) { problem, _ ->
        change { copy(problem = problem).focused(PlasmaFocus.Disconnect) }
    }

    fun askSignOut() = change { copy(step = PlasmaStep.SIGN_OUT, problem = null) }

    fun signOut() = run({ actions.signOut(); close() }) { problem, _ -> change { copy(problem = problem) } }

    // Leaving

    /** Back: first stops a running operation, then goes one step back, then closes. */
    fun back() {
        val state = current
        when {
            state.step == PlasmaStep.LOGIN && state.check == PlasmaCheck.Connecting -> cancelSignIn()
            state.step == PlasmaStep.LOGIN && fromList -> {
                stopOperation()
                change { copy(password = Secret.NONE, passwordNote = PasswordNote.EMPTY, check = PlasmaCheck.None, busy = false) }
                if (state.servers == null) startSearch()
                else {
                    val row = origin.takeIf { from -> from is PlasmaFocus.Server && state.servers.any { it.url == from.url } }
                    change { copy(step = PlasmaStep.SELECT).focused(row ?: PlasmaFocus.Manual) }
                }
            }
            state.step == PlasmaStep.SIGN_OUT -> {
                stopOperation()
                val asked = if (state.revoked) PlasmaStep.LOGIN else PlasmaStep.CONNECTED
                change { copy(step = asked, busy = false).focused(PlasmaFocus.SignOut) }
            }
            else -> {
                dispose()
                close()
            }
        }
    }

    private fun cancelSignIn() {
        stopOperation()
        change { copy(check = PlasmaCheck.None).focused(PlasmaFocus.Connect) }
        // The server may already have accepted the password before the cancellation arrived.
        if (actions.signedIn) {
            change { copy(password = Secret.NONE) }
            showConnected()
        }
    }

    fun dispose() {
        stopOperation()
        opening?.cancel()
        deviceList?.cancel()
        search?.cancel()
        countdown?.cancel()
        change { copy(password = Secret.NONE) }
    }

    private fun stopOperation() {
        operation?.cancel()
        operation = null
    }

    private fun run(action: suspend () -> Unit, onError: (PlasmaProblem, Exception) -> Unit) {
        if (current.busy) return
        stopOperation()
        change { copy(busy = true, problem = null) }
        operation = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { onError(problem(e, signingIn = false), e) }
            finally { change { copy(busy = false) } }
        }
    }

    private fun problem(error: Exception, signingIn: Boolean): PlasmaProblem = when (error) {
        is PlasmaSyncRateLimitFailure -> PlasmaProblem.RATE_LIMIT
        is SyncFailure -> when (error.reason) {
            SyncError.AUTHORIZATION -> if (signingIn) PlasmaProblem.PASSWORD else PlasmaProblem.REVOKED
            SyncError.OFFLINE, SyncError.TIMEOUT -> PlasmaProblem.OFFLINE
            SyncError.HTTPS_REQUIRED -> PlasmaProblem.HTTPS_REQUIRED
            SyncError.UPDATE_REQUIRED -> PlasmaProblem.UPDATE_REQUIRED
            // REV-SYNC P1-5: the old server's 409 at the answer is an update problem, not a generic
            // error — onboarding has no root host to pick the new string, the panel says it here.
            SyncError.GENERATION_CONFLICT -> PlasmaProblem.UPDATE_REQUIRED
            SyncError.INVALID_DATA -> PlasmaProblem.NOT_PLASMA
            SyncError.QUOTA -> PlasmaProblem.SERVER_FULL
            else -> PlasmaProblem.OTHER
        }
        is java.io.IOException -> PlasmaProblem.OFFLINE
        else -> PlasmaProblem.OTHER
    }

    private companion object {
        const val DEFAULT_RETRY_SECONDS = 60L
        const val MAX_RETRY_SECONDS = 24 * 60 * 60L
    }
}

/**
 * Without a scheme, use HTTP for eligible IP literals and local hostnames. Default to HTTPS elsewhere.
 */
internal fun plasmaAddress(input: String): String? {
    val text = input.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() || it.isISOControl() } || '\\' in text) return null
    val full = if ("://" in text) text else {
        val url = "http://$text".toHttpUrlOrNull() ?: return null
        val host = url.host.removeSuffix(".")
        val literal = ':' in host || host.all { it.isDigit() || it == '.' }
        val defaultsToHttp = if (literal) runCatching { PlasmaSyncClient.httpConnectionUrl(url) }.isSuccess
        else '.' !in host || listOf(".local", ".lan", ".home.arpa").any(host::endsWith)
        (if (defaultsToHttp) "http://" else "https://") + text
    }
    return try { PlasmaSyncClient.cleanAddress(full).toString() } catch (_: SyncFailure) { null }
}

/** Server limit: not blank, at most 256 bytes. */
internal fun deviceName(input: String): String? {
    var name = input.filterNot(Char::isISOControl).trim()
    while (name.toByteArray().size > 256) name = name.dropLast(if (name.last().isLowSurrogate()) 2 else 1)
    return name.trim().takeIf(String::isNotEmpty)
}

/** «Name» rows and subtitles show the host without a scheme or a trailing slash. */
internal fun displayAddress(address: String): String =
    address.substringAfter("://").trimEnd('/')

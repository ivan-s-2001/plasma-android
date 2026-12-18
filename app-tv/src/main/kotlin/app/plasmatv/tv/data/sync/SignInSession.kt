package app.plasmatv.tv.data.sync

import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.ProviderAuthState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Controller-owned login. Cancelling a phone waiter never cancels the TV's login job. */
internal class SignInSession(
    private val scope: CoroutineScope,
    private val state: StateFlow<ProviderAuthState>,
    private val authorize: suspend (force: Boolean) -> Unit,
    private val connected: suspend () -> Unit,
) {
    private var login: Job? = null
    private var postLogin: Job? = null
    private var ready = CompletableDeferred<Unit>()
    private val terminal = setOf(ProviderAuthPhase.DENIED, ProviderAuthPhase.EXPIRED, ProviderAuthPhase.ERROR,
        ProviderAuthPhase.REAUTH_REQUIRED, ProviderAuthPhase.SIGNED_OUT)

    @Synchronized fun begin(force: Boolean = false) {
        if (!force && state.value.phase == ProviderAuthPhase.AUTHORIZED) { ready.complete(Unit); return }
        if (login?.isActive == true) return
        val response = CompletableDeferred<Unit>().also { ready = it }
        login = scope.launch(start = CoroutineStart.LAZY) {
            try {
                coroutineScope {
                    // Subscribe before authorize: the previous DENIED/EXPIRED/ERROR is skipped.
                    val observe = launch(start = CoroutineStart.UNDISPATCHED) {
                        state.drop(1).first { it.phase in setOf(ProviderAuthPhase.WAITING, ProviderAuthPhase.AUTHORIZED) }.also {
                            SyncLog.info("sign-in: ${if (it.phase == ProviderAuthPhase.AUTHORIZED) "token granted" else "code shown, waiting for the phone"}")
                            response.complete(Unit)
                        }
                    }
                    try { authorize(force) } finally { response.complete(Unit); observe.cancel() }
                    // The sheet that shows the code leaves composition the moment the login succeeds, and its
                    // disposal cancels this job. The post-login connect must survive that: the state the screens
                    // wait for (the silent link or the data question) is produced by the controller's own scope.
                    // Q-FLAKE 2026-12-10: the launch stays INSIDE this block, synchronously after the grant.
                    // From outside, a cancellation landing at the coroutineScope resumption (the login job is
                    // suspended there while the completion is dispatched) skipped the launch and lost the
                    // connect — the question sheet then waited for an error that never came. Only the challenge
                    // polling belongs to the cancellable login job.
                    if (state.value.phase == ProviderAuthPhase.AUTHORIZED) {
                        SyncLog.info("sign-in: authorized, running the post-login connect")
                        synchronized(this@SignInSession) {
                            postLogin?.cancel()
                            postLogin = scope.launch { connected() }
                        }
                    }
                }
            } finally { response.complete(Unit) }
        }.also { job -> job.invokeOnCompletion { response.complete(Unit) }; job.start() }
    }

    suspend fun request(): ProviderAuthState {
        while (true) {
            if (state.value.phase == ProviderAuthPhase.AUTHORIZED) return state.value
            val old = synchronized(this) { login?.takeIf { it.isActive && ready.isCompleted && state.value.phase in terminal } }
            if (old != null) { old.join(); continue }
            val response = synchronized(this) { begin(); ready }
            response.await()
            return state.value // Read current state, never a cached challenge/terminal result.
        }
    }

    @Synchronized fun cancel() {
        SyncLog.info("sign-in: cancelled (phase=${state.value.phase})")
        login?.cancel()
    }

    @Synchronized fun cancelConnected() {
        postLogin?.cancel()
        postLogin = null
    }
}

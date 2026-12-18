package app.plasmatv.tv.data.sync

import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInSessionTest {
    @Test fun `a leftover waiting challenge is not reused for a new attempt`() = runTest {
        val state = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-stale"))
        val proceed = CompletableDeferred<Unit>()
        val owner = SignInSession(backgroundScope, state, {
            state.value = ProviderAuthState(ProviderAuthPhase.REQUESTING_CODE)
            proceed.await()
            state.value = ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-fresh")
            awaitCancellation()
        }, {})
        val phone = async { owner.request() }
        runCurrent(); assertFalse(phone.isCompleted)
        proceed.complete(Unit); runCurrent()
        assertEquals("fictional-fresh", phone.await().userCode)
        owner.cancel()
    }

    @Test fun `retry skips old terminal state and reads a fresh challenge`() = runTest {
        for (old in listOf(ProviderAuthPhase.DENIED, ProviderAuthPhase.EXPIRED, ProviderAuthPhase.ERROR)) {
            val state = MutableStateFlow(ProviderAuthState(old))
            val proceed = CompletableDeferred<Unit>()
            val owner = SignInSession(backgroundScope, state, {
                state.value = ProviderAuthState(ProviderAuthPhase.REQUESTING_CODE)
                proceed.await()
                state.value = ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-new-code")
                awaitCancellation()
            }, {})
            val phone = async { owner.request() }
            runCurrent(); assertFalse(phone.isCompleted)
            proceed.complete(Unit); runCurrent()
            assertEquals("fictional-new-code", phone.await().userCode)
            state.value = ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-current-code")
            assertEquals("fictional-current-code", owner.request().userCode)
            owner.cancel()
        }
    }

    @Test fun `authorized state does not start another login`() = runTest {
        val state = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.AUTHORIZED))
        val owner = SignInSession(backgroundScope, state, { error("Must not restart login") }, {})
        assertEquals(ProviderAuthPhase.AUTHORIZED, owner.request().phase)
    }

    @Test fun `cancelling phone waiter cannot cancel the login owned by TV`() = runTest {
        val state = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.SIGNED_OUT))
        val ready = CompletableDeferred<Unit>()
        var cancelled = false
        val owner = SignInSession(backgroundScope, state, {
            try {
                state.value = ProviderAuthState(ProviderAuthPhase.REQUESTING_CODE)
                ready.await()
                state.value = ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-code")
                awaitCancellation()
            } finally { cancelled = true }
        }, {})
        owner.begin() // TV starts first; phone attaches while REQUESTING_CODE.
        val phone = async { owner.request() }
        runCurrent(); phone.cancelAndJoin()
        assertFalse(cancelled)
        ready.complete(Unit); runCurrent()
        assertEquals("fictional-code", owner.request().userCode)
        owner.cancel(); runCurrent(); assertTrue(cancelled)
    }

    @Test fun `phone login connects synchronization after success without a TV panel`() = runTest {
        val state = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.SIGNED_OUT))
        val authorized = CompletableDeferred<Unit>()
        var connected = 0
        val owner = SignInSession(backgroundScope, state, {
            state.value = ProviderAuthState(ProviderAuthPhase.REQUESTING_CODE)
            yield()
            state.value = ProviderAuthState(ProviderAuthPhase.WAITING, userCode = "fictional-code")
            authorized.await()
            state.value = ProviderAuthState(ProviderAuthPhase.AUTHORIZED)
        }, { connected++ })
        val phone = async { owner.request() }; runCurrent()
        assertEquals(ProviderAuthPhase.WAITING, phone.await().phase)
        authorized.complete(Unit); runCurrent()
        assertEquals(1, connected)
        assertEquals(ProviderAuthPhase.AUTHORIZED, owner.request().phase)
        assertEquals(1, connected)
    }

    @Test fun `cancelConnected aborts post-login connect while cancel keeps it alive`() = runTest {
        val state = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.SIGNED_OUT))
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val owner = SignInSession(backgroundScope, state, {
            state.value = ProviderAuthState(ProviderAuthPhase.AUTHORIZED)
        }, {
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        })
        owner.begin()
        runCurrent()
        assertTrue(started.isCompleted)
        // Panel disposal cancels the sign-in job, not the post-login connect.
        owner.cancel()
        runCurrent()
        assertFalse(cancelled)
        // Explicit user Cancel aborts the post-login connect.
        owner.cancelConnected()
        runCurrent()
        assertTrue(cancelled)
    }
}

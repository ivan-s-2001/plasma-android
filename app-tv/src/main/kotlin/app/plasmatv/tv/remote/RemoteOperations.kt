package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Bounded, client-owned asynchronous work. A socket disconnect does not own its lifetime. */
internal class RemoteOperations(private val scope: CoroutineScope, private val publish: (BackendEvent) -> Unit,
                                private val timeoutMs: Long = 120_000) {
    private class Slot(val owner: String, val state: MutableStateFlow<Operation>, var job: Job? = null)
    private val slots = LinkedHashMap<String, Slot>()
    @Synchronized fun get(id: String, owner: String): Operation? = slots[id]?.takeIf { it.owner == owner }?.state?.value
    @Synchronized fun getAny(id: String): Operation? = slots[id]?.state?.value
    @Synchronized fun start(command: Command, owner: String, block: suspend (String) -> CommandResult?): String {
        // Never evict a running operation. A hostile client cannot grow retained work without bound.
        if (slots.size >= 128) slots.entries.removeAll { it.value.state.value.state != OperationState.running }
        if (slots.size >= 128) fail(ErrorCode.RATE_LIMITED)
        val id = UUID.randomUUID().toString()
        val slot = Slot(owner, MutableStateFlow(Operation(id, OperationState.running)))
        slots[id] = slot
        slot.job = scope.launch {
            try {
                val result = withTimeout(timeoutMs) { block(id) }
                finish(slot, OperationState.succeeded, result?.let { OperationResult(command.type, it) })
            } catch (_: TimeoutCancellationException) {
                finish(slot, OperationState.failed, error = RemoteError(ErrorCode.TIMEOUT, "Operation timed out"))
            } catch (e: CancellationException) {
                finish(slot, OperationState.cancelled)
                throw e
            } catch (e: Exception) { finish(slot, OperationState.failed, error = remoteError(e)) }
        }
        slot.job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) finish(slot, OperationState.cancelled)
        }
        return id
    }
    @Synchronized fun progress(id: String, stage: String) {
        val slot = slots[id] ?: return
        if (slot.state.value.state != OperationState.running) return
        slot.state.value = slot.state.value.copy(progress = OperationProgress(stage))
        publish(BackendEvent("operation.progress", OperationProgressEvent(slot.state.value)))
    }
    @Synchronized fun cancel(id: String) { slots[id]?.job?.cancel() }
    suspend fun cancelAndJoin(id: String) {
        val job = synchronized(this) { slots[id]?.job }
        job?.cancelAndJoin()
    }
    @Synchronized private fun finish(slot: Slot, state: OperationState, result: OperationResult? = null, error: RemoteError? = null) {
        if (slot.state.value.state != OperationState.running) return
        slot.state.value = slot.state.value.copy(state = state, result = result, error = error)
        publish(BackendEvent("operation.done", OperationDoneEvent(slot.state.value)))
    }
}

package app.plasmatv.tv.remote

import app.plasmatv.tv.ui.navigation.Sources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One retained request: a backgrounded/destroyed shell cannot silently lose it. Latest wins. */
class RemoteNavigationRequests {
    data class Request(val route: Sources, val profileId: String)
    private val pending = MutableStateFlow<Request?>(null)
    val requests = pending.asStateFlow()
    fun submit(request: Request) { pending.value = request }
    fun handled(request: Request) { pending.compareAndSet(request, null) }
    fun cancel(operationId: String) {
        pending.value?.takeIf { it.route.remoteOperationId == operationId }?.let { pending.compareAndSet(it, null) }
    }
}

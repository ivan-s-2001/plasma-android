package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 8b (owner decision 2026-12-10): the app-side driver of the mandatory dataset-switch question.
 *
 * Watches the connected providers — cloud storage AND Plasma Sync (owner decision 2026-12-10: the
 * window covers ANY connected provider): when a provider waits (another TV chose a different set and
 * this provider moved to a NEW group while this TV holds user data — INITIAL_CHOICE_REQUIRED + PAUSED),
 * it first tries the silent acceptance (proven descendant, nothing unsent to this route — variant C)
 * and otherwise collects the question for the root modal: one answer per new group, different groups
 * in turn. The modal renders [DatasetSwitchPrompt]; this class only feeds it. The waiting state is
 * durable (the route stays paused), so a killed process asks again at the next launch.
 */
internal class SwitchWatcher(private val scope: CoroutineScope, private val clouds: List<Cloud>) {
    /** One connected provider: [key] identifies the route, [title] names it in the question. */
    class Cloud(val key: String, val title: String, val controller: DatasetSwitchController)

    private val mutableWaiting = MutableStateFlow<List<DatasetSwitchPrompt.Waiting>>(emptyList())
    val waiting = mutableWaiting.asStateFlow()
    private var job: Job? = null

    private enum class Wait { NONE, CHOICE, SIGN_IN, REFRESHING }

    fun start() {
        job = scope.launch(start = CoroutineStart.LAZY) { watch() }
        job?.start()
    }

    private suspend fun watch() = kotlinx.coroutines.coroutineScope {
        clouds.forEach { cloud ->
            launch {
                cloud.controller.error.combine(cloud.controller.status) { error, statuses ->
                    val status = statuses[cloud.controller.providerId]
                    when {
                        cloud.controller is CloudSyncController && error == SyncError.AUTHORIZATION -> Wait.SIGN_IN
                        needsDatasetChoice(error, status) -> Wait.CHOICE
                        cloud.controller is CloudSyncController && error == null && status?.phase == ProviderPhase.PAUSED &&
                            status.error == SyncError.AUTHORIZATION -> Wait.SIGN_IN
                        cloud.controller is CloudSyncController &&
                            cloud.controller.authState.value.phase == app.plasmatv.providers.sync.objectstore.ProviderAuthPhase.AUTHORIZED &&
                            mutableWaiting.value.any {
                                it.key == cloud.key && it.group == null && it.initialError == SyncError.AUTHORIZATION
                            } &&
                            (
                                (error == null && (status == null || status.phase == ProviderPhase.DISABLED || status.phase == ProviderPhase.RUNNING)) ||
                                    (error != null && !cloud.controller.enabled.value)
                                ) -> Wait.REFRESHING
                        else -> Wait.NONE
                    }
                }.distinctUntilChanged().collect { now ->
                    when (now) {
                        Wait.CHOICE -> episode(cloud)
                        Wait.SIGN_IN -> replace(cloud.key, signIn(cloud))
                        Wait.REFRESHING -> Unit // Hold the sign-in modal until post-login group discovery completes.
                        Wait.NONE -> drop(cloud.key)
                    }
                }
            }
        }
    }

    /** One waiting spell of a cloud: silent acceptance first, then the question (with the group its
      *  head moved to — clouds of one new group share one answer). */
    private suspend fun episode(cloud: Cloud) {
        val accepted = try { cloud.controller.acceptForeignGroupIfProven() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        if (accepted) {
            drop(cloud.key)
            return
        }
        val waiting = try {
            cloud.controller.waitingQuestion()?.let { waiting(cloud, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cloud.controller is CloudSyncController && (e as? SyncFailure)?.reason == SyncError.AUTHORIZATION)
                signIn(cloud)
            else return
        }
        if (waiting == null) drop(cloud.key) else replace(cloud.key, waiting)
    }

    private fun signIn(cloud: Cloud) =
        DatasetSwitchPrompt.Waiting(cloud.key, cloud.title, null, SyncError.AUTHORIZATION) {
            throw SyncFailure(SyncError.AUTHORIZATION)
        }

    private fun replace(key: String, waiting: DatasetSwitchPrompt.Waiting) {
        mutableWaiting.update { list ->
            if (list.any { it.key == key }) list.map { if (it.key == key) waiting else it }
            else list + waiting
        }
    }

    private fun waiting(cloud: Cloud, question: DatasetSwitchQuestion): DatasetSwitchPrompt.Waiting {
        lateinit var wait: DatasetSwitchPrompt.Waiting
        wait = DatasetSwitchPrompt.Waiting(cloud.key, cloud.title, question.group, null, question.localDateMs, question.cloudDateMs) { useCloud ->
            try {
                question.confirm(useCloud)
            } catch (e: SyncFailure) {
                if (e.reason == SyncError.STALE_CHOICE) {
                    val replacement = cloud.controller.waitingQuestion()?.let { waiting(cloud, it) }
                    mutableWaiting.update { list ->
                        list.flatMap { if (it === wait) listOfNotNull(replacement) else listOf(it) }
                    }
                }
                throw e
            }
        }
        return wait
    }

    private fun drop(key: String) {
        mutableWaiting.update { list -> list.filterNot { it.key == key } }
    }
}

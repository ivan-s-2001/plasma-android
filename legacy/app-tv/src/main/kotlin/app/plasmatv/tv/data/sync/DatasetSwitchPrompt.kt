package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The mandatory dataset-switch question (8b). The watcher owns the durable route waits. */
internal class DatasetSwitchPrompt {
    class Waiting(val key: String, val title: String, val group: String?,
                  val initialError: SyncError?, val localDateMs: Long? = null, val cloudDateMs: Long? = null,
                  val apply: suspend (useCloud: Boolean) -> Unit) {
        constructor(key: String, title: String, group: String?, apply: suspend (Boolean) -> Unit) :
            this(key, title, group, null, null, null, apply)
    }

    data class QuestionId(val group: String?, val route: String, val generation: Long)

    sealed interface Action {
        val question: QuestionId
        data class Choose(override val question: QuestionId, val useCloud: Boolean) : Action
        data class Retry(override val question: QuestionId) : Action
        data class ContinueOffline(override val question: QuestionId) : Action
    }

    enum class Phase { HIDDEN, ASKING, WORKING, FAILED }

    data class State(
        val phase: Phase = Phase.HIDDEN,
        val question: QuestionId? = null,
        val titles: List<String> = emptyList(),
        /** Route keys of [titles], same order: the window words the names from resources by route. */
        val routes: List<String> = emptyList(),
        val error: SyncError? = null,
        val offline: Boolean = false,
        val serverOld: Boolean = false,
        val localDateMs: Long? = null,
        val cloudDateMs: Long? = null,
        /** Last post-login recovery error for this route; survives Waiting replacement (e.g. TIMEOUT -> AUTHORIZATION). */
        val recoveryError: SyncError? = null,
    ) {
        val needsSignIn get() = error == SyncError.AUTHORIZATION &&
            question?.route in setOf("google", "onedrive", "yandex")
        val busy get() = phase == Phase.WORKING
        val group get() = question?.let { it.group ?: it.route }
    }

    private sealed interface Progress {
        data object Pending : Progress
        data object Applying : Progress
        data object Applied : Progress
        data class Failed(val attempt: Attempt, val error: SyncError) : Progress
    }

    private data class Attempt(val question: QuestionId, val useCloud: Boolean)

    private data class Group(val remote: String?, val ungroupedRoute: String?)

    private class Transition {
        val routes = mutableSetOf<String>()
        var answer: Boolean? = null
        var dismissed = false
    }

    private class Question(val id: QuestionId, val waiting: Waiting, val transition: Transition) {
        var progress: Progress = Progress.Pending
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val mutex = Mutex()
    private val transitions = mutableMapOf<Group, Transition>()
    private var questions = emptyList<Question>()
    private var generation = 0L
    private var suppressed = false
    private var online = true
    private var externalLoading: QuestionId? = null
    private val recoveryErrors = mutableMapOf<String, SyncError>()

    /** Long work owned by a screen outside the choice callback (for example cloud reauthorization). */
    suspend fun beginLoading(question: QuestionId) = mutex.withLock {
        if (mutableState.value.question == question) {
            recoveryErrors.remove(question.route)
            externalLoading = question
            publish()
        }
    }

    suspend fun endLoading(question: QuestionId, recoveryError: SyncError? = null) = mutex.withLock {
        val hasSignIn = questions.any { it.id.route == question.route && it.waiting.initialError == SyncError.AUTHORIZATION }
        if (recoveryError != null && hasSignIn) recoveryErrors[question.route] = recoveryError
        else if (externalLoading == question) recoveryErrors.remove(question.route)
        if (externalLoading == question || (recoveryError != null && hasSignIn)) {
            if (externalLoading == question) externalLoading = null
            publish()
        }
    }

    suspend fun update(clouds: List<Waiting>, suppressed: Boolean, networkAvailable: Boolean) = mutex.withLock {
        val previous = questions.associateBy { it.waiting }
        val stale = questions.filter {
            (it.progress as? Progress.Failed)?.error == SyncError.STALE_CHOICE && it.waiting !in clouds
        }.associateBy { groupOf(it.waiting) to it.waiting.key }
        val newcomers = clouds.filterNot { it in previous || (groupOf(it) to it.key) in stale }.groupBy(::groupOf)
        // A stale capture stays with its transition when the watcher refreshes it for the same
        // route and group. An independent second wait from that route starts another transition.
        // Keep answers after the last wait disappears for routes that report the same group later.
        for ((group, members) in newcomers) {
            val active = transitions[group]
            if (active == null || members.any { it.key in active.routes }) transitions[group] = Transition()
        }
        questions = clouds.map { cloud ->
            previous[cloud] ?: run {
                val group = groupOf(cloud)
                val transition = stale[group to cloud.key]?.transition ?: transitions.getValue(group)
                transition.routes += cloud.key
                Question(QuestionId(cloud.group, cloud.key, ++generation), cloud, transition)
            }
        }
        if (externalLoading != null && questions.none { it.id == externalLoading }) externalLoading = null
        val signInRoutes = questions.filter { it.waiting.initialError == SyncError.AUTHORIZATION }.map { it.id.route }.toSet()
        recoveryErrors.keys.retainAll(signInRoutes)
        this.suppressed = suppressed
        if (networkAvailable && !online) {
            transitions.values.forEach { it.dismissed = false }
            questions.forEach { it.transition.dismissed = false }
        }
        online = networkAvailable
        publish()
        if (!suppressed) {
            for (question in questions) {
                val transition = question.transition
                val answer = transition.answer ?: continue
                if (question.progress == Progress.Pending && !transition.dismissed &&
                    questions.none { it.transition === transition && it.progress is Progress.Failed }) {
                    apply(question, answer)
                }
            }
        }
    }

    /** Actions carry the ID captured by the rendered window, including while waiting for the mutex. */
    suspend fun dispatch(action: Action) = mutex.withLock {
        val shown = mutableState.value
        if (shown.question != action.question || shown.busy) return@withLock
        if (shown.needsSignIn && action !is Action.ContinueOffline) return@withLock
        val target = questions.first { it.id == action.question }
        when (action) {
            is Action.Choose -> answer(target, action.useCloud)
            is Action.Retry -> {
                val failure = target.progress as? Progress.Failed ?: return@withLock
                if (failure.attempt.question == action.question) answer(target, failure.attempt.useCloud)
            }
            is Action.ContinueOffline -> if (shown.offline || shown.needsSignIn) {
                target.transition.dismissed = true
                publish()
            }
        }
    }

    private suspend fun answer(target: Question, useCloud: Boolean) {
        val remaining = questions.filter {
            it !== target && it.transition === target.transition && it.progress != Progress.Applied
        }
        for (question in listOf(target) + remaining) {
            if (!apply(question, useCloud)) break
        }
    }

    private suspend fun apply(question: Question, useCloud: Boolean): Boolean {
        val before = question.progress
        val attempt = Attempt(question.id, useCloud)
        question.progress = Progress.Applying
        publish(working = question)
        try {
            question.waiting.apply(useCloud)
            question.progress = Progress.Applied
            question.transition.answer = useCloud
        } catch (e: CancellationException) {
            question.progress = before
            throw e
        } catch (e: Exception) {
            question.progress = Progress.Failed(attempt, syncErrorReason(e))
        } finally {
            publish()
        }
        return question.progress == Progress.Applied
    }

    private fun publish(working: Question? = null) {
        val pending = questions.filter { it.progress != Progress.Applied && !it.transition.dismissed }
        val external = externalLoading?.let { id -> questions.firstOrNull { it.id == id } }
        val shown = working ?: external ?: pending.firstOrNull { it.progress is Progress.Failed }
            ?: pending.firstOrNull { it.transition.answer == null }
        if (suppressed || shown == null) {
            mutableState.value = State()
            return
        }
        val failed = shown.progress as? Progress.Failed
        val error = failed?.error ?: shown.waiting.initialError
        mutableState.value = State(
            phase = when {
                shown === external -> Phase.WORKING
                shown.progress == Progress.Pending && error != null -> Phase.FAILED
                shown.progress == Progress.Pending -> Phase.ASKING
                shown.progress == Progress.Applying -> Phase.WORKING
                shown.progress is Progress.Failed -> Phase.FAILED
                shown.progress == Progress.Applied -> error("A resolved question cannot be displayed")
                else -> error("Unknown progress state")
            },
            question = shown.id,
            titles = pending.filter { it.transition === shown.transition }.map { it.waiting.title },
            routes = pending.filter { it.transition === shown.transition }.map { it.waiting.key },
            error = error,
            offline = !online || failed?.error in setOf(SyncError.OFFLINE, SyncError.TIMEOUT),
            serverOld = failed?.error == SyncError.GENERATION_CONFLICT && shown.id.route == "plasma-sync",
            localDateMs = shown.waiting.localDateMs,
            cloudDateMs = shown.waiting.cloudDateMs,
            recoveryError = recoveryErrors[shown.id.route].takeIf { shown.waiting.initialError == SyncError.AUTHORIZATION },
        )
    }

    private fun groupOf(waiting: Waiting) = Group(waiting.group, waiting.key.takeIf { waiting.group == null })
}

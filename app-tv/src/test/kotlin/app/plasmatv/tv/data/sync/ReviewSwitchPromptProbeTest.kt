package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * REV-SWITCH-PROMPT reviewer probes. A STALE_CHOICE answer makes [SwitchWatcher] re-capture the
 * same route's wait as a new [DatasetSwitchPrompt.Waiting] with the same key and group
 * (SwitchWatcher.kt `waiting`, STALE_CHOICE branch). The probes feed the prompt exactly that
 * sequence and record how many separate questions the user sees for ONE switch (one group).
 * Regression tests for REV-SWITCH-PROMPT P2-1.
 */
class ReviewSwitchPromptProbeTest {
    private val calls = mutableListOf<String>()

    private fun waiting(key: String, group: String, stale: Boolean = false) =
        DatasetSwitchPrompt.Waiting(key, key, group) { useCloud ->
            calls += "$key:$useCloud"
            if (stale) throw SyncFailure(SyncError.STALE_CHOICE)
        }

    private suspend fun DatasetSwitchPrompt.choose(useCloud: Boolean) =
        dispatch(DatasetSwitchPrompt.Action.Choose(requireNotNull(state.value.question), useCloud))

    /** A late participant of an ANSWERED switch whose auto-answer went stale is asked again. */
    @Test fun `probe a stale re-capture of a late participant asks the answered group again`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = waiting("google", "g")
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.choose(useCloud = true)
        // OneDrive reports the same new group later; the auto-answer meets a moved head version.
        val oneDrive = waiting("onedrive", "g", stale = true)
        prompt.update(listOf(google, oneDrive), suppressed = false, networkAvailable = true)
        // The watcher replaces the stale wait with a fresh capture of the same route and group.
        val recaptured = waiting("onedrive", "g")
        prompt.update(listOf(google, recaptured), suppressed = false, networkAvailable = true)
        val state = prompt.state.value
        println("PROBE late-stale phase=${state.phase} group=${state.group} titles=${state.titles} calls=$calls")
        assertEquals("the same switch must not be asked twice", DatasetSwitchPrompt.Phase.HIDDEN, state.phase)
        assertEquals(listOf("google:true", "onedrive:true", "onedrive:true"), calls)
    }

    /** A user answer for two clouds of one group whose first apply went stale splits the switch. */
    @Test fun `probe a stale first apply splits one group into two questions`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val oneDrive = waiting("onedrive", "g")
        prompt.update(listOf(waiting("google", "g", stale = true), oneDrive), suppressed = false, networkAvailable = true)
        prompt.choose(useCloud = true)
        prompt.update(listOf(waiting("google", "g"), oneDrive), suppressed = false, networkAvailable = true)
        var questions = 0
        val seen = mutableListOf<String>()
        while (prompt.state.value.phase == DatasetSwitchPrompt.Phase.ASKING && questions < 5) {
            questions++
            seen += "${prompt.state.value.group}${prompt.state.value.titles}"
            prompt.choose(useCloud = true)
        }
        println("PROBE split questions=$questions shown=$seen calls=$calls")
        assertEquals("one group, one question after the first stale attempt", 1, questions)
        assertEquals(listOf("g[google, onedrive]"), seen)
        assertEquals(listOf("google:true", "google:true", "onedrive:true"), calls)
    }
}

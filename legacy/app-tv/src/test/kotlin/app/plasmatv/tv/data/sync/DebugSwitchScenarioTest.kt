package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SYNC-EMU: debug-only scenarios that bring the 8b window into every state on the emulator without a
 * real cloud (launch extra `plasmatv.debug.switch_scenario`). The scenario feeds the real
 * [DatasetSwitchPrompt]; these tests pin what each scenario makes the window show.
 */
class DebugSwitchScenarioTest {
    private val titles = mapOf("gd" to "Google Диск", "od" to "OneDrive", "yd" to "Яндекс Диск", "plasma" to "Plasma Sync")

    private fun waitings(raw: String, applied: () -> Unit = {}) =
        DebugSwitchScenario.waitings(requireNotNull(DebugSwitchScenario.parse(raw)), titles, applied)

    @Test fun `parse reads routes and failure`() {
        assertEquals(DebugSwitchScenario.Spec(listOf("gd"), DebugSwitchScenario.Failure.NONE), DebugSwitchScenario.parse("gd"))
        assertEquals(DebugSwitchScenario.Spec(listOf("gd", "od", "yd", "plasma"), DebugSwitchScenario.Failure.OFFLINE),
            DebugSwitchScenario.parse("all/offline"))
        assertEquals(DebugSwitchScenario.Spec(listOf("plasma"), DebugSwitchScenario.Failure.SERVER_OLD),
            DebugSwitchScenario.parse("plasma/server-old"))
        assertEquals(DebugSwitchScenario.Spec(listOf("od", "yd"), DebugSwitchScenario.Failure.STORAGE),
            DebugSwitchScenario.parse("od+yd/storage"))
        assertEquals(DebugSwitchScenario.Spec(listOf("gd"), DebugSwitchScenario.Failure.LOADING),
            DebugSwitchScenario.parse("gd/loading"))
        assertEquals(DebugSwitchScenario.Spec(listOf("gd"), DebugSwitchScenario.Failure.AUTH_LOADING),
            DebugSwitchScenario.parse("gd/auth-loading"))
        assertEquals(DebugSwitchScenario.Spec(listOf("gd"), DebugSwitchScenario.Failure.AUTH_ERROR),
            DebugSwitchScenario.parse("gd/auth-error"))
    }

    @Test fun `parse refuses unknown input`() {
        assertNull(DebugSwitchScenario.parse(null))
        assertNull(DebugSwitchScenario.parse(""))
        assertNull(DebugSwitchScenario.parse("bogus"))
        assertNull(DebugSwitchScenario.parse("gd/bogus"))
        assertNull(DebugSwitchScenario.parse("off"))
    }

    @Test fun `the question names every cloud of the scenario in one group`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(waitings("all"), suppressed = false, networkAvailable = true)
        assertEquals(DatasetSwitchPrompt.Phase.ASKING, prompt.state.value.phase)
        assertEquals(listOf("Google Диск", "OneDrive", "Яндекс Диск", "Plasma Sync"), prompt.state.value.titles)
    }

    @Test fun `storage failure keeps the window open with retry and no offline exit`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(waitings("gd/storage"), suppressed = false, networkAvailable = true)
        prompt.dispatch(DatasetSwitchPrompt.Action.Choose(prompt.state.value.question!!, useCloud = true))
        val state = prompt.state.value
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, state.phase)
        assertEquals(SyncError.STORAGE, state.error)
        assertFalse(state.offline)
    }

    @Test fun `offline failure offers the exit without sync`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(waitings("gd/offline"), suppressed = false, networkAvailable = true)
        prompt.dispatch(DatasetSwitchPrompt.Action.Choose(prompt.state.value.question!!, useCloud = true))
        val state = prompt.state.value
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, state.phase)
        assertTrue(state.offline)
    }

    @Test fun `the old Plasma Sync server is named in the error`() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(waitings("plasma/server-old"), suppressed = false, networkAvailable = true)
        prompt.dispatch(DatasetSwitchPrompt.Action.Choose(prompt.state.value.question!!, useCloud = false))
        val state = prompt.state.value
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, state.phase)
        assertTrue(state.serverOld)
    }

    @Test fun `a successful answer reports back so the debug state can be cleared`() = runBlocking {
        var applied = 0
        val prompt = DatasetSwitchPrompt()
        prompt.update(waitings("gd") { applied++ }, suppressed = false, networkAvailable = true)
        prompt.dispatch(DatasetSwitchPrompt.Action.Choose(prompt.state.value.question!!, useCloud = true))
        assertEquals(1, applied)
        assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
    }

    /** The same scenario launched again after it was answered must ask again: a StateFlow drops an
     *  equal value, so every launch is a new injection with its own identity. */
    @Test fun `every launch of a scenario is a new injection`() {
        val spec = requireNotNull(DebugSwitchScenario.parse("gd"))
        val flow = kotlinx.coroutines.flow.MutableStateFlow<DebugSwitchScenario.Injection?>(null)
        flow.value = DebugSwitchScenario.Injection(spec)
        val first = flow.value
        flow.value = DebugSwitchScenario.Injection(spec)
        assertTrue("a second injection of the same scenario is a different value", first !== flow.value && first != flow.value)
    }
}

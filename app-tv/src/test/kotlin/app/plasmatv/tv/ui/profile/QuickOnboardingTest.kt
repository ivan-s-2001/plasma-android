package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.tv.data.profile.ProfileStartup
import org.junit.Assert.*
import org.junit.Test

class QuickOnboardingTest {
    private val first = Profile(ProfileId.new(), "Viewer", ProfileColor.mint, false, 0)
    private val second = Profile(ProfileId.new(), "Second", ProfileColor.sky, false, 0)
    private val startup = ProfileStartup(null)

    @Test fun freshSetupOnlyHasLanguageAndProfile() {
        assertFalse(quickOnboardingPath(emptyList(), startup).restore)
        assertEquals(1 to 2, quickOnboardingProgress(1, false))
        assertEquals(2 to 2, quickOnboardingProgress(3, false))
    }

    @Test fun explicitCloudRestoreDoesNotTurnTheEngineIntoAMandatoryStep() {
        assertEquals(2 to 3, quickOnboardingProgress(2, true))
        assertEquals(3 to 3, quickOnboardingProgress(4, true))
        assertEquals(3 to 3, quickOnboardingProgress(3, true))
        assertEquals(3 to 4, quickOnboardingProgress(3, true, existingPicker = true))
        assertEquals(4 to 4, quickOnboardingProgress(4, true, existingPicker = true))
        assertEquals(2 to 3, quickOnboardingProgress(3, false, existingPicker = true))
        assertEquals(3 to 3, quickOnboardingProgress(4, false, existingPicker = true))
    }

    @Test fun alreadyStoredProfileIsReusedEvenWithoutCloudSync() {
        val path = quickOnboardingPath(listOf(first), startup)
        assertTrue(path.restore)
        assertEquals(first.id, path.autoSelect)
    }

    @Test fun existingMultipleProfilesProtectedProfilesAndOptOutRequirePicker() {
        for ((profiles, options) in listOf(
            listOf(first, second) to startup,
            listOf(first.copy(hasPin = true)) to startup,
            listOf(first) to startup.copy(openSingle = false),
        )) {
            val path = quickOnboardingPath(profiles, options)
            assertTrue(path.restore)
            assertNull(path.autoSelect)
        }
    }
}

package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSettingsModelTest {
    private val roman = Profile(ProfileId.new(), "Профиль 1", ProfileColor.lavender, false, 0)
    private val anna = Profile(ProfileId.new(), "Аня", ProfileColor.mint, true, 0)

    @Test fun `a tile says current before pin before edit`() {
        assertEquals(ProfileTileCaption.Current, profileTileCaption(isCurrent = true, hasPin = true))
        assertEquals(ProfileTileCaption.Current, profileTileCaption(isCurrent = true, hasPin = false))
        assertEquals(ProfileTileCaption.Pin, profileTileCaption(isCurrent = false, hasPin = true))
        assertEquals(ProfileTileCaption.Edit, profileTileCaption(isCurrent = false, hasPin = false))
    }

    @Test fun `the open-last hint names the last opened profile, else the current one`() {
        assertEquals("Аня", lastProfileName(listOf(roman, anna), last = anna.id, current = roman.id))
        assertEquals("Профиль 1", lastProfileName(listOf(roman, anna), last = null, current = roman.id))
        // A deleted last profile is not named.
        assertEquals("Профиль 1", lastProfileName(listOf(roman), last = anna.id, current = roman.id))
        assertNull(lastProfileName(emptyList(), last = null, current = null))
    }

    @Test fun `adding stops at the profile limit`() {
        assertTrue(canAddProfile(7))
        assertFalse(canAddProfile(8))
        assertFalse(canAddProfile(9))
    }
}

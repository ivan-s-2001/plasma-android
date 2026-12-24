package app.plasmatv.tv.data.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfilesTest {
    private val a = Profile(ProfileId.new(), "Анна", ProfileColor.mint, false, 0)
    private val b = Profile(ProfileId.new(), "Борис", ProfileColor.sky, false, 0)

    @Test fun startupChecksBothDeviceSwitchesAndRequiresPin() {
        assertEquals(a.id, ProfileStartup(a.id).automatic(listOf(a, b)))
        assertEquals(b.id, ProfileStartup(a.id, openLast = false).automatic(listOf(b)))
        assertNull(ProfileStartup(a.id, openSingle = false).automatic(listOf(a)))
        assertNull(ProfileStartup(a.id, openLast = false, openSingle = false).automatic(listOf(a, b)))
        assertNull(ProfileStartup(a.id).automatic(listOf(a.copy(hasPin = true), b)))
        assertNull(ProfileStartup(a.id).automatic(listOf(a.copy(hasPin = true))))
    }

    @Test fun onboardingChoosesFreshSetupOrRestoresProfilesAfterSync() {
        val startup = ProfileStartup(null)
        assertEquals(ProfileOnboardingPath(false, null), onboardingPath(false, false, emptyList(), startup))
        assertEquals(ProfileOnboardingPath(false, null), onboardingPath(true, false, emptyList(), startup))
        assertEquals(ProfileOnboardingPath(true, null), onboardingPath(true, false, listOf(a, b), startup))
        assertEquals(ProfileOnboardingPath(true, a.id), onboardingPath(true, false, listOf(a), startup))
        assertEquals(ProfileOnboardingPath(true, null), onboardingPath(true, false, listOf(a), startup.copy(openSingle = false)))
        assertEquals(ProfileOnboardingPath(true, null), onboardingPath(true, false, listOf(a.copy(hasPin = true)), startup))
    }

    @Test fun pinVerificationRateLimitAndRemoval() = runBlocking {
        var now = 0L
        val pins = ProfilePins { now }
        val saved = pins.encode("1234")
        assertEquals(PinResult.Accepted, pins.check(a.id, saved, "1234"))
        repeat(4) { assertEquals(PinResult.Incorrect, pins.check(a.id, saved, "0000")) }
        assertEquals(PinResult.Locked, pins.check(a.id, saved, "0000"))
        assertEquals(PinResult.Accepted, pins.check(b.id, saved, "1234"))
        now += 29_999
        assertEquals(PinResult.Locked, pins.check(a.id, saved, "1234"))
        now++
        assertEquals(PinResult.Accepted, pins.check(a.id, saved, "1234"))
        assertEquals(PinResult.Accepted, pins.check(a.id, null, ""))
    }

    @Test fun switchingRunsCleanupBeforePublishingIdentity() {
        val observed = mutableListOf<ProfileId?>()
        lateinit var current: CurrentProfile
        current = CurrentProfile(a.id) { observed += current.id.value }
        current.select(b.id)
        current.select(b.id)
        assertEquals(listOf(a.id), observed)
        assertEquals(b.id, current.id.value)
    }
}

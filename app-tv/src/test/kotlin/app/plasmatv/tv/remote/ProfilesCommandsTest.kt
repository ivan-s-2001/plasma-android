package app.plasmatv.tv.remote

import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.tv.data.profile.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProfilesCommandsTest {
    @Test fun q5DefaultsOnAndPinLimiterIsSharedWithTv() = runTest {
        assertTrue(RemoteFeatures().profileSwitching)
        var elapsed = 0L
        val pins = ProfilePins { elapsed }
        val id = ProfileId.new()
        val code = (1000..9999).random().toString()
        val verifier = pins.encode(code)
        repeat(4) { assertEquals(PinResult.Incorrect, pins.check(id, verifier, "")) }
        assertEquals(PinResult.Locked, pins.check(id, verifier, ""))
        assertEquals(PinResult.Locked, pins.check(id, verifier, code))
        elapsed = 12_000
        assertEquals(18_000L, pins.lockedForMs(id))
        elapsed = 30_001
        assertEquals(0L, pins.lockedForMs(id))
        assertEquals(PinResult.Accepted, pins.check(id, verifier, code))
    }
}

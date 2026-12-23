package app.plasmatv.tv.settings

import androidx.datastore.preferences.core.emptyPreferences
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.Stamp
import app.plasmatv.core.sync.profileSection
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.readProfileSettings
import app.plasmatv.tv.data.sharedValue
import app.plasmatv.tv.playback.shouldCountNextEpisode
import app.plasmatv.tv.ui.components.posterWatchState
import org.junit.Assert.*
import org.junit.Test

class SettingsRowsTest {
    @Test fun defaultsAndProfileSync() {
        assertTrue(AppSettings("", "", emptyMap(), "", "", "", "").nextEpisodeAutoPlay)
        assertTrue(AppSettings("", "", emptyMap(), "", "", "", "").posterWatchStatus)
        assertTrue(SettingKeys.NEXT_EPISODE_AUTO_PLAY.name in SharedSchema.profileSettings)
        assertTrue(SettingKeys.POSTER_WATCH_STATUS.name in SharedSchema.profileSettings)
    }
    @Test fun disabledAutoPlayNeverCounts() {
        assertFalse(shouldCountNextEpisode(false, reliable = true, stopped = false))
        assertTrue(shouldCountNextEpisode(true, reliable = true, stopped = false))
        assertFalse(shouldCountNextEpisode(true, reliable = false, stopped = false))
    }
    @Test fun disabledPosterStatusHidesWatchedAndProgress() {
        assertEquals(WatchState.None, posterWatchState(false, WatchState.Watched(1)))
        assertEquals(WatchState.None, posterWatchState(false, WatchState.InProgress(50, 100)))
        assertEquals(WatchState.Watched(1), posterWatchState(true, WatchState.Watched(1)))
    }
    @Test fun readsProfileAutoPlayAndPosterStatusFromSharedRecords() {
        val profile = ProfileId.new()
        val other = ProfileId.new()
        val section = profileSection(profile.value, "settings")
        val otherSection = profileSection(other.value, "settings")
        val stamp = Stamp(1L, "tv1")
        val records = listOf(
            Event("e1", "g1", Address(section, SettingKeys.NEXT_EPISODE_AUTO_PLAY.name), stamp, stamp,
                value = sharedValue(SettingKeys.NEXT_EPISODE_AUTO_PLAY, "false")),
            Event("e2", "g1", Address(section, SettingKeys.POSTER_WATCH_STATUS.name), stamp, stamp,
                value = sharedValue(SettingKeys.POSTER_WATCH_STATUS, "false")),
            Event("e3", "g1", Address(otherSection, SettingKeys.NEXT_EPISODE_AUTO_PLAY.name), stamp, stamp,
                value = sharedValue(SettingKeys.NEXT_EPISODE_AUTO_PLAY, "true")),
        )
        val p1Settings = readProfileSettings(emptyPreferences(), records, profile)
        assertFalse(p1Settings.nextEpisodeAutoPlay)
        assertFalse(p1Settings.posterWatchStatus)

        val p2Settings = readProfileSettings(emptyPreferences(), records, other)
        assertTrue(p2Settings.nextEpisodeAutoPlay)
        assertTrue(p2Settings.posterWatchStatus)
    }
}

package app.plasmatv.tv.data

import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.profileSection
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.Stamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedAddressTest {
    @Test
    fun `shared server address carries no user info or query`() {
        assertEquals("http://192.0.2.10:8090/", sharedAddress(" http://user:fixture@192.0.2.10:8090/ "))
        assertEquals("https://jac-red.example/api", sharedAddress("https://jac-red.example/api?apikey=fixture#x"))
        assertEquals("not a url", sharedAddress("not a url"))
    }

    @Test
    fun `search list and legacy addresses are shared without keys or device state`() {
        val shared = SettingKeys.ALL.filter { it.scope == SettingScope.SHARED }.map { it.name }.toSet()
        assertEquals(setOf("ui.reducedMotion", "search.servers", "search.jacred.url", "search.jackett.url", "torrserver.url", "tmdb.proxyUrl",
            "tmdb.sources", "tmdb.imageUrl", "sync.plasma.url", "sync.plasma.name") +
            SettingKeys.AUTOPICK.map { it.name } + SettingKeys.RECO.map { it.name } + setOf(SettingKeys.LANGUAGE.name, SettingKeys.NEXT_EPISODE_AUTO_PLAY.name, SettingKeys.POSTER_WATCH_STATUS.name), shared)
        assertTrue(SettingKeys.ALL.filter { it.secret }.none { it.scope == SettingScope.SHARED })
        assertEquals(SharedSchema.settings + setOf("ui.language", "autopick.subtitles", "playback.nextEpisodeAutoPlay", "ui.posterWatchStatus"), shared)
        fun event(entity: String) = Event("id", "g", Address("settings", entity), Stamp(1, "d"), Stamp(1, "d"))
        assertTrue(SharedSchema.supports(event("search.servers")))
        assertTrue(SharedSchema.supports(event("tmdb.sources")))
        assertFalse(SharedSchema.supports(event("tmdb.sources").copy(address = Address("settings", "tmdb.sources", "mode"))))
        assertFalse(SharedSchema.supports(event("tmdb.credential")))
        assertFalse(SharedSchema.supports(event("search.jacred.apiKey")))
        assertFalse(SharedSchema.supports(event("search.jackett.apiKey")))
        assertFalse(SharedSchema.supports(event("search.server.00000000-0000-4000-8000-000000000001.apiKey")))
        assertFalse(SharedSchema.supports(event("search.draft.JACKETT.apiKey")))
        assertFalse(SharedSchema.supports(event("search.deviceState")))
        assertFalse(SharedSchema.supports(event("search.servers").copy(address = Address("settings", "search.servers", "apiKey"))))
        assertFalse(SharedSchema.supports(event("torrserver.password")))
        fun scoped(entity: String) = event(entity).copy(address = Address(profileSection(LEGACY_PROFILE_ID, "settings"), entity))
        assertTrue(SharedSchema.supports(scoped("ui.language")))
        assertTrue(SharedSchema.supports(scoped("playback.nextEpisodeAutoPlay")))
        assertTrue(SharedSchema.supports(scoped("ui.posterWatchStatus")))
        assertFalse(SharedSchema.supports(event("playback.nextEpisodeAutoPlay")))
        assertFalse(SharedSchema.supports(event("ui.posterWatchStatus")))
        assertFalse(SharedSchema.supports(scoped("search.servers")))
        assertFalse(SharedSchema.supports(scoped("torrserver.url")))
        assertFalse(SharedSchema.supports(scoped("torrserver.password")))
    }
}

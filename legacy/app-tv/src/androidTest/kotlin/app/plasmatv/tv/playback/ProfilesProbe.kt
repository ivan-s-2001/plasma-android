package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.tv.data.FavoritesRepository
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SettingsRepository
import app.plasmatv.tv.data.SecretStore
import kotlinx.coroutines.withTimeout
import java.io.File
import android.os.Bundle
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.history.*
import androidx.room.RoomDatabase
import app.plasmatv.tv.data.profile.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class ProfilesProbe : Instrumentation() {
    private var fixture: String? = null
    private var watchNext = false
    private var checkLoading = false
    private var seedRestore = false
    override fun onCreate(arguments: Bundle?) {
        fixture = arguments?.getString("fixture")
        watchNext = arguments?.getString("watchNext") == "1"
        checkLoading = arguments?.getString("loading") == "1"
        seedRestore = arguments?.getString("seedRestore") == "1"
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val data = Bundle()
        try {
            runBlocking {
                withTimeout(50_000) {
                    if (seedRestore) seedRestoration()
                    else {
                        isolationAndSync()
                        fixture?.let { playback(it) }
                        if (checkLoading) loading()
                    }
                }
            }
            data.putString("stream", if (seedRestore) "ProfilesProbe OK: restoration snapshot installed\n" else "ProfilesProbe OK: isolated history/continue/watched/tracks/cache, pinned playback writer, favorites/settings/search, second database sync and tombstones; playback fixture=${fixture != null}; Watch Next=$watchNext; loading=$checkLoading\n")
            finish(Activity.RESULT_OK, data)
        } catch (e: Throwable) {
            data.putString("stream", "ProfilesProbe failed: ${e.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED, data)
        }
    }

    private suspend inline fun <D : RoomDatabase> D.withDatabase(block: (D) -> Unit) {
        try { block(this) } finally { close() }
    }

    private suspend fun isolationAndSync() {
        val left = "profile-probe-a.db"
        val right = "profile-probe-b.db"
        targetContext.deleteDatabase(left)
        targetContext.deleteDatabase(right)
        HistoryDatabase.open(targetContext, left).withDatabase { a ->
            HistoryDatabase.open(targetContext, right).withDatabase { b ->
                val coreA = SyncCore(HistorySyncStore(a))
                val coreB = SyncCore(HistorySyncStore(b))
                val aId = ProfileId.new()
                val bId = ProfileId.new()
                val current = CurrentProfile(aId)
                val sandbox = File(targetContext.cacheDir, "profile-probe-${aId.value}").also { it.mkdirs() }
                val context = object : ContextWrapper(targetContext) {
                    override fun getApplicationContext(): Context = this
                    override fun getFilesDir(): File = sandbox
                }
                val settings = SettingsRepository(context, SecretStore(), Dispatchers.IO, current, a)
                val favorites = FavoritesRepository(context, current, a)
                val history = WatchHistory(a, Dispatchers.IO, current = current)
                val title = MediaId.tmdb(MediaType.MOVIE, 123)
                val source = SourceKey("btih:08ada5a7a6183aae1e09d831df6748d566095a10/1")
                val viewing = Viewing.Movie(title)
                fun payload(name: String) = ProfilePayload(name, ProfileColor.sky, null, 0).encode()
                val profileA = Address("profiles", aId.value)
                val profileB = Address("profiles", bId.value)
                coreA.changeAll(mapOf(profileA to payload("Анна"), profileB to payload("Борис")))
                val playback = history.forPlayback()
                val summary = MediaSummary(title, "A", null, null, null, emptyList(), null, Artwork(null, null))
                favorites.toggle(summary)
                settings.updateRecentSearches { listOf("example A") }
                settings.setAll(mapOf(SettingKeys.AUTOPICK_MIN_SEEDERS to "77", SettingKeys.RECO_USE_HISTORY to "false",
                    SettingKeys.LANGUAGE to "en-US", SettingKeys.NEXT_EPISODE_AUTO_PLAY to "false",
                    SettingKeys.POSTER_WATCH_STATUS to "false", SettingKeys.TORRSERVER_URL to "http://192.0.2.1:8090/"))
                check(favorites.items.first().single().id == title)
                check(settings.current().let { it.recentSearches == listOf("example A") && it.autoPick.minSeeders == 77 &&
                    !it.recoUseHistory && !it.nextEpisodeAutoPlay && !it.posterWatchStatus && it.language == "en-US" })

                history.record(ProgressUpdate(viewing, source, "a.mkv", "A", 65_000, 180_000, false, 0, "session", 1))
                history.setWatched("tmdb:movie:2", true)
                history.saveTrackPreference(title, TrackPreference("ru", null, null, null, true))
                a.dao().putRecoCache(RecoCacheEntity("result", "{}", 10, aId.value))
                check(history.observeContinue().first().single().positionMs == 65_000L)
                check(history.observeHistory().first().isNotEmpty())
                check(history.trackPreference(title)?.audioLanguage == "ru")
                val publisher = WatchNextPublisher(targetContext)
                if (watchNext) {
                    publisher.clear()
                    publisher.publish(history.observeContinue().first())
                    check(title.key in watchNextItems()) { "Profile A was not published to Watch Next" }
                }
                current.select(bId)
                if (watchNext) {
                    publisher.publish(history.observeContinue().first())
                    check(title.key !in watchNextItems()) { "Profile A stayed in Watch Next after switching" }
                }
                check(history.observeAll().first() == (emptyList<ProgressEntity>() to emptyList<WatchedEntity>()))
                check(history.observeHistory().first().isEmpty() && history.observeContinue().first().isEmpty())
                check(history.observeWatchStates().first().isEmpty())
                check(history.trackPreference(title) == null && a.dao().recoCache("result", bId.value) == null)
                check(favorites.items.first().isEmpty())
                check(settings.current().let { it.recentSearches.isEmpty() && it.autoPick.minSeeders == 5 &&
                    it.recoUseHistory && it.nextEpisodeAutoPlay && it.posterWatchStatus && it.language == "ru-RU" && it.torrServerUrl == "http://192.0.2.1:8090/" })
                playback.record(ProgressUpdate(viewing, source, "a.mkv", "A", 91_000, 180_000, false, 0, "session", 2))
                check(history.latestFor(title) == null)
                current.select(aId)
                check(history.latestFor(title)?.positionMs == 91_000L)

                coreB.joinRemoteGroup(coreA.snapshot(), coreB.snapshot())
                check(b.dao().profile(aId.value)?.name == "Анна")
                val remoteCurrent = CurrentProfile(aId)
                val remoteProfiles = ProfileRepository(b, remoteCurrent)
                check(b.dao().progress(title.key, source.value, aId.value)?.positionMs == 91_000L)
                coreA.change(profileA, payload("Аня"))
                coreB.receive(coreA.packet("probe"))
                check(b.dao().profile(aId.value)?.name == "Аня")
                val addresses = coreA.snapshot().records.filter { it.profileSection()?.first == aId.value }.map { it.address }
                coreA.changeAll((addresses + profileA).associateWith { null }, delete = true)
                coreB.receive(coreA.packet("probe"))
                check(b.dao().profile(aId.value) == null && b.dao().profile(bId.value) != null)
                remoteProfiles.clearIfRemoved()
                check(remoteCurrent.id.value == null)
                check(b.dao().progress(title.key, source.value, aId.value) == null)
                check(a.dao().recoCache("result", aId.value) == null)
                check(coreB.snapshot().records.filter { it.address in addresses }.all { it.action == "delete" })
                sandbox.deleteRecursively()
            }
        }
        targetContext.deleteDatabase(left)
        targetContext.deleteDatabase(right)
    }
    /** Installs a remote snapshot only into an empty debug app on an isolated AVD. */
    private suspend fun seedRestoration() {
        val local = HistoryDatabase.open(targetContext)
        check(local.dao().meta(ONBOARDING_COMPLETE) != "1" && local.dao().profiles().isEmpty())
        val name = "profile-probe-restore.db"
        targetContext.deleteDatabase(name)
        HistoryDatabase.open(targetContext, name).withDatabase { db ->
            val remote = ProfileRepository(db, CurrentProfile(null))
            remote.create("Ирина", ProfileColor.lavender)
            remote.create("Дима", ProfileColor.aqua)
            val remoteCore = SyncCore(HistorySyncStore(db))
            val localCore = SyncCore(HistorySyncStore(local))
            localCore.joinRemoteGroup(remoteCore.snapshot(), localCore.snapshot())
            check(local.dao().meta(ONBOARDING_RESTORED) == "1")
        }
        targetContext.deleteDatabase(name)
    }

    /** Opt-in on an isolated AVD with the fixture profiles from the fresh installation. */
    private suspend fun loading() {
        val container = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container
        container.profileSetup.await()
        val original = container.profiles.profiles.first().first { !it.hasPin }.id
        val temporary = container.profiles.create("Load probe", ProfileColor.silver)
        try {
            check(container.activateProfile(original) == PinResult.Accepted)
            val foreground = kotlinx.coroutines.Job()
            container.cancelWithProfile(foreground)
            check(foreground.isActive)
            check(container.activateProfile(temporary) == PinResult.Accepted)
            check(foreground.isCancelled)
            check(container.recommendations.latest.value == null)
        } finally {
            container.activateProfile(original)
            container.profiles.delete(temporary)
        }
    }

    private fun watchNextItems(): Set<String> {
        val provider = android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI
        val projection = arrayOf(android.media.tv.TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
        return targetContext.contentResolver.query(provider, projection, null, null, null)?.use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        } ?: error("Watch Next provider not available")
    }

    private suspend fun playback(uri: String) {
        val name = "profile-probe-play.db"
        targetContext.deleteDatabase(name)
        HistoryDatabase.open(targetContext, name).withDatabase { db ->
            kotlinx.coroutines.coroutineScope {
                val current = CurrentProfile(null)
                val profiles = ProfileRepository(db, current)
                val first = profiles.create("First", ProfileColor.mint)
                val second = profiles.create("Second", ProfileColor.sky, "1234")
                check(profiles.activate(first) == PinResult.Accepted)
                val history = WatchHistory(db, Dispatchers.IO, current = current)
                val clip = MediaId.tmdb(MediaType.MOVIE, 321)
                val hash = app.plasmatv.core.model.source.InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
                val source = app.plasmatv.core.model.source.SourceCandidate(
                    app.plasmatv.core.model.source.ProviderId("profile-probe"), hash.hex, "Fixture", emptyList(),
                    app.plasmatv.core.model.source.TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
                    null, null, null, null, java.time.Instant.EPOCH, null, null, emptySet(), null, null,
                    emptyList(), emptyList(), emptySet(), emptySet(), null)
                val file = app.plasmatv.core.model.torrent.TorrentFile(app.plasmatv.core.model.torrent.TorrentFileId(1), "clip.mp4", 1)
                val key = SourceKey.torrent(hash, file.id)
                val torrent = app.plasmatv.tv.ui.files.TorrentSelectionState.Files(source,
                    app.plasmatv.core.model.torrent.TorrentMetadata(hash, "Fixture", listOf(file)))
                val ready = app.plasmatv.tv.ui.files.TorrentSelectionState.Ready(torrent, file,
                    app.plasmatv.core.model.torrent.StreamHandle(uri, 1, "video/mp4"))
                val player = kotlinx.coroutines.withContext(Dispatchers.Main) {
                    PlaybackController(targetContext, ready, PlaybackTarget(clip, "Fixture", key),
                        history.forPlayback(), SubtitleFetcher(okhttp3.OkHttpClient(), Dispatchers.IO,
                            targetContext.cacheDir.resolve("profile-probe-subtitles")), this@coroutineScope).also { it.start() }
                }
                try {
                    player.state.first { it.playing || it.error != null }.also { check(it.playing) { "Fixture did not play" } }
                    check(profiles.activate(second, "0000") == PinResult.Incorrect)
                    check(current.id.value == first && player.state.value.player != null)
                    kotlinx.coroutines.withContext(Dispatchers.Main) { player.seekTo(65_000) }
                    player.state.first { it.positionMs in 64_000..80_000 }
                    check(profiles.activate(second, "1234") {
                        kotlinx.coroutines.withContext(Dispatchers.Main) { player.close(); player.awaitPositionSave() }
                        check(current.id.value == first)
                    } == PinResult.Accepted)
                    check(player.state.value.player == null)
                    check(db.dao().progress(clip.key, key.value, first.value)?.positionMs?.let { it in 64_000L..80_000L } == true)
                    check(db.dao().progress(clip.key, key.value, second.value) == null)
                    check(history.observeContinue().first().isEmpty())
                    check(profiles.edit(second, "Second", ProfileColor.sky, "1234", keepPin = false) == PinResult.Accepted)
                    check(profiles.verify(second, "") == PinResult.Accepted)
                } finally {
                    kotlinx.coroutines.withContext(Dispatchers.Main) { player.close() }
                }
            }
        }
        targetContext.deleteDatabase(name)
    }

}

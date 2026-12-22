package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.content.Intent
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.PlasmaApp
import java.io.File
import java.time.LocalDate
import android.view.Surface
import androidx.room.Room
import app.plasmatv.core.sync.Receipt
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.syncJson
import app.plasmatv.tv.data.history.HistorySyncStore
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.ProgressPayload
import app.plasmatv.tv.data.history.ProgressUpdate
import app.plasmatv.tv.data.history.ResumeDecision
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.tv.ui.files.EpisodePlan
import app.plasmatv.tv.ui.files.ExternalSubtitle
import org.json.JSONObject
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import okhttp3.OkHttpClient
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * History on a real device database. Never touches the app's own history.db.
 * - `-e phase journal`: in-memory Room, journal/transaction/immutable events/watched rules.
 * - `-e phase play -e url <fixture>`: play through [PlaybackController], background/foreground,
 *   seek, close; progress lands in `history-probe.db`.
 * - `-e phase resume -e url <fixture>`: run as a NEW process after `play`; checks resume from disk,
 *   the other-source offer and «start over», then deletes the probe database.
 */
class HistoryProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val movie = MediaId.tmdb(MediaType.MOVIE, 999_999_001)
    private val series = MediaId.tmdb(MediaType.SERIES, 999_999_002)

    override fun onStart() {
        val result = Bundle()
        try {
            val report = when (args.getString("phase")) {
                "journal" -> journal()
                "identity" -> identity()
                "removal" -> removal()
                "series-reset" -> seriesReset()
                "continue-ui" -> continueUi()
                "play" -> play(requireNotNull(args.getString("url")))
                "resume" -> resume(requireNotNull(args.getString("url")))
                "tracks" -> tracks(requireNotNull(args.getString("url")), requireNotNull(args.getString("srt")))
                "migration" -> migration()
                "file-binding" -> fileBinding()
                "sync" -> sync()
                "robust" -> robust(requireNotNull(args.getString("base")))
                "cues" -> cues(requireNotNull(args.getString("url")), args.getString("plain") == "1")
                else -> error("phase")
            }
            result.putString("stream", report)
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "HistoryProbe failed: ${e.javaClass.simpleName}: ${e.message?.take(200)} @ ${e.stackTrace.firstOrNull { it.className.startsWith(javaClass.name) }}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun viewing(media: MediaId): Viewing = if (media.type == MediaType.MOVIE) Viewing.Movie(media) else Viewing.SeriesFile(media)

    private fun update(media: MediaId, file: Int, pos: Long, dur: Long, session: String, seq: Long, gen: Int = 0, ended: Boolean = false) =
        update(viewing(media), file, pos, dur, session, seq, gen, ended)

    private fun update(v: Viewing, file: Int, pos: Long, dur: Long, session: String, seq: Long, gen: Int = 0, ended: Boolean = false) =
        ProgressUpdate(v, SourceKey.torrent(hash, TorrentFileId(file)), "f$file.mkv", "Probe", pos, dur, ended, gen, session, seq)

    /** Real Room entry point: legacy raw keys survive, verified reads unify and ambiguity restores isolation. */
    private fun identity(): String = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build()
        try {
            var now = 100_000L
            val history = WatchHistory(db, Dispatchers.IO, clock = { now })
            val kp = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "999999005")
            val source = SourceKey.torrent(hash, TorrentFileId(1))
            val other = SourceKey.torrent(hash, TorrentFileId(2))
            history.record(update(kp, 1, 100_000, 300_000, "kp", 1))
            check(history.resume(Viewing.Movie(movie), source) == ResumeDecision.FromStart(0))
            val identity = app.plasmatv.tv.data.MediaIdentityRepository(db)
            val probeProfile = app.plasmatv.core.model.profile.ProfileId.new()
            val profile = app.plasmatv.tv.data.profile.CurrentProfile(probeProfile)
            val favorites = app.plasmatv.tv.data.FavoritesRepository(targetContext, profile, db, identity)
            fun card(id: MediaId) = MediaSummary(id, "Probe", null, 2024, null, emptyList(), null, Artwork(null, null))
            try {
                favorites.toggle(card(movie))
                favorites.toggle(card(kp))
                check(favorites.entries.first().size == 2)
                identity.recordVerifiedPair(movie, "tt1234567", kp, "tt1234567")
                check(favorites.entries.first().size == 1)
                check(favorites.memberKeys.first() == setOf(movie.key, kp.key))
                favorites.toggle(card(kp))
                check(favorites.entries.first().isEmpty())
                favorites.toggle(card(movie))
                check(favorites.find(kp)?.id == movie)
            } finally { favorites.removeLocalProfile(probeProfile) }
            // Re-create the repository/history as after opening the app again.
            val reopened = WatchHistory(db, Dispatchers.IO, clock = { now })
            check(reopened.resume(Viewing.Movie(movie), source) == ResumeDecision.Continue(95_000, 0))
            check(reopened.resume(Viewing.Movie(movie), other) == ResumeDecision.Offer(95_000, 300_000, 0))
            check(reopened.latestFor(movie)?.media == movie)
            check(reopened.latestFor(kp)?.media == kp)
            now += 1
            reopened.record(update(movie, 2, 120_000, 300_000, "tmdb", 1))
            check(reopened.observeHistory().first().size == 1)
            check(reopened.observeContinue().first().single().positionMs == 120_000L)
            check(db.dao().progressOf(movie.key).size == 1 && db.dao().progressOf(kp.key).size == 1)
            now += 1
            val mark = reopened.setWatched(kp.key, true)
            check(reopened.observeWatchStates().first()[movie.key] is app.plasmatv.design.WatchState.Watched)
            check(reopened.observeContinue().first().isEmpty())
            reopened.undoWatched(mark)
            check(reopened.observeContinue().first().size == 1)
            val kpOnly = WatchHistory(db, Dispatchers.IO, clock = { now }, configuredNamespaces = {
                kotlinx.coroutines.flow.flowOf(setOf(MediaId.KINOPOISK))
            })
            check(kpOnly.observeHistory().first().single().media == kp)

            // A second ID in one namespace makes this group ambiguous. No rows were removed.
            identity.recordVerified(kp.copy(value = "999999006"), "tt1234567")
            check(reopened.observeHistory().first().size == 2)
            check(reopened.resume(Viewing.Movie(movie), source) is ResumeDecision.Offer)
            val kpSeries = MediaId(MediaId.KINOPOISK, MediaType.SERIES, "999999007")
            identity.recordVerifiedPair(series, "tt7654321", kpSeries, "tt7654321")
            val kpEpisode = EpisodeRef(kpSeries, 1, 1)
            val tmdbEpisode = EpisodeRef(series, 1, 1)
            now += 1
            reopened.record(update(Viewing.Episode(kpEpisode), 1, 100_000, 300_000, "kp-series", 1))
            check(reopened.resume(Viewing.Episode(tmdbEpisode), source) == ResumeDecision.Continue(95_000, 0))
            check(reopened.resume(Viewing.Episode(tmdbEpisode), other) == ResumeDecision.FromStart(0))
            now += 1
            reopened.setWatched(episodeKey(kpEpisode), true)
            check(reopened.observeWatchedEpisodes(series).first().isEmpty())
            now += 1
            reopened.record(update(Viewing.Episode(tmdbEpisode), 2, 120_000, 300_000, "tmdb-series", 1))
            check(reopened.observeHistory().first().count { it.media.type == MediaType.SERIES } == 1)
            val fallback = kpOnly.observeHistory().first().single { it.media.type == MediaType.SERIES }
            check(fallback.media == kpSeries && fallback.episode == null)
            check(kpOnly.observeContinue().first().none { it.media.type == MediaType.SERIES })
            "identity ok"
        } finally { db.close() }
    }

    private fun removal(): String = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build()
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            history.record(update(movie, 1, 100_000, 300_000, "movie", 1))
            for (episode in 1..2) {
                history.record(update(Viewing.Episode(EpisodeRef(series, 1, episode)), episode,
                    100_000, 300_000, "episode$episode", 1))
            }
            val marked = episodeKey(EpisodeRef(series, 1, 2))
            history.setWatched(marked, true)
            history.removeFromHistory(series)
            check(history.observeHistory().first().map { it.media } == listOf(movie))
            check(db.dao().progressOf(series.key).isEmpty())
            check(history.observeUpNext().first().isEmpty())
            check(history.observeContinue().first().map { it.media } == listOf(movie))
            check(history.resume(Viewing.Episode(EpisodeRef(series, 1, 1)), SourceKey.torrent(hash, TorrentFileId(1))) ==
                ResumeDecision.FromStart(0))
            val movieSource = SourceKey.torrent(hash, TorrentFileId(1))
            history.setWatched(movie.key, true)
            history.removeFromHistory(movie)
            check(history.observeContinue().first().isEmpty())
            check(history.observeHistory().first().isEmpty())
            check(history.resume(Viewing.Movie(movie), movieSource) == ResumeDecision.FromStart(0))
            check(db.dao().watched(movie.key)?.watched == true)
            check(db.dao().watched(marked)?.watched == true)
            "removal ok"
        } finally { db.close() }
    }

    /** Run on an isolated, offline emulator. Seeds the real Home/History routes and drives D-pad. */
    private fun continueUi(): String {
        val language = args.getString("lang") ?: "ru-RU"
        val en = language == "en-US"
        fun launch() = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("plasmatv.debug.language", language))
        val bootstrap = launch()
        val container = (bootstrap.application as PlasmaApp).container
        runOnMainSync { bootstrap.finish() }
        val show = MediaId.tmdb(MediaType.SERIES, 998_001)
        val films = (1L..3L).map { MediaId.tmdb(MediaType.MOVIE, 998_010 + it) }
        val title = "Проверочный сериал с длинным русским названием для проверки диалога"
        fun filmName(media: MediaId) = "Fixture ${films.indexOf(media)}"
        val episode = EpisodeRef(show, 1, 3)
        val history = container.history
        runBlocking {
            container.profileSetup.await()
            if (container.currentProfile.id.value == null) {
                val profile = container.profiles.profiles.first().firstOrNull()?.id
                    ?: container.profiles.create("Continue probe", app.plasmatv.core.model.profile.ProfileColor.mint)
                container.activateProfile(profile)
            }
            container.finishOnboarding()
            history.clearHistory()
            history.resetSeriesViewing(show)
            for (media in films) {
                history.setWatched(media.key, false)
                history.record(update(media, 1, 110_000, 370_000, media.key, 1).copy(title = filmName(media)))
            }
            val details = MediaDetails(MediaSummary(show, title, null, null, null, emptyList(), null, Artwork(null, null)),
                null, null, null, null, emptyList(), listOf(SeasonSummary(1, "Season 1", 8, null, null)),
                lastAiredEpisode = EpisodeSummary(EpisodeRef(show, 1, 8), "Last aired", null, LocalDate.now().minusDays(40), null, null))
            container.recommendations.airing.get(show, allowStale = true, expectedLanguage = container.settings.current().language) { details }
            history.record(update(Viewing.Episode(episode), 1, 125_000, 370_000, "ui-episode", 1).copy(title = title))
        }
        val activity = launch()
        val center = KeyEvent.KEYCODE_DPAD_CENTER
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        val back = KeyEvent.KEYCODE_BACK
        val resetProgress = if (en) "Reset progress" else "Сбросить прогресс"
        val resetWatch = if (en) "Reset watch status" else "Сбросить просмотр"
        val mark = if (en) "Mark as watched" else "Отметить просмотренным"
        val unmark = if (en) "Unmark" else "Снять отметку"
        val next = if (en) "Next episode" else "Следующая серия"
        val cancel = if (en) "Cancel" else "Отмена"
        fun press(code: Int) { sendKeyDownUpSync(code); waitForIdleSync() }
        fun current() = probeNodes().firstOrNull { it.isFocused }?.let { probeLabel(it).trim() }.orEmpty()
        fun waitForFocus(label: String) = awaitProbe("focus on ${label.take(35)}") { current().contains(label.take(35)) }
        fun longOk() {
            val start = SystemClock.uptimeMillis()
            sendKeySync(KeyEvent(start, start, KeyEvent.ACTION_DOWN, center, 0))
            sendKeySync(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, center, 1))
            sendKeySync(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, center, 0))
        }
        fun choose(label: String) {
            awaitProbe("menu item $label") { probeNodes().any { probeLabel(it) == label } }
            repeat(12) {
                if (current() in setOf(label, "$label $label")) { press(center); return }
                press(down)
            }
            error("cannot reach $label, focus: ${current()}")
        }
        fun screenshot(name: String) {
            val image = checkNotNull(uiAutomation.takeScreenshot())
            File(targetContext.filesDir, "continue-$language-$name.png").outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            image.recycle()
        }
        try {
            waitForFocus(title)
            longOk()
            awaitProbe("series menu") { probeNodes().any { probeLabel(it) == resetWatch } }
            screenshot("menu")
            choose(mark)
            awaitProbe("next episode on focused series") { current().contains(next) && current().contains(title.take(35)) }
            longOk()
            choose(unmark)
            awaitProbe("previous position on focused series") { current().contains(title.take(35)) && !current().contains(next) }

            press(right)
            waitForFocus(filmName(films[2]))
            press(right)
            waitForFocus(filmName(films[1]))
            longOk()
            choose(resetProgress)
            waitForFocus(filmName(films[0]))
            awaitProbe("middle card removed") { probeNodes().none { probeLabel(it).startsWith(filmName(films[1])) } }
            longOk()
            choose(mark)
            waitForFocus(filmName(films[2]))
            longOk()
            choose(resetProgress)
            waitForFocus(title)

            longOk()
            choose(resetWatch)
            waitForFocus(cancel)
            screenshot("dialog")
            press(center)
            waitForFocus(title)
            longOk()
            choose(resetWatch)
            waitForFocus(cancel)
            press(back)
            waitForFocus(title)
            longOk()
            choose(resetWatch)
            waitForFocus(cancel)
            press(right)
            waitForFocus(resetWatch)
            press(center)
            awaitProbe("empty row and visible focus") { current().isNotBlank() && probeNodes().none { probeLabel(it).startsWith(title) } }
            screenshot("empty")
            check(runBlocking { history.observeHistory().first().map { it.media } } == listOf(films[0]))

            runBlocking {
                history.record(update(Viewing.Episode(episode), 1, 125_000, 370_000, "ui-history", 1).copy(title = title))
                history.setWatched(episodeKey(episode), true)
            }
            val historyLabel = if (en) "History" else "История"
            press(back)
            choose(historyLabel)
            waitForFocus(title)
            longOk()
            choose(resetWatch)
            waitForFocus(cancel)
            press(right)
            waitForFocus(resetWatch)
            press(center)
            runBlocking {
                kotlinx.coroutines.withTimeout(10_000) { history.observeWatchedEpisodes(show).first { it.isEmpty() } }
            }
            awaitProbe("removed from History with visible focus") {
                current().isNotBlank() && probeNodes().none { probeLabel(it).startsWith(title) }
            }
            return "continue-ui $language: mark/unmark, middle/end removals, confirm/cancel/Back and empty row, History reset"
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun probeLabel(node: AccessibilityNodeInfo): String =
        node.text?.toString() ?: node.contentDescription?.toString()
        ?: (0 until node.childCount).mapNotNull(node::getChild).joinToString(" ", transform = ::probeLabel)

    private fun probeNodes(): List<AccessibilityNodeInfo> {
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        fun flatten(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
            yield(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let { yieldAll(flatten(it)) }
        }
        return uiAutomation.rootInActiveWindow?.let { flatten(it).toList() }.orEmpty()
    }

    private fun awaitProbe(scenario: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        do {
            waitForIdleSync()
            if (condition()) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < end)
        error("$scenario: " + probeNodes().filter { it.isFocused }.joinToString(transform = ::probeLabel))
    }

    private fun seriesReset(): String = runBlocking {
        val dbs = List(2) { Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build() }
        try {
            val (db, replica) = dbs
            var now = 100L
            val a = WatchHistory(db, Dispatchers.IO, clock = { ++now })
            val b = WatchHistory(replica, Dispatchers.IO, clock = { ++now })
            val ca = SyncCore(HistorySyncStore(db))
            val cb = SyncCore(HistorySyncStore(replica))
            cb.joinRemoteGroup(ca.snapshot(), cb.snapshot())
            suspend fun exchange(from: SyncCore, to: SyncCore, route: String) {
                val packet = from.packet(route)
                from.acknowledge(route, packet.generation, to.receive(packet))
            }
            val show = MediaId.tmdb(MediaType.SERIES, 1)
            val neighbour = MediaId.tmdb(MediaType.SERIES, 12)
            val first = EpisodeRef(show, 1, 1)
            val second = EpisodeRef(show, 2, 3)
            val adjacent = EpisodeRef(neighbour, 1, 1)
            val source = SourceKey.torrent(hash, TorrentFileId(1))
            val otherProfile = app.plasmatv.tv.data.profile.ProfileRepository(db, app.plasmatv.tv.data.profile.CurrentProfile())
                .create("Secondary", app.plasmatv.core.model.profile.ProfileColor.mint)
            val other = a.forProfile(otherProfile)
            for (episode in listOf(first, second, adjacent)) {
                a.record(update(Viewing.Episode(episode), 1, 100_000, 300_000, "reset", 1), flush = true)
                a.setWatched(episodeKey(episode), true)
            }
            a.record(update(Viewing.FileOnly(show), 3, 100_000, 300_000, "file", 1), flush = true)
            other.record(update(Viewing.Episode(first), 1, 100_000, 300_000, "other", 1), flush = true)
            other.setWatched(episodeKey(first), true)
            val favorites = app.plasmatv.core.sync.profileSection(LEGACY_PROFILE_ID, "favorites")
            ca.change(app.plasmatv.core.sync.Address(favorites, show.key), kotlinx.serialization.json.JsonPrimitive(true))
            val tracks = TrackPreference("ru", null, null, null, false)
            a.saveTrackPreference(show, tracks)
            a.confirmEpisodeFiles(show, mapOf(source to first))
            check(a.observeUpNext().first().any { it.series == show && it.episode == second })
            exchange(ca, cb, "to-replica")
            b.setWatched(episodeKey(first), true)
            val stale = cb.packet("to-primary")

            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER fail_mark_reset BEFORE DELETE ON watched BEGIN SELECT RAISE(ABORT, 'reset probe'); END")
            try {
                try {
                    a.resetSeriesViewing(show)
                    error("Reset succeeded despite failing mark delete")
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                    check(db.dao().progressOf(show.key).size == 2)
                    check(db.dao().watched(episodeKey(first))?.watched == true)
                    check(ca.packet("to-replica").events.isEmpty())
                }
            } finally { sql.execSQL("DROP TRIGGER fail_mark_reset") }

            now += 1_000
            a.resetSeriesViewing(show)
            exchange(ca, cb, "to-replica")
            ca.receive(stale)
            for (history in listOf(a, b)) {
                check(history.observeWatchedEpisodes(show).first().isEmpty())
                check(history.observeContinue().first().none { it.media == show })
                check(history.observeUpNext().first().none { it.series == show })
                check(history.observeHistory().first().map { it.media } == listOf(neighbour))
                check(history.resume(Viewing.Episode(first), source) == ResumeDecision.FromStart(0))
                check(history.trackPreference(show) == tracks)
                check(history.observeEpisodeFiles(show).first()[source] == first)
            }
            check(db.dao().watched(episodeKey(adjacent))?.watched == true)
            check(db.dao().watched(episodeKey(first), otherProfile.value)?.watched == true)
            check(other.latestFor(show)?.episode == first)
            check(ca.nonProgressRecords().any { it.address.section == favorites && it.address.entity == show.key && it.action == "put" })
            b.setWatched(episodeKey(first), true)
            exchange(cb, ca, "to-primary")
            check(a.observeWatchedEpisodes(show).first()[first] == true)
            "series-reset ok: seasons, rollback, two replicas, stale and fresh marks, profile and other data"
        } finally { dbs.forEach { it.close() } }
    }

    private fun journal(): String = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build()
        try {
            var now = 100L
            val h = WatchHistory(db, Dispatchers.IO, clock = { ++now })
            val core = SyncCore(HistorySyncStore(db))
            val src = SourceKey.torrent(hash, TorrentFileId(1))
            check(h.resume(Viewing.Movie(movie), src) == ResumeDecision.FromStart(0))
            // Unpublished positions coalesce until sent, even across sessions.
            h.record(update(movie, 1, 100_000, 7_200_000, "s1", 1))
            h.record(update(movie, 1, 200_000, 7_200_000, "s1", 2))
            val first = core.packet("first").events.single()
            check(first.value.toString().contains("\"positionMs\":200000"))
            check(h.resume(Viewing.Movie(movie), src) == ResumeDecision.Continue(195_000, 0))
            h.record(update(movie, 1, 300_000, 7_200_000, "s2", 1))
            check(core.packet("second").events.let { it.size == 2 && it.first() == first })
            // Finishing a movie adds a watched op once; repeated end saves do not duplicate it.
            h.record(update(movie, 1, 7_200_000, 7_200_000, "s2", 2, ended = true))
            h.record(update(movie, 1, 7_200_000, 7_200_000, "s2", 3, ended = true))
            val ops = core.packet("second").events
            check(ops.count { it.address.section.endsWith("/watched") } == 1)
            check(ops.map { it.id }.toSet().size == ops.size && ops.map { it.changed.device }.toSet().size == 1)
            check(db.dao().watched(movie.key)?.watched == true)
            check(h.resume(Viewing.Movie(movie), src) == ResumeDecision.FromStart(1)) { "after finish" }
            // Another source of the same movie: offer. Series: other files are other episodes, no offer.
            h.record(update(movie, 1, 900_000, 7_200_000, "s3", 1, gen = 1))
            check(h.resume(Viewing.Movie(movie), SourceKey.torrent(hash, TorrentFileId(2))) is ResumeDecision.Offer)
            h.record(update(series, 5, 900_000, 2_400_000, "s4", 1))
            check(h.resume(Viewing.SeriesFile(series), SourceKey.torrent(hash, TorrentFileId(6))) == ResumeDecision.FromStart(0))
            check(db.dao().watched(series.key) == null)
            // File list badges: latest per file of this torrent.
            val badges = h.observeTorrent(hash.hex).first()
            check(badges[src]?.positionMs == 900_000L && badges[SourceKey.torrent(hash, TorrentFileId(5))] != null) { "badges: $badges" }
            // Episode mapping: confirmed in one transaction; old file progress resumes the episode;
            // finishing it marks the episode watched; removing a mapping is journaled too.
            val e5 = EpisodeRef(series, 1, 5)
            h.confirmEpisodeFiles(series, mapOf(SourceKey.torrent(hash, TorrentFileId(5)) to e5, SourceKey.torrent(hash, TorrentFileId(6)) to EpisodeRef(series, 1, 6)))
            check(h.episodeFor(series, SourceKey.torrent(hash, TorrentFileId(5))) == e5)
            check(h.resume(Viewing.Episode(e5), SourceKey.torrent(hash, TorrentFileId(5))) == ResumeDecision.Continue(895_000, 0)) { "series progress → episode" }
            h.record(update(Viewing.Episode(e5), 5, 2_400_000, 2_400_000, "s5", 1, ended = true))
            check(h.observeWatchedEpisodes(series).first() == mapOf(e5 to true))
            h.setWatched(episodeKey(e5), false)
            check(h.observeWatchedEpisodes(series).first() == mapOf(e5 to false))
            h.confirmEpisodeFiles(series, mapOf(SourceKey.torrent(hash, TorrentFileId(6)) to null))
            check(h.observeEpisodeFiles(series).first().keys == setOf(SourceKey.torrent(hash, TorrentFileId(5))))
            // The latest track preference is visible locally.
            h.saveTrackPreference(movie, TrackPreference("ru", "LostFilm", null, null, true))
            h.saveTrackPreference(movie, TrackPreference("en", null, "ru", null, false))
            check(h.trackPreference(movie) == TrackPreference("en", null, "ru", null, false))
            // «Продолжить просмотр»: latest per title, finished titles hidden, magnet kept only if public.
            h.record(update(movie, 1, 1_000_000, 7_200_000, "s9", 1).copy(magnet = "magnet:?xt=urn:btih:${hash.hex}&tr=http%3A%2F%2Ft"))
            h.record(update(Viewing.Episode(EpisodeRef(series, 1, 6)), 6, 500_000, 2_400_000, "s10", 1).copy(magnet = "https://secret.invalid/dl?apikey=X"))
            val cont = h.observeContinue().first()
            check(cont.map { it.media } == listOf(series, movie)) { "continue: ${cont.map { it.media }}" }
            check(cont[0].episode == EpisodeRef(series, 1, 6) && cont[0].magnet == null && cont[1].magnet!!.startsWith("magnet:"))
            check(h.latestFor(series)?.episode?.episode == 6)
            h.record(update(movie, 1, 7_200_000, 7_200_000, "s9", 2, ended = true))
            check(h.observeContinue().first().map { it.media } == listOf(series)) { "finished movie still listed" }
            val all = core.packet("second").events
            check(all.count { it.address.section.endsWith("/tracks") } == 2)
            check(all.count { it.address.section == "episodeFile" } == 3)
            check(all.map { it.id }.toSet().size == all.size)
            "journal ok: events=${all.size}; published IDs and watched, tracks, mappings preserved"
        } finally { db.close() }
    }

    private fun ready(url: String, file: Int, subtitles: List<ExternalSubtitle> = emptyList()): TorrentSelectionState.Ready {
        val source = SourceCandidate(ProviderId("probe"), hash.hex, "Probe", listOf("probe"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
            Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)
        val f = TorrentFile(TorrentFileId(file), "probe/f$file.mkv", 1)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(hash, "Probe", listOf(f)))
        return TorrentSelectionState.Ready(files, f, StreamHandle(url, 1, "video/x-matroska"), subtitles)
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun controller(history: WatchHistory, url: String, file: Int, subtitles: List<ExternalSubtitle> = emptyList()): PlaybackController {
        lateinit var c: PlaybackController
        runOnMainSync {
            c = PlaybackController(targetContext, ready(url, file, subtitles),
                PlaybackTarget(movie, "Probe", SourceKey.torrent(hash, TorrentFileId(file))), history,
                SubtitleFetcher(OkHttpClient(), Dispatchers.IO, targetContext.cacheDir.resolve("probe-subs")), appScope)
            c.start()
        }
        return c
    }

    private fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            var ok = false
            runOnMainSync { ok = condition() }
            if (ok) return
            Thread.sleep(200)
        }
        error("timeout: $what")
    }

    private fun play(url: String): String {
        targetContext.deleteDatabase(DB)
        val db = HistoryDatabase.open(targetContext, DB)
        val history = WatchHistory(db, Dispatchers.IO)
        val core = SyncCore(HistorySyncStore(db))
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        val c = controller(history, url, 1)
        fun attachSurface() {
            waitFor(30_000, "player to attach surface") {
                c.state.value.player?.let { it.setVideoSurface(surface); true } ?: false
            }
        }
        fun publishedPosition() = runBlocking {
            c.awaitPositionSave()
            val packet = core.packet("probe/out")
            val event = packet.events.single()
            core.acknowledge("probe/out", packet.generation, Receipt(setOf(event.id)))
            syncJson.decodeFromJsonElement<ProgressPayload>(checkNotNull(event.value)).positionMs
        }
        try {
            attachSurface()
            waitFor(30_000, "first video frame") { c.state.value.started && c.state.value.playing }
            runOnMainSync { c.state.value.player!!.seekTo(60_000) }
            waitFor(15_000, "after seek") { c.state.value.playing && c.state.value.positionMs in 61_000..70_000 }
            runOnMainSync { c.state.value.player!!.pause() }
            waitFor(5_000, "paused") { !c.state.value.playing }
            val paused = publishedPosition()
            check(paused >= 61_000)
            runOnMainSync { c.state.value.player!!.play() }
            waitFor(10_000, "after pause") { c.state.value.playing && c.state.value.positionMs > paused }
            // Background: decoders released, position kept; foreground: new player at the same place.
            runOnMainSync { c.stop() }
            val stopped = publishedPosition()
            check(stopped > paused)
            runOnMainSync { check(c.state.value.player == null); c.start() }
            attachSurface()
            waitFor(30_000, "playing again") { c.state.value.playing }
            var afterStart = 0L
            runOnMainSync { afterStart = c.state.value.player!!.currentPosition }
            check(afterStart >= stopped - 1_000) { "position lost: stopped=$stopped restarted=$afterStart" }
            runOnMainSync { c.close() }
            val finalPosition = publishedPosition()
            val saved = runBlocking { db.dao().progress(movie.key, SourceKey.torrent(hash, TorrentFileId(1)).value) }
            check(saved != null && saved.positionMs == finalPosition && !saved.finished)
            return "play ok: pausedAt=$paused stoppedAt=$stopped restartedAt=$afterStart saved=${saved.positionMs}/${saved.durationMs} seq=${saved.sequence}"
        } finally {
            runOnMainSync { c.close() }
            runBlocking { c.awaitPositionSave() }
            surface.release()
            texture.release()
            db.close()
        }
    }

    private fun resume(url: String): String {
        val db = HistoryDatabase.open(targetContext, DB)
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            val saved = runBlocking { db.dao().progress(movie.key, SourceKey.torrent(hash, TorrentFileId(1)).value) }
                ?: error("nothing saved by the previous process")
            val c = controller(history, url, 1)
            waitFor(30_000, "resumed playing") { c.state.value.playing }
            var resumedFrom: Long? = null
            var position = 0L
            runOnMainSync { resumedFrom = c.state.value.resumedFromMs; position = c.state.value.player!!.currentPosition }
            check(resumedFrom == saved.positionMs - 5_000) { "resumedFrom=$resumedFrom saved=${saved.positionMs}" }
            check(position >= resumedFrom!! - 500) { "position=$position" }
            runOnMainSync { c.close() }
            // Same movie from another file: the user is asked; «start over» begins a new generation.
            val other = controller(history, url, 2)
            waitFor(10_000, "offer") { other.state.value.resumeOffer != null }
            var offer: ResumeDecision.Offer? = null
            runOnMainSync { offer = other.state.value.resumeOffer; check(other.state.value.player == null); other.answerOffer(resume = false) }
            waitFor(30_000, "start over playing") { other.state.value.playing }
            var startPos = 0L
            runOnMainSync { startPos = other.state.value.player!!.currentPosition }
            check(startPos < 10_000) { "start over at $startPos" }
            runOnMainSync { other.close() }
            Thread.sleep(1_500)
            return "resume ok (new process): saved=${saved.positionMs} resumedFrom=$resumedFrom playerAt=$position offer=${offer?.positionMs} startOverAt=$startPos"
        } finally {
            db.close()
            targetContext.deleteDatabase(DB)
        }
    }

    /** Multi-track fixture: audio ru «Дубляж» + en «Original», embedded subtitles, external cp1251 SRT. */
    private fun tracks(url: String, srtUrl: String): String {
        targetContext.deleteDatabase(DB)
        val db = HistoryDatabase.open(targetContext, DB)
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            val srtFile = TorrentFile(TorrentFileId(77), "probe/Subs/Rus/f1.srt", 1)
            val external = listOf(ExternalSubtitle(srtFile, StreamHandle(srtUrl, 1, null), "ru", "Rus · SRT"))
            fun selected(c: PlaybackController, kind: TrackKind) = c.state.value.tracks.firstOrNull { it.kind == kind && it.selected }
            // 1. Defaults: Russian audio preferred, subtitles left to the player (not forced on).
            var c = controller(history, url, 1, external)
            waitFor(30_000, "tracks") { c.state.value.playing && c.state.value.tracks.count { it.kind == TrackKind.TEXT } >= 3 }
            val report = StringBuilder()
            runOnMainSync {
                val t = c.state.value.tracks
                report.append("tracks=" + t.joinToString { "${it.kind}/${it.language}/${it.label}/${it.mime}/ext=${it.external}/sel=${it.selected}" } + "\n")
                check(selected(c, TrackKind.AUDIO)?.language == "ru") { "default audio ${selected(c, TrackKind.AUDIO)}" }
                check(t.any { it.kind == TrackKind.TEXT && it.external && it.language == "ru" }) { "external missing" }
                c.selectTrack(t.first { it.kind == TrackKind.AUDIO && it.language == "en" })
            }
            waitFor(10_000, "en selected") { selected(c, TrackKind.AUDIO)?.language == "en" }
            runOnMainSync { c.close() }
            Thread.sleep(1_000)
            check(runBlocking { history.trackPreference(movie) }?.audioLanguage == "en")
            // 2. New playback: remembered English audio, Russian full subtitles turned on automatically.
            c = controller(history, url, 1, external)
            waitFor(30_000, "pref applied") { c.state.value.playing && selected(c, TrackKind.AUDIO)?.language == "en" && selected(c, TrackKind.TEXT)?.language == "ru" }
            val cues = java.util.concurrent.CopyOnWriteArrayList<String>()
            runOnMainSync {
                c.state.value.player!!.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { cueGroup.cues.forEach { cues += it.text.toString() } }
                })
                c.selectTrack(c.state.value.tracks.first { it.kind == TrackKind.TEXT && it.external })
            }
            try { waitFor(15_000, "external cue") { cues.any { it.contains("Привет из внешних") } } }
            catch (e: IllegalStateException) {
                var dbg = ""
                runOnMainSync {
                    val p = c.state.value.player!!
                    dbg = "cues=${cues.take(5)} sel=${selected(c, TrackKind.TEXT)} disabled=${p.trackSelectionParameters.disabledTrackTypes} " +
                        "renderers=${(0 until p.rendererCount).map { p.getRendererType(it) }} textGroups=${p.currentTracks.groups.filter { it.type == 3 }.map { g -> (0 until g.length).map { g.getTrackFormat(it).sampleMimeType + "/" + g.getTrackFormat(it).codecs + "/sel=" + g.isTrackSelected(it) } }}"
                }
                error("no external cue: $dbg")
            }
            // The external file was normalized to UTF-8 from windows-1251.
            val text = targetContext.cacheDir.resolve("probe-subs").walkTopDown().first { it.isFile }.readText()
            check(text.contains("Привет из внешних субтитров")) { "decoded subtitle" }
            runOnMainSync { report.append("pref: audio=${selected(c, TrackKind.AUDIO)?.label} cues=$cues\n"); c.subtitlesOff() }
            waitFor(10_000, "text off") { selected(c, TrackKind.TEXT) == null }
            runOnMainSync { c.close() }
            Thread.sleep(1_000)
            // 3. Off is remembered.
            c = controller(history, url, 1, external)
            waitFor(30_000, "off applied") { c.state.value.playing && c.state.value.tracks.isNotEmpty() }
            Thread.sleep(1_000)
            runOnMainSync { check(selected(c, TrackKind.TEXT) == null && c.state.value.subtitlesOff) { "off not applied" }; c.close() }
            Thread.sleep(500)
            return report.append("tracks ok").toString()
        } finally {
            db.close()
            targetContext.deleteDatabase(DB)
        }
    }

    private fun control(base: String, path: String) {
        val c = java.net.URL("$base$path").openConnection() as java.net.HttpURLConnection
        try { check(c.responseCode == 200) } finally { c.disconnect() }
    }

    /**
     * Needs scripts/playback/flaky-server.py at [base]: rate limit, seek storm, outage → visible
     * error with saved position → retry after recovery, then repeated open/close for leaks.
     */
    private fun robust(base: String): String {
        val url = "$base/h264-360-3min.mkv"
        targetContext.deleteDatabase(DB)
        val db = HistoryDatabase.open(targetContext, DB)
        val report = StringBuilder()
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            control(base, "/__break?on=0"); control(base, "/__rate?kbps=600")
            var c = controller(history, url, 1)
            waitFor(60_000, "playing (throttled)") { c.state.value.playing }
            // Seek storm.
            val random = java.util.Random(7)
            repeat(15) { runOnMainSync { c.state.value.player?.seekTo(random.nextInt(170_000).toLong()) }; Thread.sleep(700) }
            val stormEnd = System.currentTimeMillis()
            waitFor(60_000, "playing after seeks") { c.state.value.playing && c.state.value.error == null }
            report.append("seekStorm: recovered in ${System.currentTimeMillis() - stormEnd} ms\n")
            Thread.sleep(3_000)
            // Outage: connections drop, then 503.
            var before = 0L
            runOnMainSync { before = c.state.value.positionMs }
            control(base, "/__break?on=1")
            val outage = System.currentTimeMillis()
            waitFor(180_000, "visible error") { c.state.value.error != null }
            var message = ""
            runOnMainSync { message = c.state.value.error!!.lineSequence().first(); check(c.state.value.player == null) { "readers not released" } }
            Thread.sleep(500)
            val saved = runBlocking { db.dao().progress(movie.key, SourceKey.torrent(hash, TorrentFileId(1)).value) }
            report.append("outage: error after ${System.currentTimeMillis() - outage} ms, playedFrom=$before saved=${saved?.positionMs} «$message»\n")
            check(saved != null && saved.positionMs >= before - 1_000) { "progress not kept: $saved" }
            // Recovery: user presses «Повторить».
            control(base, "/__break?on=0")
            runOnMainSync { c.retry() }
            waitFor(60_000, "playing after retry") { c.state.value.playing }
            var resumed = 0L
            runOnMainSync { resumed = c.state.value.player!!.currentPosition }
            check(resumed >= saved!!.positionMs - 2_000) { "retry restarted at $resumed" }
            report.append("retry: playing at $resumed\n")
            // A short blip (8 s) is absorbed by retries: no error, playback continues.
            control(base, "/__break?on=1"); Thread.sleep(8_000); control(base, "/__break?on=0")
            val blipEnd = System.currentTimeMillis()
            waitFor(60_000, "playing after blip") { c.state.value.playing }
            runOnMainSync { check(c.state.value.error == null) { "blip became an error" } }
            report.append("blip 8 s: no error, playing again after ${System.currentTimeMillis() - blipEnd} ms\n")
            runOnMainSync { c.close() }
            control(base, "/__rate?kbps=0")
            // Leak check: repeated open/close in one process.
            fun pssKb(): Long { Runtime.getRuntime().gc(); Thread.sleep(500); Runtime.getRuntime().gc(); return android.os.Debug.getPss() }
            val pss0 = pssKb(); val threads0 = Thread.activeCount()
            repeat(6) {
                c = controller(history, url, 1)
                waitFor(60_000, "cycle playing") { c.state.value.playing }
                Thread.sleep(1_500)
                runOnMainSync { c.close() }
            }
            Thread.sleep(2_000)
            val pss1 = pssKb(); val threads1 = Thread.activeCount()
            report.append("cycles=6 pss ${pss0 / 1024}→${pss1 / 1024} MB threads $threads0→$threads1\n")
            return report.append("robust ok").toString()
        } finally {
            runCatching { control(base, "/__break?on=0"); control(base, "/__rate?kbps=0") }
            db.close()
            targetContext.deleteDatabase(DB)
        }
    }

    /** Three independently written Room databases exchange immutable event IDs through the production core. */
    private fun sync(): String = runBlocking {
        val dbs = List(3) { Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build() }
        try {
            var now = 100L
            val (a, b, c) = dbs.map { WatchHistory(it, Dispatchers.IO, clock = { ++now }) }
            val (ca, cb, cc) = dbs.map { SyncCore(HistorySyncStore(it)) }
            val initial = ca.snapshot()
            cb.joinRemoteGroup(initial, cb.snapshot())
            cc.joinRemoteGroup(initial, cc.snapshot())
            suspend fun pull(to: SyncCore, from: SyncCore, route: String) {
                val packet = from.packet(route)
                from.acknowledge(route, packet.generation, to.receive(packet))
            }
            val source = SourceKey.torrent(hash, TorrentFileId(1))
            a.record(update(movie, 1, 600_000, 7_200_000, "a1", 1))
            b.saveTrackPreference(movie, TrackPreference("ru", "LostFilm", null, null, false))
            pull(cb, ca, "a-to-b")
            pull(ca, cb, "b-to-a")
            pull(cc, ca, "a-to-c")
            check(listOf(a, b, c).all { it.resume(Viewing.Movie(movie), source) == ResumeDecision.Continue(595_000, 0) })
            check(listOf(a, b, c).map { it.trackPreference(movie) }.distinct().size == 1)
            val e1 = EpisodeRef(series, 1, 1)
            a.confirmEpisodeFiles(series, mapOf(source to e1))
            pull(cc, ca, "a-to-c")
            pull(cb, ca, "a-to-b")
            b.confirmEpisodeFiles(series, mapOf(source to null))
            pull(ca, cb, "b-to-a")
            pull(cc, ca, "a-to-c")
            pull(ca, cc, "c-to-a")
            check(listOf(a, b, c).all { it.observeEpisodeFiles(series).first().isEmpty() })
            check(ca.packet("a-to-c").events.isEmpty())
            "sync ok: three Room replicas, relay, independent receipts and tombstone convergence"
        } finally { dbs.forEach { it.close() } }
    }

    /** Diagnostics: are subtitle cues delivered with plain or production renderers? */
    private fun cues(url: String, plain: Boolean): String {
        val got = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var p: androidx.media3.exoplayer.ExoPlayer
        runOnMainSync {
            val b = androidx.media3.exoplayer.ExoPlayer.Builder(targetContext)
            if (!plain) b.setRenderersFactory(PlaybackRenderers(targetContext, false))
            if (args.getString("http") == "1") b.setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(androidx.media3.datasource.DefaultHttpDataSource.Factory()))
            p = b.build()
            if (args.getString("override") != "1") p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredTextLanguage("ru").build()
            else p.addListener(object : androidx.media3.common.Player.Listener {
                var done = false
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    if (done) return
                    val g = tracks.groups.firstOrNull { it.type == 3 } ?: return
                    done = true
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(3, false)
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
                }
            })
            p.addListener(object : androidx.media3.common.Player.Listener {
                override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { cueGroup.cues.forEach { got += it.text.toString() } }
            })
            val item = androidx.media3.common.MediaItem.Builder().setUri(url)
            if (args.getString("mime") == "1") item.setMimeType("video/x-matroska")
            args.getString("ext")?.let { ext -> item.setSubtitleConfigurations(listOf(
                androidx.media3.common.MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(ext))
                    .setMimeType("application/x-subrip").setLanguage("ru").setLabel("ext").setId("plasma-ext-0").build())) }
            p.setMediaItem(item.build(), (args.getString("start") ?: "0").toLong()); p.playWhenReady = true; p.prepare()
        }
        Thread.sleep(10_000)
        var info = ""
        runOnMainSync { info = "pos=${p.currentPosition} state=${p.playbackState} text=${p.currentTracks.groups.filter { it.type == 3 }.map { g -> (0 until g.length).map { g.isTrackSelected(it) } }}"; p.release() }
        return "cues plain=$plain n=${got.size} first=${got.take(3)} $info"
    }

    /**
     * A real v9 file (exact SQL of schemas/9.json, the minimum supported version) with a B2 route, an unsent
     * record, a receipt and a draft is upgraded to v10: every row stays and only the Lamport tables are dropped.
     * A v8 file is recreated empty without a crash (decision 2026-12-16).
     */
    private fun migration(): String {
        val name = "history-migration-probe.db"
        val profile = LEGACY_PROFILE_ID
        fun create(version: Int, data: (android.database.sqlite.SQLiteDatabase) -> Unit) {
            targetContext.deleteDatabase(name)
            val path = targetContext.getDatabasePath(name)
            path.parentFile?.mkdirs()
            val schema = context.assets.open("app.plasmatv.tv.data.history.HistoryDatabase/9.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
                val entities = schema.getJSONArray("entities")
                for (index in 0 until entities.length()) {
                    val entity = entities.getJSONObject(index)
                    val table = entity.getString("tableName")
                    old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices")
                    for (i in 0 until (indices?.length() ?: 0)) {
                        old.execSQL(checkNotNull(indices).getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (index in 0 until setup.length()) old.execSQL(setup.getString(index))
                data(old)
                old.version = version
            }
        }
        fun rows(db: HistoryDatabase, sql: String): Int =
            db.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }
        try {
            create(9) { v9 ->
                v9.execSQL("INSERT INTO playback_progress VALUES('${movie.key}','btih:${hash.hex}/1','${hash.hex}','f1.mkv','Probe',600000,7200000,0,0,'s',1,1,NULL,'$profile')")
                v9.execSQL("INSERT INTO watched VALUES('tmdb:movie:2',1,0,9,'$profile')")
                v9.execSQL("INSERT INTO track_preference VALUES('${movie.key}','ru',NULL,NULL,NULL,1,9,'$profile')")
                v9.execSQL("INSERT INTO episode_file VALUES('${series.key}','btih:${hash.hex}/1',2,13,1)")
                v9.execSQL("INSERT INTO manual_episode_file VALUES('${hash.hex}','f1.mkv','${series.key}','[]',5)")
                v9.execSQL("INSERT INTO profiles VALUES('$profile','Профиль 1','lavender',NULL,0,1,'materialized')")
                v9.execSQL("INSERT INTO local_meta VALUES('sync.link.v3.probe','b2-route'),('device_id','probe-device')")
                v9.execSQL("INSERT INTO sync_state_chunks VALUES(0, X'7B7D')")
                v9.execSQL("INSERT INTO sync_progress_drafts VALUES('$profile','${movie.key}','src','op-1','{}','probe-device',7)")
                v9.execSQL("INSERT INTO sync_events (eventId, event, applied) VALUES('unsent-1','{}',0),('applied-1',NULL,1)")
                v9.execSQL("INSERT INTO sync_receipts VALUES('b2-route/out','applied-1',1)")
                v9.execSQL("INSERT INTO sync_route_heads VALUES('b2-route/out', 2)")
                v9.execSQL("INSERT INTO sync_outbox VALUES('op','e','progress','{}','d',1,2,1,0,NULL,3,'')")
                v9.execSQL("INSERT INTO sync_version VALUES('e','progress','',0,3,'d')")
            }
            val db = HistoryDatabase.open(targetContext, name)
            try {
                val h = WatchHistory(db, Dispatchers.IO)
                check(runBlocking { h.resume(Viewing.Movie(movie), SourceKey.torrent(hash, TorrentFileId(1))) } == ResumeDecision.Continue(595_000, 0)) { "v9 history lost" }
                val dao = db.dao()
                runBlocking {
                    check(dao.watched("tmdb:movie:2", profile)?.watched == true)
                    check(dao.trackPreference(movie.key, profile)?.textOff == true)
                    check(dao.profile(profile)?.revision == "materialized")
                    check(dao.meta("sync.link.v3.probe") == "b2-route" && dao.meta("device_id") == "probe-device")
                    check(dao.latestBindingRevision(hash.hex) == 5L)
                    check(dao.progressDrafts().single().opId == "op-1")
                    check(dao.syncStateChunks().single().contentEquals(byteArrayOf(0x7B, 0x7D)))
                }
                check(rows(db, "SELECT COUNT(*) FROM episode_file") == 1)
                check(rows(db, "SELECT COUNT(*) FROM sync_events WHERE eventId = 'unsent-1' AND applied = 0") == 1)
                check(rows(db, "SELECT COUNT(*) FROM sync_receipts WHERE route = 'b2-route/out'") == 1)
                check(rows(db, "SELECT sequence FROM sync_route_heads WHERE route = 'b2-route/out'") == 2)
                check(rows(db, "SELECT COUNT(*) FROM sqlite_master WHERE name IN ('sync_outbox', 'sync_version')") == 0)
                runBlocking { h.saveTrackPreference(movie, TrackPreference("en", null, null, null, false)) }
            } finally { db.close() }
            create(8) { v8 ->
                v8.execSQL("INSERT INTO playback_progress VALUES('${movie.key}','btih:${hash.hex}/1','${hash.hex}','f1.mkv','Probe',600000,7200000,0,0,'s',1,1,NULL,'$profile')")
            }
            val recreated = HistoryDatabase.open(targetContext, name)
            try {
                check(rows(recreated, "SELECT COUNT(*) FROM playback_progress") == 0) { "v8 data survived the reset" }
                check(runBlocking { WatchHistory(recreated, Dispatchers.IO).resume(Viewing.Movie(movie), SourceKey.torrent(hash, TorrentFileId(1))) } == ResumeDecision.FromStart(0))
            } finally { recreated.close() }
            return "migration 9→10 keeps history, profile, manual mappings, meta, chunks, drafts, events, receipts and route heads and drops only the Lamport tables; v8 is recreated"
        } finally {
            targetContext.deleteDatabase(name)
        }
    }

    /** Reopens the database as an independent Room instance. */
    private fun fileBinding(): String = runBlocking {
        val name = "file-binding-probe.db"
        targetContext.deleteDatabase(name)
        val path = targetContext.getDatabasePath(name)
        path.parentFile?.mkdirs()
        val e1 = EpisodeRef(series, 2, 13)
        val e2 = EpisodeRef(series, 3, 1)
        val known = TorrentFile(TorrentFileId(1), "Show/S02E13.mkv", 100)
        val unknown = TorrentFile(TorrentFileId(2), "Show/Unknown.mkv", 100)
        val source = SourceKey.torrent(hash, known.id)
        try {
            val first = HistoryDatabase.open(targetContext, name)
            try {
                first.openHelper.writableDatabase.execSQL("INSERT INTO episode_file (series_key, source_key, season, episode, updated_at_ms) VALUES (?, ?, ?, ?, ?)",
                    arrayOf<Any>(series.key, source.value, 2, 13, 1L))
                val h = WatchHistory(first, Dispatchers.IO)
                check(h.episodeFor(series, source) == e1)
                h.saveManualEpisodeFile(series, hash, unknown, listOf(e1, e2))
            } finally {
                first.close()
            }
            val second = HistoryDatabase.open(targetContext, name)
            try {
                val h = WatchHistory(second, Dispatchers.IO)
                // The same file is assigned a different numeric ID by the provider.
                val reindexed = unknown.copy(id = TorrentFileId(22))
                suspend fun tabs() = EpisodePlan.tabs(EpisodePlan.rows(series, hash,
                    listOf(known, reindexed), h.observeEpisodeFiles(series).first(), emptySet(),
                    manual = h.observeManualEpisodeFiles(series, hash).first()))
                val restored = tabs()
                check(restored[2]?.single()?.manual == listOf(e1, e2))
                check(restored[2]?.single()?.file == reindexed)
                check(restored[EpisodePlan.UNRECOGNIZED]?.single()?.file == known)
                h.saveManualEpisodeFile(series, hash, reindexed, null)
                val removed = tabs()
                check(removed[2]?.single()?.file == known)
                check(removed[EpisodePlan.UNRECOGNIZED]?.single()?.file == reindexed)
                h.record(update(Viewing.FileOnly(series), reindexed.id.value, 100_000, 300_000, "extra", 1))
                check(h.observeTorrent(hash.hex).first()[SourceKey.torrent(hash, reindexed.id)]?.positionMs == 100_000L)
                check(h.latestFor(series) == null && h.observeHistory().first().isEmpty())
                val episodeViewing = update(Viewing.Episode(e1), known.id.value, 300_000, 300_000, "double", 1)
                h.record(episodeViewing, listOf(e2))
                val watched = h.observeWatchedEpisodes(series).first()
                check(watched[e1] == true && watched[e2] == true)
            } finally {
                second.close()
            }
            "binding survives Room reopen and reindex; displacement, removal and viewing checked"
        } finally {
            targetContext.deleteDatabase(name)
        }
    }

    private companion object {
        const val DB = "history-probe.db"
    }
}

package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.media.tv.TvContract.WatchNextPrograms as Programs
import android.os.Bundle
import android.os.SystemClock
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.data.profile.WatchNextPublisher
import app.plasmatv.tv.ui.favorites.NewEpisode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.net.Socket
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Evidence for review REV-A26. Drives the real AppContainer wiring against a local fake TMDB.
 * Run on a disposable emulator after `pm clear`: `-e scenario new|slow|stale|full|profile|seed|restarted|tail`.
 * Asserts the FIX-A26 acceptance criteria and reports the measured results.
 */
class WatchNextReviewProbe : Instrumentation() {
    private var scenario = "new"
    private val out = StringBuilder()
    @Volatile private var hang = false
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val latestEpisodes = ConcurrentHashMap<String, Int>()
    private val held = mutableListOf<Socket>()

    override fun onCreate(arguments: Bundle?) { scenario = arguments?.getString("scenario") ?: "new"; super.onCreate(arguments); start() }

    override fun onStart() {
        waitForIdleSync() // Application.onCreate must have built the container.
        val result = Bundle()
        try {
            runBlocking {
                when (scenario) {
                    "new" -> newEpisodes()
                    "slow" -> slowCatalog()
                    "stale" -> staleContinue()
                    "full" -> preservedRowsDisplaceContinue()
                    "profile" -> profileSwitch()
                    "seed" -> seedForRestart()
                    "tail" -> tail()
                    "restarted" -> { box.profileSetup.await(); delay(10_000); say("after process restart, catalog unreachable: rows=${rows()}") }
                    else -> error("unknown scenario")
                }
            }
            result.putString("stream", "$out")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "$out\n${e.stackTraceToString()}"); finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun say(text: String) { out.appendLine(text) }

    private fun rows(): List<String> = targetContext.contentResolver.query(Programs.CONTENT_URI,
        arrayOf(Programs.COLUMN_INTERNAL_PROVIDER_ID, Programs.COLUMN_WATCH_NEXT_TYPE), null, null, null)!!.use { c ->
        buildList {
            while (c.moveToNext()) add(c.getString(0) + " " + when (c.getInt(1)) {
                Programs.WATCH_NEXT_TYPE_NEW -> "NEW"; Programs.WATCH_NEXT_TYPE_CONTINUE -> "CONTINUE"; else -> "?" })
        }
    }

    private fun programField(id: MediaId, column: String): Int? = targetContext.contentResolver.query(
        Programs.CONTENT_URI, arrayOf(Programs.COLUMN_INTERNAL_PROVIDER_ID, column), null, null, null
    )!!.use { cursor ->
        while (cursor.moveToNext()) if (cursor.getString(0) == id.key) return@use cursor.getInt(1)
        null
    }

    private fun programText(id: MediaId, column: String): String? = targetContext.contentResolver.query(
        Programs.CONTENT_URI, arrayOf(Programs.COLUMN_INTERNAL_PROVIDER_ID, column), null, null, null
    )!!.use { cursor ->
        while (cursor.moveToNext()) if (cursor.getString(0) == id.key) return@use cursor.getString(1)
        null
    }

    /** Returns elapsed milliseconds until [done], or null after [timeoutMs]. */
    private suspend fun await(timeoutMs: Long, done: () -> Boolean): Long? {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            if (done()) return SystemClock.elapsedRealtime() - start
            delay(100)
        }
        return null
    }

    private fun fakeTmdb(): String {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val socket = server.accept()
                thread(isDaemon = true) connection@{
                    val reader = socket.getInputStream().bufferedReader()
                    val line = reader.readLine() ?: run { socket.close(); return@connection }
                    val movie = Regex("/movie/(\\d+)").find(line)?.groupValues?.get(1)
                    val id = movie ?: Regex("/tv/(\\d+)").find(line)?.groupValues?.get(1) ?: "0"
                    hits.getOrPut(id) { AtomicInteger() }.incrementAndGet()
                    if (hang) { synchronized(held) { held += socket }; return@connection }
                    while (!reader.readLine().isNullOrEmpty()) { /* Consume request headers. */ }
                    val episode = latestEpisodes[id] ?: 2
                    val body = if (movie != null) """{"id":$id,"title":"Movie $id","poster_path":"/p$id.jpg"}""".toByteArray()
                        else """{"id":$id,"name":"Series $id","number_of_seasons":1,"seasons":[{"season_number":1,"episode_count":8,"name":"S1"}],
                        "last_episode_to_air":{"season_number":1,"episode_number":$episode,"name":"E$episode","air_date":"${LocalDate.now()}"}}""".toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body); flush()
                    }
                    socket.close()
                }
            }
        }
        return "http://127.0.0.1:${server.localPort}"
    }

    private val box get() = (targetContext.applicationContext as PlasmaApp).container

    private suspend fun setUp() {
        box.profileSetup.await()
        val id = box.profiles.create("Review", ProfileColor.silver)
        box.activateProfile(id)
        box.settings.set(SettingKeys.TMDB_KEY, "review-fixture")
        box.settings.set(SettingKeys.TMDB_PROXY_URL, fakeTmdb())
        box.finishOnboarding()
        delay(1_000)
    }

    private fun series(n: Int) = MediaId.tmdb(MediaType.SERIES, n.toLong())
    private fun summary(id: MediaId, title: String) = MediaSummary(id, title, null, null, null, emptyList(), null, Artwork(null, null))

    private suspend fun watch(viewing: Viewing, positionMs: Long, ended: Boolean, sequence: Long = 1) {
        box.history.forPlayback().record(ProgressUpdate(viewing, SourceKey("btih:review/1"), "a.mkv", "Review",
            positionMs, 1_000_000, ended, 0, "review", sequence))
    }

    /** Favourite series without history, then the same series after episode 1 was watched to the end. */
    private suspend fun newEpisodes() {
        setUp()
        val id = series(101)
        box.favorites.toggle(summary(id, "Series 101"))
        val added = await(10_000) { "${id.key} NEW" in rows() }
        say("favourite, no history: NEW after $added ms, rows=${rows()}")
        check(added != null)
        box.favorites.toggle(summary(id, "Series 101"))
        val removed = await(5_000) { rows().isEmpty() }
        say("removed from favourites: gone after $removed ms")
        check(removed != null)
        box.favorites.toggle(summary(id, "Series 101"))
        await(10_000) { rows().isNotEmpty() }

        // Long-lived process: make the persisted airing copy two days old and force a re-evaluation.
        val profile = box.currentProfile.requireId().value
        val dao = HistoryDatabase.open(targetContext).dao()
        val cached = dao.recoCache("airing:${id.key}", profile)!!
        check(box.catalog().details(id).lastAiredEpisode?.ref?.episode == 2) // Warm the process-wide details cache.
        latestEpisodes["101"] = 3
        dao.putRecoCache(cached.copy(updatedAtMs = cached.updatedAtMs - 2 * 86_400_000L))
        val before = hits["101"]!!.get()
        box.favorites.toggle(summary(series(102), "Series 102"))
        await(10_000) { "${series(102).key} NEW" in rows() }
        val updated = await(10_000) { programField(id, Programs.COLUMN_EPISODE_DISPLAY_NUMBER) == 3 }
        say("airing copy expired: server requests for 101 before=$before after=${hits["101"]!!.get()}, " +
            "stored timestamp renewed=${dao.recoCache("airing:${id.key}", profile)!!.updatedAtMs > cached.updatedAtMs - 86_400_000L}, S1E3 after $updated ms")
        check(updated != null && hits["101"]!!.get() > before) { "expired airing cache did not fetch the new episode" }

        watch(Viewing.Episode(EpisodeRef(id, 1, 1)), 1_000_000, ended = true)
        box.history.observeAll().first { (progress, _) -> progress.any { it.finished } }
        delay(500)
        say("S1E1 finished, S1E3 aired today and unwatched: rows=${rows()}")
        check("${id.key} NEW" in rows())
        val states = box.history.observeWatchStates().first()
        say("favourites rule (newEpisodeOf) for the same state: " + box.ui(id, states))
        watch(Viewing.Episode(EpisodeRef(id, 1, 3)), 120_000, ended = false)
        check(await(5_000) { rows().count { it.startsWith(id.key) } == 1 && "${id.key} CONTINUE" in rows() } != null)
        say("S1E3 unfinished: rows=${rows()}")
    }

    private suspend fun app.plasmatv.tv.di.AppContainer.ui(id: MediaId, states: Map<String, app.plasmatv.design.WatchState>): String {
        val d = catalog().details(id)
        return app.plasmatv.tv.ui.favorites.newEpisodeOf(d.summary, d.lastAiredEpisode, states, LocalDate.now())
            ?.let { "new S${it.episode.ref.season}E${it.episode.ref.episode}" } ?: "nothing new"
    }

    /** A catalog that accepts connections and never answers, with 8 favourite series. */
    private suspend fun slowCatalog() {
        setUp()
        val movie = MediaId.tmdb(MediaType.MOVIE, 500)
        watch(Viewing.Movie(movie), 120_000, ended = false)
        val baseline = await(5_000) { "${movie.key} CONTINUE" in rows() }
        say("baseline, no favourites: continue row after $baseline ms")
        check(baseline != null)
        hang = true
        (201..208).forEach { box.favorites.toggle(summary(series(it), "Series $it")) }
        delay(1_000)
        val second = MediaId.tmdb(MediaType.MOVIE, 501)
        watch(Viewing.Movie(second), 130_000, ended = false)
        val secondPublished = await(3_000) { "${second.key} CONTINUE" in rows() }
        say("8 favourites, unresponsive catalog: new continue row after $secondPublished ms")
        check(secondPublished != null)

        // Playback saves progress every ProgressPolicy.SAVE_INTERVAL_MS (15 s).
        val third = MediaId.tmdb(MediaType.MOVIE, 502)
        val saveLatencies = mutableListOf<Long>()
        repeat(5) { tick ->
            val position = 140_000 + tick * 15_000
            watch(Viewing.Movie(third), position.toLong(), ended = false, sequence = tick + 1L)
            val published = await(3_000) { programField(third, Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS) == position }
            check(published != null) { "position $position was not published" }
            saveLatencies += published
            delay(ProgressPolicy.SAVE_INTERVAL_MS - published)
        }
        say("75 s of playback with a save every 15 s: latencies=$saveLatencies ms rows=${rows()}")
        watch(Viewing.Movie(movie), 1_000_000, ended = true, sequence = 2)
        val removed = await(3_000) { "${movie.key} CONTINUE" !in rows() }
        say("first movie finished: its row removed after $removed ms")
        check(removed != null)
    }

    /** «Убрать из истории» for a favourite series while the catalog does not answer. */
    private suspend fun staleContinue() {
        setUp()
        val id = series(301)
        hang = true
        box.favorites.toggle(summary(id, "Series 301"))
        watch(Viewing.Episode(EpisodeRef(id, 1, 1)), 120_000, ended = false)
        say("started series: ${await(30_000) { "${id.key} CONTINUE" in rows() }} ms, rows=${rows()}")
        box.history.removeFromHistory(id)
        delay(15_000)
        say("15 s after removal from history: rows=${rows()} continueEntries=${box.history.observeContinue().first().size}")
        check("${id.key} CONTINUE" !in rows())
    }

    /** Publisher boundary: ten preserved NEW rows, then the user starts a movie. */
    private suspend fun preservedRowsDisplaceContinue() {
        val publisher = WatchNextPublisher(targetContext)
        val news = (1..10).map { n ->
            val id = series(n)
            NewEpisode(summary(id, "S$n"), EpisodeSummary(EpisodeRef(id, 1, 2), "E", null, LocalDate.now(), null, null))
        }
        publisher.clear()
        publisher.publish(emptyList(), news = news)
        val movie = MediaId.tmdb(MediaType.MOVIE, 900)
        publisher.publish(listOf(ContinueEntry(movie, null, SourceKey("btih:review/1"), "a.mkv", 120_000, 1_000_000,
            System.currentTimeMillis(), null, "Movie")), preserve = news.map { it.series.id.key }.toSet())
        say("10 preserved NEW + 1 started movie: rows=${rows().size}, movie present=${rows().any { it.startsWith(movie.key) }}")
        check(rows().size == 10 && "${movie.key} CONTINUE" in rows())
        publisher.clear()
    }

    /** Fields of a continue row and a switch between two profiles through the real wiring. */
    private suspend fun profileSwitch() {
        setUp()
        val first = box.currentProfile.requireId()
        val movie = MediaId.tmdb(MediaType.MOVIE, 700)
        watch(Viewing.Movie(movie), 120_000, ended = false)
        box.favorites.toggle(summary(series(701), "Series 701"))
        await(20_000) { rows().size == 2 }
        say("profile A: ${rows()}")
        targetContext.contentResolver.query(Programs.CONTENT_URI, arrayOf(Programs.COLUMN_INTERNAL_PROVIDER_ID,
            Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, Programs.COLUMN_DURATION_MILLIS, Programs.COLUMN_INTENT_URI),
            null, null, null)!!.use { c -> while (c.moveToNext()) say("  ${c.getString(0)} pos=${c.getInt(1)} dur=${c.getInt(2)} ${c.getString(3)}") }
        val second = box.profiles.create("Second", ProfileColor.lavender)
        box.activateProfile(second)
        say("profile B (empty): cleared after ${await(10_000) { rows().isEmpty() }} ms")
        box.activateProfile(first)
        say("back to A: restored after ${await(20_000) { rows().size == 2 }} ms, rows=${rows()}")
        watch(Viewing.Movie(movie), 1_000_000, ended = true, sequence = 2)
        say("movie finished: removed after ${await(10_000) { "${movie.key} CONTINUE" !in rows() }} ms")
    }

    private suspend fun seedForRestart() {
        setUp()
        val id = series(801)
        box.favorites.toggle(summary(id, "Series 801"))
        await(20_000) { rows().isNotEmpty() }
        val profile = box.currentProfile.requireId().value
        val dao = HistoryDatabase.open(targetContext).dao()
        val cached = dao.recoCache("airing:${id.key}", profile)!!
        dao.putRecoCache(cached.copy(updatedAtMs = cached.updatedAtMs - 2 * 86_400_000L))
        delay(1_000)
        say("seeded: rows=${rows()}")
    }

    /** A26-TAIL: description retry (N1), the 30 s threshold (N3) and the stored copy while offline (F6). */
    private suspend fun tail() {
        setUp()
        val movie = MediaId.tmdb(MediaType.MOVIE, 950)
        hang = true
        watch(Viewing.Movie(movie), 45_000, ended = false)
        val published = await(3_000) { "${movie.key} CONTINUE" in rows() }
        say("N3 movie at 45 s: CONTINUE after $published ms")
        check(published != null)
        say("N1 catalog hangs: title=${programText(movie, Programs.COLUMN_TITLE)} poster=${programText(movie, Programs.COLUMN_POSTER_ART_URI)}")
        check(programText(movie, Programs.COLUMN_POSTER_ART_URI) == null)
        delay(5_000) // The first request has run out of its 4 s.
        hang = false
        synchronized(held) { held.forEach { it.close() }; held.clear() }
        val described = await(60_000) { programText(movie, Programs.COLUMN_POSTER_ART_URI) != null }
        say("N1 catalog back, no new progress: art after $described ms, title=${programText(movie, Programs.COLUMN_TITLE)} " +
            "poster=${programText(movie, Programs.COLUMN_POSTER_ART_URI)}")
        check(described != null)

        val id = series(901)
        box.favorites.toggle(summary(id, "Series 901"))
        check(await(10_000) { "${id.key} NEW" in rows() } != null)
        watch(Viewing.Episode(EpisodeRef(id, 1, 1)), 45_000, ended = false)
        check(await(5_000) { "${id.key} CONTINUE" in rows() && "${id.key} NEW" !in rows() } != null)
        say("N3 favourite series, S1E1 at 45 s: rows=${rows()}")
        box.history.removeFromHistory(id)
        check(await(10_000) { "${id.key} NEW" in rows() } != null)

        val first = box.currentProfile.requireId()
        val dao = HistoryDatabase.open(targetContext).dao()
        val cached = dao.recoCache("airing:${id.key}", first.value)!!
        dao.putRecoCache(cached.copy(updatedAtMs = cached.updatedAtMs - 2 * 86_400_000L))
        hang = true
        box.activateProfile(box.profiles.create("Second", ProfileColor.lavender))
        check(await(10_000) { rows().isEmpty() } != null)
        box.activateProfile(first)
        val restored = await(3_000) { "${id.key} NEW" in rows() }
        say("F6 copy 2 days old, catalog hangs, back to the profile: NEW after $restored ms, rows=${rows()}")
        check(restored != null)
        box.history.setWatched(episodeKey(EpisodeRef(id, 1, 2)), true)
        val removed = await(3_000) { "${id.key} NEW" !in rows() }
        say("F6 S1E2 marked watched offline: NEW removed after $removed ms, rows=${rows()}")
        check(removed != null)
    }
}

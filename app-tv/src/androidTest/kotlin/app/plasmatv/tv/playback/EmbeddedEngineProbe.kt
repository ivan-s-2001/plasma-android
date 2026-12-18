package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentEngine
import app.plasmatv.engine.embedded.EmbeddedTorrentProfile
import app.plasmatv.tv.data.EngineSettings
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.profile.ProfileText
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import kotlin.time.Duration.Companion.seconds

/**
 * Local synthetic torrent only; runs the real service, Range server, Media3 and A45 holder.
 * `-e cacheMiB 128|256|512`, `-e profile SOFT|BALANCED|FAST`, `-e upload true|false` pick the engine options;
 * the created config is logged by the service under `PlasmaEngine`.
 * `-e fromSettings true` stores them as the app's device settings and starts the torrent through the app's own
 * engine instead (settings → container → service); the settings are reset to the defaults afterwards.
 * `-e expiry true` checks owned video and subtitles after a 35-second idle period and a Media3 seek.
 */
class EmbeddedEngineProbe : Instrumentation() {
    private var magnet = ""
    private var alternateMagnet: String? = null
    private var fromSettings = false
    private var statsUi = false
    private var checkExpiry = false
    private var options = EmbeddedEngineOptions(5689, false)
    override fun onCreate(arguments: Bundle?) {
        magnet = requireNotNull(arguments?.getString("magnet"))
        alternateMagnet = arguments?.getString("alternateMagnet")
        fromSettings = arguments?.getString("fromSettings") == "true"
        statsUi = arguments?.getString("statsUi") == "true"
        checkExpiry = arguments?.getString("expiry") == "true"
        options = options.copy(
            memoryCacheMiB = arguments?.getString("cacheMiB")?.toInt() ?: options.memoryCacheMiB,
            profile = arguments?.getString("profile")?.let(EmbeddedTorrentProfile::valueOf) ?: options.profile,
            upload = arguments?.getString("upload")?.toBooleanStrict() ?: options.upload)
        super.onCreate(arguments); start()
    }
    override fun onStart() {
        val result = Bundle()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var player: ExoPlayer? = null
        try {
            val activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (fromSettings) {
                runBlocking { startFromSettings(result) }
                runOnMainSync { activity.finish() }
                finish(Activity.RESULT_OK, result)
                return
            }
            if (statsUi) {
                runBlocking { runStatsUi(activity as ComponentActivity, result) }
                runOnMainSync { activity.finish() }
                finish(Activity.RESULT_OK, result)
                return
            }
            runBlocking {
                val engine = EmbeddedTorrentEngine(targetContext, TorrentFileFetcher {
                    FetchedTorrent.Metainfo(requireNotNull(TorrentMetainfo.parse(File("/data/local/tmp/a16.torrent").readBytes())))
                }) { options }
                result.putString("version", engine.probe())
                result.putInt("cacheMiB", options.memoryCacheMiB)
                val holder = TorrentSessionHolder(appScope)
                val locator = TorrentLocator.Magnet(magnet, requireNotNull(InfoHash.fromMagnet(magnet)))
                val session = holder.open(engine, locator)
                val metadata = session.awaitMetadata(60.seconds)
                check(metadata.files.isNotEmpty())
                val video = metadata.videoFiles.single()
                val stream = session.prepare(video.id)
                if (checkExpiry) {
                    try {
                        probeExpiry(session, video.id, stream, metadata.files.single { it.isSubtitle }, result)
                    } finally {
                        holder.release(session).join()
                    }
                    return@runBlocking
                }
                // ENG-2: a second route cannot invalidate the first one.
                val shared = engine.open(locator)
                val subtitle = shared.prepare(metadata.files.single { it.isSubtitle }.id)
                shared.close()
                val closedRoute = URI(subtitle.uri).toURL().openConnection() as HttpURLConnection
                closedRoute.connectTimeout = 2000; closedRoute.readTimeout = 2000
                try { check(closedRoute.responseCode in 400..499) { "Closed session route is still readable" } }
                finally { closedRoute.disconnect() }
                result.putBoolean("shared_route_closed", true)
                val connection = URI(stream.uri).toURL().openConnection() as HttpURLConnection
                connection.setRequestProperty("Range", "bytes=16-47")
                connection.connectTimeout = 15_000; connection.readTimeout = 30_000
                try { check(connection.responseCode == 206); check(connection.inputStream.use { it.readBytes().size } == 32) }
                finally { connection.disconnect() }
                result.putBoolean("range", true)
                val payload = File(targetContext.cacheDir, "torrent-engine/payload/${locator.infoHash.hex}")
                fun diskBytes() = payload.walk().filter { it.isFile }.sumOf { it.length() }
                check(diskBytes() == 0L) { "Memory-only engine wrote the stream to disk" }
                alternateMagnet?.let { uri ->
                    check(stream.embedded)

                    val other = holder.open(engine, TorrentLocator.Magnet(uri, requireNotNull(InfoHash.fromMagnet(uri))), session)
                    val otherStream = try { other.prepare(other.awaitMetadata(60.seconds).videoFiles.single().id) }
                    finally { holder.release(other).join() }
                    check(streamStatus(otherStream, "bytes=65536-65567") == 404)
                    check(streamStatus(stream, "bytes=65536-65567") == 206)
                    check(streamStatus(stream, "bytes=${stream.sizeBytes}-") == 416)
                    result.putString("embedded_http", "discarded=404 live=206 pastEOF=416")
                }
                runOnMainSync {
                    player = ExoPlayer.Builder(targetContext).build().apply {
                        setMediaItem(MediaItem.fromUri(stream.uri), if (alternateMagnet == null) 0 else 32_000)
                        prepare(); playWhenReady = true
                    }
                }
                var progressed = false
                repeat(120) {
                    runOnMainSync { player?.playerError?.let { throw it }; progressed = (player?.currentPosition ?: 0) > (if (alternateMagnet == null) 1_000 else 33_000) }
                    if (!progressed) delay(250)
                }
                check(progressed) { "Player did not advance" }
                runOnMainSync { player?.seekTo(20_000) }
                var sought = false
                repeat(80) {
                    runOnMainSync { sought = (player?.currentPosition ?: 0) > 20_500 && player?.playbackState == Player.STATE_READY }
                    if (!sought) delay(250)
                }
                check(sought) { "Seek did not resume" }
                result.putBoolean("playback_seek", true)
                result.putLong("file_bytes", stream.sizeBytes)
                // Memory-only storage may have dropped the start: it has to be fetched again.
                runOnMainSync { player?.seekTo(0) }
                var returned = false
                repeat(160) {
                    runOnMainSync {
                        player?.playerError?.let { throw it }
                        returned = (player?.currentPosition ?: 0) in 1_500L..15_000L && player?.playbackState == Player.STATE_READY
                    }
                    if (!returned) delay(250)
                }
                check(returned) { "Seek back did not resume" }
                result.putBoolean("seek_back", true)
                check(diskBytes() == 0L) { "Memory-only engine wrote the stream to disk" }
                result.putBoolean("memory_only", true)
                runOnMainSync { player?.release(); player = null }
                holder.release(session).join()
                check(!holder.cleanupFailed.value)
                check(!payload.exists()) { "Closed torrent still occupies disk cache" }
                result.putBoolean("cache_released", true)
                try { session.stats(); error("Released session is alive") } catch (e: TorrentEngineException) { check(e.error == TorrentEngineError.SessionClosed) }
                val removed = URI(stream.uri).toURL().openConnection() as HttpURLConnection
                removed.connectTimeout = 2000; removed.readTimeout = 2000
                try { check(removed.responseCode >= 400) { "Dropped stream is still readable" } }
                catch (_: java.io.IOException) { /* The last session also shuts down the loopback server. */ }
                finally { removed.disconnect() }
                result.putBoolean("a45_drop", true)
                // Independent .torrent registration exercises the file-descriptor Binder path.
                val fileSession = engine.open(TorrentLocator.TorrentFile(SecretUrl("http://local/test.torrent"), null))
                check(fileSession.awaitMetadata(30.seconds).infoHash == locator.infoHash)
                fileSession.close()
                result.putBoolean("torrent_file", true)
            }
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("failure", e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        } finally { runOnMainSync { player?.release() }; appScope.cancel() }
    }

    private suspend fun probeExpiry(session: TorrentSession, fileId: TorrentFileId, video: StreamHandle, subtitle: TorrentFile, result: Bundle) {
        val connection = URI(video.uri).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            check(connection.responseCode == 200)
            val bytesRead = connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                }
                total
            }
            check(bytesRead == video.sizeBytes)
        } finally {
            connection.disconnect()
        }
        val unreadVideo = session.prepare(fileId)
        check(unreadVideo.uri != video.uri) { "Repeated prepare reused the video route" }
        val unread = session.prepare(subtitle.id)
        delay(35.seconds)
        val afterEof = streamStatus(video, "bytes=0-31")
        val firstVideo = streamStatus(unreadVideo, "bytes=0-31")
        val firstSubtitle = streamStatus(unread, "bytes=0-31")
        result.putInt("range_after_eof", afterEof)
        result.putInt("first_video_range", firstVideo)
        result.putInt("first_subtitle_range", firstSubtitle)

        // A fresh route, starting near EOF, leaves the beginning outside the player buffer.
        val fresh = session.prepare(fileId)
        lateinit var player: ExoPlayer
        runOnMainSync {
            player = ExoPlayer.Builder(targetContext).build().apply {
                setMediaItem(MediaItem.fromUri(fresh.uri), 38_000)
                prepare()
            }
        }
        try {
            withTimeout(30.seconds) {
                while (true) {
                    var atEnd = false
                    runOnMainSync {
                        player.playerError?.let { throw it }
                        atEnd = player.playbackState == Player.STATE_READY && player.bufferedPosition >= player.duration
                    }
                    if (atEnd) break
                    delay(100)
                }
            }
            delay(35.seconds)
            runOnMainSync { player.seekTo(0); player.play() }
            val error = withTimeout(30.seconds) {
                while (true) {
                    var errorCode: Int? = null
                    var resumed = false
                    runOnMainSync {
                        errorCode = player.playerError?.errorCode
                        resumed = player.currentPosition > 1_000 && player.isPlaying
                    }
                    if (errorCode != null || resumed) return@withTimeout errorCode
                    delay(100)
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
            result.putInt("media3_seek_error", error ?: 0)
            check(afterEof == 206 && firstVideo == 206 && firstSubtitle == 206 && error == null) { "An owned stream expired" }
        } finally {
            runOnMainSync { player.release() }
        }

        session.releaseStream(video)
        session.releaseStream(video)
        session.releaseStream(unreadVideo)
        session.releaseStream(unread)
        check(streamStatus(video, "bytes=0-31") == 404)
        check(streamStatus(unreadVideo, "bytes=0-31") == 404)
        check(streamStatus(unread, "bytes=0-31") == 404)
        check(streamStatus(fresh, "bytes=0-31") == 206)
        result.putBoolean("explicit_release", true)
    }

    private fun streamStatus(stream: StreamHandle, range: String): Int {
        val connection = URI(stream.uri).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Range", range)
            connection.responseCode
        } finally { connection.disconnect() }
    }

    private suspend fun startFromSettings(result: Bundle) {
        val container = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container
        fun values(engine: EngineSettings) = mapOf(SettingKeys.ENGINE_MODE to "embedded",
            SettingKeys.ENGINE_CACHE to engine.cacheMiB.toString(), SettingKeys.ENGINE_PROFILE to engine.profile.name,
            SettingKeys.ENGINE_UPLOAD to engine.upload.toString())
        container.settings.setAll(values(EngineSettings(options.memoryCacheMiB, options.profile, options.upload)))
        try {
            val session = container.torrentEngine().open(
                TorrentLocator.Magnet(magnet, requireNotNull(InfoHash.fromMagnet(magnet))))
            try {
                val video = session.awaitMetadata(60.seconds).videoFiles.single()
                val connection = URI(session.prepare(video.id).uri).toURL().openConnection() as HttpURLConnection
                connection.setRequestProperty("Range", "bytes=0-65535")
                connection.connectTimeout = 15_000; connection.readTimeout = 30_000
                try { check(connection.responseCode == 206); check(connection.inputStream.use { it.readBytes().size } == 65_536) }
                finally { connection.disconnect() }
                result.putInt("cacheMiB", options.memoryCacheMiB)
                result.putBoolean("started_from_settings", true)
            } finally { session.close() }
        } finally { container.settings.setAll(values(EngineSettings())) }
    }

    private suspend fun runStatsUi(activity: ComponentActivity, result: Bundle) {
        val db = HistoryDatabase.open(targetContext, "embedded-stats-ui-probe.db")
        val main = Dispatchers.Main.immediate
        val uiScope = CoroutineScope(SupervisorJob() + main)
        try {
            val engine = EmbeddedTorrentEngine(targetContext, TorrentFileFetcher {
                FetchedTorrent.Metainfo(requireNotNull(TorrentMetainfo.parse(File("/data/local/tmp/a16.torrent").readBytes())))
            }) { options }
            val holder = TorrentSessionHolder(uiScope)
            val selection = TorrentSelection(uiScope, holder) { engine }
            val hash = requireNotNull(InfoHash.fromMagnet(magnet))
            val source = SourceCandidate(
                ProviderId("embedded-probe"), hash.hex, "Фикстура встроенного движка", listOf("probe"),
                TorrentLocator.Magnet(magnet, hash), null, 10_550_733L, 1, 1, Instant.EPOCH,
                null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
            )
            withContext(main) { selection.select(source) }
            val ready = withTimeout(60_000) { selection.state.first { it is TorrentSelectionState.Ready } } as TorrentSelectionState.Ready
            val media = MediaId.tmdb(MediaType.MOVIE, 999_999_099)
            val history = WatchHistory(db, Dispatchers.IO)
            val subtitles = SubtitleFetcher(OkHttpClient(), Dispatchers.IO, targetContext.cacheDir.resolve("stats-ui-subs"))
            val library = PlaybackLibrary(
                media, history,
                { MediaDetails(MediaSummary(media, "Фикстура встроенного движка", null, null, null, emptyList(), null, Artwork(null, null)), null, null, null, null, emptyList(), emptyList()) },
                { emptyList() }, { listOf(source) }, { null }, null, ProfileText(targetContext),
            )
            withContext(main) {
                activity.setContent {
                    PlasmaTheme {
                        PlaybackScreen(
                            ready,
                            PlaybackTarget(media, "Фикстура встроенного движка", SourceKey.torrent(hash, ready.file.id)),
                            history, subtitles, uiScope, selection, library,
                            AutoPickPreferences(), null, {}, {}, {},
                            engineLabel = "Встроенный движок",
                        )
                    }
                }
            }
            var foundTexts: List<String> = emptyList()
            for (step in 0 until 80) {
                if (step % 8 == 0) sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                val texts = collectTexts(uiAutomation.rootInActiveWindow)
                val hasSeeds = texts.any { it.contains("сид", ignoreCase = true) }
                val hasPeers = texts.any { it.contains("пир", ignoreCase = true) }
                if (hasSeeds && hasPeers) {
                    foundTexts = texts.filter {
                        it.contains("Буфер", ignoreCase = true) ||
                            it.contains("сид", ignoreCase = true) ||
                            it.contains("пир", ignoreCase = true) ||
                            it.contains("КБ/с", ignoreCase = true) ||
                            it.contains("МБ/с", ignoreCase = true)
                    }
                    break
                }
                delay(250)
            }
            check(foundTexts.any { it.contains("сид", ignoreCase = true) } && foundTexts.any { it.contains("пир", ignoreCase = true) }) {
                "Stats not visible in player HUD; visible texts=${collectTexts(uiAutomation.rootInActiveWindow)}"
            }
            val bitmap = checkNotNull(uiAutomation.takeScreenshot()) { "Screenshot failed" }
            val screenshot = File(targetContext.cacheDir, "embedded-stats-v2.png")
            FileOutputStream(screenshot).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            result.putString("screenshot", screenshot.absolutePath)
            result.putString("stats_ui_texts", foundTexts.joinToString(" | "))
            withContext(main) { selection.clear() }
        } finally {
            uiScope.cancel()
            db.close()
        }
    }

    private fun collectTexts(root: AccessibilityNodeInfo?): List<String> {
        if (root == null) return emptyList()
        val result = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo) {
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let(result::add)
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(result::add)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        walk(root)
        return result
    }
}

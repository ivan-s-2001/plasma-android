package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.plasmatv.core.model.source.FetchedTorrent
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.TorrentFileFetcher
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TorrentMetainfo
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentEngine
import app.plasmatv.engine.embedded.EmbeddedTorrentProfile
import app.plasmatv.engine.torrserver.TorrServerConfig
import app.plasmatv.engine.torrserver.TorrServerEngine
import app.plasmatv.tv.data.PlayerBuffer
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** Runs the same Media3 load control over both real engine adapters on the private bench fixture. */
@androidx.annotation.OptIn(UnstableApi::class)
class TorrentBufferingProbe : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle?) {
        args = requireNotNull(arguments)
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val activity = startActivitySync(
                Intent(targetContext, app.plasmatv.tv.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            try {
                runBlocking(Dispatchers.IO) { measure() }
            } finally {
                runOnMainSync { activity.finish() }
            }
            result.putString("bench", "ok")
            finish(Activity.RESULT_OK, result)
        } catch (error: Exception) {
            result.putString("bench", error.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun measure() {
        val metainfo = requireNotNull(TorrentMetainfo.parse(File("/data/local/tmp/buffering.torrent").readBytes()))
        val fetcher = TorrentFileFetcher { FetchedTorrent.Metainfo(metainfo) }
        val external = args.getString("torrServer")
        val engine = if (external != null) {
            TorrServerEngine(TorrServerConfig(external.toHttpUrl()), OkHttpClient(), torrentFiles = fetcher)
        } else {
            EmbeddedTorrentEngine(targetContext, fetcher) {
                EmbeddedEngineOptions(
                    port = 5700,
                    portMapping = false,
                    memoryCacheMiB = args.getString("cacheMiB", "256").toInt(),
                    profile = EmbeddedTorrentProfile.valueOf(args.getString("profile", "BALANCED")),
                )
            }
        }
        val started = now()
        val session = engine.open(TorrentLocator.TorrentFile(SecretUrl("http://localhost/buffering.torrent"), metainfo.infoHash))
        try {
            val metadata = session.awaitMetadata(60.seconds)
            val videos = metadata.videoFiles.sortedBy { it.path }
            require(videos.size == 1 || (videos.size == 2 && external == null))
            val stream = session.prepare(videos.first().id)
            Log.i(TAG, "open_ms=${now() - started} file_bytes=${stream.sizeBytes}")
            val received = AtomicLong()
            val seek = AtomicReference<SeekMeasurement?>()
            val listener = object : TransferListener {
                private var seekRequest: SeekMeasurement? = null

                override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
                override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) {
                    seekRequest = seek.get()?.takeIf { spec.position > stream.sizeBytes / 2 }
                    Log.i(TAG, "request_start,${now() - started},${spec.position},${spec.length}")
                }
                override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) {
                    received.addAndGet(count.toLong())
                    seekRequest?.let {
                        it.firstByte.compareAndSet(-1, now())
                        seekRequest = null
                    }
                }
                override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            }
            lateinit var player: ExoPlayer
            var firstReady = -1L
            var rebuffers = 0
            var stallStarted = -1L
            var stallTotal = 0L
            val durationMs = args.getString("seconds", "30").toLong() * 1000
            val playStarted = now()
            val playDeadline = playStarted + durationMs
            Log.i(TAG, "play_epoch_ms=${System.currentTimeMillis()}")
            runOnMainSync {
                val http = DefaultHttpDataSource.Factory()
                    .setDefaultRequestProperties(stream.requestHeaders.toMap())
                    .setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
                    .setTransferListener(listener)
                player = ExoPlayer.Builder(targetContext)
                    .setLoadControl(playerLoadControl(PlayerBuffer()))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                    .build()
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        val at = now()
                        if (at >= playDeadline) return
                        if (state == Player.STATE_READY) {
                            if (firstReady < 0) firstReady = at - playStarted
                            if (stallStarted >= 0) {
                                stallTotal += at - stallStarted
                                stallStarted = -1
                            }
                        }
                        if (state == Player.STATE_BUFFERING && firstReady >= 0) {
                            rebuffers++
                            stallStarted = at
                        }
                    }
                })
                player.setMediaItem(MediaItem.fromUri(stream.uri))
                player.prepare()
                player.playWhenReady = true
            }
            try {
                Log.i(TAG, "sample_ms,position_ms,buffer_ms,loading,http_total_bytes,peer_Bps,seeds,preloaded_bytes,state")
                var sampledPss = false
                while (now() < playDeadline) {
                    val stats = session.stats()
                    if (!sampledPss && now() - playStarted >= durationMs / 2) {
                        Log.i(TAG, "pss_kib=${Debug.getPss()}")
                        sampledPss = true
                    }
                    runOnMainSync {
                        player.playerError?.let { throw it }
                        Log.i(TAG, "${now() - playStarted},${player.currentPosition},${player.totalBufferedDuration}," +
                            "${player.isLoading},${received.get()},${stats.downloadSpeedBytesPerSecond}," +
                            "${stats.connectedSeeders},${stats.preloadedBytes},${player.playbackState}")
                    }
                    delay((playDeadline - now()).coerceIn(0, 1_000))
                }
                runOnMainSync {
                    val stallMs = stallTotal + if (stallStarted >= 0) playDeadline - stallStarted else 0
                    Log.i(TAG, "start_ms=$firstReady rebuffers=$rebuffers position_ms=${player.currentPosition}")
                    Log.i(TAG, "stall_ms=$stallMs")
                }
                val seekMs = args.getString("seekMs")?.toLong()
                if (seekMs != null) measureSeek(player, seek, seekMs)
                if (videos.size == 2) switchEpisode(player, session, stream, videos.last().id)
            } finally {
                runOnMainSync { player.release() }
            }
            if (videos.size == 1) {
                val far = 1536L * 1024 * 1024
                range(stream, far)
                range(stream, far)
                range(stream, 0)
            }
        } finally {
            session.close()
            Log.i(TAG, "session_closed=true")
        }
    }

    private suspend fun switchEpisode(
        player: ExoPlayer,
        session: TorrentSession,
        current: StreamHandle,
        nextId: TorrentFileId,
    ) {
        val started = now()
        runOnMainSync { player.stop() }
        session.releaseStream(current)
        val next = session.prepare(nextId)
        check(next.uri != current.uri)
        runOnMainSync {
            player.setMediaItem(MediaItem.fromUri(next.uri))
            player.prepare()
            player.playWhenReady = true
        }
        withTimeout(30.seconds) {
            var position = 0L
            while (position <= 0) {
                runOnMainSync {
                    player.playerError?.let { throw it }
                    if (player.isPlaying) position = player.currentPosition
                }
                if (position <= 0) delay(20)
            }
        }
        Log.i(TAG, "switch_ms=${now() - started}")
    }

    private suspend fun measureSeek(player: ExoPlayer, seek: AtomicReference<SeekMeasurement?>, position: Long) {
        lateinit var measurement: SeekMeasurement
        runOnMainSync {
            measurement = SeekMeasurement(now())
            seek.set(measurement)
            player.seekTo(position)
        }
        while (now() - measurement.started < 30_000) {
            var resumed = -1L
            runOnMainSync {
                player.playerError?.let { throw it }
                if (player.isPlaying && player.currentPosition > position) resumed = now()
            }
            val first = measurement.firstByte.get()
            if (resumed >= first && first >= measurement.started) {
                Log.i(TAG, "seek,$position,${first - measurement.started},${resumed - measurement.started}")
                return
            }
            delay(20)
        }
        error("Seek did not resume within 30 seconds")
    }

    private class SeekMeasurement(val started: Long, val firstByte: AtomicLong = AtomicLong(-1))

    private fun range(stream: StreamHandle, offset: Long) {
        val connection = URI(stream.uri).toURL().openConnection() as HttpURLConnection
        stream.requestHeaders.toMap().forEach { (name, value) -> connection.setRequestProperty(name, value) }
        val size = 1024 * 1024
        connection.setRequestProperty("Range", "bytes=$offset-${offset + size - 1}")
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        val start = now()
        try {
            check(connection.responseCode == 206)
            connection.inputStream.use { input ->
                check(input.read() >= 0)
                val first = now() - start
                val total = 1 + input.readBytes().size
                check(total == size)
                Log.i(TAG, "range,$offset,$first,${now() - start},$total")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val TAG = "TorrentBufferBench"
    }
}

package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays synthetic fixtures through the production [PlaybackRenderers] on a real SurfaceView.
 * Reports the chosen decoders, rendered/dropped frames, process CPU and a seek check.
 * Synthetic HTTP fixtures or a local file in the app's private directory. Avoid private stream URLs.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class SoftwareVideoProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        val report = StringBuilder()
        try {
            val urls = requireNotNull(args.getString("urls")) { "urls argument" }.split(',').filter { it.isNotBlank() }
            val seconds = args.getString("seconds")?.toLong() ?: 15L
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)
                ?: requireNotNull(targetContext.packageManager.getLaunchIntentForPackage(targetContext.packageName))
            val activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val surfaceReady = CountDownLatch(1)
            lateinit var view: SurfaceView
            runOnMainSync {
                view = SurfaceView(activity)
                view.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = surfaceReady.countDown()
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                })
                activity.addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            check(surfaceReady.await(10, TimeUnit.SECONDS)) { "surface" }
            report.append("softwareVideo=${isSoftwareVideoAvailable()} hevc=${softwareVideoSupports("video/hevc")} avc=${softwareVideoSupports("video/avc")} mpeg4=${softwareVideoSupports("video/mp4v-es")} vc1=${softwareVideoSupports("video/wvc1")} mjpeg=${softwareVideoSupports("video/mjpeg")} cores=${Runtime.getRuntime().availableProcessors()}\n")
            urls.forEach { url ->
                val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
                report.append(probe(name, url, seconds, view)).append('\n')
            }
            result.putString("stream", report.toString())
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", report.toString() + "Probe failed: ${e.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun probe(name: String, url: String, seconds: Long, view: SurfaceView): String {
        lateinit var player: ExoPlayer
        var videoDecoder = "-"
        var audioDecoder = "-"
        var error: PlaybackException? = null
        val ready = CountDownLatch(1)
        val adjustments = PlaybackAudioAdjustments()
        val verifyAudioDelay = args.getString("verifyAudioDelay") == "true"
        val frameClockDeltaUs = AtomicLong()
        runOnMainSync {
            val excluded = if (args.getString("forceSoftwareAv1") == "true") {
                MediaCodecSelector.DEFAULT.getDecoderInfos("video/av01", false, false).map { it.name }.toSet()
            } else emptySet()
            player = ExoPlayer.Builder(targetContext,
                PlaybackRenderers(targetContext, systemAudio = false, excluded, audioAdjustments = adjustments))
                .setMediaSourceFactory(DefaultMediaSourceFactory(
                    DefaultDataSource.Factory(targetContext, DeferredOpenDataSource.Factory(DefaultHttpDataSource.Factory())),
                    PlaybackExtractors(targetContext, forceBaseLayer = false),
                ).setLoadErrorHandlingPolicy(StreamLoadPolicy()))
                .build()
            if (verifyAudioDelay) {
                player.setVideoFrameMetadataListener { presentationTimeUs, releaseTimeNs, _, _ ->
                    frameClockDeltaUs.set(presentationTimeUs - releaseTimeNs / 1_000)
                }
            }
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { videoDecoder = safeCodecToken(decoderName) }
                override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audioDecoder = safeCodecToken(decoderName) }
            })
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) ready.countDown() }
                override fun onPlayerError(e: PlaybackException) { error = e; ready.countDown() }
            })
            player.setVideoSurfaceView(view)
            player.setMediaItem(MediaItem.fromUri(url))
            player.playWhenReady = true
            player.prepare()
        }
        try {
            if (!ready.await(30, TimeUnit.SECONDS)) return "$name: timeout before READY"
            error?.let { return "$name: error\n${playbackFailureDetails(it, audioDecoder, videoDecoder)}" }
            val delayResult = if (verifyAudioDelay) verifyAudioDelay(adjustments, frameClockDeltaUs) else ""
            val cpu0 = Process.getElapsedCpuTime()
            val wall0 = SystemClock.elapsedRealtime()
            Thread.sleep(seconds * 1000)
            val cpuPercent = (Process.getElapsedCpuTime() - cpu0) * 100 / (SystemClock.elapsedRealtime() - wall0)
            var line = ""
            var renderedBeforeSeek = 0
            runOnMainSync {
                val v = player.videoDecoderCounters?.apply { ensureUpdated() }
                renderedBeforeSeek = v?.renderedOutputBufferCount ?: 0
                val videoFormat = player.videoFormat
                line = "$name: video=$videoDecoder mime=${safeCodecToken(videoFormat?.sampleMimeType)} " +
                    "codecs=${safeCodecToken(videoFormat?.codecs)} audio=$audioDecoder rendered=${v?.renderedOutputBufferCount} dropped=${v?.droppedBufferCount} " +
                    "maxConsecutiveDropped=${v?.maxConsecutiveDroppedBufferCount} skipped=${v?.skippedOutputBufferCount} cpu=${cpuPercent}% of one core " +
                    "pos=${player.currentPosition}ms"
                if (args.getString("switchAudio") == "true") {
                    val audio = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    check(audio.size == 2) { "Expected two audio tracks, got ${audio.size}" }
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(audio[1].mediaTrackGroup, 0)).build()
                }
                player.seekTo(args.getString("seekMs")?.toLong() ?: (player.duration.coerceAtLeast(0) / 2))
            }
            Thread.sleep(5_000)
            runOnMainSync {
                val v = player.videoDecoderCounters?.apply { ensureUpdated() }
                line += " | afterSeek pos=${player.currentPosition}ms state=${player.playbackState} renderedDelta=${(v?.renderedOutputBufferCount ?: 0) - renderedBeforeSeek}"
                val audioCounters = player.audioDecoderCounters?.apply { ensureUpdated() }
                line += " audioRate=${player.audioFormat?.sampleRate} audioOutput=${audioCounters?.renderedOutputBufferCount}"
                error?.let { line += " error=${it.errorCode}" }
            }
            return line + delayResult
        } finally {
            runOnMainSync { player.release() }
        }
    }

    private fun verifyAudioDelay(adjustments: PlaybackAudioAdjustments, frameClockDeltaUs: AtomicLong): String {
        // Compare scheduled frame time versus media time while the audio clock runs continuously.
        fun sample(delayMs: Int): Long {
            runOnMainSync { adjustments.setDelay(delayMs) }
            Thread.sleep(1_500)
            val frames = List(10) { Thread.sleep(50); frameClockDeltaUs.get() }
            check(frames.all { it != 0L } && frames.toSet().size >= 3) { "Video frame scheduling stopped" }
            return frames.sorted()[frames.size / 2]
        }
        val baseline = sample(0)
        val positiveMs = (sample(250) - baseline) / 1_000
        val negativeMs = (sample(-250) - baseline) / 1_000
        check(positiveMs in 200..300 && negativeMs in -300..-200) {
            "Expected ±250 ms, observed +$positiveMs and $negativeMs ms"
        }
        return " | A/V offset +$positiveMs / $negativeMs ms"
    }
}

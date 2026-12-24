package app.plasmatv.tv.playback

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Player

internal enum class PositionSave(val ended: Boolean, val flush: Boolean) {
    PERIODIC(ended = false, flush = false),
    CHECKPOINT(ended = false, flush = true),
    FINISHED(ended = true, flush = true),
}

internal class PlaybackPositionEvents(private val persist: (PositionSave) -> Unit) {
    fun tick() = persist(PositionSave.PERIODIC)

    fun playWhenReadyChanged(playWhenReady: Boolean, state: Int) {
        if (!playWhenReady && state != Player.STATE_ENDED) persist(PositionSave.CHECKPOINT)
    }

    fun playbackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) persist(PositionSave.FINISHED)
    }

    fun stopped(state: Int) =
        persist(if (state == Player.STATE_ENDED) PositionSave.FINISHED else PositionSave.CHECKPOINT)
}

internal fun playbackLifecycleObserver(start: () -> Unit, stop: () -> Unit) =
    LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> start()
            Lifecycle.Event.ON_STOP -> stop()
            else -> Unit
        }
    }

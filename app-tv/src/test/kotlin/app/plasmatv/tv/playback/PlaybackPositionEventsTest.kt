package app.plasmatv.tv.playback

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class PlaybackPositionEventsTest {
    private val saves = mutableListOf<PositionSave>()
    private val events = PlaybackPositionEvents { saves += it }

    @Test fun `pausing releases the position held by the periodic save`() {
        events.tick()
        events.playWhenReadyChanged(true, Player.STATE_READY)
        events.playWhenReadyChanged(false, Player.STATE_READY)
        assertReleased(ended = false)
    }

    @Test fun `stopping releases the position held by the periodic save`() {
        events.tick()
        events.stopped(Player.STATE_READY)
        assertReleased(ended = false)
    }

    @Test fun `leaving the foreground stops playback and releases the position`() {
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = error("The observer only uses the event")
        }
        val observer = playbackLifecycleObserver(start = { error("ON_STOP cannot start playback") },
            stop = { events.stopped(Player.STATE_READY) })
        events.tick()
        observer.onStateChanged(owner, Lifecycle.Event.ON_STOP)
        assertReleased(ended = false)
    }

    @Test fun `the final frame releases the position as completed`() {
        events.tick()
        events.playbackStateChanged(Player.STATE_READY)
        events.playbackStateChanged(Player.STATE_ENDED)
        events.playWhenReadyChanged(false, Player.STATE_ENDED)
        assertReleased(ended = true)
    }

    private fun assertReleased(ended: Boolean) {
        assertEquals(2, saves.size)
        assertFalse(saves.first().flush)
        assertFalse(saves.first().ended)
        assertTrue(saves.last().flush)
        assertEquals(ended, saves.last().ended)
    }
}

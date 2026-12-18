package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackCommandsTest {
    @Test fun subtitlesOffFixtureDecodesNullTrack() {
        val path = "remote-web/fixtures/v1/commands/playback.command.subtitles-off.request.json"
        val file = listOf(java.io.File(path), java.io.File("../$path")).first { it.exists() }
        val command = (ProtocolCodec.decodeCommand(file.readText()) as CommandDecode.Valid).command
        assertEquals(PlaybackAction.subtitles, (command.args as PlaybackCommandArgs).action)
        assertNull((command.args as PlaybackCommandArgs).trackId)
    }
    @Test fun staleSessionCannotPauseOrStopNewPlayback() {
        val args = PlaybackCommandArgs("old", PlaybackAction.pause)
        try { validatePlaybackCommand(args, "new", true); fail("expected stale session") }
        catch (failure: RemoteFailure) { assertEquals(ErrorCode.STALE_PLAYBACK_SESSION, failure.error.code) }
    }
    @Test fun stopRequiresConfirmationButPauseDoesNot() {
        validatePlaybackCommand(PlaybackCommandArgs("session", PlaybackAction.pause), "session", false)
        try { validatePlaybackCommand(PlaybackCommandArgs("session", PlaybackAction.stop), "session", false); fail("expected confirmation") }
        catch (failure: RemoteFailure) { assertEquals(ErrorCode.CONFIRMATION_REQUIRED, failure.error.code) }
    }
    @Test fun phoneLaunchTakesNameAndBackdropFromTheCatalogue() {
        val catalogue = app.plasmatv.core.model.media.MediaSummary(mediaId("tmdb:tv:123"), "Из каталога", null, null, null,
            emptyList(), null, app.plasmatv.core.model.media.Artwork(null, "https://image.example/catalogue.jpg"))
        assertEquals("Из каталога" to "https://image.example/catalogue.jpg", playingTitle(null, null, catalogue))
        assertEquals("Свой" to "https://image.example/own.jpg", playingTitle("Свой", "https://image.example/own.jpg", catalogue))
        assertEquals(null to null, playingTitle(" ", null, null))
        // The player's own address is filtered like any other.
        assertNull(playingTitle("Свой", "https://user:fixture@image.example/own.jpg", null).second)
    }
    @Test fun relativeSeekClampsAndCannotOverflow() {
        assertEquals(0, relativePosition(100, -1000, 500))
        assertEquals(500, relativePosition(100, Long.MAX_VALUE, 500))
        assertEquals(150, relativePosition(100, 50, 500))
    }
}

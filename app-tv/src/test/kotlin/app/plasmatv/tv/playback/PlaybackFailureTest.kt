package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackFailureTest {
    @Test fun rejectsPrivateStrings() {
        listOf("https://private.example/a?token=secret", "Bearer secret", "decoder\nsecret", "a".repeat(121)).forEach {
            assertEquals("unknown", safeCodecToken(it))
        }
    }
    @Test fun retainsCodecIdentifiers() {
        assertEquals("c2.goldfish.hevc.decoder", safeCodecToken("c2.goldfish.hevc.decoder"))
        assertEquals("mp4a.40.2", safeCodecToken("mp4a.40.2"))
    }
}

class StreamErrorMessageTest {
    private val bad = androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS

    @org.junit.Test fun `http status selects the advice`() {
        org.junit.Assert.assertTrue(playbackErrorMessage(bad, 401).contains("логин"))
        org.junit.Assert.assertTrue(playbackErrorMessage(bad, 404).contains("Откройте раздачу заново"))
        org.junit.Assert.assertTrue(playbackErrorMessage(bad, 503).contains("код 503"))
        org.junit.Assert.assertTrue(playbackErrorMessage(bad, null).contains("отклонил"))
    }

    @org.junit.Test fun `retry backoff stays bounded`() {
        org.junit.Assert.assertEquals(1_000L, StreamLoadPolicy.retryDelayMs(0))
        org.junit.Assert.assertEquals(6_000L, minOf(StreamLoadPolicy.retryDelayMs(9), StreamLoadPolicy.MAX_DELAY_MS))
        val total = (1..StreamLoadPolicy.MAX_RETRIES).sumOf { minOf(StreamLoadPolicy.retryDelayMs(it), StreamLoadPolicy.MAX_DELAY_MS) }
        org.junit.Assert.assertTrue(total in 30_000..50_000)
    }
}

class PlaybackFailureActionTest {
    @Test fun `focus goes to the action that helps`() {
        val decoding = androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        val bad = androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        val network = androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertEquals(PlaybackErrorAction.OTHER_FILE, playbackFailure(decoding, null, "").action)
        assertEquals(PlaybackErrorAction.SOURCES, playbackFailure(bad, 410, "").action)
        assertEquals(PlaybackErrorAction.RETRY, playbackFailure(bad, 503, "").action)
        assertEquals(PlaybackErrorAction.RETRY, playbackFailure(network, null, "").action)
    }

    @Test fun `details stay out of the visible message`() {
        val f = playbackFailure(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED, null, "Видеодекодер · код 4001")
        assertFalse(f.message.contains("Видеодекодер"))
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED, f.code)
        assertTrue(f.title.isNotBlank())
    }
}

class MissingVideoTest {
    @Test fun `waits for extraction and distinguishes absent video from unsupported video`() {
        val audio = androidx.media3.common.C.TRACK_TYPE_AUDIO
        val video = androidx.media3.common.C.TRACK_TYPE_VIDEO
        assertNull(missingVideoFailure(false, emptyList()))
        assertNull(missingVideoFailure(false, listOf(audio)))
        assertNull(missingVideoFailure(true, listOf(video)))
        assertNull(missingVideoFailure(true, listOf(audio, video)))
        for (types in listOf(emptyList(), listOf(audio))) {
            val failure = missingVideoFailure(true, types)!!
            assertEquals("В файле нет видео", failure.title)
            assertEquals(NO_VIDEO, failure.code)
            assertEquals(PlaybackErrorAction.SOURCES, failure.action)
        }
    }
}

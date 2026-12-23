package app.plasmatv.tv.ui.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionTest {
    private class FakeRecognizer : Recognizer {
        var listener: Recognizer.Listener? = null
        var language: String? = null
        var stopped = false
        var destroyed = false
        override fun start(language: String, listener: Recognizer.Listener) { this.language = language; this.listener = listener }
        override fun stop() { stopped = true }
        override fun destroy() { destroyed = true }
    }

    private val created = mutableListOf<FakeRecognizer>()
    private val texts = mutableListOf<String>()
    private fun session(available: Boolean = true) =
        VoiceSession("ru-RU", { if (available) FakeRecognizer().also(created::add) else null }, texts::add)

    @Test fun listensShowsPartialAndDeliversTheResult() {
        val s = session()
        s.start()
        assertEquals(VoiceState.Listening(""), s.state.value)
        assertEquals("ru-RU", created.single().language)
        created.single().listener!!.onPartial("интер")
        assertEquals(VoiceState.Listening("интер"), s.state.value)
        created.single().listener!!.onResult(" интерстеллар ")
        assertEquals(listOf("интерстеллар"), texts)
        assertEquals(VoiceState.Idle, s.state.value)
        assertTrue("recognizer released after the result", created.single().destroyed)
    }

    @Test fun errorsBecomeMessages() {
        for (error in listOf(VoiceError.Silence, VoiceError.Network, VoiceError.NoMatch)) {
            val s = session()
            s.start()
            created.last().listener!!.onError(error)
            assertEquals(VoiceState.Failed(error), s.state.value)
            assertTrue(created.last().destroyed)
        }
        assertTrue(texts.isEmpty())
    }

    @Test fun emptyResultIsNoMatch() {
        val s = session()
        s.start()
        created.single().listener!!.onResult("  ")
        assertEquals(VoiceState.Failed(VoiceError.NoMatch), s.state.value)
    }

    @Test fun backCancelsAndLateCallbacksAreIgnored() {
        val s = session()
        s.start()
        val r = created.single()
        s.cancel()
        assertEquals(VoiceState.Idle, s.state.value)
        assertTrue(r.destroyed)
        r.listener!!.onResult("поздно")
        r.listener!!.onError(VoiceError.Other)
        assertTrue(texts.isEmpty())
        assertEquals(VoiceState.Idle, s.state.value)
    }

    @Test fun secondPressStopsListening() {
        val s = session()
        s.start()
        s.start() // no second recognizer while one listens
        assertEquals(1, created.size)
        s.stop()
        assertTrue(created.single().stopped)
    }

    @Test fun releaseOnStopFreesTheMicrophone() {
        val s = session()
        s.start()
        s.release()
        assertTrue(created.single().destroyed)
        assertEquals(VoiceState.Idle, s.state.value)
    }

    @Test fun noRecognizerAndRefusedPermission() {
        val s = session(available = false)
        s.start()
        assertEquals(VoiceState.Failed(VoiceError.Unavailable), s.state.value)
        val p = session()
        p.fail(VoiceError.Permission)
        assertEquals(VoiceState.Failed(VoiceError.Permission), p.state.value)
        assertTrue("a refusal never starts the recognizer", created.isEmpty())
        p.dismissError()
        assertEquals(VoiceState.Idle, p.state.value)
    }

    @Test fun platformCodes() {
        assertEquals(VoiceError.Silence, voiceErrorOf(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(VoiceError.NoMatch, voiceErrorOf(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(VoiceError.Network, voiceErrorOf(android.speech.SpeechRecognizer.ERROR_NETWORK))
        assertEquals(VoiceError.Permission, voiceErrorOf(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(VoiceError.Other, voiceErrorOf(999))
    }
}

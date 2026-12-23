package app.plasmatv.tv.ui.catalog

import androidx.annotation.StringRes
import app.plasmatv.tv.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why voice input ended without text (18-design-system.md, section 14). */
enum class VoiceError(@StringRes val text: Int) {
    Silence(R.string.voice_silence),
    NoMatch(R.string.voice_no_match),
    Network(R.string.voice_network),
    Busy(R.string.voice_busy),
    Permission(R.string.voice_permission),
    Unavailable(R.string.voice_unavailable),
    Other(R.string.voice_other),
}

sealed interface VoiceState {
    data object Idle : VoiceState
    /** Microphone is open; [partial] is the text heard so far (empty before the first words). */
    data class Listening(val partial: String = "") : VoiceState
    data class Failed(val error: VoiceError) : VoiceState
}

/**
 * One platform recognizer, created per session and destroyed when it ends. Implementations are
 * main-thread only (Android [android.speech.SpeechRecognizer] requires it).
 */
interface Recognizer {
    fun start(language: String, listener: Listener)
    /** Stop listening and deliver the final result. */
    fun stop()
    /** Release everything; no callback arrives after this. */
    fun destroy()

    interface Listener {
        fun onPartial(text: String)
        fun onResult(text: String?)
        fun onError(error: VoiceError)
    }
}

/**
 * Voice input state machine, independent of Android: Idle → Listening(partial…) → result or
 * Failed. Every end of a session (result, error, cancel, [release]) destroys the recognizer, and
 * callbacks of a destroyed one are ignored. Main thread only, like the recognizer.
 */
class VoiceSession(
    private val language: String,
    private val factory: () -> Recognizer?,
    private val onText: (String) -> Unit,
) {
    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()
    private var recognizer: Recognizer? = null

    val listening: Boolean get() = _state.value is VoiceState.Listening

    fun start() {
        if (recognizer != null) return
        val created = factory() ?: run { _state.value = VoiceState.Failed(VoiceError.Unavailable); return }
        recognizer = created
        _state.value = VoiceState.Listening()
        created.start(language, object : Recognizer.Listener {
            override fun onPartial(text: String) {
                if (recognizer === created && text.isNotBlank()) _state.value = VoiceState.Listening(text.trim())
            }
            override fun onResult(text: String?) {
                if (recognizer !== created) return
                finish()
                val clean = text?.trim().orEmpty()
                if (clean.isEmpty()) _state.value = VoiceState.Failed(VoiceError.NoMatch)
                else { _state.value = VoiceState.Idle; onText(clean) }
            }
            override fun onError(error: VoiceError) {
                if (recognizer !== created) return
                finish()
                _state.value = VoiceState.Failed(error)
            }
        })
    }

    /** Second press of the microphone: stop listening, the final result still arrives. */
    fun stop() { recognizer?.stop() }

    /** Back while listening: nothing is inserted. */
    fun cancel() {
        finish()
        _state.value = VoiceState.Idle
    }

    /** Permission refused: a message, no new request until the user presses the microphone again. */
    fun fail(error: VoiceError) {
        finish()
        _state.value = VoiceState.Failed(error)
    }

    /** Leaving the screen or onStop: the microphone is released, a pending session is dropped. */
    fun release() {
        if (recognizer == null) return
        finish()
        _state.value = VoiceState.Idle
    }

    fun dismissError() { if (_state.value is VoiceState.Failed) _state.value = VoiceState.Idle }

    private fun finish() {
        val current = recognizer ?: return
        recognizer = null
        current.destroy()
    }
}

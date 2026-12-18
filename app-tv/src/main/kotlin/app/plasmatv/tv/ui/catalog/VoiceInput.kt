package app.plasmatv.tv.ui.catalog

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.plasmatv.design.LocalUiLanguage

/** Platform [SpeechRecognizer] behind [Recognizer]. Created and destroyed on the main thread. */
private class AndroidRecognizer(context: Context) : Recognizer {
    private val recognizer = SpeechRecognizer.createSpeechRecognizer(context)

    override fun start(language: String, listener: Recognizer.Listener) {
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) { first(partialResults)?.let(listener::onPartial) }
            override fun onResults(results: Bundle?) = listener.onResult(first(results))
            override fun onError(error: Int) = listener.onError(voiceErrorOf(error))
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
    }

    override fun stop() = recognizer.stopListening()

    override fun destroy() {
        recognizer.setRecognitionListener(null)
        recognizer.cancel()
        recognizer.destroy()
    }

    private fun first(bundle: Bundle?) = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
}

/** Platform error codes in plain words. */
internal fun voiceErrorOf(code: Int): VoiceError = when (code) {
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceError.Silence
    SpeechRecognizer.ERROR_NO_MATCH -> VoiceError.NoMatch
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, SERVER_DISCONNECTED -> VoiceError.Network
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_AUDIO, TOO_MANY_REQUESTS -> VoiceError.Busy
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceError.Permission
    LANGUAGE_UNAVAILABLE, LANGUAGE_NOT_SUPPORTED -> VoiceError.Unavailable
    else -> VoiceError.Other
}

// Codes added after API 28 (minSdk); the values are fixed platform constants.
private const val TOO_MANY_REQUESTS = 10
private const val SERVER_DISCONNECTED = 11
private const val LANGUAGE_NOT_SUPPORTED = 12
private const val LANGUAGE_UNAVAILABLE = 13

/**
 * Voice input for one screen. Null when the device has no recognizer. The permission is asked only
 * when the user presses the microphone; a refusal is a message,
 * never a repeated request. The recognizer lives only while listening and is released when the
 * screen leaves the composition or the activity stops.
 */
@Composable
fun rememberVoiceSession(onText: (String) -> Unit): VoiceSession? {
    val context = LocalContext.current
    val available = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    if (!available) return null
    val currentOnText by rememberUpdatedState(onText)
    // Recognition follows the interface language of the profile.
    val language = LocalUiLanguage.current
    val session = remember(context, language) {
        VoiceSession(language, { runCatching { AndroidRecognizer(context) }.getOrNull() }, { currentOnText(it) })
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) session.release() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); session.release() }
    }
    return session
}

/** Microphone press: stop if listening, otherwise start (asking for the permission first if needed). */
@Composable
fun rememberVoiceToggle(session: VoiceSession?): (() -> Unit)? {
    session ?: return null
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) session.start() else session.fail(VoiceError.Permission)
    }
    return remember(session, permission) {
        {
            when {
                session.listening -> session.stop()
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> session.start()
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}

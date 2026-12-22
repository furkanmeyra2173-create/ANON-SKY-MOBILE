package com.anon.sky.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Multilingual speech capture.
 *
 * Language detection/switching is requested from the device speech provider.
 * Actual language coverage depends on the installed recognition service and models.
 */
class VoiceAgentController(
    context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onPartialResult: (String) -> Unit,
    private val onFinalResult: (String, String?) -> Unit,
    private val onLanguageDetected: (String) -> Unit,
    private val onError: (String) -> Unit
) : RecognitionListener {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var detectedLanguage: String? = null

    val isAvailable: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening() {
        if (!isAvailable) {
            onError("No speech recognition service is available on this device.")
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).also {
                it.setRecognitionListener(this)
            }
        }
        detectedLanguage = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Do not force Turkish or the device locale: let the provider identify the spoken language.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (Build.VERSION.SDK_INT >= 34) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, "balanced")
            }
        }
        try {
            recognizer?.startListening(intent)
        } catch (error: Exception) {
            onError(error.localizedMessage ?: "Could not start microphone.")
        }
    }

    fun stopListening() {
        recognizer?.stopListening()
    }

    fun destroy() {
        recognizer?.destroy()
        recognizer = null
    }

    override fun onReadyForSpeech(params: Bundle?) = onListeningChanged(true)
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() = onListeningChanged(false)

    override fun onLanguageDetection(results: Bundle) {
        if (Build.VERSION.SDK_INT >= 34) {
            val language = results.getString(SpeechRecognizer.DETECTED_LANGUAGE)
            if (!language.isNullOrBlank()) {
                detectedLanguage = language
                onLanguageDetected(language)
            }
        }
    }

    override fun onError(error: Int) {
        onListeningChanged(false)
        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio capture failed."
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognition could not start."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "The speech provider may require an internet connection."
            SpeechRecognizer.ERROR_NO_MATCH -> "Speech was not understood. Please try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech service is busy. Try again shortly."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech was detected."
            else -> "Speech recognition error ($error)."
        }
        onError(message)
    }

    override fun onResults(results: Bundle?) {
        onListeningChanged(false)
        val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (best.isNotBlank()) onFinalResult(best, detectedLanguage)
        else onError("No recognizable speech was detected.")
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (partial.isNotBlank()) onPartialResult(partial)
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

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
 * [onError] delivers both the readable message and the raw [SpeechRecognizer] error code so
 * the microphone session can tell silence apart from real failures.
 */
class VoiceAgentController(
    context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onPartialResult: (String) -> Unit,
    private val onFinalResult: (String, String?) -> Unit,
    private val onLanguageDetected: (String) -> Unit,
    private val onError: (String, Int) -> Unit
) : RecognitionListener {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var detectedLanguage: String? = null
    private var active = false
    private var cancelled = false

    val isAvailable: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    val isListening: Boolean
        get() = active

    fun startListening() {
        if (active) return
        if (!isAvailable) {
            onError("Bu cihazda konuşma tanıma servisi yok.", SpeechRecognizer.ERROR_CLIENT)
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).also {
                it.setRecognitionListener(this)
            }
        }
        detectedLanguage = null
        cancelled = false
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
            active = true
        } catch (error: Exception) {
            active = false
            onError(error.localizedMessage ?: "Mikrofon başlatılamadı.", SpeechRecognizer.ERROR_CLIENT)
        }
    }

    fun stopListening() {
        recognizer?.stopListening()
    }

    /** Stops capture and drops the current utterance without delivering a final result. */
    fun cancelListening() {
        if (!active) return
        cancelled = true
        active = false
        runCatching { recognizer?.cancel() }
        onListeningChanged(false)
    }

    fun destroy() {
        active = false
        cancelled = false
        runCatching { recognizer?.destroy() }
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
        active = false
        if (cancelled) {
            cancelled = false
            onListeningChanged(false)
            return
        }
        onListeningChanged(false)
        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Ses kaydı kesildi. Mikrofon başka bir uygulama veya arama tarafından kullanılıyor olabilir."
            SpeechRecognizer.ERROR_CLIENT -> "Konuşma tanıma başlatılamadı."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon izni gerekli."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Konuşma servisi ağ bağlantısı istiyor olabilir."
            SpeechRecognizer.ERROR_NO_MATCH -> "Konuşma anlaşılamadı."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Konuşma servisi meşgul."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Ses algılanmadı."
            else -> "Konuşma tanıma hatası ($error)."
        }
        onError(message, error)
    }

    override fun onResults(results: Bundle?) {
        active = false
        if (cancelled) {
            cancelled = false
            onListeningChanged(false)
            return
        }
        onListeningChanged(false)
        val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (best.isNotBlank()) onFinalResult(best, detectedLanguage)
        else onError("Konuşma anlaşılamadı.", SpeechRecognizer.ERROR_NO_MATCH)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (partial.isNotBlank()) onPartialResult(partial)
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

package com.anon.sky.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Speech-to-text foundation for the voice-first agent.
 * This class only captures speech; it does not pretend to run an AI task.
 */
class VoiceAgentController(
    context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onPartialResult: (String) -> Unit,
    private val onFinalResult: (String) -> Unit,
    private val onError: (String) -> Unit
) : RecognitionListener {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    val isAvailable: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening() {
        if (!isAvailable) {
            onError("Bu cihazda konuşma tanıma servisi bulunamadı.")
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).also {
                it.setRecognitionListener(this)
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            recognizer?.startListening(intent)
        } catch (error: Exception) {
            onError(error.localizedMessage ?: "Mikrofon başlatılamadı.")
        }
    }

    fun stopListening() {
        recognizer?.stopListening()
    }

    fun destroy() {
        listening = false
        recognizer?.destroy()
        recognizer = null
    }

    override fun onReadyForSpeech(params: Bundle?) {
        listening = true
        onListeningChanged(true)
    }

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        listening = false
        onListeningChanged(false)
    }

    override fun onError(error: Int) {
        listening = false
        onListeningChanged(false)
        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Ses kaydı alınamadı."
            SpeechRecognizer.ERROR_CLIENT -> "Konuşma tanıma işlemi başlatılamadı."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon izni gerekli."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Konuşma tanıma servisi için ağ bağlantısı gerekli olabilir."
            SpeechRecognizer.ERROR_NO_MATCH -> "Konuşma anlaşılamadı. Tekrar deneyebilirsin."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Konuşma servisi meşgul. Biraz sonra dene."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Ses algılanmadı."
            else -> "Konuşma tanıma hatası ($error)."
        }
        onError(message)
    }

    override fun onResults(results: Bundle?) {
        listening = false
        onListeningChanged(false)
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val best = matches?.firstOrNull()?.trim().orEmpty()
        if (best.isNotBlank()) onFinalResult(best)
        else onError("Anlaşılır bir komut algılanmadı.")
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val partial = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()
        if (partial.isNotBlank()) onPartialResult(partial)
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

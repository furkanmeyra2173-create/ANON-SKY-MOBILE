package com.anon.sky.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Multilingual speech output. The latest response is queued if TTS is still initializing.
 */
class VoiceResponseEngine(
    context: Context,
    private val onReady: (Boolean) -> Unit = {}
) : TextToSpeech.OnInitListener {

    private val tts = TextToSpeech(context.applicationContext, this)
    private var initialized = false
    private var pendingSpeech: Pair<String, String?>? = null

    override fun onInit(status: Int) {
        initialized = status == TextToSpeech.SUCCESS
        onReady(initialized)
        if (initialized) {
            pendingSpeech?.let { (text, languageTag) -> speakNow(text, languageTag) }
            pendingSpeech = null
        }
    }

    fun speak(text: String, languageTag: String?) {
        if (text.isBlank()) return
        if (!initialized) {
            pendingSpeech = text to languageTag
            return
        }
        speakNow(text, languageTag)
    }

    private fun speakNow(text: String, languageTag: String?) {
        val requestedLocale = languageTag
            ?.takeIf { it.isNotBlank() && it != "und" }
            ?.let(Locale::forLanguageTag)
            ?: Locale.getDefault()
        val languageResult = tts.setLanguage(requestedLocale)
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
            languageResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            tts.setLanguage(Locale.getDefault())
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "anon-sky-agent-response")
    }

    fun stop() {
        pendingSpeech = null
        tts.stop()
    }

    fun shutdown() {
        pendingSpeech = null
        tts.stop()
        tts.shutdown()
    }
}

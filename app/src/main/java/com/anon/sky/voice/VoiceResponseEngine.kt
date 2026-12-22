package com.anon.sky.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Text-to-speech output for agent responses.
 * Pass the BCP-47 language detected from the user's current utterance.
 */
class VoiceResponseEngine(
    context: Context,
    private val onReady: (Boolean) -> Unit = {}
) : TextToSpeech.OnInitListener {

    private val tts = TextToSpeech(context.applicationContext, this)
    private var initialized = false

    override fun onInit(status: Int) {
        initialized = status == TextToSpeech.SUCCESS
        onReady(initialized)
    }

    fun speak(text: String, languageTag: String?) {
        if (!initialized || text.isBlank()) return
        val locale = if (languageTag.isNullOrBlank()) Locale.getDefault() else Locale.forLanguageTag(languageTag)
        val languageResult = tts.setLanguage(locale)
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
            languageResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            tts.setLanguage(Locale.getDefault())
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "anon-sky-agent-response")
    }

    fun stop() {
        tts.stop()
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }
}

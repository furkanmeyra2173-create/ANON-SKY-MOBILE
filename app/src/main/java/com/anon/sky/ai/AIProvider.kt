package com.anon.sky.ai

enum class AIProvider(
    val title: String,
    val defaultModel: String,
    val keyHint: String
) {
    GEMINI("Gemini", "gemini-2.5-flash", "AIza..."),
    OPENAI("OpenAI", "gpt-4.1-mini", "sk-..."),
    GROK("Grok", "grok-3-mini", "xai-...");

    val supportsVision: Boolean get() = this != GROK

    companion object {
        fun fromName(value: String?): AIProvider =
            entries.firstOrNull { it.name == value } ?: GEMINI
    }
}

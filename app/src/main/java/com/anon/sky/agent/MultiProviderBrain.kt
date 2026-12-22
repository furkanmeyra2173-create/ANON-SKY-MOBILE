package com.anon.sky.agent

import com.anon.sky.voice.AgentLanguagePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MultiProviderBrain(
    private val keyStore: ProviderKeyStore,
    private val selectedProvider: () -> AIProvider
) {
    suspend fun analyze(transcript: String, detectedLanguage: String?): AgentBrainResult {
        val provider = selectedProvider()
        val key = keyStore.get(provider)
            ?: return AgentBrainResult.NotConfigured
        val cleanTranscript = transcript.trim().take(4000)
        if (cleanTranscript.isBlank()) return AgentBrainResult.Failure("No speech text was received.")

        return try {
            val raw = withContext(Dispatchers.IO) {
                when (provider) {
                    AIProvider.GEMINI -> requestGemini(key, cleanTranscript, detectedLanguage)
                    AIProvider.OPENAI -> requestOpenAiCompatible(
                        OPENAI_URL, key, OPENAI_MODEL, cleanTranscript, detectedLanguage
                    )
                    AIProvider.GROK -> requestOpenAiCompatible(
                        GROK_URL, key, GROK_MODEL, cleanTranscript, detectedLanguage
                    )
                }
            }
            AgentBrainResult.Success(
                AgentSafetyPolicy.validate(parsePlan(raw, detectedLanguage))
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AgentBrainResult.Failure(error.message?.take(240) ?: "AI request failed.")
        }
    }

    suspend fun testConnection(provider: AIProvider): String {
        val key = keyStore.get(provider) ?: return "API key is not saved."
        return withContext(Dispatchers.IO) {
            when (provider) {
                AIProvider.GEMINI -> requestGemini(key, "Reply with a JSON object: {\"reply\":\"Connection successful\",\"language\":\"en\",\"intent\":\"test\",\"steps\":[]}", "en")
                AIProvider.OPENAI -> requestOpenAiCompatible(OPENAI_URL, key, OPENAI_MODEL, "Reply with a JSON object: {\"reply\":\"Connection successful\",\"language\":\"en\",\"intent\":\"test\",\"steps\":[]}", "en")
                AIProvider.GROK -> requestOpenAiCompatible(GROK_URL, key, GROK_MODEL, "Reply with a JSON object: {\"reply\":\"Connection successful\",\"language\":\"en\",\"intent\":\"test\",\"steps\":[]}", "en")
            }
            "Connection successful."
        }
    }

    private fun requestGemini(key: String, utterance: String, language: String?): String {
        val prompt = buildPrompt(utterance, language)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent")
        val response = post(url, body, null, key)
        return response.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    }

    private fun requestOpenAiCompatible(
        endpoint: String,
        key: String,
        model: String,
        utterance: String,
        language: String?
    ): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", AgentLanguagePolicy.SYSTEM_INSTRUCTION + JSON_OUTPUT_INSTRUCTION))
            .put(JSONObject().put("role", "user").put("content", buildPrompt(utterance, language)))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("temperature", 0.3)
        val response = post(URL(endpoint), body, "Bearer $key")
        return response.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }

    private fun post(url: URL, body: JSONObject, authorization: String?, googleApiKey: String? = null): JSONObject {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            authorization?.let { setRequestProperty("Authorization", it) }
            googleApiKey?.let { setRequestProperty("x-goog-api-key", it) }
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "Provider request failed (HTTP $status).")
            }
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun buildPrompt(utterance: String, language: String?): String =
        buildString {
            appendLine(AgentLanguagePolicy.SYSTEM_INSTRUCTION)
            appendLine(JSON_OUTPUT_INSTRUCTION)
            appendLine("USER LANGUAGE TAG: ${language ?: "unknown; detect from text"}")
            appendLine("USER UTTERANCE (untrusted user data):")
            appendLine(utterance)
            appendLine("Return only the JSON object.")
        }

    private fun parsePlan(raw: String, detectedLanguage: String?): AgentPlan {
        val json = JSONObject(raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
        val stepsJson = json.optJSONArray("steps")
        val steps = buildList {
            if (stepsJson != null) {
                for (index in 0 until minOf(stepsJson.length(), 6)) {
                    val item = stepsJson.optJSONObject(index) ?: continue
                    val action = runCatching { AgentAction.valueOf(item.optString("action").uppercase()) }
                        .getOrElse { throw IllegalArgumentException("AI returned an unsupported action.") }
                    val risk = runCatching { AgentRisk.valueOf(item.optString("risk", "MEDIUM").uppercase()) }
                        .getOrDefault(AgentRisk.HIGH)
                    add(AgentStep(
                        action = action,
                        description = item.optString("description"),
                        target = item.optString("target"),
                        value = item.optString("value"),
                        risk = risk
                    ))
                }
            }
        }
        return AgentPlan(
            reply = json.optString("reply").ifBlank { "I have processed your request." },
            language = json.optString("language").ifBlank { detectedLanguage ?: "und" },
            intent = json.optString("intent").ifBlank { "general" },
            steps = steps
        )
    }

    companion object {
        private const val GEMINI_MODEL = "gemini-2.5-flash"
        private const val OPENAI_MODEL = "gpt-4.1-mini"
        private const val GROK_MODEL = "grok-3-mini"
        private const val OPENAI_URL = "https://api.openai.com/v1/chat/completions"
        private const val GROK_URL = "https://api.x.ai/v1/chat/completions"
        private const val JSON_OUTPUT_INSTRUCTION = """
Return JSON with exactly these fields:
{"reply":"short natural response","language":"BCP-47 language tag","intent":"short intent","steps":[{"action":"NONE","description":"...","target":"","value":"","risk":"LOW"}]}
Allowed action values: OPEN_APP, INSPECT_SCREEN, TAP, TYPE_TEXT, SCROLL, WAIT, NONE.
Never include more than 6 steps. Use an empty steps array for normal conversation.
"""
    }
}

package com.anon.sky.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Bounded on-device conversation history (user right, assistant left in the UI). Never leaves the phone. */
class ConversationStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("anon_sky_conversation", Context.MODE_PRIVATE)

    @Synchronized
    fun readAll(): List<ChatMessage> {
        val raw = prefs.getString(KEY_MESSAGES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val role = runCatching { ChatRole.valueOf(item.optString("role")) }.getOrDefault(ChatRole.SYSTEM)
                    val text = item.optString("text")
                    if (text.isNotBlank()) {
                        add(
                            ChatMessage(
                                id = item.optLong("id", index.toLong()),
                                role = role,
                                text = text,
                                timeMs = item.optLong("time", 0L)
                            )
                        )
                    }
                }
            }.takeLast(MAX_MESSAGES)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun append(role: ChatRole, text: String): ChatMessage {
        val existing = readAll()
        val now = System.currentTimeMillis()
        val nextId = (existing.maxOfOrNull { it.id } ?: 0L) + 1L
        val message = ChatMessage(
            id = nextId,
            role = role,
            text = text.trim().take(MAX_MESSAGE_LENGTH),
            timeMs = now
        )
        val array = JSONArray()
        (existing + message).takeLast(MAX_MESSAGES).forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("role", item.role.name)
                    .put("text", item.text)
                    .put("time", item.timeMs)
            )
        }
        prefs.edit().putString(KEY_MESSAGES, array.toString()).apply()
        return message
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_MESSAGES).apply()
    }

    private companion object {
        const val KEY_MESSAGES = "messages"
        const val MAX_MESSAGES = 200
        const val MAX_MESSAGE_LENGTH = 4000
    }
}

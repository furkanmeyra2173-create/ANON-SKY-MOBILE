package com.anon.sky.core

import android.content.Context
import org.json.JSONArray

/** Bounded on-device task history. Entries never leave the phone. */
class TaskHistoryStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("anon_sky_history", Context.MODE_PRIVATE)

    @Synchronized
    fun readAll(): List<String> {
        val raw = preferences.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }.takeLast(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun append(entry: String) {
        if (entry.isBlank()) return
        replace(readAll() + entry.take(MAX_ENTRY_LENGTH))
    }

    @Synchronized
    fun clear() {
        preferences.edit().remove(KEY_ENTRIES).apply()
    }

    @Synchronized
    private fun replace(entries: List<String>) {
        val array = JSONArray()
        entries.takeLast(MAX_ENTRIES).forEach(array::put)
        preferences.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    private companion object {
        const val KEY_ENTRIES = "entries"
        const val MAX_ENTRIES = 120
        const val MAX_ENTRY_LENGTH = 1600
    }
}

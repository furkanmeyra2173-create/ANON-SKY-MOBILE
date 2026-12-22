package com.anon.sky

import android.content.Context
import org.json.JSONArray

/**
 * Small bounded local history store. Entries stay on-device and are never uploaded.
 */
class TaskHistoryStore(context: Context) {
    private val preferences = context.getSharedPreferences("anon_sky_task_history", Context.MODE_PRIVATE)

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
    fun replace(entries: List<String>) {
        val array = JSONArray()
        entries.takeLast(MAX_ENTRIES).forEach(array::put)
        preferences.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    @Synchronized
    fun append(entry: String) {
        if (entry.isBlank()) return
        replace(readAll() + entry.take(MAX_ENTRY_LENGTH))
    }

    companion object {
        private const val KEY_ENTRIES = "entries"
        private const val MAX_ENTRIES = 100
        private const val MAX_ENTRY_LENGTH = 1600
    }
}

package com.yogesh.jarvis.ai

import android.content.Context
import org.json.JSONArray

object JarvisMemoryManager {
    private const val PREF_NAME = "jarvis_ultra_prefs"
    private const val KEY_MEMORIES = "permanent_memories_json"

    fun getMemories(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MEMORIES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it, "") }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addMemory(context: Context, note: String) {
        val clean = note.trim()
        if (clean.isBlank()) return
        val list = getMemories(context).toMutableList()
        if (list.none { it.equals(clean, ignoreCase = true) }) {
            list.add(clean)
            if (list.size > 30) list.removeAt(0)
            saveList(context, list)
        }
    }

    fun removeMemory(context: Context, index: Int) {
        val list = getMemories(context).toMutableList()
        if (index in list.indices) {
            list.removeAt(index)
            saveList(context, list)
        }
    }

    fun clearMemories(context: Context) {
        saveList(context, emptyList())
    }

    private fun saveList(context: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MEMORIES, arr.toString())
            .apply()
    }
}

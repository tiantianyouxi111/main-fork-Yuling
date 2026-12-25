// Search query history: newest first, deduplicated case-insensitively, persisted locally.
package top.izuna.yuling

import android.content.Context
import org.json.JSONArray

internal object SearchHistory {
    private const val PREFS = "yuling.search_history"
    private const val KEY = "queries"
    private const val LIMIT = 20

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(context: Context): List<String> = runCatching {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        val result = ArrayList<String>()
        for (index in 0 until array.length()) {
            val query = array.optString(index, "").trim()
            if (query.isEmpty()) continue
            if (result.any { it.equals(query, ignoreCase = true) }) continue
            result.add(query)
            if (result.size >= LIMIT) break
        }
        result
    }.getOrDefault(emptyList())

    /** Puts [query] on top and moves an existing entry up instead of duplicating it. */
    fun add(context: Context, query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return list(context)
        val existing = list(context)
        val merged = (listOf(trimmed) + existing.filterNot { it.equals(trimmed, ignoreCase = true) }).take(LIMIT)
        write(context, merged)
        return merged
    }

    fun remove(context: Context, query: String): List<String> {
        val trimmed = query.trim()
        val remaining = list(context).filterNot { it == trimmed }
        write(context, remaining)
        return remaining
    }

    fun clear(context: Context): List<String> {
        prefs(context).edit().remove(KEY).apply()
        return emptyList()
    }

    private fun write(context: Context, entries: List<String>) {
        val array = JSONArray()
        entries.forEach { array.put(it) }
        prefs(context).edit().putString(KEY, array.toString()).apply()
    }
}

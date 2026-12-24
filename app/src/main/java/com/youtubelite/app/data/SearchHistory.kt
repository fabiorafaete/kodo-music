package com.youtubelite.app.data

import org.json.JSONArray
import org.json.JSONObject

data class SearchEntry(val query: String, val count: Int, val lastUsed: Long)

/** Pesquisas feitas neste aparelho. [read] e [write] guardam o texto já serializado. */
class SearchHistory(
    private val read: () -> String,
    private val write: (String) -> Unit
) {
    private var entries: List<SearchEntry> = decode(read())

    @Synchronized
    fun record(rawQuery: String) {
        val query = normalize(rawQuery)
        if (query.isEmpty()) return
        val old = entries.find { it.query.equals(query, ignoreCase = true) }
        // Contador em vez de relógio: a ordem não muda se a hora do celular for alterada.
        val stamp = (entries.maxOfOrNull { it.lastUsed } ?: 0L) + 1
        val updated = SearchEntry(query, (old?.count ?: 0) + 1, stamp)
        store((entries - setOfNotNull(old) + updated).sortedByDescending { it.lastUsed }.take(MAX_ENTRIES))
    }

    @Synchronized
    fun recent(filter: String = "", limit: Int = SHOWN): List<String> =
        matching(filter).sortedByDescending { it.lastUsed }.take(limit).map { it.query }

    /** Só entra aqui o que foi pesquisado mais de uma vez. */
    @Synchronized
    fun mostSearched(filter: String = "", limit: Int = SHOWN): List<String> =
        matching(filter).filter { it.count > 1 }
            .sortedWith(compareByDescending<SearchEntry> { it.count }.thenByDescending { it.lastUsed })
            .take(limit).map { it.query }

    @Synchronized
    fun remove(query: String) = store(entries.filterNot { it.query.equals(query, ignoreCase = true) })

    @Synchronized
    fun clear() = store(emptyList())

    private fun matching(filter: String): List<SearchEntry> {
        val f = normalize(filter)
        return if (f.isEmpty()) entries else entries.filter { it.query.contains(f, ignoreCase = true) }
    }

    private fun store(next: List<SearchEntry>) {
        entries = next
        write(encode(next))
    }

    companion object {
        const val SHOWN = 5
        const val MAX_ENTRIES = 100

        private fun normalize(q: String) = q.trim().replace(Regex("\\s+"), " ")

        private fun encode(list: List<SearchEntry>): String = JSONArray().apply {
            list.forEach { put(JSONObject().put("q", it.query).put("n", it.count).put("t", it.lastUsed)) }
        }.toString()

        private fun decode(raw: String): List<SearchEntry> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .map { SearchEntry(it.optString("q"), it.optInt("n", 1), it.optLong("t")) }
                .filter { it.query.isNotBlank() }
        }.getOrDefault(emptyList())
    }
}

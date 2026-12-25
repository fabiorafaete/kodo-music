package com.youtubelite.app.data

import com.youtubelite.app.text.InterfaceText

/** The short videos of YouTube. */
class ShortsCatalog(private val bridge: BridgePort) {
    /** Without a query, each page brings another subject. */
    fun search(query: String, cursor: String = ""): SearchPage {
        if (query.isNotBlank()) return about(query, cursor)
        val subjects = InterfaceText.SHORTS_SUBJECTS
        val at = (cursor.toIntOrNull() ?: 0).coerceIn(subjects.indices)
        val page = about(subjects[at], "")
        val more = page.ok && at < subjects.lastIndex
        return page.copy(hasMore = more, nextCursor = if (more) "${at + 1}" else "")
    }

    private fun about(query: String, cursor: String): SearchPage {
        val page = FeedParser.parseFeedPage(bridge.ytFeedQuery("shorts_search", query, cursor))
        return page.copy(items = page.items.filter { it.isPlayable }.map { it.copy(title = withoutTags(it.title)) })
    }

    companion object {
        private val TAGS = Regex("""(\s*#[^\s#]+)+\s*$""")

        /** Most titles end in many hashtags, which the screen reader would read one by one. */
        fun withoutTags(title: String): String = title.replace(TAGS, "").trim().ifBlank { title }
    }
}

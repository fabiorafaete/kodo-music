package com.youtubelite.app.data

import com.youtubelite.app.text.InterfaceText
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** What is being broadcast now, of YouTube and of YouTube Music, where artists keep their stations. */
class LiveCatalog(private val bridge: BridgePort) {
    /** Broadcasts found among the songs of the person since the app opened, newest last. */
    private val found = LinkedHashMap<String, TrackItem>()

    /** Takes the broadcasts out of a list of songs. The ones of the person are kept for the first page of the tab. */
    fun takeFrom(page: SearchPage, kind: ListSource.Kind): SearchPage {
        val (broadcasts, songs) = page.items.partition { it.live }
        if (broadcasts.isEmpty()) return page
        if (kind in OF_THE_PERSON) synchronized(found) {
            broadcasts.filter { it.hasVideoId }.forEach { found.remove(it.id); found[it.id] = it }
            while (found.size > MAX_FOUND) found.remove(found.keys.first())
        }
        return page.copy(items = songs)
    }

    /** Without a query, the broadcasts of the person come first and each page brings another subject. */
    fun search(query: String, cursor: String = ""): SearchPage {
        if (query.isNotBlank()) return about(query, query, cursor)
        val subjects = InterfaceText.LIVE_SUBJECTS
        val at = (cursor.toIntOrNull() ?: 0).coerceIn(subjects.indices)
        val (broadcasts, stations) = subjects[at]
        val load = { about(broadcasts, stations, "") }
        val page = if (at == 0) withThoseOfThePerson(load) else load()
        val more = page.ok && at < subjects.lastIndex
        return page.copy(hasMore = more, nextCursor = if (more) "${at + 1}" else "")
    }

    private fun withThoseOfThePerson(load: () -> SearchPage): SearchPage {
        // The liked songs may not have been opened yet. Without an account the answer comes at once.
        val liked = later { FeedParser.parseFeedPage(bridge.ytFeed("music_liked", "")) }
        val page = load()
        liked.whenReady()?.let { takeFrom(it, ListSource.Kind.LIKED) }
        val kept = synchronized(found) { found.values.toList().asReversed().toList() }
        return if (kept.isEmpty()) page else page.copy(ok = true, items = (kept + page.items).distinctBy { it.id })
    }

    private fun about(query: String, ofArtists: String, cursor: String): SearchPage {
        fun ask(feed: String, query: String) = FeedParser.parseFeedPage(bridge.ytFeedQuery(feed, query, cursor))
            .let { page -> page.copy(items = page.items.filter { it.live && it.hasVideoId }) }
        if (cursor.isNotBlank()) return ask("live_search", query)
        val stations = later { ask("music_search_videos", ofArtists) }
        val broadcasts = ask("live_search", query)
        val ofMusic = stations.whenReady()?.items.orEmpty()
        if (!broadcasts.ok && ofMusic.isEmpty()) return broadcasts
        return broadcasts.copy(ok = true, items = (ofMusic + broadcasts.items).distinctBy { it.id })
    }

    private fun later(load: () -> SearchPage) = CompletableFuture.supplyAsync(load)

    /** One source that fails or takes too long does not hold the others. */
    private fun CompletableFuture<SearchPage>.whenReady(): SearchPage? =
        runCatching { get(WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()?.takeIf { it.ok }

    companion object {
        private val OF_THE_PERSON = setOf(ListSource.Kind.HOME, ListSource.Kind.LIKED, ListSource.Kind.COLLECTION)
        private const val MAX_FOUND = 30
        private const val WAIT_MS = 6_000L
        private val WATCHING = Regex("""\d[\d.,]*\s*(?:mil|mi|k|m)?\s*(?:assistindo|watching)$""", RegexOption.IGNORE_CASE)

        /** "Artist • 45 assistindo": only a broadcast has people watching now. Songs have views. */
        fun hasAudience(info: String): Boolean = WATCHING.containsMatchIn(info.trim())
    }
}

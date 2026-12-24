package com.youtubelite.app.download

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import kotlinx.coroutines.delay

/** Goes through every page of a playlist; an unstable page is requested again. */
class PlaylistCollector(
    private val load: suspend (ListSource, String) -> SearchPage,
    private val waitMs: (Int) -> Long = { DownloadRetry.delayMs(it) }
) {
    data class Result(val count: Int, val complete: Boolean, val error: String = "")

    /** Delivers the songs page by page, so the download starts early. */
    suspend fun collect(browseId: String, onTracks: suspend (List<TrackItem>) -> Unit): Result {
        val source = ListSource(ListSource.Kind.COLLECTION, browseId)
        val cursors = HashSet<String>()
        val urls = HashSet<String>()
        var cursor = ""
        while (cursors.size < MAX_PAGES && cursors.add(cursor)) {
            val page = loadWithRetry(source, cursor)
            if (!page.ok) return Result(urls.size, false, page.error)
            page.items.filter { it.canDownload && urls.add(it.url) }.takeIf { it.isNotEmpty() }?.let { onTracks(it) }
            if (!page.hasMore || page.nextCursor.isBlank()) return Result(urls.size, true)
            cursor = page.nextCursor
        }
        return Result(urls.size, cursors.size < MAX_PAGES)
    }

    private suspend fun loadWithRetry(source: ListSource, cursor: String): SearchPage {
        var page = load(source, cursor)
        for (attempt in 1 until PAGE_ATTEMPTS) {
            if (page.ok || page.needsLogin) return page
            delay(waitMs(attempt))
            page = load(source, cursor)
        }
        return page
    }

    private companion object {
        const val MAX_PAGES = 100
        const val PAGE_ATTEMPTS = 3
    }
}

package com.youtubelite.app.data

/**
 * Lists loaded in the last minutes, so that going back to a tab is immediate and YouTube gets fewer requests.
 * Only in memory. Whatever changes the lists of the person must call [forget].
 */
class RecentPages(
    private val keepMs: Long = 5 * 60_000L,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Entry(val page: SearchPage, val at: Long)

    private val pages = LinkedHashMap<Pair<ListSource, String>, Entry>()
    private var changes = 0

    fun get(source: ListSource, cursor: String, load: () -> SearchPage): SearchPage {
        val key = source to cursor
        val before = synchronized(pages) {
            pages[key]?.takeIf { now() - it.at < keepMs }?.let { return it.page }
            changes
        }
        val page = load()
        // An empty or failed answer is asked again; one from before a change is already old.
        if (page.ok && page.items.isNotEmpty()) synchronized(pages) {
            if (before == changes) {
                pages.remove(key)
                pages[key] = Entry(page, now())
                if (pages.size > MAX_PAGES) pages.remove(pages.keys.first())
            }
        }
        return page
    }

    fun forget() = synchronized(pages) {
        changes++
        pages.clear()
    }

    private companion object {
        const val MAX_PAGES = 20
    }
}

package com.youtubelite.app.ui

import com.youtubelite.app.data.ListSource

/** Where the person is in a paged list. Immutable: going to another page returns a new one. */
data class Pager(
    val source: ListSource? = null,
    val cursor: String = "",
    val nextCursor: String = "",
    private val visited: List<String> = emptyList()
) {
    val hasNext: Boolean get() = nextCursor.isNotBlank()
    val hasPrevious: Boolean get() = visited.isNotEmpty()

    fun next(): Pager? = if (hasNext) Pager(source, nextCursor, "", visited + cursor) else null

    fun previous(): Pager? = if (hasPrevious) Pager(source, visited.last(), "", visited.dropLast(1)) else null

    fun loaded(next: String): Pager = copy(nextCursor = next)
}

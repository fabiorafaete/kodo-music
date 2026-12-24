package com.youtubelite.app.ui

import com.youtubelite.app.data.ListSource

/** Onde a pessoa está numa lista paginada. É imutável: ir para outra página devolve um novo. */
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

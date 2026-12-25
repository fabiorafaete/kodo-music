package com.kodomusic.app.tv

import java.io.IOException
import java.io.InputStream

/** Many parts of a file in one request ("multipart/byteranges"): the servers refuse who makes a thousand small ones. */
object ByteRanges {
    class Part(val from: Long, val size: Int)

    private const val MAX_PART = 1024 * 1024

    /** The value of the "Range" header. */
    fun ask(parts: List<Part>): String = parts.joinToString(",", "bytes=") { "${it.from}-${it.from + it.size - 1}" }

    /** The parts by where they begin. A server that ignored the request, and sends the whole file, is a failure. */
    @Throws(IOException::class)
    fun read(input: InputStream): Map<Long, ByteArray> = buildMap {
        while (true) {
            var line = LanHttp.line(input)
            if (line.isEmpty() && isEmpty()) line = LanHttp.line(input)
            if (!line.startsWith("--")) throw IOException("not in parts")
            if (line.length > 4 && line.endsWith("--")) return@buildMap
            val range = LanHttp.headers(input)["content-range"].orEmpty().substringAfter("bytes ").substringBefore('/')
            val (from, last) = range.split('-').mapNotNull { it.trim().toLongOrNull() }.takeIf { it.size == 2 }
                ?: throw IOException("strange part")
            if (last - from !in 0 until MAX_PART) throw IOException("strange part")
            put(from, input.exactly((last - from + 1).toInt()))
            LanHttp.line(input)
        }
    }
}

@Throws(IOException::class)
internal fun InputStream.exactly(size: Int): ByteArray {
    val all = ByteArray(size)
    var at = 0
    while (at < size) {
        val n = read(all, at, size - at)
        if (n < 0) throw IOException("cut")
        at += n
    }
    return all
}

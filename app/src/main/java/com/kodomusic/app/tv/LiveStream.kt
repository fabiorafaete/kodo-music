package com.kodomusic.app.tv

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/**
 * A broadcast for the TV. YouTube gives it as a list of short pieces (HLS) that changes every few seconds, which most TVs
 * do not read. The pieces are MPEG-TS, made to be joined: one after the other, without end, they are a channel of TV.
 */
class LiveStream private constructor(
    private val source: Source, private val wanted: Int, private val opened: String, private val rest: (Long) -> Unit
) : TvFile {
    interface Source {
        /** The first list. Asked again when the one before stops working: it is only valid for a few hours. */
        @Throws(IOException::class)
        fun address(): String

        @Throws(IOException::class)
        fun open(address: String): InputStream
    }

    override val size get() = TvFile.ENDLESS
    override val type get() = "video/vnd.dlna.mpeg-tts"

    /** Every time the TV asks, from the present. Returns when the broadcast ends. */
    override fun write(from: Long, to: Long, out: OutputStream) {
        var list = opened
        var next = -1L
        var failures = 0
        while (true) {
            val piece: ByteArray? = try {
                if (failures >= ASK_AGAIN_AFTER) list = choose(source, wanted) ?: throw IOException("no list")
                val pieces = HlsList.pieces(source.text(list), list)
                // Also when the TV was paused for longer than the list remembers.
                if (next < pieces.first || next > pieces.end) next = maxOf(pieces.first, pieces.end - AHEAD)
                if (next >= pieces.end && pieces.over) return
                pieces.at(next)?.let { address -> source.open(address).use { it.readBytes() } }
            } catch (e: IOException) {
                if (++failures > MAX_FAILURES) throw e
                rest(FAILURE_MS)
                continue
            }
            failures = 0
            if (piece == null) {
                rest(NEWS_MS)
            } else {
                out.write(piece) // fails when the TV leaves, and that is the end
                next++
            }
        }
    }

    companion object {
        /** How many pieces the TV receives at once, to have something to show when the internet is late. */
        private const val AHEAD = 3
        private const val NEWS_MS = 1_000L
        private const val FAILURE_MS = 1_000L
        private const val ASK_AGAIN_AFTER = 3
        private const val MAX_FAILURES = 20

        /** Null when the broadcast has no form that a TV reads. */
        @Throws(IOException::class)
        fun open(source: Source, wanted: Int, rest: (Long) -> Unit = Thread::sleep): LiveStream? {
            val list = choose(source, wanted) ?: return null
            return if (HlsList.pieces(source.text(list), list).joinable) LiveStream(source, wanted, list, rest) else null
        }

        private fun choose(source: Source, wanted: Int): String? {
            val address = source.address()
            return HlsList.choose(source.text(address), address, wanted)
        }

        private fun Source.text(address: String) = open(address).use { it.readBytes().decodeToString() }
    }
}

/** The two lists of HLS: the resolutions of a broadcast and the pieces of one of them. */
object HlsList {
    /** The pieces from [first] until [end], not included. */
    class Pieces(val first: Long, private val addresses: List<String>, val over: Boolean, val joinable: Boolean) {
        val end: Long get() = first + addresses.size
        fun at(number: Long): String? = addresses.getOrNull((number - first).toInt())
    }

    /** The best that is not above [wanted], with picture and sound together, in the formats that every TV opens. */
    fun choose(text: String, address: String, wanted: Int): String? {
        val lines = linesOf(text)
        if (lines.none { it.startsWith(RESOLUTION) }) return address
        val options = lines.zipWithNext().filter { (about, _) ->
            about.startsWith(RESOLUTION) && "avc1" in about && "mp4a" in about && !about.contains(Regex("[:,]AUDIO="))
        }.map { (about, link) ->
            val height = Regex("RESOLUTION=\\d+x(\\d+)").find(about)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val weight = Regex("[:,]BANDWIDTH=(\\d+)").find(about)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            Triple(height, weight, link)
        }
        val best = options.filter { it.first <= wanted }.maxWithOrNull(compareBy({ it.first }, { it.second }))
            ?: options.minByOrNull { it.first }
        return best?.let { resolve(address, it.third) }
    }

    fun pieces(text: String, address: String): Pieces {
        val lines = linesOf(text)
        if (lines.firstOrNull() != "#EXTM3U") throw IOException("not a list")
        val first = lines.firstOrNull { it.startsWith(FIRST) }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0
        return Pieces(
            first, lines.filter { !it.startsWith("#") }.map { resolve(address, it) }, over = "#EXT-X-ENDLIST" in lines,
            // Pieces of MP4 need a header, and encrypted ones a key.
            joinable = lines.none { it.startsWith("#EXT-X-MAP") || it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it }
        )
    }

    private fun linesOf(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun resolve(address: String, link: String): String = try {
        if (link.startsWith("http")) link else URI(address).resolve(link).toString()
    } catch (e: IllegalArgumentException) {
        throw IOException(e)
    }

    private const val RESOLUTION = "#EXT-X-STREAM-INF:"
    private const val FIRST = "#EXT-X-MEDIA-SEQUENCE:"
}

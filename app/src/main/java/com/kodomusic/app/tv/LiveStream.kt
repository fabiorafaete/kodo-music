package com.kodomusic.app.tv

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/**
 * A broadcast for the TV. YouTube gives it as a list of short pieces (HLS) that changes every few seconds, which most TVs
 * do not read. The pieces are MPEG-TS, made to be joined: one after the other, without end, they are a channel of TV. When
 * the sound has a list of its own, [TsJoiner] puts it beside the picture.
 */
class LiveStream private constructor(
    private val source: Source, private val wanted: Int, private val opened: HlsList.Choice, private val rest: (Long) -> Unit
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
        var lost = 0
        val joiner = TsJoiner()
        // Kept while they have the next piece: the lists of a long broadcast are big.
        var known: Pair<HlsList.Pieces, HlsList.Pieces?>? = null
        while (true) {
            val piece: ByteArray? = try {
                if (failures >= ASK_AGAIN_AFTER) list = choose(source, wanted) ?: throw IOException("no list")
                val (pieces, sounds) = known ?: (source.pieces(list.picture) to list.sound?.let { source.pieces(it) })
                known = pieces to sounds
                // Also when the TV was paused for longer than the list remembers.
                val first = maxOf(pieces.first, sounds?.first ?: 0)
                if (next < first || next > pieces.end) next = maxOf(first, pieces.end - AHEAD)
                val end = minOf(pieces.end, sounds?.end ?: Long.MAX_VALUE)
                if (next >= end && pieces.over && sounds?.over != false) return
                val picture = pieces.at(next)
                val sound = sounds?.at(next)
                // Both have the same numbers, but one may arrive a moment before the other.
                if (picture == null || sounds != null && sound == null) null
                else try {
                    source.bytes(picture).let { if (sound == null) it else joiner.join(it, source.bytes(sound)) }.also { lost = 0 }
                } catch (e: IOException) {
                    if (++lost > PIECE_TRIES) { lost = 0; next++ } // better a jump than a TV that stops
                    throw e
                }
            } catch (e: IOException) {
                known = null
                if (++failures > MAX_FAILURES) throw e
                rest(FAILURE_MS)
                continue
            }
            failures = 0
            if (piece == null) {
                rest(known?.first?.newsMs ?: FAILURE_MS)
                known = null
            } else {
                out.write(piece) // fails when the TV leaves, and that is the end
                next++
            }
        }
    }

    companion object {
        /** How many pieces the TV receives at once, to have something to show when the internet is late. */
        private const val AHEAD = 3
        private const val PIECE_TRIES = 4
        private const val FAILURE_MS = 1_000L
        private const val ASK_AGAIN_AFTER = 3
        private const val MAX_FAILURES = 20

        /** Null when the broadcast has no form that a TV reads. */
        @Throws(IOException::class)
        fun open(source: Source, wanted: Int, rest: (Long) -> Unit = Thread::sleep): LiveStream? {
            val list = choose(source, wanted) ?: return null
            return if (source.pieces(list.picture).joinable) LiveStream(source, wanted, list, rest) else null
        }

        private fun choose(source: Source, wanted: Int): HlsList.Choice? {
            val address = source.address()
            return HlsList.choose(source.text(address), address, wanted)
        }

        private fun Source.bytes(address: String) = open(address).use { it.readBytes() }
        private fun Source.text(address: String) = bytes(address).decodeToString()
        private fun Source.pieces(address: String) = HlsList.pieces(text(address), address)
    }
}

/** The two lists of HLS: the resolutions of a broadcast and the pieces of one of them. */
object HlsList {
    /** The addresses of the pieces. [sound] is null when it comes together with the picture. */
    data class Choice(val picture: String, val sound: String?)

    /** The pieces from [first] until [end], not included. */
    class Pieces(
        val first: Long, private val addresses: List<String>, val over: Boolean, val joinable: Boolean,
        /** How long to wait for another piece. */
        val newsMs: Long
    ) {
        val end: Long get() = first + addresses.size
        fun at(number: Long): String? = addresses.getOrNull((number - first).toInt())
    }

    /** The best that is not above [wanted], in the formats that every TV opens. */
    fun choose(text: String, address: String, wanted: Int): Choice? {
        val lines = linesOf(text)
        if (lines.none { it.startsWith(RESOLUTION) }) return Choice(address, null)
        val options = lines.zipWithNext().filter { (about, _) ->
            about.startsWith(RESOLUTION) && "avc1" in about && "mp4a" in about
        }.map { (about, link) ->
            val height = Regex("RESOLUTION=\\d+x(\\d+)").find(about)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val weight = Regex("[:,]BANDWIDTH=(\\d+)").find(about)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            Option(height, weight, link, about)
        }
        val best = options.filter { it.height <= wanted }.maxWithOrNull(compareBy({ it.height }, { it.weight }))
            ?: options.minByOrNull { it.height } ?: return null
        val group = Regex("[:,]AUDIO=\"([^\"]+)\"").find(best.about)?.groupValues?.get(1)
            ?: return Choice(resolve(address, best.link), null)
        val sounds = lines.filter { it.startsWith(SOUND) && "TYPE=AUDIO" in it && "GROUP-ID=\"$group\"" in it }
        val sound = sounds.firstOrNull { "DEFAULT=YES" in it } ?: sounds.firstOrNull() ?: return null
        // Without an address, the sound of the group is the one that comes with the picture.
        val link = Regex("[:,]URI=\"([^\"]+)\"").find(sound)?.groupValues?.get(1)
        return Choice(resolve(address, best.link), link?.let { resolve(address, it) })
    }

    private class Option(val height: Int, val weight: Long, val link: String, val about: String)

    fun pieces(text: String, address: String): Pieces {
        val lines = linesOf(text)
        if (lines.firstOrNull() != "#EXTM3U") throw IOException("not a list")
        val first = lines.firstOrNull { it.startsWith(FIRST) }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0
        return Pieces(
            first, lines.filter { !it.startsWith("#") }.map { resolve(address, it) }, over = "#EXT-X-ENDLIST" in lines,
            // Pieces of MP4 need a header, and encrypted ones a key.
            joinable = lines.none { it.startsWith("#EXT-X-MAP") || it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it },
            newsMs = ((lines.lastOrNull { it.startsWith(LASTS) }?.substringAfter(':')?.substringBefore(',')?.toDoubleOrNull() ?: 0.0) * 500)
                .toLong().coerceIn(500, 3_000)
        )
    }

    private fun linesOf(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun resolve(address: String, link: String): String = try {
        if (link.startsWith("http")) link else URI(address).resolve(link).toString()
    } catch (e: IllegalArgumentException) {
        throw IOException(e)
    }

    private const val RESOLUTION = "#EXT-X-STREAM-INF:"
    private const val SOUND = "#EXT-X-MEDIA:"
    private const val LASTS = "#EXTINF:"
    private const val FIRST = "#EXT-X-MEDIA-SEQUENCE:"
}

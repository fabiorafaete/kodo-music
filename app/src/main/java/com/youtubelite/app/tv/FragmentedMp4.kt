package com.youtubelite.app.tv

import java.io.IOException
import java.nio.ByteBuffer

/** A box of an MP4 file: [start] is where its header begins and [body] where the content does. */
class Mp4Box(val type: String, val start: Int, val body: Int, val end: Int)

object Mp4Boxes {
    fun inside(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): List<Mp4Box> = buildList {
        val b = ByteBuffer.wrap(bytes)
        var at = from
        while (at + 8 <= to) {
            var size = b.getInt(at).toLong() and 0xFFFFFFFFL
            var header = 8
            if (size == 1L && at + 16 <= to) {
                size = b.getLong(at + 8)
                header = 16
            }
            if (size < header || at + size > to) break // cut in the middle, or not an MP4
            add(Mp4Box(String(bytes, at + 4, 4, Charsets.ISO_8859_1), at, at + header, (at + size).toInt()))
            at += size.toInt()
        }
    }

    /** The first box found going down by [path]. */
    fun find(bytes: ByteArray, vararg path: String, from: Int = 0, to: Int = bytes.size): Mp4Box? {
        var box: Mp4Box? = null
        for (type in path) {
            box = inside(bytes, box?.body ?: from, box?.end ?: to).firstOrNull { it.type == type } ?: return null
        }
        return box
    }
}

/** The samples (images or pieces of sound) of one file, and where each group of them is. */
class Mp4Samples(
    val sizes: IntArray, val durations: IntArray, val shifts: IntArray, val keys: BooleanArray, val groups: List<Group>
) {
    /** Samples one after the other in the file. */
    class Group(val first: Int, val count: Int, val offset: Long)
}

/**
 * Reads the way YouTube cuts its files: a header, an index and many pieces, each with a list of its samples ("moof").
 * Only the lists are read here, not the picture nor the sound.
 */
class FragmentedMp4(val header: ByteArray, private val index: ByteArray, private val indexEnd: Long) {
    class Piece(val offset: Long, val size: Int)

    val pieces: List<Piece> = readIndex()

    private fun readIndex(): List<Piece> {
        val box = Mp4Boxes.find(index, "sidx") ?: throw IOException("no index")
        val b = ByteBuffer.wrap(index).apply { position(box.body) }
        val long = b.int ushr 24 != 0
        b.int // reference
        b.int // timescale
        if (long) b.long else b.int
        var at = indexEnd + if (long) b.long else b.int.toLong()
        b.short
        return List(b.short.toInt() and 0xFFFF) {
            val size = b.int and Int.MAX_VALUE
            b.int
            b.int
            Piece(at, size).also { at += size }
        }
    }

    /** [heads] has the beginning of each piece, long enough for [headSize]. */
    fun samples(heads: List<ByteArray>): Mp4Samples {
        val usual = Mp4Boxes.find(header, "moov", "mvex", "trex")?.let { box ->
            ByteBuffer.wrap(header, box.body + 12, 12).let { Defaults(it.int, it.int, it.int) }
        } ?: Defaults(0, 0, 0)
        val all = Growing()
        val groups = mutableListOf<Mp4Samples.Group>()
        pieces.forEachIndexed { i, piece -> readPiece(heads[i], piece.offset, usual, all, groups) }
        if (all.count == 0) throw IOException("no samples")
        return Mp4Samples(all.sizes(), all.durations(), all.shifts(), all.keys(), groups)
    }

    private fun readPiece(
        head: ByteArray, offset: Long, usual: Defaults, all: Growing, groups: MutableList<Mp4Samples.Group>
    ) {
        val moof = Mp4Boxes.inside(head).firstOrNull { it.type == "moof" } ?: throw IOException("no list of samples")
        val traf = Mp4Boxes.inside(head, moof.body, moof.end).firstOrNull { it.type == "traf" }
            ?: throw IOException("no track")
        var base = offset + moof.start
        var here = usual
        for (box in Mp4Boxes.inside(head, traf.body, traf.end)) {
            val b = ByteBuffer.wrap(head).apply { position(box.body) }
            when (box.type) {
                "tfhd" -> {
                    val flags = b.int and 0xFFFFFF
                    b.int
                    if (flags and 0x1 != 0) base = b.long
                    if (flags and 0x2 != 0) b.int
                    here = Defaults(
                        if (flags and 0x8 != 0) b.int else usual.duration,
                        if (flags and 0x10 != 0) b.int else usual.size,
                        if (flags and 0x20 != 0) b.int else usual.flags
                    )
                }
                "trun" -> {
                    val flags = b.int and 0xFFFFFF
                    val count = b.int
                    val start = base + if (flags and 0x1 != 0) b.int else 0
                    val firstFlags = if (flags and 0x4 != 0) b.int else null
                    groups += Mp4Samples.Group(all.count, count, start)
                    repeat(count) { i ->
                        val duration = if (flags and 0x100 != 0) b.int else here.duration
                        val size = if (flags and 0x200 != 0) b.int else here.size
                        val own = if (flags and 0x400 != 0) b.int else here.flags
                        val shift = if (flags and 0x800 != 0) b.int else 0
                        all.add(size, duration, shift, key = ((if (i == 0) firstFlags else null) ?: own) and NOT_KEY == 0)
                    }
                }
            }
        }
    }

    private class Defaults(val duration: Int, val size: Int, val flags: Int)

    /** Hours of video have hundreds of thousands of samples: plain numbers instead of objects. */
    private class Growing {
        var count = 0
        private var data = IntArray(4 * 4096)
        fun add(size: Int, duration: Int, shift: Int, key: Boolean) {
            if (count * 4 == data.size) data = data.copyOf(data.size * 2)
            data[count * 4] = size
            data[count * 4 + 1] = duration
            data[count * 4 + 2] = shift
            data[count * 4 + 3] = if (key) 1 else 0
            count++
        }
        fun sizes() = IntArray(count) { data[it * 4] }
        fun durations() = IntArray(count) { data[it * 4 + 1] }
        fun shifts() = IntArray(count) { data[it * 4 + 2] }
        fun keys() = BooleanArray(count) { data[it * 4 + 3] == 1 }
    }

    companion object {
        private const val NOT_KEY = 0x10000

        /** How many bytes of a piece its list takes: more than were read, or null when that cannot be known. */
        fun headSize(head: ByteArray): Int? {
            val b = ByteBuffer.wrap(head)
            var at = 0
            while (at + 8 <= head.size) {
                val size = b.getInt(at)
                if (size < 8) return null
                if (String(head, at + 4, 4, Charsets.ISO_8859_1) == "moof") return at + size
                at += size
            }
            return null
        }
    }
}

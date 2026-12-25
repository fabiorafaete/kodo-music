package com.youtubelite.app.tv

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * An ordinary MP4 made of the picture of one file and the sound of another. It exists only as a plan: a new header, which
 * is in the memory, and the places in the two files where each second is. Nothing is compressed again or saved, and any
 * part can be asked, so the TV goes to any moment by itself.
 */
class JoinedMp4 private constructor(val header: ByteArray, private val parts: List<Part>) {
    private class Part(val at: Long, val file: Int, val offset: Long, val size: Int)

    val size: Long = parts.lastOrNull()?.let { it.at + it.size } ?: header.size.toLong()

    /** Gives, in order, what fills from [from] until [to] (not included). False from a callback stops. */
    fun read(from: Long, to: Long, fromHeader: (Int, Int) -> Boolean, fromFile: (Int, Long, Int) -> Boolean) {
        var at = from
        if (at < header.size) {
            val end = minOf(to, header.size.toLong())
            if (!fromHeader(at.toInt(), (end - at).toInt())) return
            at = end
        }
        var i = parts.binarySearch { it.at.compareTo(at) }.let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
        while (at < to && i < parts.size) {
            val part = parts[i++]
            val skip = at - part.at
            val count = minOf(part.size - skip, to - at)
            if (!fromFile(part.file, part.offset + skip, count.toInt())) return
            at += count
        }
    }

    /** One file with the description of its track and its samples. */
    class Source(val file: FragmentedMp4, val samples: Mp4Samples)

    private class Chunk(val track: Int, val first: Int, val count: Int, val offset: Long, val size: Int, val second: Double)

    companion object {
        private const val TIMESCALE = 1000

        fun of(picture: Source, sound: Source): JoinedMp4 {
            val sources = listOf(picture, sound)
            val scales = sources.map(::timescale)
            val chunks = sources.flatMapIndexed { i, s -> chunks(i, s.samples, scales[i]) }.sortedBy { it.second }
            // The positions take the same space whatever they are: written once to measure and once more with the values.
            val measured = header(sources, scales, chunks, LongArray(chunks.size))
            val data = chunks.sumOf { it.size.toLong() }
            var at = measured.size + 16L
            val places = LongArray(chunks.size) { i -> at.also { at += chunks[i].size } }
            val header = header(sources, scales, chunks, places) + bytes {
                writeInt(1)
                writeBytes("mdat")
                writeLong(data + 16)
            }
            return JoinedMp4(header, chunks.mapIndexed { i, c -> Part(places[i], c.track, c.offset, c.size) })
        }

        private fun timescale(s: Source): Int {
            val h = s.file.header
            val box = requireNotNull(Mp4Boxes.find(h, "moov", "trak", "mdia", "mdhd"))
            return ByteBuffer.wrap(h).getInt(box.body + if (h[box.body].toInt() == 1) 20 else 12)
        }

        /** One second of each at a time, so that the TV reads forward instead of jumping between picture and sound. */
        private fun chunks(track: Int, s: Mp4Samples, scale: Int): List<Chunk> = buildList {
            var time = 0L
            for (group in s.groups) {
                var offset = group.offset
                var first = group.first
                var size = 0
                var length = 0L
                for (i in group.first until group.first + group.count) {
                    size += s.sizes[i]
                    length += s.durations[i]
                    if (length < scale && i < group.first + group.count - 1) continue
                    add(Chunk(track, first, i + 1 - first, offset, size, time.toDouble() / scale))
                    offset += size
                    time += length
                    first = i + 1
                    size = 0
                    length = 0
                }
            }
        }

        private fun header(sources: List<Source>, scales: List<Int>, chunks: List<Chunk>, places: LongArray): ByteArray {
            val lengths = sources.map { s -> s.samples.durations.sumOf { it.toLong() } }
            val total = lengths.indices.maxOf { lengths[it] * TIMESCALE / scales[it] }
            return bytes {
                box("ftyp") {
                    writeBytes("isom")
                    writeInt(512)
                    writeBytes("isomiso2avc1mp41")
                }
                box("moov") {
                    box("mvhd") {
                        writeInt(0)
                        writeInt(0)
                        writeInt(0)
                        writeInt(TIMESCALE)
                        writeInt(total.toInt())
                        writeInt(0x10000)
                        writeShort(0x100)
                        repeat(10) { writeByte(0) }
                        for (v in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(v)
                        repeat(6) { writeInt(0) }
                        writeInt(sources.size + 1)
                    }
                    sources.forEachIndexed { i, s ->
                        val own = chunks.indices.filter { chunks[it].track == i }
                        track(i, s, lengths[i], scales[i], own.map { chunks[it] }, own.map { places[it] })
                    }
                }
            }
        }

        private fun DataOutputStream.track(
            i: Int, s: Source, length: Long, scale: Int, chunks: List<Chunk>, places: List<Long>
        ) {
            val h = s.file.header
            val trak = requireNotNull(Mp4Boxes.find(h, "moov", "trak"))
            fun inTrack(vararg path: String) = Mp4Boxes.find(h, *path, from = trak.body, to = trak.end)
            fun DataOutputStream.copy(box: Mp4Box?) = box?.let { write(h, it.start, it.end - it.start) }
            val millis = (length * TIMESCALE / scale).toInt()
            box("trak") {
                val tkhd = requireNotNull(inTrack("tkhd"))
                val size = ByteBuffer.wrap(h).run { getInt(tkhd.end - 8) to getInt(tkhd.end - 4) }
                box("tkhd") {
                    writeInt(3) // enabled and in the movie
                    writeInt(0)
                    writeInt(0)
                    writeInt(i + 1)
                    writeInt(0)
                    writeInt(millis)
                    repeat(2) { writeInt(0) }
                    writeInt(0)
                    writeShort(if (size.first == 0) 0x100 else 0) // the volume of the sound
                    writeShort(0)
                    for (v in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(v)
                    writeInt(size.first)
                    writeInt(size.second)
                }
                delay(h, inTrack("edts", "elst"))?.let { start ->
                    box("edts") {
                        box("elst") {
                            writeInt(0)
                            writeInt(1)
                            writeInt(millis)
                            writeInt(start)
                            writeInt(0x10000)
                        }
                    }
                }
                box("mdia") {
                    box("mdhd") {
                        writeInt(0x1000000)
                        writeLong(0)
                        writeLong(0)
                        writeInt(scale)
                        writeLong(length)
                        writeShort(0x55C4) // language not said
                        writeShort(0)
                    }
                    copy(inTrack("mdia", "hdlr"))
                    box("minf") {
                        copy(inTrack("mdia", "minf", "vmhd") ?: inTrack("mdia", "minf", "smhd"))
                        copy(inTrack("mdia", "minf", "dinf"))
                        box("stbl") {
                            copy(inTrack("mdia", "minf", "stbl", "stsd"))
                            tables(s.samples, chunks, places)
                        }
                    }
                }
            }
        }

        /** The picture is stored a moment ahead, and the header says how much; without this it would be late. */
        private fun delay(h: ByteArray, elst: Mp4Box?): Int? {
            val b = ByteBuffer.wrap(h)
            if (elst == null || b.getInt(elst.body + 4) < 1) return null
            val start = if (h[elst.body].toInt() == 1) b.getLong(elst.body + 16) else b.getInt(elst.body + 12).toLong()
            return start.toInt().takeIf { it > 0 }
        }

        private fun DataOutputStream.tables(s: Mp4Samples, chunks: List<Chunk>, places: List<Long>) {
            table("stts", runs(s.durations))
            if (s.shifts.any { it != 0 }) table("ctts", runs(s.shifts), version = if (s.shifts.any { it < 0 }) 1 else 0)
            if (!s.keys.all { it }) {
                val keys = s.keys.indices.filter { s.keys[it] }
                box("stss") {
                    writeInt(0)
                    writeInt(keys.size)
                    keys.forEach { writeInt(it + 1) }
                }
            }
            box("stsz") {
                writeInt(0)
                writeInt(0)
                writeInt(s.sizes.size)
                s.sizes.forEach(::writeInt)
            }
            val changes = chunks.indices.filter { it == 0 || chunks[it].count != chunks[it - 1].count }
            box("stsc") {
                writeInt(0)
                writeInt(changes.size)
                changes.forEach {
                    writeInt(it + 1)
                    writeInt(chunks[it].count)
                    writeInt(1)
                }
            }
            box("co64") {
                writeInt(0)
                writeInt(places.size)
                places.forEach(::writeLong)
            }
        }

        /** Equal values in a row, as "how many" and "which". */
        private fun runs(values: IntArray): List<IntArray> = buildList {
            for (v in values) {
                val last = lastOrNull()
                if (last != null && last[1] == v) last[0]++ else add(intArrayOf(1, v))
            }
        }

        private fun DataOutputStream.table(type: String, runs: List<IntArray>, version: Int = 0) = box(type) {
            writeInt(version shl 24)
            writeInt(runs.size)
            runs.forEach {
                writeInt(it[0])
                writeInt(it[1])
            }
        }

        private fun DataOutputStream.box(type: String, content: DataOutputStream.() -> Unit) {
            val body = bytes(content)
            writeInt(body.size + 8)
            writeBytes(type)
            write(body)
        }

        private fun bytes(content: DataOutputStream.() -> Unit): ByteArray =
            ByteArrayOutputStream().also { DataOutputStream(it).content() }.toByteArray()
    }
}

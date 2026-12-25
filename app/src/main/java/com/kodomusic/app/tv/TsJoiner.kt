package com.kodomusic.app.tv

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Puts the sound of a broadcast beside its picture. YouTube gives the picture in MPEG-TS and the sound apart, in frames of
 * AAC with the moment of the first one. Nothing is converted: the frames are only packed as a channel of TV does it.
 *
 * Keeps the numbers of the packets from one piece to the next, so each stream needs its own.
 */
class TsJoiner {
    private val counters = HashMap<Int, Int>()

    @Throws(IOException::class)
    fun join(picture: ByteArray, sound: ByteArray): ByteArray {
        if (picture.isEmpty() || picture.size % PACKET != 0) throw IOException("strange picture")
        val groups = soundGroups(sound)
        val out = ByteArrayOutputStream(picture.size + sound.size + picture.size / 8)
        out.table(PAT, PROGRAMS)
        out.table(PMT, STREAMS)
        var next = 0
        for (at in picture.indices step PACKET) {
            if (picture[at] != SYNC) throw IOException("strange picture")
            val pid = (picture.at(at + 1) and 0x1F shl 8) or picture.at(at + 2)
            val control = picture.at(at + 3)
            val hasContent = control and 0x10 != 0
            if (pid != PICTURE || !hasContent) continue
            val moment = if (picture.at(at + 1) and STARTS != 0) momentOf(picture, at) else null
            if (moment != null) {
                while (next < groups.size && isBefore(groups[next].moment, moment)) out.sound(groups[next++])
                out.clock(moment - DELAY)
            }
            out.write(picture, at, 3)
            out.write((control and 0xF0) or count(PICTURE))
            out.write(picture, at + 4, PACKET - 4)
        }
        while (next < groups.size) out.sound(groups[next++])
        return out.toByteArray()
    }

    private fun count(pid: Int): Int = (counters[pid] ?: 0).also { counters[pid] = (it + 1) and 0xF }

    /** When a frame of the picture is decoded, in 1/90000 of a second. */
    private fun momentOf(bytes: ByteArray, packet: Int): Long? {
        val from = packet + 4 + if (bytes.at(packet + 3) and 0x20 != 0) 1 + bytes.at(packet + 4) else 0
        if (from + 19 > packet + PACKET || bytes.at(from) != 0 || bytes.at(from + 1) != 0 || bytes.at(from + 2) != 1) return null
        return when (bytes.at(from + 7) shr 6) {
            2 -> bytes.moment(from + 9)
            3 -> bytes.moment(from + 14)
            else -> null
        }
    }

    // --- Sound ---

    private class Group(val moment: Long, val bytes: ByteArray, val from: Int, val to: Int)

    private fun soundGroups(bytes: ByteArray): List<Group> {
        var at = 0
        var start: Long? = null
        while (bytes.startsWith("ID3", at)) {
            if (at + 10 > bytes.size) throw IOException("strange sound")
            val end = at + 10 + (6..9).fold(0) { size, i -> (size shl 7) or (bytes.at(at + i) and 0x7F) }
            val mark = (at..minOf(end, bytes.size) - MARK.length - 8).firstOrNull { bytes.startsWith(MARK, it) }
            if (mark != null) start = (0 until 8).fold(0L) { n, i -> (n shl 8) or bytes.at(mark + MARK.length + i).toLong() }
            at = end
        }
        val first = start ?: throw IOException("sound without a moment")
        val groups = ArrayList<Group>()
        var frames = 0
        while (at + 7 <= bytes.size) {
            val from = at
            var count = 0
            var rate = 0
            while (count < FRAMES_TOGETHER && at + 7 <= bytes.size) {
                if (bytes.at(at) != 0xFF || bytes.at(at + 1) and 0xF6 != 0xF0) throw IOException("strange sound")
                rate = RATES.getOrNull(bytes.at(at + 2) shr 2 and 0xF) ?: throw IOException("strange sound")
                val size = (bytes.at(at + 3) and 3 shl 11) or (bytes.at(at + 4) shl 3) or (bytes.at(at + 5) shr 5)
                if (size < 7 || at + size > bytes.size) throw IOException("cut sound")
                at += size
                count++
            }
            groups += Group((first + frames * FRAME * CLOCK / rate) and MOMENTS, bytes, from, at)
            frames += count
        }
        return groups
    }

    private fun ByteArrayOutputStream.sound(group: Group) {
        val size = group.to - group.from
        val head = ByteArray(14)
        head[2] = 1
        head[3] = 0xC0.toByte()
        head[4] = (size + 8 shr 8).toByte()
        head[5] = (size + 8).toByte()
        head[6] = 0x84.toByte() // aligned: a frame starts right after
        head[7] = 0x80.toByte()
        head[8] = 5
        val m = group.moment
        head[9] = (0x21 or (m shr 29).toInt() and 0x2F).toByte()
        head[10] = (m shr 22).toByte()
        head[11] = ((m shr 14).toInt() or 1).toByte()
        head[12] = (m shr 7).toByte()
        head[13] = ((m shl 1).toInt() or 1).toByte()
        val content = head + group.bytes.copyOfRange(group.from, group.to)
        var at = 0
        while (at < content.size) {
            val n = minOf(PACKET - 4, content.size - at)
            val spare = PACKET - 4 - n
            write(SYNC.toInt())
            write((if (at == 0) STARTS else 0) or (SOUND shr 8))
            write(SOUND and 0xFF)
            write((if (spare > 0) 0x30 else 0x10) or count(SOUND))
            if (spare > 0) {
                write(spare - 1)
                if (spare > 1) write(0)
                repeat(spare - 2) { write(0xFF) }
            }
            write(content, at, n)
            at += n
        }
    }

    // --- What the TV needs to know ---

    /** The clock that the TV follows, which YouTube leaves out. In a packet of its own, that has no number. */
    private fun ByteArrayOutputStream.clock(moment: Long) {
        val m = moment and MOMENTS
        write(SYNC.toInt())
        write(PICTURE shr 8)
        write(PICTURE and 0xFF)
        write(0x20 or ((counters[PICTURE] ?: 0) + 15 and 0xF))
        write(PACKET - 5)
        write(0x10)
        for (shift in intArrayOf(25, 17, 9, 1)) write((m shr shift).toInt() and 0xFF)
        write(((m and 1).toInt() shl 7) or 0x7E)
        write(0)
        repeat(PACKET - 12) { write(0xFF) }
    }

    private fun ByteArrayOutputStream.table(pid: Int, content: ByteArray) {
        val crc = crc(content)
        write(SYNC.toInt())
        write(STARTS or (pid shr 8))
        write(pid and 0xFF)
        write(0x10 or count(pid))
        write(0)
        write(content, 0, content.size)
        for (shift in intArrayOf(24, 16, 8, 0)) write(crc ushr shift and 0xFF)
        repeat(PACKET - 9 - content.size) { write(0xFF) }
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47
        private const val STARTS = 0x40
        private const val PAT = 0
        private const val PMT = 0x1000

        /** The number that YouTube gives to the picture. */
        private const val PICTURE = 0x100
        private const val SOUND = 0x101

        private const val CLOCK = 90_000L
        /** The TV has this time to receive a frame before it is shown. */
        private const val DELAY = CLOCK / 2
        private const val MOMENTS = (1L shl 33) - 1
        private const val FRAME = 1024L
        private const val FRAMES_TOGETHER = 6
        private const val MARK = "com.apple.streaming.transportStreamTimestamp\u0000"
        private val RATES = listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000)

        private val PROGRAMS = bytes(0, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xE0 or (PMT shr 8), PMT and 0xFF)

        /** H.264 and AAC, with the clock beside the picture. */
        private val STREAMS = bytes(
            2, 0xB0, 23, 0, 1, 0xC1, 0, 0, 0xE1, 0, 0xF0, 0, 0x1B, 0xE1, 0, 0xF0, 0, 0x0F, 0xE1, 1, 0xF0, 0
        )

        private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        private fun ByteArray.at(i: Int): Int = this[i].toInt() and 0xFF

        private fun ByteArray.startsWith(text: String, at: Int): Boolean =
            at + text.length <= size && text.indices.all { this[at + it] == text[it].code.toByte() }

        private fun ByteArray.moment(i: Int): Long = (at(i) shr 1 and 7).toLong() shl 30 or
            (at(i + 1).toLong() shl 22) or ((at(i + 2) shr 1).toLong() shl 15) or
            (at(i + 3).toLong() shl 7) or (at(i + 4) shr 1).toLong()

        /** The moments go back to zero every 26 hours. */
        private fun isBefore(a: Long, b: Long): Boolean = (b - a) and MOMENTS < (1L shl 32)

        private fun crc(bytes: ByteArray): Int = bytes.fold(-1) { start, byte ->
            (0 until 8).fold(start xor (byte.toInt() and 0xFF shl 24)) { c, _ -> if (c < 0) c shl 1 xor 0x04C11DB7 else c shl 1 }
        }
    }
}

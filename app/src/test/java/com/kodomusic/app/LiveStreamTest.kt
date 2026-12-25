package com.kodomusic.app

import com.kodomusic.app.tv.DlnaTv
import com.kodomusic.app.tv.HlsList
import com.kodomusic.app.tv.LiveStream
import com.kodomusic.app.tv.TsJoiner
import com.kodomusic.app.tv.TvFile
import com.kodomusic.app.tv.TvServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A broadcast on its way to the TV. */
class LiveStreamTest {
    private val resolutions = """#EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=300,CODECS="mp4a.40.5,avc1.42C015",RESOLUTION=426x240,FRAME-RATE=30
        240.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2000,CODECS="mp4a.40.2,avc1.4D401F",RESOLUTION=1280x720,FRAME-RATE=30
        https://other/720.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=3000,CODECS="mp4a.40.2,avc1.4D4020",RESOLUTION=1280x720,FRAME-RATE=60
        720p60.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=9000,CODECS="mp4a.40.2,vp09.00.40.08",RESOLUTION=1280x720
        vp9.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=9000,CODECS="mp4a.40.2,avc1.64002A",RESOLUTION=1366x768,AUDIO="a"
        silent.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5000,CODECS="mp4a.40.2,avc1.64002A",RESOLUTION=1920x1080
        1080.m3u8"""

    private fun list(first: Int, count: Int, end: String = "") = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:$first\n" +
        (first until first + count).joinToString("") { "#EXTINF:5.0,\n$it.ts\n" } + end

    /** The lists in the order they are given; the last one stays. A null is a failure. */
    private class Internet(vararg lists: String?) : LiveStream.Source {
        val lists = lists.toMutableList()
        val lost = mutableSetOf<String>()
        var addresses = 0
        override fun address() = "https://h/${++addresses}.m3u8"
        override fun open(address: String) = (
            if (address.endsWith(".m3u8")) (if (lists.size > 1) lists.removeAt(0) else lists[0]) ?: throw IOException("refused")
            else if (lost.remove(address)) throw IOException("lost") else "[${address.substringAfterLast('/').removeSuffix(".ts")}]"
        ).byteInputStream()
    }

    private val rests = mutableListOf<Long>()
    private fun received(internet: Internet): String {
        val live = LiveStream.open(internet, 720) { rests += it }!!
        return ByteArrayOutputStream().also { live.write(0, Long.MAX_VALUE, it) }.toString()
    }

    @Test
    fun resolutionIsOneThatTheTvOpens() {
        fun chosen(wanted: Int) = HlsList.choose(resolutions, "https://h/a/master.m3u8", wanted)?.also { assertNull(it.sound) }?.picture
        assertEquals("https://h/a/720p60.m3u8", chosen(720))
        assertEquals("https://h/a/1080.m3u8", chosen(2160))
        assertEquals("https://h/a/240.m3u8", chosen(480))
        assertEquals("the smallest, when all are above", "https://h/a/240.m3u8", chosen(144))
        assertEquals("already the pieces", HlsList.Choice("https://h/x", null), HlsList.choose(list(1, 2), "https://h/x", 720))
        assertNull("no sound anywhere", HlsList.choose(resolutions, "https://h/x", 768))
        val onlyVp9 = "#EXTM3U\n#EXT-X-STREAM-INF:CODECS=\"vp09\",RESOLUTION=1x1\na.m3u8"
        assertNull(HlsList.choose(onlyVp9, "https://h/x", 720))
        assertNull(LiveStream.open(Internet(onlyVp9), 720))
    }

    /** A piece of picture as YouTube makes it: tables of its own and one packet for each frame. */
    private fun picture(vararg moments: Long) = tables() + moments.map { frame(it) }.reduce(ByteArray::plus)
    private fun tables() = ByteArray(376) { -1 }.also { for ((at, pid) in listOf(0 to 0, 188 to 4095)) { it[at] = 0x47; it[at + 1] = (pid shr 8).toByte(); it[at + 2] = pid.toByte(); it[at + 3] = 0x10 } }
    private fun frame(m: Long) = ByteArray(188) { 7 }.also { p ->
        byteArrayOf(0x47, 0x41, 0, 0x10, 0, 0, 1, -32, 0, 0, -128, -128, 5, (0x21 or ((m shr 29).toInt() and 14)).toByte(), (m shr 22).toByte(),
            ((m shr 14).toInt() or 1).toByte(), (m shr 7).toByte(), ((m shl 1).toInt() or 1).toByte()).copyInto(p)
    }

    /** Frames of 200 bytes, 48000 Hz: one lasts 1920. */
    private fun sound(moment: Long, frames: Int): ByteArray {
        val mark = "com.apple.streaming.transportStreamTimestamp\u0000".toByteArray() + ByteArray(8) { (moment shr (56 - it * 8)).toByte() }
        val tag = "PRIV".toByteArray() + byteArrayOf(0, 0, 0, mark.size.toByte(), 0, 0) + mark
        val one = byteArrayOf(-1, -15, 0x4C, -128, (200 shr 3).toByte(), 0, 0) + ByteArray(193) { 9 }
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, tag.size.toByte()) + tag + (1..frames).map { one }.reduce(ByteArray::plus)
    }

    private fun packets(bytes: ByteArray) = bytes.toList().chunked(188).map { it.toByteArray() }
    private fun pid(p: ByteArray) = (p[1].toInt() and 31 shl 8) or (p[2].toInt() and 255)
    private fun content(p: ByteArray) = if (p[3].toInt() and 0x20 != 0) p.copyOfRange(5 + (p[4].toInt() and 255), 188) else p.copyOfRange(4, 188)

    @Test
    fun soundGoesBesideThePicture() {
        val joiner = TsJoiner()
        val all = (0..1).flatMap { i -> packets(joiner.join(picture(*LongArray(10) { 90_000L + (i * 10 + it) * 3_000 }), sound(90_000L + i * 30_000, 15))) }
        assertTrue(all.all { it.size == 188 && it[0] == 0x47.toByte() })
        assertEquals("only what the tables say", setOf(0, 0x1000, 0x100, 0x101), all.map(::pid).toSet())
        val sent = all.filter { pid(it) == 0x101 }
        assertEquals("no byte of the sound is lost", 2 * (15 * 200 + 3 * 14), sent.sumOf { content(it).size })
        assertEquals("every frame of the picture goes as it was", 20, all.count { pid(it) == 0x100 && it[3].toInt() and 0x10 != 0 })
        assertEquals("each with the time of the TV", 20, all.count { pid(it) == 0x100 && it[3].toInt() and 0x10 == 0 && it[5].toInt() == 0x10 })
        for (group in all.filter { it[3].toInt() and 0x10 != 0 }.groupBy(::pid).values) {
            group.forEachIndexed { i, p -> assertEquals("numbers go on from one piece to the next", i and 15, p[3].toInt() and 15) }
        }
        val order = all.map(::pid)
        assertTrue("sound does not wait for the end", order.indexOf(0x101) < order.indexOfLast { it == 0x100 } / 2)
        fun crcOf(p: ByteArray) = content(p).drop(1).take(3 + content(p)[3]).fold(-1) { c, b -> (0 until 8).fold(c xor (b.toInt() and 255 shl 24)) { n, _ -> if (n < 0) n shl 1 xor 0x04C11DB7 else n shl 1 } }
        assertEquals(listOf(0, 0), all.take(2).map(::crcOf))
    }

    @Test
    fun strangeSoundOrPictureIsAFailure() {
        val good = picture(90_000)
        val voice = sound(90_000, 3)
        for ((a, b) in listOf(good to ByteArray(0), good to voice.copyOfRange(73, voice.size), good to voice.copyOf(voice.size - 5),
            good to "ID3".toByteArray(), good to "<html>".toByteArray(), ByteArray(0) to voice, ByteArray(188) to voice, good.copyOf(300) to voice)) {
            assertThrows(IOException::class.java) { TsJoiner().join(a, b) }
        }
    }

    @Test
    fun separateListsAreFollowedByTheSameNumbers() {
        val master = """#EXTM3U
            #EXT-X-MEDIA:URI="low.m3u8",TYPE=AUDIO,GROUP-ID="233",DEFAULT=YES
            #EXT-X-MEDIA:URI="other.m3u8",TYPE=AUDIO,GROUP-ID="234",DEFAULT=NO
            #EXT-X-MEDIA:URI="sound.m3u8",TYPE=AUDIO,GROUP-ID="234",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=2,CODECS="avc1.4D401F,mp4a.40.2",RESOLUTION=1280x720,AUDIO="234",CLOSED-CAPTIONS=NONE
            picture.m3u8"""
        assertEquals(HlsList.Choice("https://h/picture.m3u8", "https://h/sound.m3u8"), HlsList.choose(master, "https://h/m.m3u8", 720))
        val opened = mutableListOf<String>()
        var asked = 0
        val source = object : LiveStream.Source {
            override fun address() = "https://h/m.m3u8"
            override fun open(address: String) = when (val name = address.substringAfterLast('/')) {
                "m.m3u8" -> master.toByteArray()
                "picture.m3u8" -> list(1, 3, "#EXT-X-ENDLIST").toByteArray()
                // The sound starts one piece before and is late with the last one.
                "sound.m3u8" -> list(0, if (++asked < 5) 3 else 4, if (asked < 5) "" else "#EXT-X-ENDLIST").replace(".ts", ".aac").toByteArray()
                else -> { opened += name; if (name.endsWith("aac")) sound(90_000, 3) else picture(90_000) }
            }.inputStream()
        }
        val out = ByteArrayOutputStream()
        LiveStream.open(source, 720) { rests += it }!!.write(0, Long.MAX_VALUE, out)
        assertEquals(listOf("1.ts", "1.aac", "2.ts", "2.aac", "3.ts", "3.aac"), opened)
        assertTrue(rests.isNotEmpty() && out.size() % 188 == 0)
    }

    @Test
    fun pieceThatNeverOpensIsJumped() {
        val source = object : LiveStream.Source {
            override fun address() = "https://h/m.m3u8"
            override fun open(address: String) =
                (if ("m3u8" in address) list(1, 3, "#EXT-X-ENDLIST") else if ("/2." in address) throw IOException("lost") else address.takeLast(4)).byteInputStream()
        }
        val out = ByteArrayOutputStream()
        LiveStream.open(source, 720) { rests += it }!!.write(0, Long.MAX_VALUE, out)
        assertEquals("1.ts3.ts", out.toString())
    }

    @Test
    fun startsAtThePresentAndDoesNotRepeatNorLoseAPiece() {
        val opening = list(10, 6)
        val sent = received(Internet(opening, opening, opening, list(12, 6), list(14, 5, "#EXT-X-ENDLIST")))
        assertEquals("[13][14][15][16][17][18]", sent)
        assertEquals("half a piece at a time, and never while there is one to send", listOf(2_500L, 2_500L), rests)
    }

    @Test
    fun afterALongPauseItComesBackAtThePresent() {
        val start = list(10, 3)
        assertEquals("[10][11][12][47][48][49]", received(Internet(start, start, start, list(40, 10, "#EXT-X-ENDLIST"))))
    }

    @Test
    fun failuresAreTriedAgainWithAnotherAddress() {
        val all = list(1, 3, "#EXT-X-ENDLIST")
        val internet = Internet(all, all, null, null, null, all)
        internet.lost += "https://h/2.ts"
        assertEquals("[1][2][3]", received(internet))
        assertTrue(internet.addresses > 1)
        assertThrows(IOException::class.java) { received(Internet(all, all, null)) }
        assertTrue(rests.size < 50)
    }

    @Test
    fun tvThatLeavesEndsIt() {
        val live = LiveStream.open(Internet(list(1, 3)), 720) { rests += it }!!
        val gone = object : OutputStream() { override fun write(b: Int) = throw IOException("gone") }
        assertThrows(IOException::class.java) { live.write(0, Long.MAX_VALUE, gone) }
        assertTrue(rests.isEmpty())
    }

    @Test
    fun strangeListsAreNotSent() {
        assertThrows(IOException::class.java) { HlsList.pieces("<html>", "https://h/x") }
        assertThrows(IOException::class.java) { HlsList.pieces("#EXTM3U\n: b a d", "https://h/x") }
        assertFalse(HlsList.pieces("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"\n1.m4s", "https://h/x").joinable)
        assertNull(LiveStream.open(Internet("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n1.ts"), 720))
    }

    @Test
    fun tvReceivesItWithoutASize() {
        val live = LiveStream.open(Internet(list(1, 3, "#EXT-X-ENDLIST")), 720)!!
        assertEquals(TvFile.ENDLESS, live.size)
        TvServer(InetAddress.getByName("127.0.0.1")).use { server ->
            val url = server.publish(live)
            assertTrue(url.endsWith(".ts"))
            fun ask(method: String) = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                setRequestProperty("Range", "bytes=0-")
            }
            ask("GET").run {
                assertEquals(200 to "video/vnd.dlna.mpeg-tts", responseCode to contentType)
                assertEquals(DlnaTv.LIVE_FEATURES, getHeaderField("contentFeatures.dlna.org"))
                assertEquals(-1L, contentLengthLong)
                assertEquals("[1][2][3]", inputStream.readBytes().decodeToString())
            }
            assertEquals(200, ask("HEAD").responseCode)
        }
    }
}

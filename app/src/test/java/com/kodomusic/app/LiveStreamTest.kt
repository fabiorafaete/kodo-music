package com.kodomusic.app

import com.kodomusic.app.tv.DlnaTv
import com.kodomusic.app.tv.HlsList
import com.kodomusic.app.tv.LiveStream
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
        #EXT-X-STREAM-INF:BANDWIDTH=9000,CODECS="mp4a.40.2,avc1.64002A",RESOLUTION=1280x720,AUDIO="a"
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
        fun chosen(wanted: Int) = HlsList.choose(resolutions, "https://h/a/master.m3u8", wanted)
        assertEquals("https://h/a/720p60.m3u8", chosen(720))
        assertEquals("https://h/a/1080.m3u8", chosen(2160))
        assertEquals("https://h/a/240.m3u8", chosen(480))
        assertEquals("the smallest, when all are above", "https://h/a/240.m3u8", chosen(144))
        assertEquals("already the pieces", "https://h/x", HlsList.choose(list(1, 2), "https://h/x", 720))
        val onlyVp9 = "#EXTM3U\n#EXT-X-STREAM-INF:CODECS=\"vp09\",RESOLUTION=1x1\na.m3u8"
        assertNull(HlsList.choose(onlyVp9, "https://h/x", 720))
        assertNull(LiveStream.open(Internet(onlyVp9), 720))
    }

    @Test
    fun startsAtThePresentAndDoesNotRepeatNorLoseAPiece() {
        val opening = list(10, 6)
        val sent = received(Internet(opening, opening, opening, opening, opening, opening, list(12, 6), list(14, 5, "#EXT-X-ENDLIST")))
        assertEquals("[13][14][15][16][17][18]", sent)
        assertTrue("it waits for news instead of asking all the time", rests.isNotEmpty())
    }

    @Test
    fun afterALongPauseItComesBackAtThePresent() {
        val start = list(10, 3)
        assertEquals("[10][47][48][49]", received(Internet(start, start, start, list(40, 10, "#EXT-X-ENDLIST"))))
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

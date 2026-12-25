package com.kodomusic.app

import com.kodomusic.app.tv.ByteRanges
import com.kodomusic.app.tv.DlnaTv
import com.kodomusic.app.tv.LanHttp
import com.kodomusic.app.tv.Mp4Boxes
import com.kodomusic.app.tv.QuickestSource
import com.kodomusic.app.tv.TvCast
import com.kodomusic.app.tv.TvFile
import com.kodomusic.app.tv.TvFinder
import com.kodomusic.app.tv.TvLink
import com.kodomusic.app.tv.TvRules
import com.kodomusic.app.tv.TvServer
import com.kodomusic.app.tv.TvSource
import com.kodomusic.app.tv.TvState
import com.kodomusic.app.tv.TvStatus
import com.kodomusic.app.tv.TvTime
import com.kodomusic.app.tv.TvTrack
import com.kodomusic.app.tv.TvVideo
import com.kodomusic.app.tv.WholeVideo
import com.kodomusic.app.tv.Xml
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val HOME: InetAddress = InetAddress.getByName("127.0.0.1")

/** A TV that speaks as the real ones, in this computer. */
private class FakeTv(private val answer: (action: String, body: String) -> Pair<Int, String>) : AutoCloseable {
    private val socket = ServerSocket(0, 8, HOME)
    val url = "http://127.0.0.1:${socket.localPort}"
    val asked: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val input = BufferedInputStream(it.getInputStream())
                    LanHttp.line(input)
                    val headers = LanHttp.headers(input)
                    val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { b -> var n = 0; while (n < b.size) n += input.read(b, n, b.size - n) }
                    val action = headers["soapaction"].orEmpty().trim('"').substringAfter('#')
                    asked += action to String(body)
                    val (status, text) = answer(action, String(body))
                    // In pieces, as many TVs answer.
                    it.getOutputStream().write(("HTTP/1.1 $status X\r\nTransfer-Encoding: chunked\r\n\r\n" +
                        text.chunked(50).joinToString("") { p -> "${p.toByteArray().size.toString(16)}\r\n$p\r\n" } + "0\r\n\r\n").toByteArray())
                }
            }
        }
    }

    override fun close() = socket.close()
}

@OptIn(ExperimentalCoroutinesApi::class)
class TvTest {
    private val description = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
        <friendlyName>TV da sala &amp; cozinha</friendlyName><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>av?x=1</controlURL></service>
        </serviceList></device></root>"""

    // --- Finding ---

    @Test
    fun findsTheAddressAndTheServicesOfTheTv() {
        val answer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: http://192.168.0.5:9197/dmr\r\nST: x\r\n\r\n"
        assertEquals("http://192.168.0.5:9197/dmr", TvFinder.location(answer))
        assertNull(TvFinder.location("HTTP/1.1 200 OK\r\n\r\n"))
        FakeTv { _, _ -> 200 to description }.use { tv ->
            val (device, _) = DlnaTv.open("${tv.url}/dmr")!!
            assertEquals("TV da sala & cozinha", device.name)
        }
        assertNull("a lamp, not a TV", DlnaTv.read("http://192.168.0.9/x", "<device><friendlyName>L</friendlyName></device>"))
        FakeTv { _, _ -> 404 to "" }.use { assertNull(DlnaTv.open(it.url)) }
    }

    @Test
    fun listOfTvsDoesNotWaitForWhoIsSlow() {
        val sala = FakeTv { _, _ -> 200 to description.replace("TV da sala", "Sala") }
        val quarto = FakeTv { _, _ -> 200 to description.replace("TV da sala", "Quarto") }
        val stuck = FakeTv { _, _ -> Thread.sleep(5_000); 200 to description }
        fun search(vararg tvs: FakeTv): Pair<List<String>, Long> = DatagramSocket(0, HOME).use { network ->
            thread(isDaemon = true) {
                val question = DatagramPacket(ByteArray(1_024), 1_024)
                runCatching {
                    while (true) {
                        network.receive(question)
                        for (tv in tvs) {
                            val answer = "HTTP/1.1 200 OK\r\nLOCATION: ${tv.url}/dmr\r\n\r\n".toByteArray()
                            network.send(DatagramPacket(answer, answer.size, question.socketAddress))
                        }
                    }
                }
            }
            val start = System.nanoTime()
            val names = TvFinder.find(InetSocketAddress(HOME, network.localPort)).map { it.name }
            names to (System.nanoTime() - start) / 1_000_000
        }
        val (names, ms) = search(stuck, sala, quarto)
        assertEquals("once each, in the order of the names", listOf("Quarto & cozinha", "Sala & cozinha"), names)
        assertTrue("$ms ms", ms < 3_000)
        val (none, longer) = search()
        assertEquals(emptyList<String>(), none)
        assertTrue("one still waking up has more time: $longer ms", longer >= 3_400)
        listOf(sala, quarto, stuck).forEach { it.close() }
    }

    @Test
    fun plainHttpNeverLeavesTheHome() {
        for (url in listOf("http://8.8.8.8/x", "https://192.168.0.5/x", "file:///x", "nothing")) {
            assertThrows(url, IOException::class.java) { LanHttp.send("GET", url) }
        }
        assertTrue(LanHttp.isAtHome(InetAddress.getByName("192.168.1.20")))
        assertFalse(LanHttp.isAtHome(InetAddress.getByName("142.250.79.14")))
    }

    // --- Orders ---

    @Test
    fun ordersAreTheOnesTheTvExpects() {
        val tv = FakeTv { action, _ ->
            200 to when (action) {
                "GetTransportInfo" -> "<s:Body><CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState></s:Body>"
                "GetPositionInfo" -> "<TrackDuration>1:02:03</TrackDuration><TrackURI>http://a/b?x=1&amp;y</TrackURI><RelTime>0:01:05.200</RelTime>"
                "GetVolume" -> "<u:R><CurrentVolume>14</CurrentVolume></u:R>"
                else -> ""
            }
        }
        tv.use {
            val link = DlnaTv.read(tv.url + "/dmr", description)!!.second
            link.load("http://10.0.0.2/a.mp4", "Rock & <Roll>", "video/mp4", 1234, 65_000)
            link.seek(3_725_000)
            link.setVolume(20)
            assertEquals(14, link.volume())
            assertEquals(TvStatus(TvStatus.State.PAUSED, 65_000, 3_723_000, "http://a/b?x=1&y"), link.status())
            val (action, body) = tv.asked[0]
            assertEquals("SetAVTransportURI", action)
            assertEquals("http://10.0.0.2/a.mp4", Xml.text(body, "CurrentURI"))
            val item = Xml.unescape(Xml.text(body, "CurrentURIMetaData"))
            assertEquals("Rock & <Roll>", Xml.unescape(Xml.text(item, "dc:title").ifEmpty { Xml.text(item, "title") }))
            assertTrue("size=\"1234\" duration=\"0:01:05\"" in item)
            assertEquals("1:02:05", Xml.text(tv.asked[1].second, "Target"))
            assertEquals("20", Xml.text(tv.asked[2].second, "DesiredVolume"))
            tv.asked.clear()
            link.load("http://10.0.0.2/a.ts", "Now", "video/x", TvFile.ENDLESS, 0)
            val live = Xml.unescape(Xml.text(tv.asked.single().second, "CurrentURIMetaData"))
            assertTrue(live, "protocolInfo=\"http-get:*:video/x:${DlnaTv.LIVE_FEATURES}\">" in live)
        }
    }

    @Test
    fun refusedOrderIsAFailure() {
        FakeTv { _, _ -> 500 to "<errorCode>716</errorCode>" }.use {
            val link = DlnaTv(it.url, null)
            assertTrue(assertThrows(IOException::class.java) { link.play() }.message!!.contains("716"))
            assertNull("no volume to change", link.volume())
        }
        assertEquals(0, TvTime.read("NOT_IMPLEMENTED"))
        assertEquals("0:00:00", TvTime.write(-5))
    }

    // --- Sending the video ---

    private fun file(name: String) = checkNotNull(javaClass.getResourceAsStream("/tv/$name")).readBytes()
    private val files = mapOf(134 to file("video.mp4"), 140 to file("audio.mp4"))
    private var failures = 0
    private val together = Collections.synchronizedSet(mutableSetOf<Pair<Int, Long>>())
    private val internet = object : TvSource {
        override fun open(itag: Int, from: Long, size: Long): ByteArrayInputStream {
            if (failures-- > 0) throw IOException("connection dropped")
            val all = files.getValue(itag)
            return ByteArrayInputStream(all, from.toInt(), minOf(size, all.size - from).toInt())
        }

        override fun openParts(itag: Int, parts: List<ByteRanges.Part>): ByteArrayInputStream {
            if (failures-- > 0) throw IOException("connection dropped")
            together += parts.map { itag to it.from }
            return ByteArrayInputStream(inParts(files.getValue(itag), parts))
        }
    }

    /** As the servers of YouTube write it. */
    private fun inParts(all: ByteArray, parts: List<ByteRanges.Part>) = ByteArrayOutputStream().apply {
        for (p in parts) {
            write("\r\n--Goog\r\nContent-Type: video/mp4\r\nContent-Range: bytes ${p.from}-${p.from + p.size - 1}/${all.size}\r\n\r\n".toByteArray())
            write(all, p.from.toInt(), p.size)
        }
        write("\r\n--Goog--\r\n".toByteArray())
    }.toByteArray()

    private fun track(itag: Int) = Mp4Boxes.inside(files.getValue(itag)).first { it.type == "sidx" }
        .let { TvTrack(itag, it.start, it.start.toLong(), it.end - 1L) }

    private fun video() = TvVideo.open(track(134), track(140), internet)

    @Test
    fun tvReceivesAnyPartOfTheVideo() {
        val video = video()
        val all = ByteArrayOutputStream().also { video.write(0, video.size, it) }.toByteArray()
        assertEquals(video.size, all.size.toLong())
        assertEquals(listOf("ftyp", "moov", "mdat"), Mp4Boxes.inside(all).map { it.type })
        TvServer(HOME).use { server ->
            val url = server.publish(video)
            fun ask(range: String?, method: String = "GET", to: String = url) = (URL(to).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                if (range != null) setRequestProperty("Range", range)
            }
            ask(null).run {
                assertEquals(200 to "video/mp4", responseCode to contentType)
                assertArrayEquals(all, inputStream.readBytes())
            }
            ask("bytes=9000-9999").run {
                assertEquals(206, responseCode)
                assertEquals("bytes 9000-9999/${all.size}", getHeaderField("Content-Range"))
                assertEquals(DlnaTv.FEATURES, getHeaderField("contentFeatures.dlna.org"))
                assertArrayEquals(all.copyOfRange(9000, 10_000), inputStream.readBytes())
            }
            assertArrayEquals(all.copyOfRange(all.size - 100, all.size), ask("bytes=${all.size - 100}-").inputStream.readBytes())
            assertEquals(all.size.toLong(), ask(null, "HEAD").contentLengthLong)
            assertEquals(416, ask("bytes=${all.size}-").responseCode)
            assertEquals("without the secret", 404, ask(null, to = url.substringBeforeLast('/') + "/video.mp4").responseCode)
            val next = server.publish(object : TvFile {
                override val size = 3L
                override fun write(from: Long, to: Long, out: OutputStream) = out.write(byteArrayOf(1, 2, 3))
            })
            assertNotEquals(url, next)
            assertEquals("the one before is over", 404, ask(null).responseCode)
        }
    }

    @Test
    fun droppedConnectionGoesOnFromTheSamePoint() {
        val video = video()
        val all = ByteArrayOutputStream().also { video.write(0, video.size, it) }.toByteArray()
        failures = 2
        assertArrayEquals(all, ByteArrayOutputStream().also { video.write(0, video.size, it) }.toByteArray())
    }

    @Test
    fun fileWithPictureAndSoundGoesAsItIs() {
        val all = files.getValue(134)
        val video = WholeVideo(134, all.size.toLong(), internet)
        failures = 1
        assertArrayEquals(all, ByteArrayOutputStream().also { video.write(0, video.size, it) }.toByteArray())
        assertArrayEquals(all.copyOfRange(700, 1_900), ByteArrayOutputStream().also { video.write(700, 1_900, it) }.toByteArray())
    }

    @Test
    fun oneLostAnswerDoesNotLoseTheVideo() {
        failures = 2
        assertEquals(video().size, video().size)
        failures = 1_000
        assertThrows(IOException::class.java) { video() }
    }

    @Test
    fun listsAreAskedTogether() {
        video()
        val lists = files.flatMap { (itag, file) ->
            Mp4Boxes.inside(file).filter { it.type == "moof" }.map { itag to it.start.toLong() }
        }
        assertTrue(lists.size > 4)
        assertEquals(lists.toSet(), together.toSet())
    }

    @Test
    fun partsOfAnAnswer() {
        val all = ByteArray(100) { it.toByte() }
        val wanted = listOf(ByteRanges.Part(5, 3), ByteRanges.Part(90, 10))
        assertEquals("bytes=5-7,90-99", ByteRanges.ask(wanted))
        val found = ByteRanges.read(ByteArrayInputStream(inParts(all, wanted)))
        assertEquals(setOf(5L, 90L), found.keys)
        assertArrayEquals(all.copyOfRange(90, 100), found[90])
        fun fails(answer: ByteArray) = assertThrows(IOException::class.java) { ByteRanges.read(ByteArrayInputStream(answer)) }
        fails(all) // the whole file
        fails(ByteArray(0))
        fails(inParts(all, wanted).copyOf(80)) // cut
        fails("--x\r\nContent-Range: bytes 9-2/100\r\n\r\n".toByteArray())
        fails("--x\r\nContent-Range: bytes 0-9999999999/100\r\n\r\n".toByteArray())
    }

    @Test
    fun connectionWithoutAnswerDoesNotHoldTheVideo() {
        val asked = AtomicInteger()
        val closed = AtomicInteger()
        fun source(vararg answers: Pair<Long, String?>) = QuickestSource(object : TvSource {
            override fun open(itag: Int, from: Long, size: Long): ByteArrayInputStream {
                val (delay, text) = answers[asked.getAndIncrement()]
                Thread.sleep(delay)
                return object : ByteArrayInputStream((text ?: throw IOException("refused")).toByteArray()) {
                    override fun close() { closed.incrementAndGet() }
                }
            }

            override fun openParts(itag: Int, parts: List<ByteRanges.Part>) = open(itag, 0, 0)
        }, askAgainMs = 60)
        fun open(vararg answers: Pair<Long, String?>): String {
            asked.set(0)
            return String(source(*answers).open(1, 0, 10).readBytes())
        }
        val start = System.nanoTime()
        assertEquals("second", open(700L to "first", 0L to "second"))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 500)
        Thread.sleep(800)
        assertEquals("the late one is not left open", 1, closed.get())
        assertEquals("first", open(0L to "first"))
        assertEquals("a quick one is asked only once", 1, asked.get())
        assertEquals("refused", assertThrows(IOException::class.java) { open(0L to null) }.message)
        assertEquals("only slow", "first", open(100L to "first", 700L to "second", 700L to "third"))
    }

    @Test
    fun rangesOfTheTv() {
        assertEquals(0L to 100L, TvServer.range(null, 100))
        assertEquals(10L to 100L, TvServer.range("bytes=10-", 100))
        assertEquals(10L to 21L, TvServer.range("bytes=10-20", 100))
        assertEquals(10L to 100L, TvServer.range("bytes=10-900", 100))
        assertEquals(95L to 100L, TvServer.range("bytes=-5", 100))
        assertNull(TvServer.range("bytes=100-", 100))
        assertNull(TvServer.range("bytes=20-10", 100))
    }

    // --- Following the TV ---

    private class Screen : TvLink {
        val orders = mutableListOf<String>()
        var now = TvStatus(TvStatus.State.STOPPED, 0, 0)
        var broken = false
        override fun load(address: String, title: String, type: String, size: Long, durationMs: Long) { orders += "load $address" }
        override fun play() { orders += "play"; now = now.copy(state = TvStatus.State.PLAYING) }
        override fun pause() { if (orders.any { "live" in it }) throw IOException("a broadcast does not pause"); orders += "pause"; now = now.copy(state = TvStatus.State.PAUSED) }
        override fun stop() { orders += "stop"; now = now.copy(state = TvStatus.State.STOPPED) }
        override fun seek(positionMs: Long) { orders += "seek $positionMs"; now = now.copy(positionMs = positionMs) }
        override fun status(): TvStatus = if (broken) throw IOException("off") else now
        override fun volume() = 14
        override fun setVolume(volume: Int) { orders += "volume $volume" }
    }

    private class Heard : TvCast.Events {
        val list = mutableListOf<String>()
        var fail = false
        override fun prepare(id: String) =
            if (fail) throw IOException("no video")
            else if (id == "live") TvCast.Prepared("http://h/live.ts", id, TvFile.ENDLESS, 0, "video/x")
            else TvCast.Prepared("http://h/$id.mp4", id, 10, 60_000)
        override fun onChange() = Unit
        override fun onEnded() { list += "ended" }
        override fun onUnavailable(failure: Exception) { list += "unavailable ${failure.message}" }
        override fun onLeft(positionMs: Long, failure: Throwable?) { list += "left $positionMs ${failure?.message}" }
    }

    private val tv = Screen()
    private val heard = Heard()

    private fun TestScope.cast() = TvCast(backgroundScope, heard, StandardTestDispatcher(testScheduler)) { currentTime }
        .also { it.start(tv, "Sala") }

    private fun TestScope.wait(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test
    fun videoStartsInTheTvFromTheSameMoment() = runTest {
        val cast = cast()
        cast.load("a", 20_000, playing = true)
        assertTrue(cast.state!!.loading)
        wait(100)
        assertEquals(listOf("stop", "load http://h/a.mp4", "play", "seek 20000"), tv.orders)
        assertEquals(TvState("Sala", playing = true, loading = false, positionMs = 20_000, volume = 14), cast.state)
        wait(1_000)
        assertTrue("time goes on between the answers", cast.positionMs in 21_000..21_200)
    }

    @Test
    fun broadcastIsAlwaysAtThePresent() = runTest {
        val cast = cast()
        cast.load("live", 20_000, playing = true)
        wait(2_000)
        cast.seek(9_000)
        wait(1_000)
        assertEquals(listOf("stop", "load http://h/live.ts", "play"), tv.orders)
        cast.setPlaying(false)
        wait(1_000)
        assertEquals("stop", tv.orders.last())
        assertFalse(cast.state!!.playing)
        cast.setPlaying(true)
        wait(1_000)
        assertEquals(listOf("stop", "load http://h/live.ts", "play"), tv.orders.takeLast(3))
        assertTrue(cast.state!!.run { playing && !loading })
        assertTrue(heard.list.isEmpty())
    }

    @Test
    fun broadcastPausedWhileOpeningWaitsForThePerson() = runTest {
        val cast = cast()
        cast.load("live", 0, playing = true)
        assertTrue(cast.state!!.loading)
        cast.setPlaying(false)
        wait(3_000)
        assertTrue(heard.list.toString(), heard.list.isEmpty())
        assertEquals("stop", tv.orders.last())
        assertFalse(cast.state!!.run { playing || loading })
        cast.setPlaying(true)
        wait(3_000)
        assertEquals("play", tv.orders.last())
        assertTrue(cast.state!!.run { playing && !loading })
        for (on in listOf(false, true, false)) cast.setPlaying(on)
        wait(3_000)
        assertTrue(heard.list.isEmpty())
        assertFalse(cast.state!!.playing)
        assertEquals("stop", tv.orders.last())
    }

    @Test
    fun remoteControlOfTheTvIsFollowed() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.now = TvStatus(TvStatus.State.PAUSED, 33_000, 60_000, "http://h/a.mp4")
        wait(1_100)
        assertEquals(false to 33_000L, cast.state!!.playing to cast.positionMs)
        tv.now = tv.now.copy(state = TvStatus.State.PLAYING, positionMs = 40_000)
        wait(1_100)
        assertTrue(cast.state!!.playing && cast.positionMs >= 40_000)
    }

    @Test
    fun ordersOfThePhoneReachTheTv() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.orders.clear()
        cast.setPlaying(false)
        assertFalse("shown at once", cast.state!!.playing)
        wait(10)
        cast.seek(50_000)
        cast.setVolume(130)
        wait(400)
        assertEquals(listOf("pause", "volume 100", "seek 50000"), tv.orders)
        assertEquals(50_000, cast.stop())
        assertNull(cast.state)
        wait(10)
        assertEquals("stop", tv.orders.last())
        assertEquals("the person asked: nothing to tell", emptyList<String>(), heard.list)
    }

    @Test
    fun endOfTheVideoIsNotTheSameAsLeaving() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.now = TvStatus(TvStatus.State.PLAYING, 58_500, 60_000)
        wait(1_000)
        tv.now = TvStatus(TvStatus.State.STOPPED, 0, 0)
        wait(1_100)
        assertEquals(listOf("ended"), heard.list)
        assertEquals("the TV waits for the next one", "Sala", cast.state?.name)
        cast.load("b", 0, playing = true)
        wait(3_000)
        tv.now = TvStatus(TvStatus.State.PLAYING, 30_000, 60_000, "http://other/app.mp4")
        wait(1_100)
        assertEquals("ended", heard.list[0])
        assertTrue(heard.list[1].startsWith("left"))
        assertNull(cast.state)
    }

    @Test
    fun tvThatDisappearsGivesTheMomentBack() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.now = TvStatus(TvStatus.State.PLAYING, 30_000, 60_000)
        wait(1_100)
        tv.broken = true
        wait(3_000)
        assertEquals("a short failure of the Wi-Fi", emptyList<String>(), heard.list)
        wait(5_000)
        assertEquals(1, heard.list.size)
        assertTrue(heard.list[0], heard.list[0].matches(Regex("left 3\\d{4} off")))
    }

    @Test
    fun videoThatCannotBeSentIsTold() = runTest {
        heard.fail = true
        val cast = cast()
        cast.load("a", 7_000, playing = true)
        wait(100)
        assertEquals(listOf("unavailable no video"), heard.list)
        heard.fail = false
        cast.load("b", 0, playing = true)
        wait(100)
        assertTrue("the TV is still there for another one", "load http://h/b.mp4" in tv.orders)
        assertFalse(cast.state!!.loading)
    }

    @Test
    fun manyQuickTouchesGoToTheLastMoment() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.orders.clear()
        repeat(3) {
            cast.seek(cast.positionMs + 10_000)
            wait(150)
        }
        val wanted = cast.positionMs
        assertTrue("shown at once", wanted > 30_000)
        wait(500)
        assertEquals(1, tv.orders.size)
        assertTrue(tv.orders.single().removePrefix("seek ").toLong() in wanted - 500..wanted)
        tv.orders.clear()
        cast.seek(50_000)
        cast.load("b", 0, playing = true)
        wait(1_000)
        assertFalse("it was for the video before", "seek 50000" in tv.orders)
    }

    @Test
    fun oneBeforeGoesSilentAtOnce() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.orders.clear()
        cast.load("b", 0, playing = true)
        wait(500)
        assertEquals(listOf("pause", "stop", "load http://h/b.mp4", "play"), tv.orders)
        assertTrue(cast.state!!.playing)
    }

    @Test
    fun videoChangedWhilePausedWaitsForThePerson() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        wait(3_000)
        tv.orders.clear()
        cast.load("b", 0, playing = false)
        wait(5_000)
        assertEquals(listOf("stop"), tv.orders)
        cast.seek(12_000)
        cast.setPlaying(true)
        wait(100)
        assertEquals(listOf("stop", "stop", "load http://h/b.mp4", "play", "seek 12000"), tv.orders)
        assertEquals("stopped by the app, not by someone at the TV", emptyList<String>(), heard.list)
    }

    @Test
    fun leavingWhileTheTvOpensDoesNotLetItPlay() = runTest {
        val cast = cast()
        cast.load("a", 0, playing = true)
        cast.seek(9_000)
        assertEquals(9_000, cast.stop())
        wait(5_000)
        assertEquals("stop", tv.orders.last())
        assertFalse("load http://h/a.mp4" in tv.orders && tv.now.state == TvStatus.State.PLAYING)
    }

    @Test
    fun stopInTheMiddleIsAChoiceAtTheTv() {
        val state = TvState("Sala", playing = true, loading = false)
        val stopped = TvStatus(TvStatus.State.STOPPED, 0, 0)
        assertEquals(TvRules.Next.LEFT, TvRules.next(state, 20_000, 60_000, stopped, "http://h/a.mp4"))
        assertEquals(TvRules.Next.ENDED, TvRules.next(state, 57_000, 60_000, stopped, "http://h/a.mp4"))
        assertEquals("the TV wrote the address its own way", TvRules.Next.FOLLOW,
            TvRules.next(state, 0, 60_000, stopped.copy(state = TvStatus.State.PLAYING, address = "HTTP://H:80/a.mp4"), "http://h/a.mp4"))
    }
}

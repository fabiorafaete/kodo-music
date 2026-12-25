package com.youtubelite.app

import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.AudioType
import com.youtubelite.app.download.ContentRange
import com.youtubelite.app.download.DownloadEngine
import com.youtubelite.app.download.DownloadException
import com.youtubelite.app.download.DownloadException.Kind
import com.youtubelite.app.download.DownloadRetry
import com.youtubelite.app.download.DownloadState
import com.youtubelite.app.download.DownloadStore
import com.youtubelite.app.download.DownloadTask
import com.youtubelite.app.download.Fetcher
import com.youtubelite.app.download.NetState
import com.youtubelite.app.download.PlaylistCollector
import com.youtubelite.app.download.Publisher
import com.youtubelite.app.download.RangeDownloader
import com.youtubelite.app.download.TrackFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private fun track(n: Int) = TrackItem("id$n", "T$n", "https://x/$n")

/** Fake media server: answers `Range` and can drop, refuse or go silent on command. */
private class MediaServer(val content: ByteArray) {
    private val socket = ServerSocket(0)
    val url = "http://127.0.0.1:${socket.localPort}/a?itag=140&clen=${content.size}&lmt=1&sig=x"
    val ranges = CopyOnWriteArrayList<String>()
    /** Cuts the connection after this many bytes, once. */
    @Volatile var dropAfter = -1
    @Volatile var status = 206
    @Volatile var hang = false

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use { serve(it) } } }
            }
        }
    }

    private fun serve(c: java.net.Socket) {
        val lines = generateSequence(c.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        val range = lines.first { it.startsWith("Range:") }.substringAfter("bytes=")
        ranges += range
        val from = range.substringBefore('-').toInt()
        val to = minOf(range.substringAfter('-').toLong(), content.size - 1L).toInt()
        val out = c.getOutputStream()
        fun head(line: String, vararg h: String) =
            out.write(("HTTP/1.1 $line\r\nConnection: close\r\n" + h.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
        when {
            status == 200 -> { head("200 OK", "Content-Length: ${content.size}"); out.write(content) }
            status != 206 -> head("$status X", "Content-Length: 0")
            from >= content.size -> head("416 X", "Content-Range: bytes */${content.size}", "Content-Length: 0")
            else -> {
                head("206 Partial Content", "Content-Range: bytes $from-$to/${content.size}", "Content-Length: ${to - from + 1}")
                val cut = dropAfter
                if (cut >= 0) {
                    dropAfter = -1
                    out.write(content, from, minOf(cut, to - from + 1))
                } else if (hang) {
                    out.write(content, from, 100); out.flush(); Thread.sleep(30_000)
                } else out.write(content, from, to - from + 1)
            }
        }
        out.flush()
    }
}

class DownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val net = MutableStateFlow(NetState(online = true, wifi = true))
    private var wifiOnly = false
    private var parallel = 2

    @After fun end() = scope.cancel()

    private val audio = ByteArray(300_000) { (it * 31 % 251).toByte() }.also { "ftypdash".toByteArray().copyInto(it, 4) }

    private fun until(what: String, ok: () -> Boolean) {
        val limit = System.currentTimeMillis() + 5_000
        while (!ok()) {
            if (System.currentTimeMillis() > limit) fail("did not happen: $what")
            Thread.sleep(5)
        }
    }

    private fun engine(fetcher: Fetcher, file: File = File(tmp.root, "q.json")) = DownloadEngine(
        scope, fetcher, DownloadStore(file), net, { parallel }, { wifiOnly }, retryDelayMs = { _, _ -> 10L }
    )

    private class FakeFetcher(val work: suspend (DownloadTask) -> Unit) : Fetcher {
        val discarded = CopyOnWriteArrayList<String>()
        val calls = CopyOnWriteArrayList<DownloadTask>()
        override suspend fun fetch(task: DownloadTask, onProgress: (Long, Long) -> Unit) {
            calls += task
            work(task)
        }
        override fun discard(id: String) { discarded += id }
    }

    // --- Transfer ---

    @Test
    fun resumesAfterADrop() = runBlocking {
        val server = MediaServer(audio).apply { dropAfter = 120_000 }
        val part = File(tmp.root, "a.part")
        val http = RangeDownloader()
        try {
            http.download(server.url, emptyMap(), part) { _, _ -> }
            fail("should have dropped")
        } catch (e: DownloadException) {
            assertEquals(Kind.NETWORK, e.kind)
        }
        assertEquals(120_000L, part.length())
        http.download(server.url, emptyMap(), part) { _, _ -> }
        assertArrayEquals(audio, part.readBytes())
        assertTrue(server.ranges.last().startsWith("120000-"))
        // Already complete: the server answers 416 and nothing changes.
        http.download(server.url, emptyMap(), part) { _, _ -> }
        assertArrayEquals(audio, part.readBytes())
    }

    @Test
    fun downloadsInChunksAndRestartsIfRangeIsIgnored() = runBlocking {
        val server = MediaServer(audio)
        val part = File(tmp.root, "a.part")
        RangeDownloader(chunkBytes = 100_000).download(server.url, emptyMap(), part) { _, _ -> }
        assertEquals(listOf("0-99999", "100000-199999", "200000-299999"), server.ranges.toList())
        assertArrayEquals(audio, part.readBytes())

        part.writeBytes(ByteArray(50))
        server.status = 200
        RangeDownloader().download(server.url, emptyMap(), part) { _, _ -> }
        assertArrayEquals(audio, part.readBytes())
    }

    @Test
    fun cancelingAStalledConnectionWritesNothingElse() = runBlocking {
        val server = MediaServer(audio).apply { hang = true }
        val part = File(tmp.root, "a.part")
        val job = launch(Dispatchers.IO) { RangeDownloader(readTimeoutMs = 700).download(server.url, emptyMap(), part) { _, _ -> } }
        until("first bytes") { part.length() == 100L }
        // On Android disconnect() closes the socket at once; on desktop Java the read waits for its limit.
        withTimeout(5_000) { job.cancelAndJoin() }
        assertEquals(100L, part.length())
    }

    @Test
    fun refusalAndRateLimitAreHandledDifferently() = runBlocking {
        val server = MediaServer(audio)
        suspend fun kind(status: Int): Kind? {
            server.status = status
            return try {
                RangeDownloader().download(server.url, emptyMap(), File(tmp.root, "x.part")) { _, _ -> }
                null
            } catch (e: DownloadException) { e.kind }
        }
        assertEquals(Kind.BAD_SOURCE, kind(403))
        assertEquals(Kind.NETWORK, kind(429))
        assertEquals(Kind.NETWORK, kind(503))
        assertEquals(ContentRange(5, 9, 10), ContentRange.parse("bytes 5-9/10"))
        assertNull(ContentRange.parse("lixo"))
    }

    // --- One song from start to finish ---

    private class Folder : Publisher {
        val files = ConcurrentHashMap<String, ByteArray>()
        override fun isPlayable(file: File, expectedSec: Long) = true
        override fun publish(file: File, title: String, type: AudioType): String {
            files["$title.${type.extension}"] = file.readBytes()
            return "content://$title"
        }
    }

    private fun found(audioUrl: String, videoUrl: String = "") =
        ExtractResult(true, videoUrl, audioUrl, audioUrl.isBlank(), emptyMap(), "", 0, "")

    @Test
    fun partialFileIsReusedOnlyForTheSameSource() = runBlocking {
        val server = MediaServer(audio)
        val folder = Folder()
        val saved = mutableListOf<String>()
        val fetcher = TrackFetcher({ found(server.url).copy(loudnessDb = 2.5) }, folder, tmp.root,
            onPublished = { t, uri, loudness -> saved += "${t.title} $uri $loudness" })
        val task = DownloadTask(track(1))
        File(tmp.root, "${task.id}.part").writeBytes(ByteArray(1_000))
        File(tmp.root, "${task.id}.src").writeText("itag=251&clen=9&lmt=2")
        fetcher.fetch(task) { _, _ -> }
        assertTrue(server.ranges.single().startsWith("0-"))
        assertArrayEquals(audio, folder.files["T1.m4a"])
        assertEquals(listOf("T1 content://T1 2.5"), saved)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
        assertEquals("itag=140&clen=5&lmt=7", TrackFetcher.fingerprint("https://r2/v?lmt=7&sig=zz&itag=140&expire=9&clen=5"))
    }

    @Test
    fun errorPageIsNotASongAndVideoIsTheLastResort() = runBlocking {
        val html = MediaServer("<html>nada aqui, tente depois</html>".toByteArray())
        val folder = Folder()
        try {
            TrackFetcher({ found(html.url) }, folder, tmp.root).fetch(DownloadTask(track(1))) { _, _ -> }
            fail("accepted garbage")
        } catch (e: DownloadException) {
            assertEquals(Kind.BAD_SOURCE, e.kind)
        }
        assertTrue(folder.files.isEmpty())

        val good = MediaServer(audio)
        val asked = mutableListOf<String>()
        TrackFetcher({ asked += it; if ("ytl_alt" in it) found(good.url) else found("", "http://127.0.0.1:1/video") },
            folder, tmp.root).fetch(DownloadTask(track(2))) { _, _ -> }
        assertEquals(listOf("https://x/2", "https://x/2?ytl_alt=1"), asked)
        assertArrayEquals(audio, folder.files["T2.m4a"])
    }

    @Test
    fun lowQualityIsOnlyTheLastResort() = runBlocking {
        val low = MediaServer(audio + byteArrayOf(1))
        val lowUrl = low.url.replace("itag=140", "itag=139")
        val good = MediaServer(audio)
        val folder = Folder()
        val asked = mutableListOf<String>()
        suspend fun fetch(n: Int, second: () -> ExtractResult) =
            TrackFetcher({ asked += it; if ("ytl_alt" in it) second() else found(lowUrl) }, folder, tmp.root)
                .fetch(DownloadTask(track(n))) { _, _ -> }
        fetch(1) { found(good.url) }
        assertArrayEquals("128 kbps instead of 48", audio, folder.files["T1.m4a"])
        fetch(2) { found(lowUrl) }
        fetch(3) { found("", "http://127.0.0.1:1/video") }
        fetch(4) { throw IOException("offline") }
        (2..4).forEach { assertEquals("better than nothing", audio.size + 1, folder.files["T$it.m4a"]!!.size) }
        asked.clear()
        TrackFetcher({ asked += it; found(good.url) }, folder, tmp.root).fetch(DownloadTask(track(5))) { _, _ -> }
        assertEquals("the usual one asks once", 1, asked.size)
    }

    // --- Queue ---

    @Test
    fun oneFailureDoesNotStopThePlaylistNorExceedTheLimit() {
        val now = AtomicInteger()
        val peak = AtomicInteger()
        val fetcher = FakeFetcher {
            peak.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            try {
                Thread.sleep(5)
                if (it.track.id == "id3") throw DownloadException(Kind.PERMANENT, "Música indisponível")
            } finally { now.decrementAndGet() }
        }
        val e = engine(fetcher)
        e.enqueue((1..12).map(::track), fromPlaylist = true)
        until("end of the queue") { !e.progress.value.active }
        assertEquals(11, e.progress.value.completedCount)
        assertEquals("11 músicas baixadas, 1 falhou", e.progress.value.message)
        assertEquals("Música indisponível", e.tasks.value.single { it.isUnfinished }.error)
        assertEquals(2, peak.get())
    }

    @Test
    fun transientFailureRetriesAndBadSourceAsksForAnother() {
        val fetcher = FakeFetcher { if (it.attempts < 2) throw DownloadException(Kind.BAD_SOURCE, "recusado") }
        val e = engine(fetcher)
        e.enqueue(listOf(track(1)))
        until("success on the third attempt") { e.progress.value.completedCount == 1 }
        assertEquals(listOf(false, true, true), fetcher.calls.map { it.needsOtherSource })

        val never = FakeFetcher { throw DownloadException(Kind.NETWORK, "caiu") }
        val f = engine(never, File(tmp.root, "b.json"))
        f.enqueue(listOf(track(2)))
        until("giving up") { f.progress.value.failedCount == 1 }
        assertEquals(DownloadRetry.MAX_ATTEMPTS, never.calls.size)
        f.resume()
        until("new round") { never.calls.size > DownloadRetry.MAX_ATTEMPTS }
    }

    @Test
    fun cancelKeepsPartialToResumeOrDiscardsIt() {
        val open = CompletableDeferred<Unit>()
        var block = true
        val fetcher = FakeFetcher { if (block) awaitCancellation() else open.await() }
        val e = engine(fetcher)
        e.enqueue((1..4).map(::track))
        until("two running") { fetcher.calls.size == 2 }
        e.cancelAll(keepPartial = true)
        assertFalse(e.progress.value.active)
        assertEquals(4, e.progress.value.pausedCount)
        assertTrue(fetcher.discarded.isEmpty())

        block = false
        open.complete(Unit)
        e.resume()
        until("resumed") { e.progress.value.completedCount == 4 }

        block = true
        e.enqueue(listOf(track(9)))
        until("ninth running") { fetcher.calls.last().track.id == "id9" }
        e.cancelAll(keepPartial = false)
        until("partial file deleted") { fetcher.discarded.size == 1 }
        assertFalse(e.progress.value.active)
    }

    @Test
    fun closingTheNoticeForgetsFailuresAndKeepsWhatIsPaused() {
        val fetcher = FakeFetcher {
            when (it.track.id) {
                "id1" -> throw DownloadException(Kind.PERMANENT, "Música indisponível")
                "id3" -> awaitCancellation()
            }
        }
        val e = engine(fetcher)
        e.enqueue(listOf(track(1), track(2)))
        until("one failed") { !e.progress.value.active }
        e.dismiss()
        assertEquals("", e.progress.value.message)
        until("partial file deleted") { fetcher.discarded.toList() == listOf(DownloadTask(track(1)).id) }

        e.enqueue(listOf(track(3)))
        until("third running") { fetcher.calls.last().track.id == "id3" }
        e.cancelAll(keepPartial = true)
        e.dismiss()
        assertEquals("1 parada", e.progress.value.message)
        assertEquals(1, fetcher.discarded.size)
    }

    @Test
    fun queueSurvivesTheEndOfTheProcess() {
        val file = File(tmp.root, "q.json")
        val first = engine(FakeFetcher { awaitCancellation() }, file)
        first.enqueue((1..3).map(::track), fromPlaylist = true)
        until("progress saved") { DownloadStore(file).load().size == 3 }

        val fetcher = FakeFetcher { }
        val second = engine(fetcher, file)
        assertTrue(second.progress.value.active)
        assertTrue("only moves after start()", fetcher.calls.isEmpty())
        second.start()
        until("old queue finished") { second.progress.value.completedCount == 3 }
        assertTrue(DownloadStore(file).load().isEmpty())
    }

    @Test
    fun waitsOfflineAndWifiOnlyHoldsPlaylists() {
        net.value = NetState(online = false, wifi = false)
        val fetcher = FakeFetcher { }
        val e = engine(fetcher)
        e.enqueue(listOf(track(1)))
        Thread.sleep(50)
        assertTrue(fetcher.calls.isEmpty())
        assertTrue(e.progress.value.message.startsWith("Sem internet"))

        wifiOnly = true
        e.enqueue(listOf(track(2)), fromPlaylist = true)
        net.value = NetState(online = true, wifi = false)
        until("single song on mobile data") { e.progress.value.completedCount == 1 }
        Thread.sleep(50)
        assertEquals(listOf("id1"), fetcher.calls.map { it.track.id })
        assertTrue(e.progress.value.message.startsWith("Esperando o Wi-Fi"))
        net.value = NetState(online = true, wifi = true)
        until("playlist on Wi-Fi") { e.progress.value.completedCount == 2 }
    }

    @Test
    fun sameSongIsNotQueuedTwice() {
        val fetcher = FakeFetcher { awaitCancellation() }
        val e = engine(fetcher)
        assertEquals(1, e.enqueue(listOf(track(1), track(1), track(2).copy(isPlaylist = true))))
        assertEquals(0, e.enqueue(listOf(track(1))))
        assertEquals(1, e.progress.value.totalCount)
    }

    @Test
    fun delayGrowsAndRespectsTheServer() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L), (1..4).map { DownloadRetry.delayMs(it) })
        assertEquals(90_000L, DownloadRetry.delayMs(1, retryAfterSec = 90))
    }

    @Test
    fun wholePlaylistComesFromEveryPage() = runBlocking {
        var failures = 1
        val pages = mapOf("" to listOf(1, 2), "B" to listOf(3, 2), "C" to listOf(4))
        val next = mapOf("" to "B", "B" to "C", "C" to "")
        val got = mutableListOf<TrackItem>()
        val r = PlaylistCollector({ _, cursor ->
            if (cursor == "B" && failures-- > 0) SearchPage(false, emptyList(), false, "", "caiu", 4)
            else SearchPage(true, pages.getValue(cursor).map(::track), next.getValue(cursor) != "", next.getValue(cursor))
        }, { 1L }).collect("PL1") { got += it }
        assertEquals(PlaylistCollector.Result(4, true), r)
        assertEquals(listOf("id1", "id2", "id3", "id4"), got.map { it.id })

        val live = PlaylistCollector({ _, _ ->
            SearchPage(true, listOf(track(1), track(2).copy(live = true)), false, "")
        }, { 1L }).collect("PL1") { }
        assertEquals("a broadcast cannot be downloaded", PlaylistCollector.Result(1, true), live)

        val broken = PlaylistCollector({ _, _ -> SearchPage(false, emptyList(), false, "", "caiu", 4) }, { 1L }).collect("PL1") { }
        assertFalse(broken.complete)
    }
}

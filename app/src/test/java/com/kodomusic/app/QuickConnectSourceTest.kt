package com.kodomusic.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.kodomusic.app.player.QuickConnectSource
import com.kodomusic.app.player.SecondServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickConnectSourceTest {
    private val calls = mutableListOf<String>()
    private val asked = mutableListOf<DataSpec>()
    private val spec = DataSpec(Uri.parse("https://host/audio"))

    private inner class FakeSource(private val name: String, var failure: IOException? = null) : DataSource {
        override fun open(dataSpec: DataSpec): Long {
            calls += "$name open"
            asked += dataSpec
            failure?.let { throw it }
            return 7
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT.also { calls += "$name read" }
        override fun getUri(): Uri = Uri.parse("https://$name")
        override fun close() { calls += "$name close" }
        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    private fun failure(cause: IOException) = HttpDataSource.HttpDataSourceException(
        cause, spec, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN
    )

    private val quick = FakeSource("quick")
    private val patient = FakeSource("patient")
    private val source = QuickConnectSource(quick, patient)

    @After
    fun clearInterruption() {
        Thread.interrupted()
    }

    @Test
    fun answeredConnectionIsUsedAsItIs() {
        assertEquals(7, source.open(spec))
        source.read(ByteArray(1), 0, 1)
        source.close()
        assertEquals(listOf("quick open", "quick read", "quick close"), calls)
    }

    @Test
    fun unansweredConnectionIsAskedAgainAtOnceWithPatience() {
        quick.failure = failure(SocketTimeoutException())
        assertEquals(7, source.open(spec))
        source.read(ByteArray(1), 0, 1)
        assertEquals("https://patient", source.uri.toString())
        source.close()
        assertEquals(listOf("quick open", "quick close", "patient open", "patient read", "patient close"), calls)

        quick.failure = null
        calls.clear()
        source.open(spec)
        assertEquals("the next request is quick again", listOf("quick open"), calls)
    }

    private val song = DataSpec.Builder()
        .setUri("https://rr3---sn-near.googlevideo.com/videoplayback?mn=sn-near%2Csn-far-5j&fvip=1&sig=a%3D")
        .setPosition(5).setHttpRequestHeaders(mapOf("User-Agent" to "Test/1")).build()

    @Test
    fun silentServerIsReplacedByTheSecondOne() {
        quick.failure = failure(SocketTimeoutException())
        assertEquals(7, source.open(song))
        assertEquals(
            "https://rr1---sn-far-5j.googlevideo.com/videoplayback?mn=sn-near%2Csn-far-5j&fvip=1&sig=a%3D",
            asked.last().uri.toString()
        )
        assertEquals(song.position to song.httpRequestHeaders, asked.last().position to asked.last().httpRequestHeaders)
    }

    @Test
    fun refusalOfTheSecondServerDoesNotCondemnTheAddress() {
        val silence = failure(SocketTimeoutException())
        quick.failure = silence
        patient.failure = HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), song, ByteArray(0))
        assertSame(silence, assertThrows(IOException::class.java) { source.open(song) })
    }

    @Test
    fun addressWithoutAValidSecondServerIsKept() {
        val near = "https://rr3---sn-near.googlevideo.com/videoplayback"
        listOf(
            "$near?mn=sn-near&fvip=1", "$near?mn=sn-near,sn-far", near, "$near?mn=sn-near,evil.com/&fvip=1",
            "$near?mn=sn-near,sn-near&fvip=3", "https://other.com/a?mn=sn-near,sn-far&fvip=1", "file:///song.m4a"
        ).forEach { assertNull(it, SecondServer.of(Uri.parse(it))) }
    }

    @Test
    fun otherFailuresFollowTheRulesOfThePlayer() {
        val refused = HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), spec, ByteArray(0))
        for (error in listOf(refused, failure(ConnectException()))) {
            calls.clear()
            quick.failure = error
            assertSame(error, assertThrows(IOException::class.java) { source.open(spec) })
            assertEquals(listOf("quick open"), calls)
        }
        val last = failure(SocketTimeoutException())
        quick.failure = failure(SocketTimeoutException())
        patient.failure = last
        assertSame("only one more try", last, assertThrows(IOException::class.java) { source.open(spec) })
    }

    @Test
    fun songLeftBehindIsNotAskedAgain() {
        quick.failure = failure(SocketTimeoutException())
        Thread.currentThread().interrupt()
        assertThrows(IOException::class.java) { source.open(spec) }
        assertEquals(listOf("quick open"), calls)
    }

    @Test
    fun silentServerIsLeftBeforeTheWaitIsNoticedButOneLossStillFits() {
        assertTrue("the request that Android repeats after 1 s", QuickConnectSource.QUICK_MS >= 1_300)
        assertTrue("who skips videos waits less than 2 s", QuickConnectSource.VIDEO_MS <= 1_000)
        assertTrue("a slow network has its time in the second try", QuickConnectSource.PATIENT_MS >= 8_000)
    }

    @Test
    fun realRequestKeepsHeadersAndPosition() {
        val asked = mutableListOf<String>()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                server.accept().use { client ->
                    val lines = client.getInputStream().bufferedReader()
                    generateSequence { lines.readLine() }.takeWhile { it.isNotEmpty() }.forEach { asked += it.lowercase() }
                    client.getOutputStream().write("HTTP/1.1 206 X\r\nContent-Length: 3\r\nConnection: close\r\n\r\nabc".toByteArray())
                }
            }
            val real = QuickConnectSource.factory().createDataSource()
            val from = DataSpec.Builder().setUri("http://127.0.0.1:${server.localPort}/a").setPosition(5)
                .setHttpRequestHeaders(mapOf("User-Agent" to "Test/1")).build()
            assertEquals(3, real.open(from))
            val body = ByteArray(3)
            var read = 0
            while (read < 3) read += real.read(body, read, 3 - read)
            real.close()
            assertArrayEquals("abc".toByteArray(), body)
        }
        assertEquals(listOf("range: bytes=5-", "user-agent: test/1"), asked.filter { "range:" in it || "user-agent" in it }.sorted())
    }
}

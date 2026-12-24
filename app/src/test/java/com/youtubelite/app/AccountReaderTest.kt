package com.youtubelite.app

import com.youtubelite.app.data.AccountReader
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountReaderTest {
    private val menu = """{"actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"header":
        {"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"Ana "},{"text":"Lima"}]}}}}}}}]}"""

    /** Answers one request and returns what was received. */
    private fun ask(status: String, body: String): Pair<String, String> = ServerSocket(0).use { server ->
        var received = ""
        val serving = thread {
            server.accept().use { c ->
                val input = c.getInputStream().bufferedReader()
                val head = generateSequence(input::readLine).takeWhile { it.isNotEmpty() }.toList()
                val length = head.first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                received = head.joinToString("\n") + "\n" + String(CharArray(length).also { input.read(it) })
                val bytes = body.toByteArray()
                c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray() + bytes)
            }
        }
        val name = AccountReader("http://127.0.0.1:${server.localPort}") { 1_000_000L }.nameOf("SAPISID=key; SID=s")
        serving.join(3_000)
        name to received
    }

    @Test
    fun readsTheNameWithASignedRequest() {
        val (name, request) = ask("200 OK", menu)
        assertEquals("Ana Lima", name)
        assertTrue(request.startsWith("POST /youtubei/v1/account/account_menu"))
        assertTrue(request.contains("Cookie: SAPISID=key; SID=s"))
        assertTrue(request.contains("Authorization: " + AccountReader.authorization("SAPISID=key", 1_000)))
        assertTrue(request.contains(""""clientVersion":"1.19700101.01.00""""))
    }

    @Test
    fun failuresGiveAnEmptyName() {
        assertEquals("", ask("401 Unauthorized", "{}").first)
        assertEquals("", ask("200 OK", "<html>").first)
        assertEquals("connection refused", "", AccountReader("http://127.0.0.1:1").nameOf("SAPISID=key"))
        assertEquals("not signed in", "", AccountReader.parseName("""{"actions":[{"popup":{"sections":[]}}]}"""))
        assertEquals("Ana", AccountReader.parseName("""{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"Ana"}}}"""))
    }

    @Test
    fun signatureFollowsTheFormatOfThePage() {
        // SHA-1 of "1000 key https://music.youtube.com"
        val expected = java.security.MessageDigest.getInstance("SHA-1")
            .digest("1000 key https://music.youtube.com".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("SAPISIDHASH 1000_$expected", AccountReader.authorization("SID=s; __Secure-3PAPISID=key", 1_000))
    }
}

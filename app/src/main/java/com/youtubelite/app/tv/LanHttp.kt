package com.youtubelite.app.tv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * Talks to a TV. TVs only know plain HTTP, which the app forbids everywhere else, so this speaks it only with addresses of
 * the home network: whatever a device answers, nothing is sent to the internet.
 */
object LanHttp {
    class Answer(val status: Int, val body: String)

    private const val TIMEOUT_MS = 5_000
    private const val MAX_BYTES = 512 * 1024

    /** The address of this phone in the network of [url], for the TV to find it. */
    @Throws(IOException::class)
    fun addressTowards(url: String): InetAddress = DatagramSocket().use { socket ->
        val host = runCatching { URI(url).host }.getOrNull() ?: throw IOException("strange address")
        socket.connect(InetSocketAddress(InetAddress.getByName(host), 9)) // nothing is sent
        socket.localAddress
    }

    fun isAtHome(address: InetAddress): Boolean =
        address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress

    @Throws(IOException::class)
    fun send(
        method: String, url: String, headers: Map<String, String> = emptyMap(), body: String = "",
        timeoutMs: Int = TIMEOUT_MS
    ): Answer {
        val uri = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme == "http" && it.host != null }
            ?: throw IOException("strange address")
        val address = InetAddress.getByName(uri.host)
        if (!isAtHome(address)) throw IOException("not in the home network")
        val port = if (uri.port > 0) uri.port else 80
        val path = uri.rawPath.orEmpty().ifEmpty { "/" } + uri.rawQuery?.let { "?$it" }.orEmpty()
        val data = body.toByteArray()
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, port), TIMEOUT_MS)
            socket.soTimeout = timeoutMs
            val head = buildString {
                append("$method $path HTTP/1.1\r\nHost: ${uri.host}:$port\r\nConnection: close\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                if (data.isNotEmpty()) append("Content-Length: ${data.size}\r\n")
                append("\r\n")
            }
            socket.getOutputStream().apply {
                write(head.toByteArray() + data)
                flush()
            }
            return read(BufferedInputStream(socket.getInputStream()))
        }
    }

    private fun read(input: InputStream): Answer {
        val status = line(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("strange answer")
        val headers = headers(input)
        val body = when {
            headers["transfer-encoding"].equals("chunked", ignoreCase = true) -> chunked(input)
            else -> exactly(input, headers["content-length"]?.toIntOrNull())
        }
        return Answer(status, String(body))
    }

    fun headers(input: InputStream): Map<String, String> = buildMap {
        while (true) {
            val line = line(input)
            if (line.isEmpty() || size > 100) return@buildMap
            put(line.substringBefore(':').trim().lowercase(), line.substringAfter(':', "").trim())
        }
    }

    fun line(input: InputStream): String {
        val out = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) return out.toString().trimEnd('\r')
            if (out.length > 8_192) throw IOException("line too long")
            out.append(c.toChar())
        }
    }

    private fun chunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = line(input).substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("strange piece")
            if (size == 0) return out.toByteArray()
            if (size < 0 || out.size() + size > MAX_BYTES) throw IOException("answer too long")
            out.write(exactly(input, size))
            line(input)
        }
    }

    /** Without a size, until the TV closes the connection. */
    private fun exactly(input: InputStream, size: Int?): ByteArray {
        if (size != null && size !in 0..MAX_BYTES) throw IOException("answer too long")
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (size == null || out.size() < size) {
            val n = input.read(buffer, 0, if (size == null) buffer.size else minOf(buffer.size, size - out.size()))
            if (n < 0) if (size == null) break else throw IOException("answer cut")
            out.write(buffer, 0, n)
            if (out.size() > MAX_BYTES) throw IOException("answer too long")
        }
        return out.toByteArray()
    }
}

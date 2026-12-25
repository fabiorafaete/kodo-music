package com.kodomusic.app.tv

import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Something the TV can ask by parts. */
interface TvFile {
    /** [ENDLESS] for a broadcast, which is always received from the present. */
    val size: Long
    val type: String get() = "video/mp4"

    /** Writes from [from] until [to], not included. */
    fun write(from: Long, to: Long, out: OutputStream)

    companion object {
        const val ENDLESS = -1L
    }
}

/**
 * Gives the video to the TV, only while there is one in it. The address has a secret that changes with every video, so
 * nothing else in the network can ask for it.
 */
class TvServer(address: InetAddress) : AutoCloseable {
    private val socket = ServerSocket(0, 8, address)
    private val base = "http://${address.hostAddress}:${socket.localPort}"
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val threads = Executors.newCachedThreadPool { Thread(it, "tv").apply { isDaemon = true } }
    private val busy = AtomicInteger()

    @Volatile
    private var published: Pair<String, TvFile>? = null

    init {
        thread(name = "tv-server", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                if (busy.get() >= MAX_CLIENTS) { client.close(); continue }
                busy.incrementAndGet()
                open += client
                threads.execute {
                    try {
                        client.use(::answer)
                    } catch (_: Exception) {
                        // The TV leaves in the middle all the time: to seek, to stop.
                    } finally {
                        open -= client
                        busy.decrementAndGet()
                    }
                }
            }
        }
    }

    /** Takes the place of the one before. Returns the address for the TV. */
    fun publish(file: TvFile): String {
        val secret = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val path = "/$secret.${if (file.size == TvFile.ENDLESS) "ts" else "mp4"}"
        published = path to file
        return base + path
    }

    private fun answer(client: Socket) {
        client.soTimeout = 15_000
        val input = BufferedInputStream(client.getInputStream())
        val out = client.getOutputStream()
        val (method, path) = LanHttp.line(input).split(' ').let { it[0] to it.getOrElse(1) { "" } }
        val headers = LanHttp.headers(input)
        val file = published?.takeIf { it.first == path }?.second
        if (file == null || method !in setOf("GET", "HEAD")) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        if (file.size == TvFile.ENDLESS) {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: ${file.type}\r\ntransferMode.dlna.org: Streaming\r\n" +
                "contentFeatures.dlna.org: ${DlnaTv.LIVE_FEATURES}\r\nConnection: close\r\n\r\n").toByteArray())
            if (method == "GET") file.write(0, Long.MAX_VALUE, out)
            return
        }
        val asked = headers["range"]
        val range = range(asked, file.size)
        if (range == null) {
            out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${file.size}\r\n" +
                "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
            return
        }
        val (from, to) = range
        out.write(buildString {
            append(if (asked == null) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 206 Partial Content\r\n")
            append("Content-Type: ${file.type}\r\nContent-Length: ${to - from}\r\nAccept-Ranges: bytes\r\n")
            if (asked != null) append("Content-Range: bytes $from-${to - 1}/${file.size}\r\n")
            append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: ${DlnaTv.FEATURES}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray())
        if (method == "GET") file.write(from, to, out)
        out.flush()
    }

    override fun close() {
        published = null
        runCatching { socket.close() }
        open.forEach { runCatching { it.close() } }
        threads.shutdownNow()
    }

    companion object {
        private const val MAX_CLIENTS = 8

        /** From and to (not included) of a "Range" header; everything without one, null when it is outside the file. */
        fun range(header: String?, size: Long): Pair<Long, Long>? {
            if (header == null) return 0L to size
            val (first, last) = Regex("""bytes=(\d*)-(\d*)$""").find(header.trim())?.destructured ?: return 0L to size
            val from = first.toLongOrNull() ?: (size - (last.toLongOrNull() ?: return null)).coerceAtLeast(0)
            val to = if (first.isEmpty()) size else last.toLongOrNull()?.plus(1)?.coerceAtMost(size) ?: size
            return if (from in 0 until to) from to to else null
        }
    }
}

package com.kodomusic.app.tv

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Asks the home network who can show a video (SSDP). */
object TvFinder {
    /** The question gives the TVs one second to answer: with one found, waiting longer brings no other. */
    private const val ENOUGH_MS = 1_400L
    private const val NOBODY_MS = 3_500L
    private const val DESCRIBE_MS = 1_000L
    private const val LOOK_MS = 100L

    /** A lost question would hide the TV. */
    private val ASK_AT_MS = longArrayOf(0, 300, 1_400, 2_300)

    private const val KIND = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private val QUESTION = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: $KIND\r\n\r\n"

    /** By name, so that each TV is always in the same place of the list. Blocks for [ENOUGH_MS], or [NOBODY_MS] with none. */
    fun find(everyone: InetSocketAddress = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 1900)): List<TvDevice> {
        // One that is slow to describe itself does not hold the others.
        val threads = Executors.newCachedThreadPool()
        try {
            val tvs = mutableMapOf<String, Future<TvDevice?>>()
            DatagramSocket().use { socket ->
                val start = System.nanoTime()
                val question = QUESTION.toByteArray()
                var asked = 0
                while (true) {
                    val time = (System.nanoTime() - start) / 1_000_000
                    if (time >= NOBODY_MS || time >= ENOUGH_MS && tvs.values.any { it.isDone && it.get() != null }) break
                    if (asked < ASK_AT_MS.size && time >= ASK_AT_MS[asked]) {
                        socket.send(DatagramPacket(question, question.size, everyone))
                        asked++
                    }
                    val location = location(receive(socket) ?: continue) ?: continue
                    tvs.getOrPut(location) {
                        threads.submit(Callable { runCatching { DlnaTv.open(location)?.first }.getOrNull() })
                    }
                }
            }
            val end = System.nanoTime() + DESCRIBE_MS * 1_000_000
            return tvs.values.mapNotNull { tv ->
                runCatching { tv.get((end - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS) }.getOrNull()
            }.sortedBy { it.name.lowercase() }
        } finally {
            threads.shutdownNow()
        }
    }

    private fun receive(socket: DatagramSocket): String? {
        socket.soTimeout = LOOK_MS.toInt()
        val packet = DatagramPacket(ByteArray(4_096), 4_096)
        return try {
            socket.receive(packet)
            String(packet.data, 0, packet.length)
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    fun location(answer: String): String? = answer.lineSequence()
        .firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()?.ifBlank { null }
}

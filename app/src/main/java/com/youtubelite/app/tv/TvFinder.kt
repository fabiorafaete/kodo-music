package com.youtubelite.app.tv

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/** Asks the home network who can show a video (SSDP). Blocks for [WAIT_MS]. */
object TvFinder {
    private const val WAIT_MS = 3_500L
    private const val KIND = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private val QUESTION = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $KIND\r\n\r\n"

    fun find(onFound: (TvDevice) -> Unit) = DatagramSocket().use { socket ->
        val all = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 1900)
        val question = QUESTION.toByteArray()
        val end = System.nanoTime() + WAIT_MS * 1_000_000
        val seen = mutableSetOf<String>()
        // A lost question would hide the TV.
        repeat(2) { socket.send(DatagramPacket(question, question.size, all)) }
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return@use
            socket.soTimeout = left.toInt()
            val packet = DatagramPacket(ByteArray(4_096), 4_096)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                return@use
            }
            val location = location(String(packet.data, 0, packet.length)) ?: continue
            if (!seen.add(location)) continue
            runCatching { DlnaTv.open(location) }.getOrNull()?.let { onFound(it.first) }
        }
    }

    fun location(answer: String): String? = answer.lineSequence()
        .firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()?.ifBlank { null }
}

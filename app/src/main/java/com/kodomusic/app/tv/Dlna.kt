package com.kodomusic.app.tv

import java.io.IOException
import java.net.URI

/** A TV found in the network. */
data class TvDevice(val name: String, val location: String)

/** What the TV says it is doing, whoever asked for it: the phone or its own remote control. */
data class TvStatus(val state: State, val positionMs: Long, val durationMs: Long, val address: String = "") {
    enum class State { PLAYING, PAUSED, LOADING, STOPPED }
}

/** The orders a TV understands. Every one blocks on the network and throws when the TV does not obey. */
interface TvLink {
    /** [type] and [size] as in [TvFile]. */
    fun load(address: String, title: String, type: String, size: Long, durationMs: Long)
    fun play()
    fun pause()
    fun stop()
    fun seek(positionMs: Long)
    fun status(): TvStatus

    /** From 0 to 100, or null when the TV does not say. */
    fun volume(): Int?
    fun setVolume(volume: Int)
}

/** DLNA (UPnP AV): what most TVs speak without installing anything. */
class DlnaTv(private val transport: String, private val rendering: String?) : TvLink {

    override fun load(address: String, title: String, type: String, size: Long, durationMs: Long) {
        val live = size == TvFile.ENDLESS
        val measures = if (live) "" else """ size="$size" duration="${TvTime.write(durationMs)}""""
        val item = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" """ +
            """xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">""" +
            """<item id="1" parentID="0" restricted="1"><dc:title>${Xml.escape(title)}</dc:title>""" +
            """<upnp:class>object.item.videoItem</upnp:class>""" +
            """<res protocolInfo="http-get:*:$type:${if (live) LIVE_FEATURES else FEATURES}"$measures>""" +
            """${Xml.escape(address)}</res></item></DIDL-Lite>"""
        ask(transport, AV, "SetAVTransportURI", "CurrentURI" to address, "CurrentURIMetaData" to item, timeoutMs = PERMISSION_MS)
    }

    override fun play() { ask(transport, AV, "Play", "Speed" to "1") }
    override fun pause() { ask(transport, AV, "Pause") }
    override fun stop() { ask(transport, AV, "Stop") }
    override fun seek(positionMs: Long) {
        ask(transport, AV, "Seek", "Unit" to "REL_TIME", "Target" to TvTime.write(positionMs))
    }

    override fun status(): TvStatus {
        val state = when (Xml.text(ask(transport, AV, "GetTransportInfo"), "CurrentTransportState")) {
            "PLAYING" -> TvStatus.State.PLAYING
            "PAUSED_PLAYBACK" -> TvStatus.State.PAUSED
            "TRANSITIONING" -> TvStatus.State.LOADING
            else -> TvStatus.State.STOPPED
        }
        val at = ask(transport, AV, "GetPositionInfo")
        return TvStatus(
            state, TvTime.read(Xml.text(at, "RelTime")), TvTime.read(Xml.text(at, "TrackDuration")),
            Xml.unescape(Xml.text(at, "TrackURI"))
        )
    }

    override fun volume(): Int? = rendering?.let {
        runCatching { Xml.text(ask(it, RENDERING, "GetVolume", "Channel" to "Master"), "CurrentVolume").toInt() }.getOrNull()
    }

    override fun setVolume(volume: Int) {
        ask(rendering ?: return, RENDERING, "SetVolume", "Channel" to "Master", "DesiredVolume" to "$volume")
    }

    private fun ask(
        url: String, service: String, action: String, vararg values: Pair<String, String>, timeoutMs: Int = ANSWER_MS
    ): String {
        val content = (listOf("InstanceID" to "0") + values).joinToString("") { (k, v) -> "<$k>${Xml.escape(v)}</$k>" }
        val body = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""" +
            """<u:$action xmlns:u="$service">$content</u:$action></s:Body></s:Envelope>"""
        val answer = LanHttp.send(
            "POST", url, mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$service#$action\""), body, timeoutMs
        )
        if (answer.status != 200) throw IOException("$action: ${answer.status} ${Xml.text(answer.body, "errorCode")}")
        return answer.body
    }

    companion object {
        private const val AV = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"

        private const val ANSWER_MS = 5_000

        /** The first time, some TVs ask in their screen whether the phone may show videos there. */
        private const val PERMISSION_MS = 25_000

        /** Any part of the file can be asked, and it is played while it arrives. */
        const val FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=1;DLNA.ORG_FLAGS=01700000000000000000000000000000"

        /** Without an end and only from the present: there are no parts to ask for. */
        const val LIVE_FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=8D100000000000000000000000000000"

        /** Opens the description of the device. Null when it does not play what others send. */
        fun open(location: String): Pair<TvDevice, DlnaTv>? {
            val answer = LanHttp.send("GET", location)
            return if (answer.status == 200) read(location, answer.body) else null
        }

        fun read(location: String, description: String): Pair<TvDevice, DlnaTv>? {
            val services = Regex("<service>.*?</service>", RegexOption.DOT_MATCHES_ALL).findAll(description).map { it.value }
            fun control(type: String) = services.firstOrNull { ":$type:" in Xml.text(it, "serviceType") }
                ?.let { Xml.unescape(Xml.text(it, "controlURL")) }?.ifBlank { null }
                ?.let { runCatching { URI(location).resolve(it).toString() }.getOrNull() }
            val transport = control("AVTransport") ?: return null
            val name = Xml.unescape(Xml.text(description, "friendlyName")).ifBlank { URI(location).host.orEmpty() }
            return TvDevice(name, location) to DlnaTv(transport, control("RenderingControl"))
        }
    }
}

/** The little of XML that TVs use. */
object Xml {
    fun text(xml: String, tag: String): String =
        Regex("<(?:\\w+:)?$tag(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?$tag>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.trim().orEmpty()

    fun escape(text: String): String = text.filter { it >= ' ' }.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    fun unescape(text: String): String = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")
}

/** "0:03:25", as TVs write a moment. */
object TvTime {
    fun write(ms: Long): String = (ms.coerceAtLeast(0) / 1000).let { s ->
        "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    }

    /** 0 for what is not a time, as "NOT_IMPLEMENTED". */
    fun read(text: String): Long {
        val parts = text.trim().substringBefore('.').split(':').map { it.toLongOrNull() ?: return 0 }
        return if (parts.size == 3) (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000 else 0
    }
}

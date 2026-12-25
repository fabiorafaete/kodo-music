package com.kodomusic.app.player

import com.kodomusic.app.data.VideoStream

/**
 * Describes the files of a video to the player (a DASH manifest), so that it can go from one resolution to another in the
 * middle. The addresses are the internal ones: the real ones expire, and [StreamResolver] renews them.
 */
object VideoManifest {
    /** Null when there is no picture or no sound. */
    fun of(streams: List<VideoStream>, clearerSound: Boolean, seconds: Double, address: (Int) -> String): String? {
        val pictures = streams.filter { it.isPicture }.sortedBy { it.bitrate }
        val sounds = streams.filterNot { it.isPicture }
        // Only one: the two sounds are cut at different points, and changing between them could be heard.
        val sound = sounds.firstOrNull { clearerSound && it.mime == CLEARER_SOUND } ?: sounds.firstOrNull()
        if (pictures.isEmpty() || sound == null || seconds <= 0) return null
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"")
            append(" type=\"static\" minBufferTime=\"PT2S\" mediaPresentationDuration=\"PT${seconds}S\"><Period>")
            append(set("video", pictures, address)).append(set("audio", listOf(sound), address))
            append("</Period></MPD>")
        }
    }

    /** The exact duration is in the address; the one of the answer is rounded. */
    fun seconds(streams: List<VideoStream>, rounded: Long): Double =
        streams.firstNotNullOfOrNull { seconds(it.url) } ?: rounded.toDouble()

    fun seconds(url: String): Double? = DURATION.find(url)?.groupValues?.get(1)?.toDoubleOrNull()

    private fun set(type: String, streams: List<VideoStream>, address: (Int) -> String) = buildString {
        append("<AdaptationSet contentType=\"$type\" mimeType=\"${xml(streams[0].mime)}\" subsegmentAlignment=\"true\">")
        streams.forEach { s ->
            append("<Representation id=\"${s.itag}\" codecs=\"${xml(s.codecs)}\" bandwidth=\"${s.bitrate}\"")
            if (s.isPicture) append(" width=\"${s.width}\" height=\"${s.height}\"")
            if (s.isPicture && s.fps > 0) append(" frameRate=\"${s.fps}\"")
            append("><BaseURL>${xml(address(s.itag))}</BaseURL>")
            append("<SegmentBase indexRange=\"${xml(s.index)}\"><Initialization range=\"${xml(s.init)}\"/></SegmentBase>")
            append("</Representation>")
        }
        append("</AdaptationSet>")
    }

    private fun xml(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private const val CLEARER_SOUND = "audio/webm"
    private val DURATION = Regex("[?&]dur=([0-9.]+)")
}

package com.youtubelite.app.download

import com.youtubelite.app.text.InterfaceText
import java.io.File

data class AudioType(val extension: String, val mime: String)

object AudioFiles {
    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
            .trimEnd('.', ' ')
        return cleaned.ifBlank { "${InterfaceText.FALLBACK_FILE_NAME}_${System.currentTimeMillis()}" }
    }

    /** The type comes from the content, not from the server: an error page never becomes a song. */
    fun detect(file: File): AudioType? {
        val head = ByteArray(12)
        val read = file.inputStream().use { it.read(head) }
        return if (read < head.size) null else detect(head)
    }

    fun detect(h: ByteArray): AudioType? {
        fun byte(i: Int) = h[i].toInt() and 0xFF
        fun text(from: Int, to: Int) = String(h, from, to - from, Charsets.ISO_8859_1)
        return when {
            text(4, 8) == "ftyp" -> AudioType("m4a", "audio/mp4")
            byte(0) == 0x1A && byte(1) == 0x45 && byte(2) == 0xDF && byte(3) == 0xA3 -> AudioType("webm", "audio/webm")
            text(0, 4) == "OggS" -> AudioType("ogg", "audio/ogg")
            text(0, 3) == "ID3" || (byte(0) == 0xFF && byte(1) and 0xE6 == 0xE2) -> AudioType("mp3", "audio/mpeg")
            else -> null
        }
    }
}

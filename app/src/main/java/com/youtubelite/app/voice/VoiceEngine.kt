package com.youtubelite.app.voice

import java.io.Closeable
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Hears the name of the assistant. Every call comes from the thread of the microphone, except [close]. */
class NameDetector private constructor(private val handle: Long) : Closeable {
    private var closed = false

    /** How the person called, if the 80 ms in [sound] complete the name. */
    @Synchronized
    fun push(sound: ByteBuffer): Call? = when (if (closed) 0 else VoiceBridge.push(handle, sound)) {
        1 -> Call.NAME
        2 -> Call.PERHAPS
        else -> null
    }

    /** The last [samples], so that nothing said right after the name is lost. */
    @Synchronized
    fun recent(samples: Int): ByteArray {
        if (closed) return ByteArray(0)
        val copy = soundBuffer(samples)
        val count = VoiceBridge.recent(handle, copy, samples).coerceAtLeast(0)
        return ByteArray(count * Microphone.SAMPLE_BYTES).also(copy::get)
    }

    @Synchronized
    fun reset() {
        if (!closed) VoiceBridge.reset(handle)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        VoiceBridge.destroy(handle)
    }

    companion object {
        /** Null if the model or the library is broken: then the app works without the assistant. */
        fun open(model: InputStream): NameDetector? = try {
            val bytes = model.use { it.readBytes() }
            val direct = ByteBuffer.allocateDirect(bytes.size).put(bytes)
            VoiceBridge.create(direct).takeIf { it != 0L }?.let(::NameDetector)
        } catch (_: LinkageError) {
            null
        }

        fun soundBuffer(samples: Int): ByteBuffer =
            ByteBuffer.allocateDirect(samples * Microphone.SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    }
}

/** Understands what was said and orders what was found. */
interface VoiceLanguage {
    fun parse(readings: List<String>): VoiceCommand
    fun rank(command: VoiceCommand, candidates: List<Candidate>): List<Ranked>
}

object NativeVoiceLanguage : VoiceLanguage {
    override fun parse(readings: List<String>): VoiceCommand =
        VoiceJson.command(VoiceBridge.parse(VoiceJson.readings(readings)))

    override fun rank(command: VoiceCommand, candidates: List<Candidate>): List<Ranked> =
        VoiceJson.ranked(VoiceBridge.rank(VoiceJson.request(command, candidates)), candidates.size)
}

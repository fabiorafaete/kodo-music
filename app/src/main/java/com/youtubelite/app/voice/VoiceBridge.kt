package com.youtubelite.app.voice

import java.nio.ByteBuffer

/** JNI declarations of `libkodovoice.so`, built from the `voice` folder. Only `VoiceEngine.kt` uses them. */
internal object VoiceBridge {
    init {
        System.loadLibrary("kodovoice")
    }

    /** [model] is a direct buffer. Returns a handle, or 0 if the model cannot be read. */
    external fun create(model: ByteBuffer): Long

    /** 80 ms of sound in a direct buffer. 1 when the name was called, 2 when perhaps, 0 when not, -1 on failure. */
    external fun push(handle: Long, sound: ByteBuffer): Int

    /** Copies the last [count] samples to a direct buffer. Returns how many, or -1. */
    external fun recent(handle: Long, out: ByteBuffer, count: Int): Int
    external fun reset(handle: Long)
    external fun destroy(handle: Long)

    /** A JSON list of readings in, a JSON command out. */
    external fun parse(readings: String): String

    /** A JSON request in, the JSON candidates in order out. */
    external fun rank(request: String): String
}

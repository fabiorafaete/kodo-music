package com.youtubelite.app.tv

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Opens a part of one of the files of the video, wherever it is. */
fun interface TvSource {
    @Throws(IOException::class)
    fun open(itag: Int, from: Long, size: Long): InputStream
}

/** One of the files, as the library describes it. */
class TvTrack(val itag: Int, val headerSize: Int, val indexFrom: Long, val indexTo: Long)

/** The [JoinedMp4] of a video, with its content brought from the internet as the TV asks for it. */
class TvVideo private constructor(
    private val plan: JoinedMp4, private val tracks: List<TvTrack>, private val source: TvSource
) : TvFile {
    override val size: Long get() = plan.size

    override fun write(from: Long, to: Long, out: OutputStream) {
        val readers = tracks.map { Reader(it.itag, source) }
        try {
            plan.read(
                from, to,
                { at, count -> out.write(plan.header, at, count); true },
                { file, at, count -> readers[file].copy(at, count, out); true }
            )
        } finally {
            readers.forEach(Closeable::close)
        }
    }

    /** Reads ahead in blocks: the TV asks for one second of each file at a time, and a connection for each would be slow. */
    private class Reader(private val itag: Int, private val source: TvSource) : Closeable {
        private var input: InputStream? = null
        private var at = 0L
        private var left = 0L
        private val buffer = ByteArray(32 * 1024)

        fun copy(from: Long, count: Int, out: OutputStream) {
            var done = 0
            var failures = 0
            while (done < count) {
                val n = try {
                    next(from + done, count - done)
                } catch (e: IOException) {
                    close()
                    if (++failures > RETRY_MS.size) throw e
                    Thread.sleep(RETRY_MS[failures - 1])
                    continue
                }
                failures = 0
                out.write(buffer, 0, n)
                done += n
            }
        }

        private fun next(from: Long, count: Int): Int {
            // The lists between two pieces are short: reading over them is faster than opening again.
            while (input != null && from > at && from - at <= SHORT_JUMP && from - at < left) {
                val n = input!!.read(buffer, 0, minOf(buffer.size.toLong(), from - at).toInt())
                if (n <= 0) throw IOException("cut")
                at += n
                left -= n
            }
            if (input == null || at != from || left <= 0) {
                close()
                input = source.open(itag, from, BLOCK)
                at = from
                left = BLOCK
            }
            val n = input!!.read(buffer, 0, minOf(buffer.size.toLong(), count.toLong(), left).toInt())
            if (n <= 0) throw IOException("cut")
            at += n
            left -= n
            return n
        }

        override fun close() {
            runCatching { input?.close() }
            input = null
        }
    }

    companion object {
        private const val BLOCK = 2L * 1024 * 1024
        private const val SHORT_JUMP = 64 * 1024L
        private const val FIRST_BYTES = 6 * 1024
        /** As many as the connections Android keeps open to use again: a new one costs more than waiting for a turn. */
        private const val AT_ONCE = 5
        private val RETRY_MS = longArrayOf(300, 1_000, 2_000, 4_000, 8_000)

        /** Reads the lists of both files. For a film of one hour that is about 1 MB. */
        @Throws(IOException::class)
        fun open(picture: TvTrack, sound: TvTrack, source: TvSource): TvVideo {
            val threads = Executors.newFixedThreadPool(AT_ONCE)
            try {
                fun part(track: TvTrack, from: Long, size: Int) = Callable {
                    source.open(track.itag, from, size.toLong()).use { it.readNBytesOrFail(size) }
                }
                val tracks = listOf(picture, sound)
                val files = tracks.map { track ->
                    threads.submit(part(track, 0, (track.indexTo + 1).toInt())) // the index comes right after the header
                }.mapIndexed { i, start ->
                    val (bytes, track) = start.get() to tracks[i]
                    FragmentedMp4(
                        bytes.copyOf(track.headerSize), bytes.copyOfRange(track.indexFrom.toInt(), bytes.size), track.indexTo + 1
                    )
                }
                val sources = files.mapIndexed { i, file ->
                    val heads = file.pieces.map { piece ->
                        threads.submit(Callable {
                            val first = part(tracks[i], piece.offset, minOf(FIRST_BYTES, piece.size)).call()
                            val size = FragmentedMp4.headSize(first) ?: throw IOException("no list of samples")
                            if (size <= first.size) first
                            else if (size > piece.size) throw IOException("strange list")
                            else part(tracks[i], piece.offset, size).call()
                        })
                    }
                    JoinedMp4.Source(file, file.samples(heads.map { it.get() }))
                }
                return TvVideo(JoinedMp4.of(sources[0], sources[1]), tracks, source)
            } catch (e: ExecutionException) {
                throw e.cause as? IOException ?: IOException(e.cause)
            } finally {
                threads.shutdownNow()
            }
        }

        private fun InputStream.readNBytesOrFail(size: Int): ByteArray {
            val all = ByteArray(size)
            var at = 0
            while (at < size) {
                val n = read(all, at, size - at)
                if (n < 0) throw IOException("cut")
                at += n
            }
            return all
        }
    }
}

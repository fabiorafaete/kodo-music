package com.kodomusic.app.tv

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Opens the files of the video, wherever they are. */
interface TvSource {
    @Throws(IOException::class)
    fun open(itag: Int, from: Long, size: Long): InputStream

    /** Many parts at once, as [ByteRanges] reads them. */
    @Throws(IOException::class)
    fun openParts(itag: Int, parts: List<ByteRanges.Part>): InputStream
}

/** One of the files, as the library describes it. */
class TvTrack(val itag: Int, val headerSize: Int, val indexFrom: Long, val indexTo: Long)

/** A video that already comes with picture and sound in one file: it goes to the TV as it is. */
class WholeVideo(private val itag: Int, override val size: Long, private val source: TvSource) : TvFile {
    override fun write(from: Long, to: Long, out: OutputStream) = TvVideo.Reader(itag, source).use { reader ->
        var at = from
        while (at < to) {
            val count = minOf(to - at, AT_A_TIME).toInt()
            reader.copy(at, count, out)
            at += count
        }
    }

    private companion object {
        const val AT_A_TIME = 1024 * 1024L
    }
}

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
    internal class Reader(private val itag: Int, private val source: TvSource) : Closeable {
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

    internal companion object {
        private const val BLOCK = 2L * 1024 * 1024
        private const val SHORT_JUMP = 64 * 1024L
        private const val FIRST_BYTES = 6 * 1024
        /** As many as the connections Android keeps open to use again: a new one costs more than waiting for a turn. */
        private const val AT_ONCE = 5
        private val LIST_RETRY_MS = longArrayOf(300, 1_000)
        private val RETRY_MS = longArrayOf(300, 1_000, 2_000, 4_000, 8_000)

        /** More than 40 in one request are refused. */
        private const val PARTS_AT_ONCE = 25

        /** Reads the lists of both files: for a film of one hour, 1100 lists in 50 requests. */
        @Throws(IOException::class)
        fun open(picture: TvTrack, sound: TvTrack, source: TvSource): TvVideo {
            val threads = Executors.newFixedThreadPool(AT_ONCE)
            try {
                val tracks = listOf(picture, sound)
                val files = tracks.map { track ->
                    // The index comes right after the header.
                    threads.submit(Callable { readPart(source, track.itag, ByteRanges.Part(0, (track.indexTo + 1).toInt())) })
                }.mapIndexed { i, start ->
                    val (bytes, track) = start.get() to tracks[i]
                    FragmentedMp4(
                        bytes.copyOf(track.headerSize), bytes.copyOfRange(track.indexFrom.toInt(), bytes.size), track.indexTo + 1
                    )
                }
                val sources = files.mapIndexed { i, file ->
                    JoinedMp4.Source(file, file.samples(heads(threads, source, tracks[i].itag, file.pieces)))
                }
                return TvVideo(JoinedMp4.of(sources[0], sources[1]), tracks, source)
            } catch (e: ExecutionException) {
                throw e.cause as? IOException ?: IOException(e.cause)
            } finally {
                threads.shutdownNow()
            }
        }

        /** The list at the beginning of each piece. The first one tells how long the others are, more or less. */
        private fun heads(
            threads: ExecutorService, source: TvSource, itag: Int, pieces: List<FragmentedMp4.Piece>
        ): List<ByteArray> {
            fun ask(parts: List<ByteRanges.Part>): List<ByteArray> = parts.chunked(PARTS_AT_ONCE)
                .map { group -> threads.submit(Callable { readParts(source, itag, group) }) }.flatMap { it.get() }

            fun sizeOf(head: ByteArray, piece: FragmentedMp4.Piece): Int =
                FragmentedMp4.headSize(head)?.takeIf { it <= piece.size } ?: throw IOException("strange list")

            val first = pieces.firstOrNull() ?: throw IOException("no pieces")
            val usual = sizeOf(ask(listOf(ByteRanges.Part(first.offset, minOf(FIRST_BYTES, first.size)))).single(), first)
            val heads = ask(pieces.map { ByteRanges.Part(it.offset, minOf(usual + usual / 4, it.size)) }).toMutableList()
            val short = heads.indices.filter { sizeOf(heads[it], pieces[it]) > heads[it].size }
            ask(short.map { ByteRanges.Part(pieces[it].offset, sizeOf(heads[it], pieces[it])) })
                .forEachIndexed { i, head -> heads[short[i]] = head }
            return heads
        }

        private fun readParts(source: TvSource, itag: Int, parts: List<ByteRanges.Part>): List<ByteArray> {
            if (parts.size == 1) return listOf(readPart(source, itag, parts[0]))
            return again {
                val found = source.openParts(itag, parts).use(ByteRanges::read)
                parts.map { part -> found[part.from]?.takeIf { it.size == part.size } ?: throw IOException("part missing") }
            }
        }

        private fun readPart(source: TvSource, itag: Int, part: ByteRanges.Part): ByteArray =
            again { source.open(itag, part.from, part.size.toLong()).use { it.exactly(part.size) } }

        /** One lost answer among dozens does not lose the video. */
        private fun <T> again(read: () -> T): T {
            for (wait in LIST_RETRY_MS) {
                try {
                    return read()
                } catch (_: IOException) {
                    Thread.sleep(wait)
                }
            }
            return read()
        }
    }
}

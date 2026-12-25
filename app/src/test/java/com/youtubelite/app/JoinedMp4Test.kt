package com.youtubelite.app

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import com.youtubelite.app.tv.FragmentedMp4
import com.youtubelite.app.tv.JoinedMp4
import com.youtubelite.app.tv.Mp4Boxes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The files of the test were made with ffmpeg, cut as the ones of YouTube. The readers of the player say what they have. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JoinedMp4Test {
    private fun file(name: String) = checkNotNull(javaClass.getResourceAsStream("/tv/$name")).readBytes()
    private val picture = file("video.mp4")
    private val sound = file("audio.mp4")

    private fun read(bytes: ByteArray): FragmentedMp4 {
        val index = Mp4Boxes.inside(bytes).first { it.type == "sidx" }
        return FragmentedMp4(bytes.copyOf(index.start), bytes.copyOfRange(index.start, index.end), index.end.toLong())
    }

    private fun source(bytes: ByteArray) = read(bytes).let { f ->
        JoinedMp4.Source(f, f.samples(f.pieces.map { bytes.copyOfRange(it.offset.toInt(), (it.offset + it.size).toInt()) }))
    }

    private val joined by lazy { JoinedMp4.of(source(picture), source(sound)) }

    private fun part(from: Long, to: Long): ByteArray = ByteArrayOutputStream().also { out ->
        joined.read(from, to,
            { at, n -> out.write(joined.header, at, n); true },
            { file, at, n -> out.write(if (file == 0) picture else sound, at.toInt(), n); true })
    }.toByteArray()

    private class Sample(val timeUs: Long, val key: Boolean, val data: List<Byte>) {
        override fun equals(other: Any?) = other is Sample && other.key == key && other.data == data &&
            kotlin.math.abs(other.timeUs - timeUs) <= 1
        override fun hashCode() = data.hashCode()
        override fun toString() = "$timeUs $key ${data.size}"
    }

    private class Track : TrackOutput {
        var format: Format? = null
        val samples = mutableListOf<Sample>()
        private val data = ByteArrayOutputStream()
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEnd: Boolean, part: Int): Int {
            val b = ByteArray(length)
            val n = input.read(b, 0, length)
            if (n > 0) data.write(b, 0, n)
            return n
        }
        override fun sampleData(bytes: ParsableByteArray, length: Int, part: Int) {
            data.write(bytes.data, bytes.position, length)
            bytes.skipBytes(length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
            val all = data.toByteArray()
            samples += Sample(timeUs, flags and 1 != 0, all.copyOfRange(all.size - offset - size, all.size - offset).toList())
        }
    }

    private class Found(val tracks: List<Track>, val durationUs: Long)

    private fun open(bytes: ByteArray, extractor: Extractor): Found {
        val tracks = sortedMapOf<Int, Track>()
        var duration = 0L
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = tracks.getOrPut(id) { Track() }
            override fun endTracks() = Unit
            override fun seekMap(map: SeekMap) { duration = map.durationUs }
        })
        val source = ByteArrayDataSource(bytes)
        fun input(at: Long): DefaultExtractorInput {
            source.close()
            source.open(DataSpec.Builder().setUri("x:").setPosition(at).build())
            return DefaultExtractorInput(source, at, bytes.size.toLong())
        }
        val seek = PositionHolder()
        var input = input(0)
        while (true) when (extractor.read(input, seek)) {
            Extractor.RESULT_END_OF_INPUT -> return Found(tracks.values.filter { it.format != null }, duration)
            Extractor.RESULT_SEEK -> input = input(seek.position)
        }
    }

    @Test
    fun hasTheSameImagesAndSoundAtTheSameMoments() {
        val all = part(0, joined.size)
        File("build/tv").apply { mkdirs() }.resolve("joined.mp4").writeBytes(all)
        assertEquals(joined.size, all.size.toLong())
        val found = open(all, Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED))
        val before = listOf(picture, sound).map {
            open(it, FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)).tracks.single()
        }
        assertEquals(6.0, found.durationUs / 1e6, 0.1)
        assertEquals(2, found.tracks.size)
        found.tracks.zip(before).forEach { (now, was) ->
            assertEquals(was.format!!.sampleMimeType, now.format!!.sampleMimeType)
            assertEquals(was.format!!.width, now.format!!.width)
            assertEquals(was.samples.size, now.samples.size)
            assertEquals(was.samples, now.samples)
        }
        assertEquals(150, found.tracks[0].samples.size)
        assertEquals("the TV can go to any of them", 3, found.tracks[0].samples.count { it.key })
    }

    @Test
    fun anyPartCanBeAsked() {
        val all = part(0, joined.size)
        val header = joined.header.size.toLong()
        for ((from, to) in listOf(0L to 1L, header - 5 to header + 5, header to header, header + 7 to joined.size,
            joined.size - 1 to joined.size, 1_000L to 20_000L)) {
            assertArrayEquals("$from-$to", all.copyOfRange(from.toInt(), to.toInt()), part(from, to))
        }
        val got = mutableListOf<Int>()
        joined.read(header, joined.size, { _, _ -> true }, { _, _, n -> got += n; got.size < 2 })
        assertEquals("stops when the TV leaves", 2, got.size)
    }

    @Test
    fun strangeFilesAreRefused() {
        assertThrows(IOException::class.java) { FragmentedMp4(ByteArray(0), ByteArray(40), 0) }
        val f = read(picture)
        assertThrows(IOException::class.java) { f.samples(f.pieces.map { ByteArray(100) }) }
        assertThrows(IOException::class.java) { f.samples(f.pieces.map { picture.copyOfRange(it.offset.toInt(), it.offset.toInt() + 20) }) }
    }

    @Test
    fun sizeOfTheListIsKnownFromTheFirstBytes() {
        val piece = read(picture).pieces[0]
        val head = picture.copyOfRange(piece.offset.toInt(), piece.offset.toInt() + 16)
        val size = checkNotNull(FragmentedMp4.headSize(head))
        assertTrue(size in 17 until piece.size)
        assertNull(FragmentedMp4.headSize(ByteArray(4)))
        assertNull(FragmentedMp4.headSize(ByteArray(64)))
    }
}

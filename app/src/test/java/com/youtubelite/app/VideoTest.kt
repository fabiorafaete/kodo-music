package com.youtubelite.app

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.data.VideoStream
import com.youtubelite.app.player.HlsStreamException
import com.youtubelite.app.player.MediaReserve
import com.youtubelite.app.player.MediaRoutes
import com.youtubelite.app.player.NoPictureException
import com.youtubelite.app.player.Picture
import com.youtubelite.app.player.StreamResolver
import com.youtubelite.app.player.StreamUnavailableException
import com.youtubelite.app.player.TrackMediaItems
import com.youtubelite.app.player.VideoManifest
import com.youtubelite.app.player.VideoQuality
import com.youtubelite.app.player.VideoRules
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val URL = "https://www.youtube.com/watch?v=abcdefghi01&x=1"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoTest {
    private fun file(itag: Int, mime: String, codecs: String, width: Int = 0, height: Int = 0) = VideoStream(
        itag, mime, codecs, itag * 1000, width, height, if (height > 0) 25 else 0, "0-741", "742-1229",
        "https://m/$itag?a=1&dur=213.041"
    )

    private val hd = file(137, "video/mp4", "avc1.640028", 1920, 800)
    private val small = file(134, "video/mp4", "avc1.4D401E", 640, 266)
    private val aac = file(140, "audio/mp4", "mp4a.40.2")
    private val opus = file(251, "audio/webm", "opus")
    private val all = listOf(aac, opus, hd, small)

    private fun answer(streams: List<VideoStream> = all, ok: Boolean = true, audio: String = "https://m/140") =
        ExtractResult(
            ok, "https://m/137", audio, false, mapOf("User-Agent" to "x"), "T",
            if (ok) 0 else NativeError.NO_INTERNET, "", 213, streams = streams
        )

    // --- What the library sends ---

    @Test
    fun strangeItemsOfTheListAreLeftOut() {
        val good = """{"itag":137,"mime":"video/mp4","codecs":"avc1","height":1080,"init":"0-1","index":"2-3","url":"u"}"""
        val list = VideoStream.listOf(JSONArray("""[$good,$good,{"itag":136,"url":"u"},null,7]"""))
        assertEquals(listOf(137), list.map { it.itag })
        assertEquals("an older library", emptyList<VideoStream>(), VideoStream.listOf(null))
    }

    // --- The description given to the player ---

    @Test
    fun playerReadsEveryResolutionAndOneSound() {
        val text = VideoManifest.of(all, clearerSound = true, seconds = 213.041) {
            TrackMediaItems.fileUri(URL, it).toString()
        }!!
        val manifest = DashManifestParser().parse(Uri.parse("ytlite://track"), text.byteInputStream())
        assertEquals(213_041, manifest.durationMs)
        val sets = manifest.getPeriod(0).adaptationSets
        assertEquals(listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), sets.map { it.type })
        assertEquals(listOf("134", "137"), sets[0].representations.map { it.format.id })
        assertEquals(listOf("251"), sets[1].representations.map { it.format.id })
        val picture = sets[0].representations[1]
        assertEquals(1920 to 800, picture.format.width to picture.format.height)
        assertEquals(742L to 488L, picture.indexUri!!.let { it.start to it.length })
        assertEquals(742, picture.initializationUri!!.length)
        val address = Uri.parse(picture.baseUrls[0].url)
        assertEquals(URL to 137, TrackMediaItems.trackUrl(address) to TrackMediaItems.itag(address))
    }

    @Test
    fun withoutPictureOrSoundThereIsNoVideo() {
        for (streams in listOf(emptyList(), listOf(aac), listOf(hd))) {
            assertNull(VideoManifest.of(streams, true, 10.0) { "" })
        }
        val usual = VideoManifest.of(all, clearerSound = false, seconds = 10.0) { "$it" }!!
        assertTrue("id=\"140\"" in usual && "id=\"251\"" !in usual)
        assertEquals(213.041, VideoManifest.seconds(all, 213), 0.0)
        assertEquals(200.0, VideoManifest.seconds(listOf(hd.copy(url = "u")), 200), 0.0)
    }

    // --- Addresses ---

    @Test
    fun eachPieceIsOpenedAtTheAddressOfItsResolution() {
        val asked = mutableListOf<String>()
        val resolver = StreamResolver({ null }, { asked += it; answer() })
        val piece = DataSpec.Builder().setUri(TrackMediaItems.fileUri(URL, 134)).setPosition(900).setLength(50).build()
        val opened = resolver.resolveDataSpec(piece)
        assertEquals(small.url, opened.uri.toString())
        assertEquals(900L to 50L, opened.position to opened.length)
        assertEquals("x", opened.httpRequestHeaders["User-Agent"])
        resolver.onRefused(piece.uri)
        resolver.resolveDataSpec(piece)
        assertEquals("a refused address is asked again", listOf(URL, "$URL&ytl_alt=1"), asked)
        assertThrows(StreamUnavailableException::class.java) {
            resolver.resolveDataSpec(DataSpec(TrackMediaItems.fileUri(URL, 136)))
        }
    }

    @Test
    fun descriptionFailsInAWayTheServiceUnderstands() {
        val uri = TrackMediaItems.fileUri(URL, 1)
        fun describe(res: ExtractResult) = StreamResolver({ null }, { res }).describe(uri)
        assertTrue("251" in describe(answer()))
        assertThrows(NoPictureException::class.java) { describe(answer(emptyList())) }
        assertThrows(HlsStreamException::class.java) { describe(answer(emptyList(), audio = "https://m/a.m3u8")) }
        val offline = assertThrows(StreamUnavailableException::class.java) { describe(answer(ok = false)) }
        assertEquals(NativeError.NO_INTERNET, offline.code)
    }

    @Test
    fun songsKeepTheirRoute() {
        fun source(name: String) = ByteArrayDataSource(name.toByteArray())
        val routes = MediaRoutes(source("description"), source("piece"), source("song"))
        fun opened(uri: Uri): String {
            val buffer = ByteArray(routes.open(DataSpec(uri)).toInt())
            routes.read(buffer, 0, buffer.size)
            routes.close()
            return String(buffer)
        }
        val song = TrackMediaItems.toMediaItem(TrackItem("abcdefghi01", "T", URL))
        val live = TrackMediaItems.toMediaItem(TrackItem("abcdefghi01", "T", URL, live = true))
        fun uri(item: androidx.media3.common.MediaItem) = item.localConfiguration!!.uri
        assertEquals("song", opened(uri(song)))
        assertEquals("description", opened(uri(TrackMediaItems.withVideo(song, true))))
        assertEquals("song", opened(uri(TrackMediaItems.withVideo(live, true))))
        assertEquals("piece", opened(TrackMediaItems.fileUri(URL, 134)))
        assertEquals("song", opened(Uri.parse("https://m/segment.ts")))
    }

    // --- Rules ---

    @Test
    fun resolutionHasTheNameThePersonKnows() {
        assertEquals("wide film", 1080, VideoQuality.nameOf("137", 1920, 800))
        assertEquals("standing video", 720, VideoQuality.nameOf(null, 720, 1280))
        val names = listOf(144, 360, 720, 1080)
        assertEquals(-1, VideoQuality.pick(names, VideoQuality.AUTO))
        assertEquals(2, VideoQuality.pick(names, 720))
        assertEquals("this video does not have it", 1, VideoQuality.pick(names, 480))
        assertEquals(0, VideoQuality.pick(names, 100))
        assertEquals(-1, VideoQuality.pick(emptyList(), 720))
    }

    @Test
    fun songsMayHaveNoVideoButVideosAlwaysDo() {
        val song = ListSource(ListSource.Kind.SEARCH_ALL, "a")
        val video = ListSource(ListSource.Kind.SEARCH, "a")
        assertTrue(VideoRules.allowed(song, songsWithoutVideo = false))
        assertFalse(VideoRules.allowed(song, songsWithoutVideo = true))
        assertFalse(VideoRules.allowed(null, songsWithoutVideo = true))
        assertTrue(VideoRules.allowed(video, songsWithoutVideo = true))
    }

    @Test
    fun videoDoesNotFillTheMemory() {
        assertFalse(MediaReserve.isFull(MediaReserve.MAX_BYTES - 1, 60_000_000))
        assertTrue(MediaReserve.isFull(MediaReserve.MAX_BYTES, 60_000_000))
        assertFalse("never stops the picture to save memory", MediaReserve.isFull(MediaReserve.MAX_BYTES, 1_000_000))
    }

    // --- Turning the picture on and off ---

    private val player by lazy { ExoPlayer.Builder(YoutubeLiteApp.instance).build() }
    private var allowed = true
    private var onPhone = false
    private val picture by lazy { Picture(player, { allowed }, { onPhone }, { 0 }) }

    @After
    fun end() = player.release()

    private fun queue(live: Boolean = false) {
        val tracks = (1..4).map { TrackItem("abcdefghi0$it", "T$it", "https://x/$it", live = live) }
        player.setMediaItems(tracks.map(TrackMediaItems::toMediaItem), 1, 45_000)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val videos get() = (0 until player.mediaItemCount).filter {
        TrackMediaItems.hasVideo(player.getMediaItemAt(it).localConfiguration?.uri)
    }
    private val pictureIsOff get() = C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes

    @Test
    fun screenOpenedShowsThePictureFromTheSameMoment() {
        queue()
        picture.wanted = true
        assertEquals("the current one and the next", listOf(1, 2), videos)
        assertEquals(1 to 45_000L, player.currentMediaItemIndex to player.currentPosition)
        assertEquals(4, player.mediaItemCount)
        assertEquals(MimeTypes.APPLICATION_MPD, player.currentMediaItem!!.localConfiguration!!.mimeType)
        assertEquals("T2", TrackMediaItems.toTrack(player.currentMediaItem!!).title)
        assertFalse(pictureIsOff)
    }

    @Test
    fun screenClosedOnlyTurnsThePictureOff() {
        queue()
        picture.wanted = true
        val playing = player.currentMediaItem
        picture.wanted = false
        assertTrue(pictureIsOff)
        assertEquals("the sound is not interrupted", playing, player.currentMediaItem)
        player.seekTo(3, 0)
        picture.refresh()
        assertEquals("the next ones are songs again", listOf(1, 2), videos)
    }

    @Test
    fun songsWithoutPictureStayAsTheyWere() {
        queue()
        allowed = false
        picture.wanted = true
        assertEquals(emptyList<Int>(), videos)
        assertTrue(pictureIsOff)
        allowed = true
        onPhone = true
        picture.refresh()
        assertEquals("downloaded: played from the phone", emptyList<Int>(), videos)
    }

    @Test
    fun turningTheVideosOffTakesEffectAtOnce() {
        queue()
        picture.wanted = true
        allowed = false
        picture.refresh()
        assertEquals(emptyList<Int>(), videos.filter { it == 1 })
        assertEquals(45_000L, player.currentPosition)
    }

    @Test
    fun videoThatFailsGoesOnAsASong() {
        queue()
        assertFalse("already a song: the service handles it", picture.giveUp())
        picture.wanted = true
        assertTrue(picture.giveUp())
        assertEquals(1 to 45_000L, player.currentMediaItemIndex to player.currentPosition)
        assertEquals(listOf(2), videos)
        picture.refresh()
        assertEquals("not tried again", listOf(2), videos)
    }

    @Test
    fun broadcastStopsDownloadingThePicture() {
        queue(live = true)
        picture.wanted = true
        assertTrue(1 in videos)
        assertEquals(MimeTypes.APPLICATION_M3U8, player.currentMediaItem!!.localConfiguration!!.mimeType)
        picture.wanted = false
        assertFalse(1 in videos)
    }
}

package com.youtubelite.app

import com.youtubelite.app.data.BridgePort
import com.youtubelite.app.data.FeedParser
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.download.AudioFiles
import com.youtubelite.app.settings.SearchMode
import com.youtubelite.app.ui.SearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal open class FakeBridge : BridgePort {
    var lastAddedPlaylist = ""
    var lastAddedVideo = ""

    override fun extractVideoUrl(url: String): String = """
        {
          "ok": true,
          "urlVideo": "https://rr1.googlevideo.com/video.mp4",
          "urlAudio": "https://rr1.googlevideo.com/audio.webm",
          "isMuxed": false,
          "headers": {"User-Agent": "TestUA/1.0", "Referer": "https://www.youtube.com/"},
          "title": "Sample Song",
          "errorCode": 0,
          "errorDetail": ""
        }
    """.trimIndent()

    override fun searchVideos(platform: String, query: String, limit: Int, cursor: String): String = """
        {
          "ok": true,
          "platform": "youtube",
          "query": "$query",
          "count": 2,
          "hasMore": true,
          "nextCursor": "NEXT_CUR_2",
          "items": [
            {"title": "Track One", "url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "duration": "03:33"},
            {"title": "Track Two", "url": "https://www.youtube.com/watch?v=jNQXAC9IVRw", "duration": "00:19"}
          ]
        }
    """.trimIndent()

    override fun setCookies(platform: String, rawCookies: String): Int = 2
    override fun clearCookies(platform: String): Int = 0
    override fun getCookies(platform: String): String = "SAPISID\tabc\nSID\txyz\n"
    override fun ytSessionStatus(): String = """{"ok":true,"data":{"cookieCount":2}}"""
    override fun ytFeed(feed: String, cursor: String): String = """
        {
          "ok": true,
          "data": {
            "hasMore": false,
            "nextCursor": "",
            "items": [
              {"type": "playlist", "id": "PL12345", "browseId": "VLPL12345", "url": "https://music.youtube.com/playlist?list=PL12345", "title": "My Rock Mix", "channel": "Me"}
            ]
          }
        }
    """.trimIndent()

    override fun ytFeedQuery(feed: String, query: String, cursor: String): String = ytFeed(feed, cursor)

    override fun ytCreatePlaylist(title: String, privacy: String, description: String): String =
        """{"ok":true,"data":{"playlistId":"PL99999","title":"$title"}}"""

    override fun ytPlaylistAdd(playlistId: String, videoId: String): String {
        lastAddedPlaylist = playlistId
        lastAddedVideo = videoId
        return """{"ok":true,"data":{"playlistId":"$playlistId","videoId":"$videoId"}}"""
    }

    override fun ytMarkWatched(videoId: String, posSec: Double, durSec: Double): String = """{"ok":true}"""
    override fun ytLike(videoId: String, action: String): String = """{"ok":true}"""
}

class MediaRepositoryTest {

    @Test
    fun searchMusicParsesItemsAndPagination() {
        val repo = MediaRepository(FakeBridge())
        val page = repo.searchMusic("rock", "", 25)
        assertTrue(page.ok)
        assertTrue(page.hasMore)
        assertEquals("NEXT_CUR_2", page.nextCursor)
        assertEquals(2, page.items.size)
        assertEquals("dQw4w9WgXcQ", page.items[0].id)
        assertEquals("Track One", page.items[0].title)
    }

    @Test
    fun extractDirectUrlParsesAudioAndHeaders() {
        val repo = MediaRepository(FakeBridge())
        val res = repo.extractDirectUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue(res.ok)
        assertFalse(res.isMuxed)
        assertEquals("https://rr1.googlevideo.com/audio.webm", res.urlAudio)
        assertEquals("TestUA/1.0", res.headers["User-Agent"])
    }

    @Test
    fun playlistsLoadCreateAndAddTrack() {
        val bridge = FakeBridge()
        val repo = MediaRepository(bridge)

        val pls = repo.loadUserPlaylists()
        assertEquals(1, pls.size)
        assertEquals("PL12345", pls[0].id)

        val created = repo.createPlaylist("Favoritas")
        assertTrue(created.ok)
        assertEquals("PL99999", created.playlistId)

        val added = repo.addTrackToPlaylist("PL99999", "dQw4w9WgXcQ")
        assertTrue(added.ok)
        assertEquals("PL99999", bridge.lastAddedPlaylist)
        assertEquals("dQw4w9WgXcQ", bridge.lastAddedVideo)
    }

    @Test
    fun sessionStatusReportsConnected() {
        val repo = MediaRepository(FakeBridge())
        val st = repo.getSessionStatus()
        assertTrue(st.connected)
        assertEquals(2, st.cookieCount)
    }

    @Test
    fun likeTrackAndDownloaderHelpersWork() {
        val repo = MediaRepository(FakeBridge())
        assertTrue(repo.likeTrack("dQw4w9WgXcQ").ok)
        assertFalse(repo.likeTrack("bad").ok)

        assertEquals("Minha Musica _ 01", AudioFiles.sanitizeFileName("Minha Musica / 01"))
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val (ext, mime) = AudioFiles.detect(webm)!!
        assertEquals(null, AudioFiles.detect("<html><body>erro".toByteArray()))
        assertEquals("webm", ext)
        assertEquals("audio/webm", mime)
    }

    @Test
    fun playlistOpensByIdNotByTitle() {
        var asked = ""
        val repo = MediaRepository(object : FakeBridge() {
            override fun ytFeedQuery(feed: String, query: String, cursor: String): String {
                asked = "$feed $query"
                return """{"ok":true,"data":{"hasMore":true,"nextCursor":"N","items":[
                    {"type":"music","id":"XFkzRNyygfk","title":"Creep","url":"https://music.youtube.com/watch?v=XFkzRNyygfk"},
                    {"type":"music","id":"","browseId":"VLPL2","title":"Outra lista","url":"https://music.youtube.com/browse/VLPL2"}]}}"""
            }
        })
        val page = repo.loadCollection("PL12345")
        assertEquals("music_browse VLPL12345", asked)
        assertEquals(listOf("Creep"), page.items.map { it.title })
        assertEquals("N", page.nextCursor)
        repo.searchPlaylists("rock")
        assertEquals("music_search_playlists rock", asked)
    }

    @Test
    fun albumOpensAsListButIsNotAnAccountPlaylist() {
        val raw = """{"ok":true,"data":{"items":[
            {"type":"music","id":"","browseId":"MPREb_x","title":"Album","url":"https://music.youtube.com/browse/MPREb_x"}]}}"""
        val item = FeedParser.parseFeedPage(raw).items.single()
        assertTrue(item.isPlaylist && !item.isPlayable)
        assertTrue(FeedParser.parseFeedPage(raw, onlyPlaylists = true).items.isEmpty())
    }

    @Test
    fun sessionErrorBecomesAPortugueseMessage() {
        val page = FeedParser.parseFeedPage("""{"ok":false,"errorCode":10,"error":"session expired"}""")
        assertTrue(page.needsLogin)
        assertEquals("Conecte sua conta para continuar", page.error)
    }

    @Test
    fun videoIdHasElevenCharacters() {
        assertEquals("dQw4w9WgXcQ", FeedParser.extractVideoId("https://www.youtube.com/watch?list=PLv=1&v=dQw4w9WgXcQ&t=3"))
        assertEquals("", FeedParser.extractVideoId("https://www.youtube.com/watch?v=curto"))
    }

    @Test
    fun searchPageReadsArtistAndThumbnailWhenPresent() {
        val raw = """
            {
              "ok": true,
              "hasMore": false,
              "nextCursor": "",
              "items": [
                {
                  "title": "Instant Crush",
                  "url": "https://music.youtube.com/watch?v=a5uQMwRMHcs",
                  "duration": "5:37",
                  "artist": "Daft Punk",
                  "thumbnail": "https://lh3.googleusercontent.com/cover.jpg"
                }
              ]
            }
        """.trimIndent()
        val item = FeedParser.parseSearchPage(raw).items.single()
        assertEquals("Daft Punk", item.channel)
        assertEquals("https://lh3.googleusercontent.com/cover.jpg", item.thumbnail)
    }

    @Test
    fun loudnessComesWithTheAddress() {
        fun answer(extra: String) = MediaRepository(object : FakeBridge() {
            override fun extractVideoUrl(url: String) = """{"ok":true,"urlAudio":"https://h/a"$extra}"""
        }).extractDirectUrl("x").loudnessDb
        assertEquals(6.8, answer(""","loudnessDb":6.8"""), 0.0)
        assertEquals("older library", 0.0, answer(""), 0.0)
        assertEquals(0.0, answer(""","loudnessDb":null"""), 0.0)
        assertEquals("", MediaRepository(FakeBridge()).extractDirectUrl("x").urlAudioHigh)
    }

    @Test
    fun searchModeMapsToExpectedFilter() {
        assertEquals(SearchFilter.ALL, SearchFilter.fromMode(SearchMode.ALL))
        assertEquals(SearchFilter.YOUTUBE_MUSIC, SearchFilter.fromMode(SearchMode.YOUTUBE_MUSIC))
        assertEquals(SearchFilter.MUSIC, SearchFilter.fromMode(SearchMode.YOUTUBE))
    }

    @Test
    fun searchWithoutNetworkIsAskedOnlyOnce() {
        var feeds = 0
        fun search(code: Int) = MediaRepository(object : FakeBridge() {
            override fun searchVideos(platform: String, query: String, limit: Int, cursor: String) =
                """{"ok":false,"errorCode":$code}"""
            override fun ytFeedQuery(feed: String, query: String, cursor: String) =
                """{"ok":false,"errorCode":$code}""".also { feeds++ }
        }).searchYouTubeMusic("x")
        assertEquals(NativeError.NO_INTERNET, search(NativeError.NO_INTERNET).errorCode)
        assertEquals(0, feeds)
        search(NativeError.PARSE_FAILED)
        assertEquals("another way is tried only when it can help", 1, feeds)
    }

    @Test
    fun searchYouTubeMusicUsesNativeYoutubeMusicPlatform() {
        var askedPlatform = ""
        val repo = MediaRepository(object : FakeBridge() {
            override fun searchVideos(platform: String, query: String, limit: Int, cursor: String): String {
                askedPlatform = platform
                return """{"ok":true,"hasMore":false,"nextCursor":"","items":[
                    {"title":"Instant Crush","url":"https://music.youtube.com/watch?v=a5uQMwRMHcs","duration":"5:37","artist":"Daft Punk","thumbnail":"https://lh3.googleusercontent.com/cover.jpg","isOfficial":true}
                ]}"""
            }
        })
        val page = repo.searchYouTubeMusic("instant crush")
        assertEquals("youtube_music", askedPlatform)
        assertEquals("Daft Punk", page.items.single().channel)
        repo.searchByPlatform("ytm_albums", "discovery")
        assertEquals("ytm_albums", askedPlatform)
    }
}

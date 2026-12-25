package com.youtubelite.app

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.player.Ducking
import com.youtubelite.app.text.InterfaceText
import com.youtubelite.app.voice.AssistantSession
import com.youtubelite.app.voice.AssistantSurroundings
import com.youtubelite.app.voice.Call
import com.youtubelite.app.voice.Candidate
import com.youtubelite.app.voice.Found
import com.youtubelite.app.voice.MusicControl
import com.youtubelite.app.voice.MusicFinder
import com.youtubelite.app.voice.PhoneCatalog
import com.youtubelite.app.voice.PhoneControl
import com.youtubelite.app.voice.Ranked
import com.youtubelite.app.voice.VoiceAction
import com.youtubelite.app.voice.VoiceActions
import com.youtubelite.app.voice.VoiceCommand
import com.youtubelite.app.voice.VoiceJson
import com.youtubelite.app.voice.VoiceKind
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant around the native library, which has its own tests in `voice`. */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantTest {

    // --- One call ---

    private class Around(vararg heard: List<String>) : AssistantSurroundings {
        val log = mutableListOf<String>()
        private val answers = heard.toMutableList()
        override fun lowerMusic(low: Boolean) { log += if (low) "low" else "normal" }
        override suspend fun listen(afterName: Boolean, confirms: ((List<String>) -> Boolean)?): List<String> {
            log += if (afterName) "with name" else "window"
            return answers.removeAt(0).also { confirms?.invoke(it) }
        }
        override suspend fun signalReady() { log += "ready" }
        override suspend fun signalEnd() { log += "end" }
        override suspend fun say(text: String) { log += "say $text" }
    }

    private fun session(around: Around, execute: suspend (VoiceCommand) -> String = { "" }) = AssistantSession(
        around, { r -> if (r.isEmpty()) VoiceCommand(VoiceAction.NONE) else VoiceCommand(VoiceAction.PLAY, query = r[0]) }, execute
    )

    @Test
    fun anOrderSaidWithTheNameIsDoneAtOnce() = runTest {
        val around = Around(listOf("rock"))
        session(around) { around.log += "do ${it.query}"; "" }.run(Call.NAME)
        assertEquals(listOf("low", "with name", "do rock", "normal"), around.log)
    }

    @Test
    fun onlyTheNameOpensAWindow() = runTest {
        val around = Around(emptyList(), listOf("rock"))
        session(around) { "pronto" }.run(Call.NAME)
        assertEquals(listOf("low", "with name", "ready", "window", "say pronto", "normal"), around.log)
    }

    @Test
    fun silenceEndsWithoutDoingAnything() = runTest {
        val around = Around(emptyList(), emptyList())
        session(around) { error("nothing was asked") }.run(Call.NAME)
        assertEquals(listOf("low", "with name", "ready", "window", "end", "normal"), around.log)
    }

    @Test
    fun theMusicComesBackAfterAFailureAndWhenTurnedOff() = runTest {
        val failed = Around(listOf("rock"))
        runCatching { session(failed) { error("broken") }.run(Call.NAME) }
        assertEquals("normal", failed.log.last())
        val ended = Around(listOf("rock"))
        val job = launch { session(ended) { awaitCancellation() }.run(Call.NAME) }
        advanceUntilIdle()
        job.cancel()
        advanceUntilIdle()
        assertEquals("normal", ended.log.last())
    }

    @Test
    fun theButtonListensWithoutTheName() = runTest {
        val around = Around(listOf("rock"))
        session(around) { around.log += "do ${it.query}"; "" }.run(Call.BUTTON)
        assertEquals(listOf("low", "ready", "window", "do rock", "normal"), around.log)
        val silent = Around(emptyList())
        session(silent) { error("nothing was asked") }.run(Call.BUTTON)
        assertEquals(listOf("low", "ready", "window", "end", "normal"), silent.log)
    }

    /** As the native library: the name is taken out of what was said. */
    private fun doubt(around: Around) = AssistantSession(around, { r ->
        val said = r.firstOrNull().orEmpty()
        val order = said.removePrefix("Kodo").trim()
        VoiceCommand(if (order.isEmpty()) VoiceAction.NONE else VoiceAction.PLAY, query = order, named = said.startsWith("Kodo"))
    }, { around.log += "do ${it.query}"; "" })

    /** As the native library: a verb alone goes on with the music, and a name without a verb is nothing. */
    private fun slow(around: Around) = AssistantSession(around, { r ->
        val said = r.firstOrNull().orEmpty()
        when {
            said == "toca" -> VoiceCommand(VoiceAction.RESUME)
            said.startsWith("toca ") -> VoiceCommand(VoiceAction.PLAY, query = said.removePrefix("toca "))
            else -> VoiceCommand(VoiceAction.NONE)
        }
    }, { around.log += "${it.action} ${it.query}".trim(); "" })

    @Test
    fun whoStopsAfterTheVerbIsStillHeard() = runTest {
        for ((rest, done) in listOf("Djavan" to "PLAY Djavan", "toca Djavan" to "PLAY Djavan", "" to "RESUME")) {
            for (call in listOf(Call.NAME, Call.BUTTON)) {
                val around = Around(listOf("toca"), listOf(rest).filter { it.isNotEmpty() })
                slow(around).run(call)
                assertEquals("$call $rest", listOf("window", done, "normal"), around.log.takeLast(3))
            }
        }
    }

    @Test
    fun withTheButtonTheNameOfTheSongIsEnough() = runTest {
        val button = Around(listOf("Djavan"))
        slow(button).run(Call.BUTTON)
        assertEquals(listOf("low", "ready", "window", "PLAY Djavan", "normal"), button.log)
        val name = Around(emptyList(), listOf("Djavan"))
        slow(name).run(Call.NAME)
        assertEquals("it may be the words of a song", listOf("window", "end", "normal"), name.log.takeLast(3))
    }

    @Test
    fun aDoubtWithoutTheNameChangesNothing() = runTest {
        for (heard in listOf(emptyList(), listOf("toca meu coração"))) {
            val around = Around(heard)
            doubt(around).run(Call.PERHAPS)
            assertEquals("the music stays as it was", listOf("with name"), around.log)
        }
    }

    @Test
    fun aDoubtWithTheNameIsACall() = runTest {
        val together = Around(listOf("Kodo rock"))
        doubt(together).run(Call.PERHAPS)
        assertEquals(listOf("with name", "low", "do rock", "normal"), together.log)
        val alone = Around(listOf("Kodo"), listOf("rock"))
        doubt(alone).run(Call.PERHAPS)
        assertEquals(listOf("with name", "low", "ready", "window", "do rock", "normal"), alone.log)
    }

    // --- What crosses to the native library ---

    @Test
    fun commandsOfTheNativeLibraryAreRead() {
        val json = """{"action":"play_item","kind":"playlist","query":"a","title":"b","artist":"c","number":4294967295,"named":true}"""
        assertEquals(VoiceCommand(VoiceAction.PLAY_ITEM, VoiceKind.PLAYLIST, "a", "b", "c", Int.MAX_VALUE, true), VoiceJson.command(json))
        listOf("", "[]", "{}", """{"action":"fly"}""").forEach {
            assertEquals(it, VoiceAction.NONE, VoiceJson.command(it).action)
        }
        assertEquals(listOf(Ranked(1, 0.5)), VoiceJson.ranked("""[{"index":1,"score":0.5},{"index":9,"score":1}]""", 2))
        assertEquals(emptyList<Ranked>(), VoiceJson.ranked("", 2))
    }

    @Test
    fun bothSidesKnowTheSameActionsAndKinds() {
        val rust = File("../voice/src/intent.rs").readText()
        fun names(type: String) = rust.substringAfter("pub enum $type {").substringBefore("\n}").lines()
            .map { it.trim() }.filter { it.matches(Regex("""\w+,""")) }
            .map { it.dropLast(1).replace(Regex("(?<=[a-z])([A-Z])"), "_$1").uppercase() }.toSet()
        assertEquals(names("Action"), VoiceAction.entries.map { it.name }.toSet())
        assertEquals(names("Kind"), VoiceKind.entries.map { it.name }.toSet())
    }

    // --- Search and orders ---

    private fun song(title: String, artist: String = "A") = TrackItem("", title, "https://x/$title", channel = "$artist • Disco")
    private fun list(title: String, id: String) = TrackItem("", title, "", isPlaylist = true, browseId = id)

    private class Phone(override val connected: Boolean = false) : PhoneControl {
        override var volume = 50
        var off = false
        override suspend fun like(track: TrackItem) = "curtida ${track.title}"
        override suspend fun download(track: TrackItem) = "baixando ${track.title}"
        override fun turnAssistantOff() { off = true }
    }

    private class Music : MusicControl {
        override var tracks = listOf<TrackItem>()
        override var index = 0
        override var source: ListSource? = null
        override var positionMs = 20_000L
        val log = mutableListOf<String>()
        override fun play(found: Found) { tracks = found.tracks; index = found.index; source = found.source; log += "play ${tracks[index].title}" }
        override fun continueWith(found: Found) { tracks = tracks + found.tracks; log += "then ${found.tracks.size}" }
        override fun playItem(index: Int) { log += "item $index" }
        override fun next() { log += "next" }
        override fun previous() { log += "previous" }
        override fun pause() { log += "pause" }
        override fun resume() { log += "resume" }
        override fun stop() { log += "stop" }
        override fun seekTo(ms: Long) { log += "seek $ms" }
        override fun setShuffle(on: Boolean) { log += "shuffle $on" }
    }

    /** The same title is 1, a title that has the words is 0.6. */
    private fun rank(command: VoiceCommand, all: List<Candidate>) = all.mapIndexed { i, c ->
        Ranked(i, when { c.title == command.query || c.artist == command.query -> 1.0; command.query in c.title -> 0.6; else -> 0.0 })
    }.sortedByDescending { it.score }

    private inner class World(
        scope: TestScope,
        connected: Boolean = false,
        phoneSongs: Map<TrackItem, List<TrackItem>> = emptyMap(),
        private val online: Map<ListSource, List<TrackItem>> = emptyMap(),
        private val hangs: ListSource? = null,
        private val network: suspend () -> Unit = {}
    ) {
        val asked = mutableListOf<ListSource>()
        val music = Music()
        val phone = Phone(connected)
        private val catalog = object : PhoneCatalog {
            override fun songs() = phoneSongs.flatMap { (l, s) -> s.map { DownloadLibrary.Place(it, l.browseId) } }
            override fun playlists() = phoneSongs.keys.toList()
        }
        private val finder = MusicFinder(CoroutineScope(SupervisorJob() + StandardTestDispatcher(scope.testScheduler)), catalog, { source, _ ->
            asked += source
            if (source == hangs) awaitCancellation()
            if (source.kind != ListSource.Kind.DOWNLOADED) network()
            val items = if (source.kind == ListSource.Kind.DOWNLOADED) {
                phoneSongs.entries.find { it.key.browseId == TrackItem.DOWNLOADED_PREFIX + source.arg }?.value
            } else {
                online[source]
            }
            SearchPage(items != null, items.orEmpty(), hasMore = false, nextCursor = "")
        }, ::rank, { connected }, StandardTestDispatcher(scope.testScheduler))
        val actions = VoiceActions(music, phone, finder, CoroutineScope(StandardTestDispatcher(scope.testScheduler)))
        suspend fun play(query: String, kind: VoiceKind = VoiceKind.ANY) =
            actions.execute(VoiceCommand(VoiceAction.PLAY, kind, query))
    }

    private val forro = list("Forró", "downloaded:PL1") to listOf(song("Um"), song("Dois"))
    private val rock = list("Rock", "downloaded:PL2") to listOf(song("Três"))
    private fun search(q: String) = ListSource(ListSource.Kind.MUSIC_SEARCH, q)

    @Test
    fun aSongOnThePhonePlaysInItsPlaylistWithoutInternet() = runTest {
        val w = World(this, phoneSongs = mapOf(forro, rock))
        assertEquals("", w.play("Dois"))
        assertEquals("play Dois", w.music.log.single())
        assertEquals(listOf("Um", "Dois"), w.music.tracks.map { it.title })
        assertTrue(w.asked.all { it.kind == ListSource.Kind.DOWNLOADED })
    }

    @Test
    fun aSongFoundOnlineIsFollowedByItsArtist() = runTest {
        val w = World(this, online = mapOf(
            search("Evidências") to listOf(song("Evidências", "Dupla"), song("Evidências", "Outro")),
            search("Dupla") to listOf(song("Sinônimos", "Dupla"))
        ))
        assertEquals("", w.play("Evidências"))
        assertEquals(listOf("Evidências"), w.music.tracks.map { it.title })
        advanceUntilIdle()
        assertEquals(listOf("Evidências", "Sinônimos"), w.music.tracks.map { it.title })
    }

    private fun playlistsOf(q: String) = ListSource(ListSource.Kind.PLAYLISTS, q)
    private val copies = ListSource(ListSource.Kind.COLLECTION, "VLPL7") to listOf(song("Cópia", "Canal"))

    @Test
    fun theOfficialSongComesBeforeAPlaylistOfSomeoneWithThatName() = runTest {
        val w = World(this, online = mapOf(
            search("Dona") to listOf(song("Dona de Mim")), playlistsOf("Dona") to listOf(list("Dona", "VLPL7")), copies
        ))
        assertEquals("", w.play("Dona"))
        assertEquals("a better name is not enough", "play Dona de Mim", w.music.log.single())
    }

    @Test
    fun anArtistSaidAloneBringsTheSongsOfTheSearch() = runTest {
        val w = World(this, online = mapOf(
            search("Ana") to listOf(song("Um", "Ana"), song("Dois", "Ana")),
            playlistsOf("Ana") to listOf(list("Ana", "VLPL7")), copies
        ))
        assertEquals("", w.play("Ana"))
        assertEquals(listOf("Um", "Dois"), w.music.tracks.map { it.title })
        assertEquals(search("Ana"), w.music.source)
    }

    @Test
    fun playlistsOfOtherPeopleAreTheLastResort() = runTest {
        for (kind in listOf(VoiceKind.ANY, VoiceKind.ARTIST)) {
            val w = World(this, online = mapOf(
                search("sertanejo") to listOf(song("É Amor")), playlistsOf("sertanejo") to listOf(list("sertanejo", "VLPL7")), copies
            ))
            assertEquals("", w.play("sertanejo", kind))
            assertEquals("play Cópia", w.music.log.single())
        }
    }

    private fun songsBy(vararg artists: String) = artists.mapIndexed { i, a -> song("Faixa $i", a) }

    @Test
    fun aNameWrittenAsItSoundsPlaysWhatTheSearchUnderstood() = runTest {
        val w = World(this, online = mapOf(
            search("lediga ga") to songsBy("Lady Gaga", "Lady Gaga", "Lady Gaga e Bruno Mars", "Outro", "Lady Gaga"),
            search("Lady Gaga") to listOf(song("Judas", "Lady Gaga")),
            playlistsOf("lediga ga") to listOf(list("lediga ga", "VLPL7")), copies
        ))
        assertEquals("", w.play("lediga ga"))
        assertEquals("play Judas", w.music.log.single())
        val title = World(this, online = mapOf(
            search("xeipe ofi iu") to listOf("Shape", "Shape (Remix)", "SHAPE", "Outra", "Shape").map { song(it, "De $it") }
        ))
        assertEquals("", title.play("xeipe ofi iu", VoiceKind.SONG))
        assertEquals("play Shape", title.music.log.single())
    }

    @Test
    fun aSearchThatDoesNotAgreeIsNotGuessed() = runTest {
        val mixed = World(this, online = mapOf(search("blorp") to songsBy("A", "B", "A", "C", "A")))
        assertEquals(InterfaceText.notFound("blorp"), mixed.play("blorp"))
        val few = World(this, online = mapOf(search("blorp") to songsBy("A", "A")))
        assertEquals(InterfaceText.notFound("blorp"), few.play("blorp"))
        val other = World(this, online = mapOf(search("blorp") to songsBy("A", "A", "A", "A", "A")))
        assertEquals("a song is not any song of the artist", InterfaceText.notFound("blorp"), other.play("blorp", VoiceKind.SONG))
    }

    @Test
    fun theOfficialSongDoesNotWaitForThePlaylists() = runTest {
        val w = World(this, online = mapOf(search("Um") to listOf(song("Um"))), hangs = playlistsOf("Um"))
        val before = testScheduler.currentTime
        assertEquals("", w.play("Um"))
        assertEquals("play Um", w.music.log.single())
        assertEquals(before, testScheduler.currentTime)
    }

    @Test
    fun whoSaysSongNeverGetsAPlaylist() = runTest {
        val w = World(this, online = mapOf(playlistsOf("Dona") to listOf(list("Dona", "VLPL7")), copies))
        assertEquals(InterfaceText.notFound("Dona"), w.play("Dona", VoiceKind.SONG))
        assertTrue(w.music.log.isEmpty())
    }

    @Test
    fun aPlaylistOfTheAccountOpensWhole() = runTest {
        val w = World(this, connected = true, online = mapOf(
            ListSource(ListSource.Kind.PLAYLISTS) to listOf(list("Viagem", "VLPL9")),
            ListSource(ListSource.Kind.COLLECTION, "VLPL9") to listOf(song("Um"), song("Dois"))
        ))
        assertEquals("", w.play("Viagem", VoiceKind.PLAYLIST))
        assertEquals(2, w.music.tracks.size)
        assertEquals(ListSource(ListSource.Kind.COLLECTION, "VLPL9"), w.music.source)
    }

    @Test
    fun aPlaylistThatIsNotFoundGivesWayToTheNextAndSaysSo() = runTest {
        val w = World(this, phoneSongs = mapOf(forro, rock))
        w.music.source = ListSource(ListSource.Kind.DOWNLOADED, "PL1")
        assertEquals(InterfaceText.playingInstead("jazz", "Rock"), w.play("jazz", VoiceKind.PLAYLIST))
        assertEquals("play Três", w.music.log.single())
    }

    @Test
    fun theFirstPlaylistOfTheSearchPlaysWhenNoNameIsAlike() = runTest {
        val empty = list("Vazia", "VLPL6")
        val w = World(this, phoneSongs = mapOf(rock), online = mapOf(
            ListSource(ListSource.Kind.PLAYLISTS, "jazz") to listOf(empty, list("Noite calma", "VLPL7"), list("Outra", "VLPL8")),
            ListSource(ListSource.Kind.COLLECTION, "VLPL7") to listOf(song("Um")),
            ListSource(ListSource.Kind.COLLECTION, "VLPL8") to listOf(song("Dois"))
        ))
        assertEquals("says which one, because it was not asked by name", "Playlist Noite calma", w.play("jazz", VoiceKind.PLAYLIST))
        assertEquals("play Um", w.music.log.single())
        assertEquals("a song is never guessed", InterfaceText.notFound("jazz"), w.play("jazz"))
    }

    @Test
    fun theNameThatWasSaidWinsOverTheFirstPlaylist() = runTest {
        val w = World(this, online = mapOf(
            ListSource(ListSource.Kind.PLAYLISTS, "jazz") to listOf(list("Noite calma", "VLPL7"), list("jazz", "VLPL8")),
            ListSource(ListSource.Kind.COLLECTION, "VLPL7") to listOf(song("Um")),
            ListSource(ListSource.Kind.COLLECTION, "VLPL8") to listOf(song("Dois"))
        ))
        assertEquals("", w.play("jazz", VoiceKind.PLAYLIST))
        assertEquals("play Dois", w.music.log.single())
    }

    @Test
    fun aSongThatIsNotFoundDoesNotChangeTheMusic() = runTest {
        val w = World(this, phoneSongs = mapOf(forro))
        assertEquals(InterfaceText.notFound("xyz"), w.play("xyz"))
        assertTrue(w.music.log.isEmpty())
    }

    @Test
    fun whatIsNotMusicIsNotSearchedNorPlayed() = runTest {
        val w = World(this, connected = true, phoneSongs = mapOf(forro))
        val command = VoiceJson.command("""{"action":"not_music","kind":"any","query":"","title":"","artist":"","number":0}""")
        assertEquals(VoiceAction.NOT_MUSIC, command.action)
        assertEquals(InterfaceText.ONLY_MUSIC, w.actions.execute(command))
        assertTrue(w.asked.isEmpty() && w.music.log.isEmpty())
    }

    @Test
    fun aSearchThatHangsOrFailsStillAnswers() = runTest {
        val hangs = World(this, phoneSongs = mapOf(forro), network = { awaitCancellation() })
        assertEquals(InterfaceText.notFound("xyz"), hangs.play("xyz"))
        assertTrue("the music cannot stay low", testScheduler.currentTime < Ducking.LIMIT_MS)
        val fails = World(this, phoneSongs = mapOf(forro), network = { error("no network") })
        assertEquals(InterfaceText.notFound("xyz"), fails.play("xyz"))
        assertEquals("", fails.play("Do")) // near enough, and on the phone
    }

    @Test
    fun playlistsGoAroundAndSkipTheEmptyOnes() = runTest {
        val empty = list("Vazia", "downloaded:PL3") to emptyList<TrackItem>()
        val w = World(this, phoneSongs = mapOf(forro, empty, rock))
        w.music.source = ListSource(ListSource.Kind.DOWNLOADED, "PL1")
        assertEquals("Playlist Rock", w.actions.execute(VoiceCommand(VoiceAction.NEXT_PLAYLIST)))
        assertEquals("Playlist Forró", w.actions.execute(VoiceCommand(VoiceAction.NEXT_PLAYLIST)))
        assertEquals("Playlist Rock", w.actions.execute(VoiceCommand(VoiceAction.PREVIOUS_PLAYLIST)))
        val alone = World(this, phoneSongs = mapOf(forro))
        alone.music.source = ListSource(ListSource.Kind.DOWNLOADED, "PL1")
        assertEquals(InterfaceText.NO_OTHER_PLAYLIST, alone.actions.execute(VoiceCommand(VoiceAction.NEXT_PLAYLIST)))
    }

    @Test
    fun ordersInsideTheQueue() = runTest {
        val w = World(this)
        suspend fun order(action: VoiceAction, n: Int = 0, query: String = "") =
            w.actions.execute(VoiceCommand(action, query = query, number = n))
        assertEquals(InterfaceText.NOTHING_IN_QUEUE, order(VoiceAction.NEXT, 1))
        assertEquals(InterfaceText.NOTHING_IN_QUEUE, order(VoiceAction.NOW_PLAYING))
        w.music.tracks = listOf(song("Um"), song("Dois"), song("Três", "Zé"))
        order(VoiceAction.NEXT, 1); order(VoiceAction.PREVIOUS, 1); order(VoiceAction.PREVIOUS, 2); order(VoiceAction.PLAY_ITEM, 2)
        order(VoiceAction.PLAY_ITEM, Int.MAX_VALUE); order(VoiceAction.PLAY_HERE, query = "Três"); order(VoiceAction.SEEK_BACK, 30)
        assertEquals(listOf("next", "previous", "item 1", "item 1", "item 2", "item 2", "seek 0"), w.music.log)
        assertEquals(InterfaceText.onlySongsInList(3), order(VoiceAction.PLAY_ITEM, 9))
        assertEquals(InterfaceText.notFoundHere("Sol"), order(VoiceAction.PLAY_HERE, query = "Sol"))
        w.music.index = 2
        assertEquals("Três, de Zé", order(VoiceAction.NOW_PLAYING))
    }

    @Test
    fun ordersToThePhone() = runTest {
        val w = World(this)
        suspend fun volumeAfter(action: VoiceAction, n: Int = 0): Int {
            assertEquals("", w.actions.execute(VoiceCommand(action, number = n)))
            return w.phone.volume
        }
        assertEquals(60, volumeAfter(VoiceAction.VOLUME_UP))
        assertEquals(100, volumeAfter(VoiceAction.VOLUME_SET, 500))
        assertEquals(100, volumeAfter(VoiceAction.VOLUME_UP))
        assertEquals(5, volumeAfter(VoiceAction.VOLUME_SET, 5))
        assertEquals(0, volumeAfter(VoiceAction.VOLUME_DOWN))
        assertEquals(InterfaceText.CONNECT_FOR_LIKED, w.actions.execute(VoiceCommand(VoiceAction.PLAY_LIKED)))
        assertEquals(InterfaceText.NOTHING_DOWNLOADED, w.actions.execute(VoiceCommand(VoiceAction.PLAY_DOWNLOADED)))
        assertEquals(InterfaceText.ASSISTANT_OFF, w.actions.execute(VoiceCommand(VoiceAction.ASSISTANT_OFF)))
        assertTrue(w.phone.off)
        assertNull(w.music.source)
    }
}

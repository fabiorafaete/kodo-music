package com.youtubelite.app.voice

import com.youtubelite.app.data.ItemKind
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.library.DownloadLibrary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Songs ready to play. [relatedTo] is an artist whose songs can follow a song that was found alone. */
data class Found(
    val tracks: List<TrackItem>,
    val index: Int,
    val source: ListSource?,
    val nextCursor: String = "",
    val relatedTo: String = "",
    /** Name of the playlist, when what was found is one. */
    val playlist: String = "",
    /** Only the first result of the search: its name is not the one that was said. */
    val guessed: Boolean = false
)

/** Everything on the phone, as [DownloadLibrary] has it. */
interface PhoneCatalog {
    fun songs(): List<DownloadLibrary.Place>
    fun playlists(): List<TrackItem>
}

/**
 * One search for songs, artists and playlists. What is on the phone answers at once, even without internet; only when it
 * is not good enough are the lists of the account and the internet asked, together. The official songs come before the
 * playlists of other people, which often hold copies with poor sound.
 */
class MusicFinder(
    /** Requests go on here after nobody waits for them: the native library cannot be interrupted. */
    private val scope: CoroutineScope,
    private val phone: PhoneCatalog,
    private val fetch: suspend (ListSource, String) -> SearchPage,
    private val rank: (VoiceCommand, List<Candidate>) -> List<Ranked>,
    private val connected: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    private class Option(
        val item: TrackItem,
        val local: Boolean,
        val open: suspend () -> Found?
    )

    suspend fun find(command: VoiceCommand): Found? = withContext(io) {
        val onPhone = phoneOptions(command)
        best(command, onPhone, GOOD_ON_PHONE)?.let { return@withContext it }
        coroutineScope {
            // Asked at the same time, so that the last resort does not add its wait to the other one.
            val others = async { publicPlaylists(command) }
            val official = officialOptions(command)
            val mine = onPhone + official
            if (command.kind == VoiceKind.PLAYLIST || command.kind == VoiceKind.ALBUM) {
                best(command, mine + others.await(), GOOD_ENOUGH) ?: firstPlaylist(command, others.await())
            } else {
                val found = best(command, mine, GOOD_ENOUGH) ?: corrected(command, official)
                    ?: best(command, others.await(), GOOD_ENOUGH)
                others.cancel()
                found
            }
        }
    }

    /** The first page of a list. A failure or a delay is a page that is not [SearchPage.ok]. */
    private suspend fun loadPage(source: ListSource): SearchPage {
        val request = scope.async(io) { runCatching { fetch(source, "") }.getOrNull() }
        return withTimeoutOrNull(ONLINE_LIMIT_MS) { request.await() }
            ?: SearchPage(ok = false, items = emptyList(), hasMore = false, nextCursor = "")
    }

    /** The playlist [steps] after the one of [current], going around. Empty ones are skipped. */
    suspend fun neighbour(current: ListSource?, steps: Int): Found? = withContext(io) {
        val all = (phone.playlists().filter(DownloadLibrary::isPlaylist) + accountPlaylists()).distinctBy(::idOf)
        if (all.isEmpty()) return@withContext null
        val here = current?.let { source -> all.indexOfFirst { idOf(it) == source.arg.removePrefix("VL") } } ?: -1
        val start = if (here >= 0) here else if (steps > 0) -1 else 0
        (1..all.size).map { Math.floorMod(start + it * steps, all.size) }.filter { it != here }.take(MAX_EMPTY)
            .firstNotNullOfOrNull { openPlaylist(all[it]) }
    }

    /** The last playlist downloaded or, without one, the songs downloaded one by one. */
    suspend fun downloaded(): Found? = withContext(io) { phone.playlists().firstNotNullOfOrNull { openPlaylist(it) } }

    suspend fun open(source: ListSource): Found? = withContext(io) {
        val page = loadPage(source)
        playable(page.items).takeIf { page.ok && it.isNotEmpty() }?.let { Found(it, 0, source, cursorOf(page)) }
    }

    /** Songs that can come after one that was found alone. */
    suspend fun related(artist: String): Found? =
        if (artist.isBlank()) null else open(ListSource(ListSource.Kind.MUSIC_SEARCH, artist))

    /** Position in [queue] of what was asked, or null. */
    fun inQueue(command: VoiceCommand, queue: List<TrackItem>): Int? =
        rank(command, queue.map { candidate(it, local = false) }).firstOrNull()?.takeIf { it.score >= GOOD_ENOUGH }?.index

    private suspend fun best(command: VoiceCommand, options: List<Option>, limit: Double): Found? {
        if (options.isEmpty()) return null
        return rank(command, options.map { candidate(it.item, it.local) })
            .filter { it.score >= limit && fits(command, options[it.index].item) }
            .take(MAX_TRIES)
            .firstNotNullOfOrNull { options[it.index].open() }
    }

    /**
     * The search understands names written as they sound ("giule bi" brings Giulia Be), but then no name is like what was
     * said. When its first songs agree on a title or an artist, that is what was meant.
     */
    private suspend fun corrected(command: VoiceCommand, official: List<Option>): Found? {
        val top = official.filter { !it.item.isPlaylist }.take(TOP)
        val first = top.firstOrNull() ?: return null
        val artist = artistOf(first.item)
        val sameTitle = top.count { it.item.title.startsWith(first.item.title, ignoreCase = true) }
        val sameArtist = if (artist.isEmpty()) 0 else top.count { artistOf(it.item).contains(artist, ignoreCase = true) }
        return when {
            command.kind != VoiceKind.ARTIST && sameTitle >= AGREE -> first.open()
            command.kind != VoiceKind.SONG && sameArtist >= AGREE -> related(artist)
            else -> null
        }
    }

    /** The search knows what is in a playlist even when its name does not say it. */
    private suspend fun firstPlaylist(command: VoiceCommand, options: List<Option>): Found? =
        if (command.kind != VoiceKind.PLAYLIST) null
        else options.filter { fits(command, it.item) }.take(MAX_TRIES)
            .firstNotNullOfOrNull { it.open() }?.copy(guessed = true)

    /** Who asks for a playlist does not want a song with that name. */
    private fun fits(command: VoiceCommand, item: TrackItem) = command.kind != VoiceKind.PLAYLIST || item.isPlaylist

    private fun phoneOptions(command: VoiceCommand): List<Option> {
        val lists = phone.playlists().filter(DownloadLibrary::isPlaylist).map { Option(it, local = true) { openPlaylist(it) } }
        if (command.kind == VoiceKind.PLAYLIST) return lists
        val songs = phone.songs()
        return lists + songs.map { place ->
            Option(place.track, local = true) {
                if (command.kind == VoiceKind.ARTIST) songsOf(command, songs.map { it.track })
                else openInItsList(place)
            }
        }
    }

    /** A few songs on the phone are not enough for who asks for an artist: the internet has all of them. */
    private fun songsOf(command: VoiceCommand, songs: List<TrackItem>): Found? {
        val own = rank(command, songs.map { candidate(it, local = true) }).filter { it.score >= GOOD_ON_PHONE }
            .map { songs[it.index] }
        return own.takeIf { it.size >= ENOUGH_OF_ARTIST }?.let { Found(it, 0, null) }
    }

    private suspend fun openInItsList(place: DownloadLibrary.Place): Found? {
        val source = ListSource(ListSource.Kind.DOWNLOADED, place.list.removePrefix(TrackItem.DOWNLOADED_PREFIX))
        val found = open(source) ?: return null
        val index = found.tracks.indexOfFirst { it.url == place.track.url }
        return if (index >= 0) found.copy(index = index) else null // the file is gone
    }

    /** The playlists of the account and the songs of the YouTube Music catalog. */
    private suspend fun officialOptions(command: VoiceCommand): List<Option> = coroutineScope {
        val wantsSongs = command.kind != VoiceKind.PLAYLIST
        val wantsLists = command.kind == VoiceKind.PLAYLIST || command.kind == VoiceKind.ANY || command.kind == VoiceKind.ALBUM
        val source = ListSource(ListSource.Kind.MUSIC_SEARCH, command.query)
        val songs = async { if (wantsSongs) loadPage(source) else null }
        val own = async { if (wantsLists) accountPlaylists() else emptyList() }
        val lists = playlistOptions(own.await())
        val page = songs.await()
        val tracks = page?.items?.let(::playable).orEmpty()
        lists + tracks.mapIndexed { i, track ->
            Option(track, local = false) {
                if (command.kind == VoiceKind.ARTIST || isArtist(command, track)) Found(tracks, i, source, cursorOf(page!!))
                // The rest of this search is the same song by others: what follows comes from the artist.
                else Found(listOf(track), 0, null, relatedTo = artistOf(track))
            }
        }
    }

    /** Anyone makes these. Who names a song does not get one in its place. */
    private suspend fun publicPlaylists(command: VoiceCommand): List<Option> =
        if (command.kind == VoiceKind.SONG) emptyList()
        else playlistOptions(loadPage(ListSource(ListSource.Kind.PLAYLISTS, command.query)).items)

    private fun playlistOptions(items: List<TrackItem>) =
        items.filter { it.isPlaylist }.map { Option(it, local = false) { openPlaylist(it) } }

    /** "Toca Djavan": what was said is who sings [track], and not its title. */
    private fun isArtist(command: VoiceCommand, track: TrackItem): Boolean {
        val singer = candidate(track, local = false).copy(title = "")
        return rank(command.copy(kind = VoiceKind.ARTIST), listOf(singer)).any { it.score >= GOOD_ON_PHONE }
    }

    private suspend fun accountPlaylists(): List<TrackItem> =
        if (!connected()) emptyList()
        else loadPage(ListSource(ListSource.Kind.PLAYLISTS)).items.filter { it.isPlaylist }

    private suspend fun openPlaylist(item: TrackItem): Found? {
        val kind = if (item.isDownloadedList) ListSource.Kind.DOWNLOADED else ListSource.Kind.COLLECTION
        return open(ListSource(kind, DownloadLibrary.idOf(item)))?.copy(playlist = item.title)
    }

    private fun candidate(item: TrackItem, local: Boolean) = Candidate(
        item.title,
        artistOf(item),
        when (item.kind) {
            ItemKind.MUSIC, ItemKind.VIDEO, ItemKind.LIVE -> VoiceKind.SONG
            ItemKind.PLAYLIST -> VoiceKind.PLAYLIST
            ItemKind.ALBUM -> VoiceKind.ALBUM
            ItemKind.ARTIST -> VoiceKind.ARTIST
        },
        local
    )

    companion object {
        const val GOOD_ON_PHONE = 0.8
        const val GOOD_ENOUGH = 0.48
        private const val ENOUGH_OF_ARTIST = 5
        private const val MAX_TRIES = 3
        private const val TOP = 5
        private const val AGREE = 4
        private const val MAX_EMPTY = 4
        private const val ONLINE_LIMIT_MS = 8_000L

        /** YouTube Music writes "artist • album" in the same place. */
        fun artistOf(item: TrackItem): String = item.channel.substringBefore(" • ").trim()

        private fun idOf(item: TrackItem) = DownloadLibrary.idOf(item).removePrefix("VL")
        private fun playable(items: List<TrackItem>) = items.filter { it.isPlayable && !it.live }
        private fun cursorOf(page: SearchPage) = if (page.hasMore) page.nextCursor else ""
    }
}

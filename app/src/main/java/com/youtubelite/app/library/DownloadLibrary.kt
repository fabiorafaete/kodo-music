package com.youtubelite.app.library

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.FeedParser
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.data.TrackJson
import com.youtubelite.app.data.replaceText
import com.youtubelite.app.download.AudioFiles
import com.youtubelite.app.player.TrackDuration
import com.youtubelite.app.text.InterfaceText
import java.io.File
import java.io.IOException
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * What is on the phone: which file belongs to each song and which songs each downloaded playlist has.
 * A song in two playlists has one file. Files deleted or on a removed card are left out of the lists,
 * but never forgotten: they come back with the card.
 */
class DownloadLibrary(
    private val file: File,
    /** Whether the address of a saved file still opens. */
    private val exists: (String) -> Boolean,
    /** Songs downloaded by versions without a library, read once. */
    private val findOlder: () -> List<TrackItem> = { emptyList() },
    /** Deletes a saved file. False when Android refuses. */
    private val delete: (String) -> Boolean = { false }
) {
    private class Playlist(
        val id: String,
        val title: String,
        val thumbnail: String,
        val songs: LinkedHashSet<String>,
        /** The name the person chose; the original one stays in [title]. */
        val customName: String = ""
    ) {
        val name: String get() = customName.ifBlank { title }

        fun renamed(name: String) = Playlist(id, title, thumbnail, songs, name.takeIf { it != title }.orEmpty())
    }
    private class Saved(
        val track: TrackItem,
        val uri: String,
        /** 0 = unknown, as in the songs downloaded before this was kept. */
        val loudnessDb: Double = 0.0
    )

    private val songs = LinkedHashMap<String, Saved>()
    private val playlists = LinkedHashMap<String, Playlist>()
    private var olderImported = false
    private var loaded = false

    /** Remembers the songs wanted from a playlist, in its order; they show up as they finish. */
    @Synchronized
    fun addToPlaylist(playlist: TrackItem, tracks: List<TrackItem>) {
        load()
        importOlder()
        tracks.forEach(::adoptOlder)
        val id = idOf(playlist)
        // Downloaded again: back to the end, which is the top of the list on the screen.
        val old = playlists.remove(id)
        playlists[id] = Playlist(id, playlist.title, playlist.thumbnail.ifBlank { old?.thumbnail.orEmpty() },
            LinkedHashSet<String>().apply { old?.let { addAll(it.songs) }; tracks.forEach { add(keyOf(it.url)) } },
            old?.customName.orEmpty())
        save()
    }

    @Synchronized
    fun onDownloaded(track: TrackItem, uri: String, loudnessDb: Double = 0.0) {
        load()
        songs[keyOf(track.url)] = Saved(track, uri, loudnessDb)
        save()
    }

    /** Changes the name of a downloaded playlist only on the phone. False for a blank name or an unknown list. */
    @Synchronized
    fun rename(list: TrackItem, name: String): Boolean {
        load()
        val old = playlists[idOf(list)] ?: return false
        if (name.isBlank()) return false
        playlists[old.id] = old.renamed(name.trim()) // same key: the position does not change
        save()
        return true
    }

    /** Names of the other downloaded playlists with this song: they need its file. */
    @Synchronized
    fun otherPlaylistsWith(track: TrackItem, list: TrackItem): List<String> {
        load()
        return playlists.values.filter { it.id != idOf(list) && keyOf(track.url) in it.songs }.map { it.name }
    }

    /**
     * Takes the song out of the list and deletes its file, unless another playlist uses it. False when the
     * file could not be deleted: then nothing changes.
     */
    @Synchronized
    fun remove(track: TrackItem, list: TrackItem): Boolean {
        load()
        val key = keyOf(track.url)
        if (otherPlaylistsWith(track, list).isEmpty()) {
            val uri = songs[key]?.uri
            if (uri != null && exists(uri) && !delete(uri)) return false
            songs.remove(key)
        }
        playlists[idOf(list)]?.let { it.songs.remove(key); if (it.songs.isEmpty()) playlists.remove(it.id) }
        save()
        return true
    }

    /** Songs that leave the phone with a playlist, and those that stay because another one has them. */
    data class Removal(val deleted: Int, val shared: Int)

    @Synchronized
    fun countRemoval(list: TrackItem): Removal {
        load()
        val (own, shared) = playlists[idOf(list)]?.songs.orEmpty()
            .filter { key -> songs[key]?.let { exists(it.uri) } == true }.partition { it in onlyIn(idOf(list)) }
        return Removal(own.size, shared.size)
    }

    /** Whether no other downloaded playlist wants this song: its download can stop with the playlist. */
    @Synchronized
    fun isOnlyIn(list: TrackItem, track: TrackItem): Boolean {
        load()
        return keyOf(track.url) in onlyIn(idOf(list))
    }

    /** Removes the playlist and the files only it uses. Returns how many files Android refused to delete: they stay in it. */
    @Synchronized
    fun removePlaylist(list: TrackItem): Int {
        load()
        val playlist = playlists[idOf(list)] ?: return 0
        val refused = onlyIn(playlist.id).filterTo(HashSet()) { key ->
            val uri = songs[key]?.uri
            (uri != null && exists(uri) && !delete(uri)).also { if (!it) songs.remove(key) }
        }
        if (refused.isEmpty()) playlists.remove(playlist.id) else playlist.songs.retainAll(refused)
        save()
        return refused.size
    }

    private fun onlyIn(id: String): Set<String> {
        val others = playlists.values.filter { it.id != id }.flatMapTo(HashSet()) { it.songs }
        return playlists[id]?.songs.orEmpty().filterTo(HashSet()) { it !in others }
    }

    /** Address of the file of this song, if it is on the phone and opens. */
    fun localUri(trackUrl: String): String? {
        if (isLocal(trackUrl)) return trackUrl
        val uri = synchronized(this) { load(); songs[keyOf(trackUrl)]?.uri } ?: return null
        return uri.takeIf(exists)
    }

    /** How many dB the song is above the reference volume of YouTube; 0 when unknown. */
    @Synchronized
    fun loudnessOf(trackUrl: String): Double {
        load()
        return songs[keyOf(trackUrl)]?.loudnessDb ?: 0.0
    }

    /** An empty [ListSource.arg] lists the playlists; otherwise, the songs of one of them. */
    fun page(source: ListSource): SearchPage {
        val items = if (source.arg.isBlank()) playlistItems() else songsOf(source.arg)
        return SearchPage(ok = true, items = items, hasMore = false, nextCursor = "")
    }

    /** A song on the phone and the `browseId` of a list that has it. */
    data class Place(val track: TrackItem, val list: String)

    /** Every song, without checking the files: whoever plays one asks [page], which does. */
    @Synchronized
    fun everySong(): List<Place> {
        load()
        importOlder()
        val lists = playlists.values.flatMap { p -> p.songs.map { it to TrackItem.DOWNLOADED_PREFIX + p.id } }.toMap()
        return songs.map { (key, saved) -> Place(saved.track, lists[key] ?: SINGLE_LIST) }
    }

    private fun playlistItems(): List<TrackItem> {
        val (all, single, available) = synchronized(this) {
            load()
            importOlder()
            Triple(playlists.values.toList().asReversed(), singles(), available())
        }
        return all.mapNotNull { p ->
            val count = p.songs.count { it in available }
            if (count == 0) null
            else item(p.id, p.name, InterfaceText.downloadedSongs(count, p.songs.size),
                p.thumbnail.ifBlank { coverOf(p.songs) })
        } + single.count { it in available }.let { count ->
            if (count == 0) emptyList()
            else listOf(item(SINGLE, InterfaceText.SINGLE_SONGS, InterfaceText.songs(count), coverOf(single)))
        }
    }

    /** The cover of the first song that has one. */
    private fun coverOf(keys: Collection<String>): String = synchronized(this) {
        keys.firstNotNullOfOrNull { key -> songs[key]?.track?.thumbnail?.ifBlank { null } }.orEmpty()
    }

    private fun songsOf(id: String): List<TrackItem> = synchronized(this) {
        load()
        val keys = if (id == SINGLE) singles().asReversed() else playlists[id]?.songs.orEmpty()
        keys.mapNotNull { songs[it] }
    }.filter { exists(it.uri) }.map { it.track }

    private fun available(): Set<String> = songs.filterValues { exists(it.uri) }.keys.toSet()

    private fun singles(): List<String> {
        val inPlaylists = playlists.values.flatMapTo(HashSet()) { it.songs }
        return songs.keys.filter { it !in inPlaylists }
    }

    private fun item(id: String, title: String, count: String, thumbnail: String) = TrackItem(
        id = "", title = title, url = "", channel = count, isPlaylist = true,
        browseId = TrackItem.DOWNLOADED_PREFIX + id, thumbnail = thumbnail
    )

    private fun importOlder() {
        if (olderImported) return
        val known = songs.values.mapTo(HashSet()) { it.uri }
        findOlder().filter { it.url !in known }.forEach { songs[keyOf(it.url)] = Saved(it, it.url) }
        olderImported = true
        save()
    }

    /**
     * Older versions kept only the file. The same name and length tell which song it is: the playlist gets it
     * without downloading again.
     */
    private fun adoptOlder(track: TrackItem) {
        val key = keyOf(track.url)
        if (songs[key]?.let { exists(it.uri) } == true) return
        val name = AudioFiles.sanitizeFileName(track.title)
        val old = songs.entries.find { (_, saved) ->
            isLocal(saved.track.url) && saved.track.title == name &&
                sameLength(saved.track.duration, track.duration) && exists(saved.uri)
        } ?: return
        songs.remove(old.key)
        songs[key] = Saved(track, old.value.uri, old.value.loudnessDb)
    }

    private fun sameLength(a: String, b: String): Boolean {
        val (x, y) = TrackDuration.parse(a) to TrackDuration.parse(b)
        return x == 0L || y == 0L || abs(x - y) <= SAME_LENGTH_MS
    }

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val root = JSONObject(file.readText())
            olderImported = root.optBoolean("olderImported")
            root.getJSONArray("songs").objects().forEach {
                songs[keyOf(it.getString("url"))] = 
                    Saved(TrackJson.decode(it), it.getString("uri"), it.optDouble("loudness", 0.0))
            }
            root.getJSONArray("playlists").objects().forEach { p ->
                val keys = p.getJSONArray("songs")
                playlists[p.getString("id")] = Playlist(
                    p.getString("id"), p.getString("title"), p.optString("thumb"),
                    (0 until keys.length()).mapTo(LinkedHashSet()) { keys.getString(it) },
                    p.optString("name")
                )
            }
        }
    }

    private fun save() {
        val root = JSONObject().put("olderImported", olderImported)
            .put("songs", JSONArray(songs.values.map { 
                TrackJson.encode(it.track).put("uri", it.uri)
                    .apply { if (it.loudnessDb != 0.0) put("loudness", it.loudnessDb) }
            }))
            .put("playlists", JSONArray(playlists.values.map {
                JSONObject().put("id", it.id).put("title", it.title).put("thumb", it.thumbnail)
                    .put("songs", JSONArray(it.songs)).put("name", it.customName)
            }))
        try {
            file.replaceText(root.toString())
        } catch (_: IOException) {
            // No space: the library goes on in memory.
        }
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    companion object {
        private const val SINGLE = "single"
        private const val SAME_LENGTH_MS = 3_000L

        /** `browseId` of the list of songs downloaded one by one. */
        const val SINGLE_LIST = TrackItem.DOWNLOADED_PREFIX + SINGLE

        /** A playlist the person downloaded, and not the list of single songs, which is of the app. */
        fun isPlaylist(list: TrackItem): Boolean = list.isDownloadedList && list.browseId != SINGLE_LIST

        fun idOf(playlist: TrackItem): String =
            playlist.browseId.removePrefix(TrackItem.DOWNLOADED_PREFIX).ifBlank { playlist.id }

        /** The same song has one address in the search and another in a playlist: the video tells. */
        private fun keyOf(url: String): String = FeedParser.extractVideoId(url).ifBlank { url }

        /** A song known only by its file, without an address on the internet. */
        fun isLocal(url: String): Boolean = url.startsWith("content://")
    }
}

package com.youtubelite.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.PlaylistSummary
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.download.DownloadTask
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab { HOME, MUSIC, LIKED, PLAYLISTS, DOWNLOADED }

enum class SearchFilter(val kind: ListSource.Kind) {
    ALL(ListSource.Kind.SEARCH_ALL),
    MUSIC(ListSource.Kind.SEARCH),
    PLAYLISTS(ListSource.Kind.PLAYLISTS),
    YOUTUBE_MUSIC(ListSource.Kind.MUSIC_SEARCH)
}

data class MainUiState(
    val connected: Boolean = false,
    /** There is a saved account, but the server no longer accepts it. */
    val sessionExpired: Boolean = false,
    val tab: AppTab = AppTab.HOME,
    val query: String = "",
    val items: List<TrackItem> = emptyList(),
    val nowPlaying: NowPlaying = NowPlaying(),
    val autoNext: Boolean = true,
    val canPrevPage: Boolean = false,
    val canNextPage: Boolean = false,
    val statusText: String = InterfaceText.READY,
    val loading: Boolean = false,
    val userPlaylists: List<PlaylistSummary> = emptyList(),
    val selectionMode: Boolean = false,
    /** Keeps the whole song: the selection survives a page change. */
    val selected: Map<String, TrackItem> = emptyMap(),
    /** The open playlist, album or artist; null on ordinary lists. */
    val collection: TrackItem? = null,
    val filter: SearchFilter = SearchFilter.ALL,
    val showYouTubeMusic: Boolean = false,
    val downloadProgress: DownloadProgress = DownloadProgress()
) {
    val showFilters: Boolean get() = tab == AppTab.MUSIC && query.isNotBlank() && collection == null
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = YoutubeLiteApp.from(application)
    private val repo = app.repo
    private val session = app.session
    private val downloads = app.downloads

    private val _state = MutableStateFlow(MainUiState(autoNext = app.queueStore.autoNext, showYouTubeMusic = app.settings.youtubeMusicSearch))
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val player = PlayerConnection(application) { now -> _state.update { it.copy(nowPlaying = now) } }

    /** Position in the current list. Only changes when the page arrives, so a failure keeps the place. */
    private var pager = Pager()

    /** The list the playlist was opened from, so that going back is immediate. */
    private var parent: Pair<MainUiState, Pager>? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            downloads.progress.collect { dp ->
                // Spoken once at the start and once at the end; the progress stays in the panel.
                val before = _state.value.downloadProgress.active
                val finished = dp.completedCount > _state.value.downloadProgress.completedCount
                _state.update {
                    it.copy(
                        downloadProgress = dp,
                        statusText = when {
                            dp.active && !before -> InterfaceText.DOWNLOAD_STARTED
                            !dp.active && before && dp.message.isNotBlank() -> InterfaceText.downloads(dp.message)
                            else -> it.statusText
                        }
                    )
                }
                if (finished) refreshDownloaded()
            }
        }
        downloads.start()
        refreshSession()
        loadTab(AppTab.HOME)
        viewModelScope.launch { session.renewIfStale() }
    }

    override fun onCleared() = player.release()

    fun refreshSession() {
        viewModelScope.launch {
            val connected = withContext(Dispatchers.IO) { session.isConnected }
            _state.update { it.copy(connected = connected, sessionExpired = false) }
            if (!connected) return@launch
            val playlists = withContext(Dispatchers.IO) { repo.loadUserPlaylists() }
            _state.update { it.copy(userPlaylists = playlists) }
        }
    }

    /** Right after the login: shows the content of the account. */
    fun onConnected() {
        app.onConnected()
        refreshSession()
        loadTab(_state.value.tab)
    }

    fun disconnect() {
        app.disconnect()
        _state.update {
            it.copy(
                connected = false,
                sessionExpired = false,
                userPlaylists = emptyList(),
                statusText = InterfaceText.DISCONNECTED
            )
        }
    }

    // --- Lists ---

    fun selectTab(tab: AppTab) {
        _state.update { it.copy(tab = tab).withoutSelection() }
        loadTab(tab)
    }

    fun search(rawQuery: String) {
        val query = rawQuery.trim()
        val tab = if (_state.value.tab == AppTab.PLAYLISTS) AppTab.PLAYLISTS else AppTab.MUSIC
        if (query.isEmpty() && tab == AppTab.MUSIC) {
            _state.update { it.copy(statusText = InterfaceText.TYPE_A_SONG) }
            return
        }
        app.searchHistory.record(query)
        _state.update { it.copy(tab = tab, query = query).withoutSelection() }
        loadTab(tab)
    }

    fun setFilter(filter: SearchFilter) {
        if (_state.value.filter == filter) return
        _state.update { it.copy(filter = filter).withoutSelection() }
        if (_state.value.showFilters) loadTab(AppTab.MUSIC)
    }

    /** When coming back from the settings. */
    fun onSettingsChanged() {
        val show = app.settings.youtubeMusicSearch
        _state.update { it.copy(showYouTubeMusic = show) }
        if (!show && _state.value.filter == SearchFilter.YOUTUBE_MUSIC) setFilter(SearchFilter.ALL)
    }

    fun nextPage() {
        pager.next()?.let(::load)
    }

    fun prevPage() {
        pager.previous()?.let(::load)
    }

    private fun loadTab(tab: AppTab) {
        val query = _state.value.query
        when (tab) {
            AppTab.HOME -> load(Pager(ListSource(ListSource.Kind.HOME)))
            AppTab.MUSIC ->
                if (query.isNotBlank()) load(Pager(ListSource(_state.value.filter.kind, query)))
                else showEmpty(InterfaceText.TYPE_A_SONG)
            AppTab.LIKED ->
                if (_state.value.connected) load(Pager(ListSource(ListSource.Kind.LIKED)))
                else showEmpty(InterfaceText.CONNECT_FOR_LIKED)
            AppTab.PLAYLISTS ->
                if (query.isNotBlank() || _state.value.connected) {
                    load(Pager(ListSource(ListSource.Kind.PLAYLISTS, query)))
                } else {
                    showEmpty(InterfaceText.CONNECT_FOR_PLAYLISTS)
                }
            AppTab.DOWNLOADED -> load(Pager(ListSource(ListSource.Kind.DOWNLOADED)), ::showDownloadedStatus)
        }
    }

    private fun showEmpty(status: String) {
        loadJob?.cancel()
        pager = Pager()
        _state.update {
            it.copy(
                items = emptyList(), loading = false, canPrevPage = false, canNextPage = false, statusText = status
            )
        }
    }

    /** One load at a time: the late answer of an old request never covers the current one. */
    private fun load(target: Pager, onLoaded: (SearchPage) -> Unit = ::showPageStatus) {
        val source = target.source ?: return
        loadJob?.cancel()
        val sameList = source == pager.source
        _state.update {
            it.copy(
                loading = true,
                statusText = if (source.kind in SEARCHES) InterfaceText.SEARCHING else InterfaceText.LOADING,
                items = if (sameList) it.items else emptyList(),
                canPrevPage = false,
                canNextPage = false
            )
        }
        loadJob = viewModelScope.launch {
            val page = withContext(Dispatchers.IO) { app.loadPage(source, target.cursor) }
            if (page.ok) pager = target.loaded(if (page.hasMore) page.nextCursor else "")
            else if (!sameList) pager = Pager()
            _state.update {
                it.copy(
                    loading = false,
                    items = if (page.ok) page.items else it.items,
                    canPrevPage = pager.hasPrevious,
                    canNextPage = pager.hasNext,
                    sessionExpired = if (page.needsLogin) it.connected else it.sessionExpired,
                    statusText = if (page.ok) it.statusText else page.error.ifBlank { InterfaceText.LOAD_FAILED }
                )
            }
            if (page.ok) onLoaded(page)
        }
    }

    private fun showPageStatus(page: SearchPage) =
        say(if (page.items.isEmpty()) InterfaceText.NOTHING_FOUND else InterfaceText.items(page.items.size))

    private fun showDownloadedStatus(page: SearchPage) = say(
        if (page.items.isEmpty()) InterfaceText.NOTHING_DOWNLOADED
        else page.items.count { it.browseId != DownloadLibrary.SINGLE_LIST }
            .let { if (it == 0) InterfaceText.SINGLE_SONGS else InterfaceText.playlists(it) }
    )

    /** A song finished while the downloaded ones are on the screen: updates them without speaking. */
    private suspend fun refreshDownloaded() {
        val source = pager.source?.takeIf { it.kind == ListSource.Kind.DOWNLOADED } ?: return
        val page = withContext(Dispatchers.IO) { app.library.page(source) }
        if (pager.source == source) _state.update { it.copy(items = page.items) }
    }

    private fun openPlaylist(playlist: TrackItem) {
        val from = _state.value
        parent = from.copy(loading = false) to pager
        _state.update { it.withoutSelection().copy(collection = playlist) }
        val kind = if (playlist.isDownloadedList) ListSource.Kind.DOWNLOADED else ListSource.Kind.COLLECTION
        load(Pager(ListSource(kind, DownloadLibrary.idOf(playlist)))) { page ->
            _state.update {
                it.copy(
                    statusText = when {
                        page.items.isEmpty() -> InterfaceText.EMPTY_PLAYLIST
                        page.hasMore -> InterfaceText.songsOnPage(page.items.size)
                        else -> InterfaceText.songs(page.items.size)
                    }
                )
            }
        }
    }

    /** False if no playlist was open. */
    fun closePlaylist(): Boolean {
        if (_state.value.collection == null) return false
        val (list, position) = parent ?: return false
        loadJob?.cancel()
        pager = position
        _state.update {
            it.withoutSelection().copy(
                items = list.items, loading = false, statusText = list.statusText,
                canPrevPage = list.canPrevPage, canNextPage = list.canNextPage
            )
        }
        return true
    }

    // --- Playback ---

    fun playAt(index: Int) {
        val list = _state.value.items
        val item = list.getOrNull(index) ?: return
        if (item.isPlaylist) {
            openPlaylist(item)
            return
        }
        if (!item.isPlayable) return
        val tracks = list.filter { it.isPlayable }
        player.play(tracks, tracks.indexOf(item), pager.source, pager.nextCursor)
    }

    /** With nothing in the queue, starts from the first song of the list. */
    fun togglePlay() {
        if (_state.value.nowPlaying.track != null) player.togglePlay() else playFirst()
    }

    fun playNext() {
        if (_state.value.nowPlaying.track != null) player.next() else playFirst()
    }

    fun playPrevious() {
        if (_state.value.nowPlaying.track != null) player.previous() else playFirst()
    }

    fun playFirst() = playAt(_state.value.items.indexOfFirst { it.isPlayable })

    fun stop() = player.stop()

    fun seekTo(ms: Long) = player.seekTo(ms)

    val timeline: Timeline get() = player.timeline

    fun setAutoNext(enabled: Boolean) {
        if (_state.value.autoNext == enabled) return
        _state.update { it.copy(autoNext = enabled) }
        player.setAutoNext(enabled)
    }

    // --- Selection and downloads ---

    /** Leaves the selection and the open playlist: used whenever the list changes its subject. */
    private fun MainUiState.withoutSelection() =
        copy(selectionMode = false, selected = emptyMap(), collection = null)

    fun toggleSelectionMode() {
        _state.update { it.copy(selectionMode = !it.selectionMode, selected = emptyMap()) }
    }

    fun enterSelectionWith(item: TrackItem) {
        if (!item.isPlayable) return
        _state.update { it.copy(selectionMode = true, selected = it.selected + (item.url to item)) }
    }

    fun toggleSelectItem(item: TrackItem) {
        if (!item.isPlayable) return
        _state.update { s ->
            s.copy(selected = if (item.url in s.selected) s.selected - item.url else s.selected + (item.url to item))
        }
    }

    /** Selects the ones on this page, adding to those selected on others. */
    fun selectAll() = _state.update { s ->
        s.copy(selected = s.selected + s.items.filter { it.isPlayable }.associateBy { it.url })
    }

    fun downloadTrackOrPlaylist(item: TrackItem) {
        if (item.isPlaylist) downloadPlaylist(item)
        else app.download(listOf(item), playlist = null, onQueued = ::sayIfNothingQueued)
    }

    fun downloadSelectedTracks() {
        val s = _state.value
        if (s.selected.isEmpty()) return
        _state.update { it.copy(selectionMode = false, selected = emptyMap()) }
        app.download(s.selected.values.toList(), s.collection, ::sayIfNothingQueued)
    }

    fun downloadCurrentPlaylist() {
        _state.value.collection?.let(::downloadPlaylist)
    }

    private fun downloadPlaylist(playlist: TrackItem) {
        say(InterfaceText.preparingPlaylist(playlist.title))
        app.downloadPlaylist(playlist) { result, queued ->
            when {
                result.count == 0 -> say(result.error.ifBlank { InterfaceText.EMPTY_PLAYLIST })
                !result.complete -> say(InterfaceText.partOfPlaylistQueued(result.count))
                else -> sayIfNothingQueued(queued)
            }
        }
    }

    private fun sayIfNothingQueued(queued: Int) {
        if (queued == 0) say(if (downloads.progress.value.active) InterfaceText.ALREADY_QUEUED else InterfaceText.ALREADY_DOWNLOADED)
    }

    private fun say(message: String) = _state.update { it.copy(statusText = message) }

    val pendingDownloads: List<DownloadTask> get() = downloads.tasks.value.filter { it.isUnfinished }

    fun cancelDownload(keepPartial: Boolean) = downloads.cancelAll(keepPartial)
    fun resumeDownloads(id: String? = null) = downloads.resume(id)
    fun removeDownload(id: String) = downloads.remove(id)
    fun removePendingDownloads() = downloads.removeUnfinished()
    fun dismissDownloads() = downloads.clearFinished()

    fun likeCurrentTrack(onDone: (Boolean, String) -> Unit) {
        val item = _state.value.nowPlaying.track
        if (item == null || !item.hasVideoId) {
            onDone(false, InterfaceText.NO_VALID_SONG)
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.likeTrack(item.id) }
            if (res.ok) {
                _state.update { it.copy(statusText = InterfaceText.liked(item.title)) }
                onDone(true, InterfaceText.LIKED)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.CONNECT_TO_LIKE })
            }
        }
    }

    fun createPlaylist(title: String, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.createPlaylist(title) }
            if (res.ok) {
                val pls = withContext(Dispatchers.IO) { repo.loadUserPlaylists() }
                _state.update { it.copy(userPlaylists = pls, statusText = InterfaceText.playlistCreated(title)) }
                onDone(true, res.playlistId)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.CONNECT_FIRST })
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: TrackItem, onDone: (Boolean, String) -> Unit) {
        if (!track.hasVideoId) {
            onDone(false, InterfaceText.INVALID_ID)
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.addTrackToPlaylist(playlistId, track.id) }
            if (res.ok) {
                _state.update { it.copy(statusText = InterfaceText.addedToPlaylist(track.title)) }
                onDone(true, InterfaceText.ADDED)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.ADD_FAILED })
            }
        }
    }

    private companion object {
        val SEARCHES = setOf(
            ListSource.Kind.SEARCH, ListSource.Kind.SEARCH_ALL, ListSource.Kind.MUSIC_SEARCH
        )
    }
}

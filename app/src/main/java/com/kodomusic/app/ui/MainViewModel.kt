package com.kodomusic.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kodomusic.app.KodoMusicApp
import com.kodomusic.app.data.ListSource
import com.kodomusic.app.data.SearchPage
import com.kodomusic.app.data.TrackItem
import com.kodomusic.app.download.DownloadTask
import com.kodomusic.app.library.DownloadLibrary
import com.kodomusic.app.player.PlayerConnection
import com.kodomusic.app.player.Timeline
import com.kodomusic.app.settings.Catalog
import com.kodomusic.app.text.InterfaceText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = KodoMusicApp.from(application)
    private val repo = app.repo
    private val session = app.session
    private val downloads = app.downloads

    private val _state = MutableStateFlow(firstState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val account = AccountActions(repo, viewModelScope, _state)
    val downloaded = DownloadedActions(app.library, downloads, viewModelScope, _state, ::showDownloadedAgain)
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
        loadTab(_state.value.tab)
        viewModelScope.launch { session.renewIfStale() }
    }

    /** The list that was open when the app was closed. */
    private fun firstState(): MainUiState {
        val catalog = app.settings.catalog
        val tab = AppTab.entries.find { it.name == app.settings.lastTab }?.takeIf { it.isIn(catalog) } ?: AppTab.HOME
        return MainUiState(
            catalog = catalog, tab = tab, query = app.settings.lastQuery, autoNext = app.queueStore.autoNext
        )
    }

    override fun onCleared() {
        player.release()
    }

    fun refreshSession() {
        viewModelScope.launch {
            val connected = withContext(Dispatchers.IO) { session.isConnected }
            _state.update { it.copy(connected = connected, accountName = session.accountName, sessionExpired = false) }
            if (!connected) return@launch
            launch {
                val name = withContext(Dispatchers.IO) { session.refreshAccountName() }
                _state.update { if (it.connected) it.copy(accountName = name) else it }
            }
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
                accountName = "",
                sessionExpired = false,
                userPlaylists = emptyList(),
                statusText = InterfaceText.DISCONNECTED
            )
        }
    }

    // --- Lists ---

    /**
     * The tab that is already open loads again; the others show what was loaded in the last minutes. With the search box
     * empty, the last search is over and the tabs show what is of the account.
     */
    fun selectTab(tab: AppTab, searchIsEmpty: Boolean = false) {
        if (searchIsEmpty) _state.update { it.copy(query = "") }
        val current = _state.value
        if (tab == current.tab && current.collection == null) repo.forgetRecent()
        _state.update { it.copy(tab = tab).withoutSelection() }
        loadTab(tab)
    }

    /** Goes from YouTube to YouTube Music or back. The search goes along; what is playing does not change. */
    fun changeCatalog() {
        val catalog = _state.value.catalog.other
        app.settings.catalog = catalog
        _state.update {
            it.copy(catalog = catalog, tab = it.tab.takeIf { tab -> tab.isIn(catalog) } ?: AppTab.HOME).withoutSelection()
        }
        loadTab(_state.value.tab)
    }

    fun search(rawQuery: String) {
        val query = rawQuery.trim()
        val tab = _state.value.tab.takeIf { it in WITH_OWN_SEARCH } ?: AppTab.MUSIC
        if (query.isEmpty() && tab == AppTab.MUSIC) {
            say(typeSomething)
            return
        }
        app.searchHistory.record(query)
        _state.update { it.copy(tab = tab, query = query).withoutSelection() }
        loadTab(tab)
    }

    fun nextPage() {
        pager.next()?.let(::load)
    }

    fun prevPage() {
        pager.previous()?.let(::load)
    }

    private fun loadTab(tab: AppTab) {
        val query = _state.value.query
        app.settings.lastTab = tab.name
        app.settings.lastQuery = query
        val videos = _state.value.catalog == Catalog.YOUTUBE
        when (tab) {
            AppTab.HOME ->
                if (videos) load(Pager(ListSource(ListSource.Kind.VIDEO_HOME)), ::showVideoHomeStatus)
                else load(Pager(ListSource(ListSource.Kind.HOME)))
            AppTab.SHORTS -> load(Pager(ListSource(ListSource.Kind.SHORTS, query)))
            AppTab.MUSIC ->
                if (query.isNotBlank()) load(Pager(ListSource(if (videos) ListSource.Kind.SEARCH else ListSource.Kind.SEARCH_ALL, query)))
                else if (_state.value.connected) loadTabOfRecommended(videos)
                else showEmpty(typeSomething)
            AppTab.LIKED ->
                if (_state.value.connected) load(Pager(ListSource(if (videos) ListSource.Kind.VIDEO_LIKED else ListSource.Kind.LIKED)))
                else showEmpty(if (videos) InterfaceText.CONNECT_FOR_LIKED_VIDEOS else InterfaceText.CONNECT_FOR_LIKED)
            AppTab.PLAYLISTS ->
                if (query.isNotBlank() || _state.value.connected) {
                    load(Pager(ListSource(ListSource.Kind.PLAYLISTS, query)))
                } else {
                    showEmpty(InterfaceText.CONNECT_FOR_PLAYLISTS)
                }
            AppTab.DOWNLOADED -> load(Pager(ListSource(ListSource.Kind.DOWNLOADED)), ::showDownloadedStatus)
            AppTab.LIVE ->
                load(Pager(ListSource(if (videos) ListSource.Kind.VIDEO_LIVE else ListSource.Kind.LIVE, query)), ::showLiveStatus)
        }
    }

    private fun loadTabOfRecommended(videos: Boolean) =
        load(Pager(ListSource(if (videos) ListSource.Kind.VIDEO_HOME else ListSource.Kind.HOME)))

    private val typeSomething
        get() = if (_state.value.catalog == Catalog.YOUTUBE) InterfaceText.TYPE_A_VIDEO else InterfaceText.TYPE_A_SONG

    /** YouTube recommends nothing to who has no account. */
    private fun showVideoHomeStatus(page: SearchPage) =
        if (page.items.isEmpty() && !_state.value.connected) say(InterfaceText.CONNECT_FOR_VIDEOS) else showPageStatus(page)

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

    private fun showLiveStatus(page: SearchPage) =
        say(if (page.items.isEmpty()) InterfaceText.NOTHING_LIVE else InterfaceText.liveNow(page.items.size))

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

    /** The person removed or renamed something. A playlist left without songs closes. */
    private suspend fun showDownloadedAgain() {
        refreshDownloaded()
        if (_state.value.items.isEmpty()) closePlaylist()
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
        // Songs removed or a new name while it was open.
        viewModelScope.launch { refreshDownloaded() }
        return true
    }

    // --- Playback ---

    /** True when there is something to watch: the video screen opens. */
    fun playAt(index: Int): Boolean {
        val list = _state.value.items
        val item = list.getOrNull(index) ?: return false
        if (item.isPlaylist) {
            openPlaylist(item)
            return false
        }
        if (!item.isPlayable) return false
        val tracks = list.filter { it.isPlayable && it.live == item.live }
        player.play(tracks, tracks.indexOf(item), pager.source, pager.nextCursor, asVideo = item.video)
        return item.video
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

    fun closePlayer() = player.close()

    fun playFirst(): Boolean = playAt(_state.value.items.indexOfFirst { it.isPlayable })

    /** Whether the current song may be seen, besides heard. */
    val hasVideo: Boolean get() = _state.value.catalog == Catalog.YOUTUBE || !app.settings.songsWithoutVideo

    fun seekTo(ms: Long) = player.seekTo(ms)

    val timeline: Timeline get() = player.timeline

    fun setAutoNext(enabled: Boolean) {
        if (_state.value.autoNext == enabled) return
        _state.update { it.copy(autoNext = enabled) }
        player.setAutoNext(enabled)
    }

    // --- Selection and downloads ---

    fun toggleSelectionMode() = _state.update { it.toggleSelectionMode() }
    fun enterSelectionWith(item: TrackItem) = _state.update { it.selecting(item) }
    fun toggleSelectItem(item: TrackItem) = _state.update { it.toggling(item) }
    fun selectAll() = _state.update { it.selectingAll() }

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
    fun dismissDownloads() = downloads.dismiss()

    // --- Account ---

    fun likeCurrentTrack(onDone: (Boolean, String) -> Unit) = account.like(_state.value.nowPlaying.track, onDone)
    fun createPlaylist(title: String, onDone: (Boolean, String) -> Unit) = account.createPlaylist(title, onDone)
    fun addTrackToPlaylist(playlistId: String, track: TrackItem, onDone: (Boolean, String) -> Unit) =
        account.addToPlaylist(playlistId, track, onDone)

    companion object {
        /** The search box looks for something in these tabs, and an empty one is not a mistake. */
        val WITH_OWN_SEARCH = setOf(AppTab.PLAYLISTS, AppTab.LIVE, AppTab.SHORTS)

        private val SEARCHES = setOf(
            ListSource.Kind.SEARCH, ListSource.Kind.SEARCH_ALL, ListSource.Kind.MUSIC_SEARCH, ListSource.Kind.LIVE,
            ListSource.Kind.SHORTS, ListSource.Kind.VIDEO_LIVE
        )
    }
}

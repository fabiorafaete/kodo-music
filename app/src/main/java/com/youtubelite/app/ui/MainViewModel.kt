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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab { HOME, MUSIC, LIKED, PLAYLISTS }

enum class SearchFilter(val kind: ListSource.Kind) {
    ALL(ListSource.Kind.SEARCH_ALL),
    MUSIC(ListSource.Kind.SEARCH),
    PLAYLISTS(ListSource.Kind.PLAYLISTS),
    YOUTUBE_MUSIC(ListSource.Kind.MUSIC_SEARCH)
}

data class MainUiState(
    val connected: Boolean = false,
    /** Há uma conta guardada, mas o servidor não a aceita mais. */
    val sessionExpired: Boolean = false,
    val tab: AppTab = AppTab.HOME,
    val query: String = "",
    val items: List<TrackItem> = emptyList(),
    val nowPlaying: NowPlaying = NowPlaying(),
    val autoNext: Boolean = true,
    val canPrevPage: Boolean = false,
    val canNextPage: Boolean = false,
    val statusText: String = "Pronto para ouvir músicas",
    val loading: Boolean = false,
    val userPlaylists: List<PlaylistSummary> = emptyList(),
    val selectionMode: Boolean = false,
    /** Guarda a música inteira: a seleção continua valendo ao mudar de página. */
    val selected: Map<String, TrackItem> = emptyMap(),
    /** Playlist, álbum ou artista aberto; nulo nas listas comuns. */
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

    /** Posição na lista atual. Só muda quando a página chega, para uma falha não perder o lugar. */
    private var pager = Pager()

    /** A lista de onde a playlist foi aberta, para "voltar" ser imediato. */
    private var parent: Pair<MainUiState, Pager>? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            downloads.progress.collect { dp ->
                // Falado uma vez no começo e uma no fim; o andamento fica só no painel.
                val before = _state.value.downloadProgress.active
                _state.update {
                    it.copy(
                        downloadProgress = dp,
                        statusText = when {
                            dp.active && !before -> "Download iniciado"
                            !dp.active && before && dp.message.isNotBlank() -> "Downloads: ${dp.message}"
                            else -> it.statusText
                        }
                    )
                }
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

    /** Logo depois do login: mostra o conteúdo da conta. */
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
                statusText = "Desconectado"
            )
        }
    }

    // --- Listas ---

    fun selectTab(tab: AppTab) {
        _state.update { it.copy(tab = tab).withoutSelection() }
        loadTab(tab)
    }

    fun search(rawQuery: String) {
        val query = rawQuery.trim()
        val tab = if (_state.value.tab == AppTab.PLAYLISTS) AppTab.PLAYLISTS else AppTab.MUSIC
        if (query.isEmpty() && tab == AppTab.MUSIC) {
            _state.update { it.copy(statusText = "Digite o nome da música para buscar") }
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

    /** Ao voltar das configurações. */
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
                else showEmpty("Digite o nome da música para buscar")
            AppTab.LIKED ->
                if (_state.value.connected) load(Pager(ListSource(ListSource.Kind.LIKED)))
                else showEmpty("Conecte sua conta para ver curtidas")
            AppTab.PLAYLISTS ->
                if (query.isNotBlank() || _state.value.connected) {
                    load(Pager(ListSource(ListSource.Kind.PLAYLISTS, query)))
                } else {
                    showEmpty("Busque uma playlist ou conecte sua conta para ver as suas")
                }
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

    /** Uma carga por vez: a resposta atrasada de um pedido antigo nunca cobre a do atual. */
    private fun load(target: Pager, onLoaded: (SearchPage) -> Unit = ::showPageStatus) {
        val source = target.source ?: return
        loadJob?.cancel()
        val sameList = source == pager.source
        _state.update {
            it.copy(
                loading = true,
                statusText = if (source.kind in SEARCHES) "Buscando..." else "Carregando...",
                items = if (sameList) it.items else emptyList(),
                canPrevPage = false,
                canNextPage = false
            )
        }
        loadJob = viewModelScope.launch {
            val page = withContext(Dispatchers.IO) { session.loadPage(source, target.cursor) }
            if (page.ok) pager = target.loaded(if (page.hasMore) page.nextCursor else "")
            else if (!sameList) pager = Pager()
            _state.update {
                it.copy(
                    loading = false,
                    items = if (page.ok) page.items else it.items,
                    canPrevPage = pager.hasPrevious,
                    canNextPage = pager.hasNext,
                    sessionExpired = if (page.needsLogin) it.connected else it.sessionExpired,
                    statusText = if (page.ok) it.statusText else page.error.ifBlank { "Falha ao carregar" }
                )
            }
            if (page.ok) onLoaded(page)
        }
    }

    private fun showPageStatus(page: SearchPage) = _state.update {
        it.copy(
            statusText = when (page.items.size) {
                0 -> "Nada encontrado"
                1 -> "1 item"
                else -> "${page.items.size} itens"
            }
        )
    }

    private fun openPlaylist(playlist: TrackItem) {
        val from = _state.value
        parent = from.copy(loading = false) to pager
        _state.update { it.withoutSelection().copy(collection = playlist) }
        load(Pager(ListSource(ListSource.Kind.COLLECTION, playlist.browseId.ifBlank { playlist.id }))) { page ->
            _state.update {
                it.copy(
                    statusText = when {
                        page.items.isEmpty() -> "Playlist vazia ou indisponível"
                        page.hasMore -> "${page.items.size} músicas nesta página"
                        page.items.size == 1 -> "1 música"
                        else -> "${page.items.size} músicas"
                    }
                )
            }
        }
    }

    /** Falso se não havia playlist aberta. */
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

    // --- Reprodução ---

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

    /** Sem nada na fila, começa pela primeira música da lista. */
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

    // --- Seleção e downloads ---

    /** Sai da seleção e da playlist aberta: usado sempre que a lista muda de assunto. */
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

    /** Marca as desta página, somando às já marcadas em outras. */
    fun selectAll() = _state.update { s ->
        s.copy(selected = s.selected + s.items.filter { it.isPlayable }.associateBy { it.url })
    }

    fun downloadTrackOrPlaylist(item: TrackItem) {
        if (item.isPlaylist) downloadPlaylist(item)
        else if (downloads.enqueue(listOf(item)) == 0) say("Esta música já está na fila")
    }

    fun downloadSelectedTracks() {
        val s = _state.value
        if (s.selected.isEmpty()) return
        _state.update { it.copy(selectionMode = false, selected = emptyMap()) }
        downloads.enqueue(s.selected.values.toList(), fromPlaylist = s.collection != null)
    }

    fun downloadCurrentPlaylist() {
        _state.value.collection?.let(::downloadPlaylist)
    }

    private fun downloadPlaylist(playlist: TrackItem) {
        say("Preparando a playlist ${playlist.title}")
        app.downloadPlaylist(playlist) { result ->
            when {
                result.count == 0 -> say(result.error.ifBlank { "Playlist vazia ou indisponível" })
                !result.complete ->
                    say("Só ${result.count} músicas entraram na fila. Toque em Baixar todas para buscar o resto")
            }
        }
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
            onDone(false, "Nenhuma música válida tocando")
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.likeTrack(item.id) }
            if (res.ok) {
                _state.update { it.copy(statusText = "Curtida: ${item.title}") }
                onDone(true, "Música curtida")
            } else {
                onDone(false, res.error.ifBlank { "Conecte sua conta para curtir" })
            }
        }
    }

    fun createPlaylist(title: String, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.createPlaylist(title) }
            if (res.ok) {
                val pls = withContext(Dispatchers.IO) { repo.loadUserPlaylists() }
                _state.update { it.copy(userPlaylists = pls, statusText = "Playlist criada: $title") }
                onDone(true, res.playlistId)
            } else {
                onDone(false, res.error.ifBlank { "Conecte sua conta primeiro" })
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: TrackItem, onDone: (Boolean, String) -> Unit) {
        if (!track.hasVideoId) {
            onDone(false, "ID do vídeo inválido")
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { repo.addTrackToPlaylist(playlistId, track.id) }
            if (res.ok) {
                _state.update { it.copy(statusText = "Adicionada à playlist: ${track.title}") }
                onDone(true, "Adicionada à playlist")
            } else {
                onDone(false, res.error.ifBlank { "Erro ao adicionar à playlist" })
            }
        }
    }

    private companion object {
        val SEARCHES = setOf(
            ListSource.Kind.SEARCH, ListSource.Kind.SEARCH_ALL, ListSource.Kind.MUSIC_SEARCH
        )
    }
}

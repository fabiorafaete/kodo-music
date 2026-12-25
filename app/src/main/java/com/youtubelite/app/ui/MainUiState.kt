package com.youtubelite.app.ui

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.PlaylistSummary
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.settings.SearchMode
import com.youtubelite.app.text.InterfaceText

enum class AppTab { HOME, MUSIC, LIKED, PLAYLISTS, DOWNLOADED, LIVE }

enum class SearchFilter(val kind: ListSource.Kind) {
    ALL(ListSource.Kind.SEARCH_ALL),
    MUSIC(ListSource.Kind.SEARCH),
    PLAYLISTS(ListSource.Kind.PLAYLISTS),
    YOUTUBE_MUSIC(ListSource.Kind.MUSIC_SEARCH);

    companion object {
        fun fromMode(mode: SearchMode): SearchFilter = when (mode) {
            SearchMode.ALL -> ALL
            SearchMode.YOUTUBE_MUSIC -> YOUTUBE_MUSIC
            SearchMode.YOUTUBE -> MUSIC
        }
    }
}

data class MainUiState(
    val connected: Boolean = false,
    /** Empty until YouTube tells it. */
    val accountName: String = "",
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

    /** Leaves the selection and the open playlist: used whenever the list changes its subject. */
    fun withoutSelection() = copy(selectionMode = false, selected = emptyMap(), collection = null)

    fun toggleSelectionMode() = copy(selectionMode = !selectionMode, selected = emptyMap())

    fun selecting(item: TrackItem) =
        if (item.canDownload) copy(selectionMode = true, selected = selected + (item.url to item)) else this

    fun toggling(item: TrackItem) = when {
        !item.canDownload -> this
        item.url in selected -> copy(selected = selected - item.url)
        else -> copy(selected = selected + (item.url to item))
    }

    /** Selects the ones on this page, adding to those selected on others. */
    fun selectingAll() = copy(selected = selected + items.filter { it.canDownload }.associateBy { it.url })
}

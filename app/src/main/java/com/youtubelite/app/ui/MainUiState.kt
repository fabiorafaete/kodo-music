package com.youtubelite.app.ui

import com.youtubelite.app.data.PlaylistSummary
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.settings.Catalog
import com.youtubelite.app.text.InterfaceText

enum class AppTab {
    /** [MUSIC] is what the search finds: videos in YouTube. */
    HOME, MUSIC, SHORTS, LIKED, PLAYLISTS, DOWNLOADED, LIVE;

    /** Shorts are not songs. What is on the phone are only songs. */
    fun isIn(catalog: Catalog): Boolean = when (this) {
        SHORTS -> catalog == Catalog.YOUTUBE
        DOWNLOADED -> catalog == Catalog.YOUTUBE_MUSIC
        else -> true
    }
}

data class MainUiState(
    val catalog: Catalog = Catalog.YOUTUBE,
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
    val downloadProgress: DownloadProgress = DownloadProgress()
) {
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

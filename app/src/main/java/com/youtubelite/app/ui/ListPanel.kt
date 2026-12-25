package com.youtubelite.app.ui

import android.os.Parcelable
import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import com.youtubelite.app.R
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.settings.Catalog

/** The list of the main screen: tabs, rows, actions over them and pages. */
class ListPanel(
    private val b: ActivityMainBinding,
    private val vm: MainViewModel,
    private val dialogs: PlaylistDialogs,
    /** Short screen: the search leaves while a playlist is open. */
    private val compact: Boolean,
    private val openVideo: () -> Unit,
    private val openTab: (AppTab) -> Unit
) {
    private val context = b.root.context
    private val adapter = TrackAdapter(
        onItemClick = { pos, _ -> if (vm.playAt(pos)) openVideo() },
        onItemLongClick = { track -> vm.enterSelectionWith(track) },
        onToggleSelect = { track -> vm.toggleSelectItem(track) },
        onDownloadClick = { track -> vm.downloadTrackOrPlaylist(track) },
        onAddPlaylistClick = { track -> dialogs.add(track) },
        onRemoveClick = { track -> dialogs.removeFromPhone(track) },
        onOptionsClick = { list -> dialogs.options(list) }
    )
    /** The tabs take two rows: an open playlist needs that space, and "back" returns to them. */
    private val largeText = context.resources.configuration.fontScale > 1.15f
    private var inPlaylist = false
    private var listPlace: Parcelable? = null

    init {
        val columns = (context.resources.configuration.screenWidthDp / CARD_WIDTH_DP).coerceAtLeast(2)
        b.rvTracks.layoutManager = GridLayoutManager(context, columns).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) =
                    if (adapter.getItemViewType(position) == TrackAdapter.PLAYLIST_CARD) 1 else columns
            }
        }
        b.rvTracks.adapter = adapter
        b.rvTracks.setHasFixedSize(true)

        b.btnTabHome.setOnClickListener { openTab(AppTab.HOME) }
        b.btnTabMusic.setOnClickListener { openTab(AppTab.MUSIC) }
        b.btnTabShorts.setOnClickListener { openTab(AppTab.SHORTS) }
        b.btnTabLiked.setOnClickListener { openTab(AppTab.LIKED) }
        b.btnTabPlaylists.setOnClickListener { openTab(AppTab.PLAYLISTS) }
        b.btnTabDownloaded.setOnClickListener { openTab(AppTab.DOWNLOADED) }
        b.btnTabLive.setOnClickListener { openTab(AppTab.LIVE) }

        b.btnSelectMode.setOnClickListener { vm.toggleSelectionMode() }
        b.btnDownloadSelected.setOnClickListener { vm.downloadSelectedTracks() }
        b.btnDownloadPlaylist.setOnClickListener { vm.downloadCurrentPlaylist() }
        b.btnSelectAll.setOnClickListener { vm.selectAll() }
        b.btnPlayAll.setOnClickListener { vm.playFirst() }
        b.btnCollectionOptions.setOnClickListener { vm.state.value.collection?.let(dialogs::options) }
        b.btnBack.setOnClickListener { vm.closePlaylist() }
        b.btnCreatePlaylist.setOnClickListener { dialogs.create() }

        b.btnPrevPage.setOnClickListener { vm.prevPage() }
        b.btnNextPage.setOnClickListener { vm.nextPage() }
    }

    fun render(s: MainUiState) {
        renderTabs(s.tab)
        renderCatalog(s.catalog)
        renderRows(s)
        renderActions(s)
        renderPlace(s)
    }

    /** Each catalog has the tabs that make sense in it. */
    private fun renderCatalog(catalog: Catalog) {
        val videos = catalog == Catalog.YOUTUBE
        b.btnTabShorts.isVisible = AppTab.SHORTS.isIn(catalog)
        b.btnTabDownloaded.isVisible = AppTab.DOWNLOADED.isIn(catalog)
        b.btnTabMusic.setTextIfChanged(context.getString(if (videos) R.string.tab_videos else R.string.tab_music))
        b.btnTabLiked.setTextIfChanged(context.getString(if (videos) R.string.tab_liked_videos else R.string.tab_liked))
        b.etSearch.hint = context.getString(if (videos) R.string.search_hint_videos else R.string.search_hint)
        if (b.btnCatalog.tag == catalog) return
        b.btnCatalog.tag = catalog
        b.btnTabMusic.setIconResource(if (videos) R.drawable.ic_video else R.drawable.ic_music_note)
        b.btnCatalog.setIconResource(if (videos) R.drawable.ic_video else R.drawable.ic_music_note)
        b.btnCatalog.contentDescription =
            context.getString(if (videos) R.string.catalog_youtube else R.string.catalog_youtube_music)
    }

    private fun renderTabs(tab: AppTab) {
        b.btnTabHome.isSelected = tab == AppTab.HOME
        b.btnTabMusic.isSelected = tab == AppTab.MUSIC
        b.btnTabShorts.isSelected = tab == AppTab.SHORTS
        b.btnTabLiked.isSelected = tab == AppTab.LIKED
        b.btnTabPlaylists.isSelected = tab == AppTab.PLAYLISTS
        b.btnTabDownloaded.isSelected = tab == AppTab.DOWNLOADED
        b.btnTabLive.isSelected = tab == AppTab.LIVE
    }

    private fun renderRows(s: MainUiState) {
        b.tvStatus.setTextIfChanged(s.statusText)
        b.pbLoading.visibility = if (s.loading) View.VISIBLE else View.INVISIBLE

        // Everything in a downloaded list is on the phone: there is nothing to select or download.
        val onPhone = s.collection?.isDownloadedList == true
        adapter.onPhone = onPhone
        adapter.selectionMode = s.selectionMode
        adapter.selectedUrls = s.selected.keys
        adapter.playingUrl = s.nowPlaying.track?.url.orEmpty()
        val newPage = adapter.currentList != s.items
        val rows = b.rvTracks.layoutManager
        if (s.collection != null && !inPlaylist) listPlace = rows?.onSaveInstanceState()
        val returnTo = if (s.collection == null && inPlaylist) listPlace else null
        inPlaylist = s.collection != null
        adapter.submitList(s.items) {
            // Coming back from a playlist, the list reappears where it was.
            if (returnTo != null) rows?.onRestoreInstanceState(returnTo)
            else if (newPage) b.rvTracks.scrollToPosition(0)
        }
    }

    private fun renderActions(s: MainUiState) {
        val onPhone = s.collection?.isDownloadedList == true
        b.btnSelectMode.isVisible = s.selectionMode || (!onPhone && s.items.any { it.canDownload })
        b.btnSelectMode.setTextIfChanged(
            context.getString(if (s.selectionMode) R.string.select_cancel_btn else R.string.select_mode_btn)
        )
        val selCount = s.selected.size
        b.btnDownloadSelected.isVisible = s.selectionMode && selCount > 0
        b.btnDownloadSelected.setTextIfChanged(context.getString(R.string.download_selected_btn) + " ($selCount)")
        val playlistReady = s.collection != null && !s.selectionMode && s.items.isNotEmpty()
        b.btnPlayAll.isVisible = playlistReady
        b.btnDownloadPlaylist.isVisible = playlistReady && !onPhone
        b.btnCollectionOptions.isVisible = s.collection?.let(DownloadLibrary::isPlaylist) == true
        b.btnSelectAll.isVisible = s.selectionMode
        b.btnCreatePlaylist.isVisible = s.connected && !s.selectionMode && s.collection == null &&
            s.tab != AppTab.DOWNLOADED && s.tab != AppTab.LIVE
    }

    private fun renderPlace(s: MainUiState) {
        b.rowCollection.isVisible = s.collection != null
        b.tvCollectionTitle.setTextIfChanged(s.collection?.title.orEmpty())
        if (compact) {
            b.boxSearch.isVisible = s.collection == null
        }
        b.rowTabs.isVisible = s.collection == null || !(compact || largeText)

        b.rowPagination.isVisible = s.canPrevPage || s.canNextPage
        b.btnPrevPage.isEnabled = s.canPrevPage
        b.btnNextPage.isEnabled = s.canNextPage
    }

    private companion object {
        const val CARD_WIDTH_DP = 180
    }
}

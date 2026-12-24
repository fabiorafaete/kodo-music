package com.youtubelite.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.player.VolumeSkipController
import com.youtubelite.app.settings.GestureMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val vm: MainViewModel by viewModels()
    private lateinit var adapter: TrackAdapter
    private lateinit var twoFingerHelper: TwoFingerGestureHelper

    private lateinit var searchPanel: SearchPanel
    private lateinit var volumeKeys: VolumeSkipController
    internal lateinit var playerPanel: PlayerPanel
    private lateinit var downloadPanel: DownloadPanel
    private lateinit var playlistDialogs: PlaylistDialogs
    private val short by lazy { resources.configuration.screenHeightDp < SHORT_HEIGHT_DP }
    private val compact by lazy { resources.configuration.screenHeightDp < COMPACT_HEIGHT_DP }
    private var gestureMode = GestureMode.SYSTEM
    private var touchInPad = false
    private var inPlaylist = false
    private var listPlace: Parcelable? = null

    private val closeSearchOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeSearch()
    }

    private val closePlaylistOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            vm.closePlaylist()
        }
    }

    private val connectLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            vm.onConnected()
            toast(getString(R.string.connected_ok))
        }
    }

    private val voiceLauncher = registerForActivityResult(VoiceSearch()) { spoken ->
        if (spoken.isEmpty()) return@registerForActivityResult // canceled or said nothing
        binding.etSearch.setText(spoken)
        submitSearch()
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // With the keyboard open, the space of the player goes to the searches.
        binding.rootContainer.avoidSystemBars { keyboard -> binding.playerCard.isVisible = !keyboard }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        adapter = TrackAdapter(
            onItemClick = { pos, _ -> vm.playAt(pos) },
            onItemLongClick = { track -> vm.enterSelectionWith(track) },
            onToggleSelect = { track -> vm.toggleSelectItem(track) },
            onDownloadClick = { track -> vm.downloadTrackOrPlaylist(track) },
            onAddPlaylistClick = { track -> playlistDialogs.add(track) }
        )
        binding.rvTracks.layoutManager = LinearLayoutManager(this)
        binding.rvTracks.adapter = adapter
        binding.rvTracks.setHasFixedSize(true)
        volumeKeys = VolumeSkipController(this, onNext = { vm.playNext() }, onPrevious = { vm.playPrevious() })

        twoFingerHelper = TwoFingerGestureHelper(
            onTwoFingerDown = { vm.playNext() },
            onTwoFingerUp = { vm.playPrevious() }
        )

        playerPanel = PlayerPanel(binding, vm, ::toast)
        downloadPanel = DownloadPanel(binding, vm) { startActivity(Intent(this, OpenFolderActivity::class.java)) }
        playlistDialogs = PlaylistDialogs(this, vm, ::toast)
        UpdateDialogs(this, YoutubeLiteApp.from(this).updater)

        if (short) moveToActions(binding.swAutoNext)
        if (compact) useCompactLayout()
        setupListeners()
        setupSearch()
        observeState()
    }

    /** Short screen: what took whole rows goes to the row of actions, and the list gains the space. */
    private fun useCompactLayout() {
        moveToActions(binding.groupFilters, 0)
        listOf(binding.btnConnect, binding.btnSettings).forEach { moveToActions(it) }
        binding.tvAppTitle.isVisible = false
        binding.boxSearch.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToBottom = ConstraintLayout.LayoutParams.UNSET
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        }
    }

    private fun moveToActions(view: View, position: Int = -1) {
        (view.parent as ViewGroup).removeView(view)
        view.layoutParams = LinearLayout.LayoutParams(
            view.layoutParams.width.takeIf { it > 0 } ?: LinearLayout.LayoutParams.WRAP_CONTENT,
            view.layoutParams.height
        ).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
        binding.listActions.addView(view, position)
    }

    override fun onStart() {
        super.onStart()
        gestureMode = YoutubeLiteApp.from(this).settings.gestureMode
        binding.gesturePad.isVisible = gestureMode == GestureMode.PLAYER
        vm.onSettingsChanged()
        YoutubeLiteApp.from(this).updater.checkQuietly()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val direction = volumeDirection(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) volumeKeys.onTap(direction) else volumeKeys.step(direction)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        volumeDirection(keyCode) != null || super.onKeyUp(keyCode, event)

    /** Null when the key must follow the normal Android path. */
    private fun volumeDirection(keyCode: Int): Int? = when {
        gestureMode != GestureMode.VOLUME || vm.state.value.nowPlaying.track == null -> null
        keyCode == KeyEvent.KEYCODE_VOLUME_UP -> 1
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN -> -1
        else -> null
    }

    private fun isInPad(ev: MotionEvent): Boolean {
        val area = Rect()
        return binding.gesturePad.isShown && binding.gesturePad.getGlobalVisibleRect(area) &&
            area.contains(ev.rawX.toInt(), ev.rawY.toInt())
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchInPad = isInPad(ev)
        if (touchInPad) return super.dispatchTouchEvent(ev) // the gesture area handles one or two fingers
        if (twoFingerHelper.onTouchEvent(ev)) {
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                // The first finger had already touched something: tell it the touch no longer counts.
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setupListeners() {
        binding.btnConnect.setOnClickListener {
            val s = vm.state.value
            if (s.connected && !s.sessionExpired) confirmDisconnect()
            else connectLauncher.launch(Intent(this, ConnectWebViewActivity::class.java))
        }

        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        binding.btnTabHome.setOnClickListener { openTab(AppTab.HOME) }
        binding.btnTabMusic.setOnClickListener { openTab(AppTab.MUSIC) }
        binding.btnTabLiked.setOnClickListener { openTab(AppTab.LIKED) }
        binding.btnTabPlaylists.setOnClickListener { openTab(AppTab.PLAYLISTS) }
        binding.btnTabDownloaded.setOnClickListener { openTab(AppTab.DOWNLOADED) }

        binding.btnSelectMode.setOnClickListener { vm.toggleSelectionMode() }
        binding.btnDownloadSelected.setOnClickListener { vm.downloadSelectedTracks() }
        binding.btnDownloadPlaylist.setOnClickListener { vm.downloadCurrentPlaylist() }
        binding.btnSelectAll.setOnClickListener { vm.selectAll() }
        binding.btnPlayAll.setOnClickListener { vm.playFirst() }
        binding.btnBack.setOnClickListener { vm.closePlaylist() }
        binding.groupFilters.setOnCheckedStateChangeListener { _, ids ->
            FILTER_CHIPS[ids.firstOrNull()]?.let(vm::setFilter)
        }
        binding.btnCreatePlaylist.setOnClickListener { playlistDialogs.create() }

        binding.btnPrevPage.setOnClickListener { vm.prevPage() }
        binding.btnNextPage.setOnClickListener { vm.nextPage() }

        binding.swAutoNext.setOnCheckedChangeListener { _, isChecked ->
            vm.setAutoNext(isChecked)
        }
    }

    private fun setupSearch() {
        searchPanel = SearchPanel(binding, YoutubeLiteApp.from(this).searchHistory) { query ->
            binding.etSearch.setText(query)
            submitSearch()
        }
        onBackPressedDispatcher.addCallback(this, closePlaylistOnBack)
        onBackPressedDispatcher.addCallback(this, closeSearchOnBack) // the last one registered answers first
        binding.btnSearch.setOnClickListener { submitSearch() }
        binding.btnVoiceSearch.setOnClickListener {
            try {
                voiceLauncher.launch(getString(R.string.voice_prompt))
            } catch (_: ActivityNotFoundException) {
                toast(getString(R.string.voice_unavailable))
            }
        }
        binding.etSearch.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                submitSearch()
                true
            } else {
                false
            }
        }
        binding.etSearch.setOnFocusChangeListener { _, focused -> if (focused) openSearch() }
        binding.etSearch.setOnClickListener { openSearch() }
        binding.etSearch.doAfterTextChanged { text ->
            binding.btnClearSearch.isVisible = !text.isNullOrEmpty()
            if (searchPanel.isOpen) searchPanel.open(text.toString())
        }
        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.text.clear()
            binding.etSearch.requestFocus()
            openSearch()
        }
    }

    /** Opening the search shows the whole history; typing shows only what matches. */
    private fun openSearch() {
        if (searchPanel.isOpen) return
        searchPanel.open("")
        closeSearchOnBack.isEnabled = true
    }

    private fun closeSearch() {
        searchPanel.close()
        closeSearchOnBack.isEnabled = false
        binding.etSearch.clearFocus()
        WindowCompat.getInsetsController(window, binding.etSearch).hide(WindowInsetsCompat.Type.ime())
    }

    private fun submitSearch() {
        val query = binding.etSearch.text.toString()
        if (query.isBlank() && vm.state.value.tab != AppTab.PLAYLISTS) {
            vm.search(query) // only says that something must be typed
            binding.etSearch.requestFocus()
            return
        }
        closeSearch()
        vm.search(query)
    }

    private fun confirmDisconnect() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_name)
            .setMessage(R.string.disconnect_question)
            .setPositiveButton(R.string.disconnect_confirm) { _, _ -> vm.disconnect() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.state.collect(::render) }
                launch {
                    while (true) {
                        playerPanel.refreshPosition()
                        delay(500)
                    }
                }
            }
        }
    }

    private fun render(s: MainUiState) {
        renderSession(s)
        renderTabs(s.tab)
        renderList(s)
        downloadPanel.render(s.downloadProgress)
        playerPanel.render(s.nowPlaying)
        binding.swAutoNext.isChecked = s.autoNext
    }

    private fun renderSession(s: MainUiState) {
        val (label, description) = when {
            s.sessionExpired -> R.string.reconnect_btn to R.string.reconnect_desc
            s.connected -> R.string.connected_btn to R.string.connected_desc
            else -> R.string.connect_btn to R.string.connect_title
        }
        binding.btnConnect.setTextIfChanged(getString(label))
        binding.btnConnect.contentDescription = getString(description)
    }

    private fun renderList(s: MainUiState) {
        binding.tvStatus.setTextIfChanged(s.statusText)
        binding.pbLoading.visibility = if (s.loading) View.VISIBLE else View.INVISIBLE

        // Everything in a downloaded list is on the phone: there is nothing to select or download.
        val onPhone = s.collection?.isDownloadedList == true
        adapter.onPhone = onPhone
        adapter.selectionMode = s.selectionMode
        adapter.selectedUrls = s.selected.keys
        adapter.playingUrl = s.nowPlaying.track?.url.orEmpty()
        val newPage = adapter.currentList != s.items
        val rows = binding.rvTracks.layoutManager
        if (s.collection != null && !inPlaylist) listPlace = rows?.onSaveInstanceState()
        val returnTo = if (s.collection == null && inPlaylist) listPlace else null
        inPlaylist = s.collection != null
        adapter.submitList(s.items) {
            // Coming back from a playlist, the list reappears where it was.
            if (returnTo != null) rows?.onRestoreInstanceState(returnTo)
            else if (newPage) binding.rvTracks.scrollToPosition(0)
        }

        binding.btnSelectMode.isVisible = s.selectionMode || (!onPhone && s.items.any { it.isPlayable })
        binding.btnSelectMode.setTextIfChanged(
            getString(if (s.selectionMode) R.string.select_cancel_btn else R.string.select_mode_btn)
        )
        val selCount = s.selected.size
        binding.btnDownloadSelected.isVisible = s.selectionMode && selCount > 0
        binding.btnDownloadSelected.setTextIfChanged(getString(R.string.download_selected_btn) + " ($selCount)")
        val playlistReady = s.collection != null && !s.selectionMode && s.items.isNotEmpty()
        binding.btnPlayAll.isVisible = playlistReady
        binding.btnDownloadPlaylist.isVisible = playlistReady && !onPhone
        binding.btnSelectAll.isVisible = s.selectionMode
        binding.btnCreatePlaylist.isVisible = s.connected && !s.selectionMode && s.collection == null && s.tab != AppTab.DOWNLOADED

        binding.rowCollection.isVisible = s.collection != null
        binding.tvCollectionTitle.setTextIfChanged(s.collection?.title.orEmpty())
        closePlaylistOnBack.isEnabled = s.collection != null
        binding.scrollFilters.isVisible = s.showFilters && !compact
        binding.groupFilters.isVisible = s.showFilters
        if (compact) {
            binding.boxSearch.isVisible = s.collection == null
            binding.scrollTabs.isVisible = s.collection == null
        }
        binding.chipYouTubeMusic.isVisible = s.showYouTubeMusic
        FILTER_CHIPS.entries.first { it.value == s.filter }.key.let {
            if (binding.groupFilters.checkedChipId != it) binding.groupFilters.check(it)
        }

        binding.rowPagination.isVisible = s.canPrevPage || s.canNextPage
        binding.btnPrevPage.isEnabled = s.canPrevPage
        binding.btnNextPage.isEnabled = s.canNextPage
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun openTab(tab: AppTab) {
        if (searchPanel.isOpen) closeSearch()
        vm.selectTab(tab)
    }

    private fun renderTabs(tab: AppTab) {
        binding.btnTabHome.isSelected = tab == AppTab.HOME
        binding.btnTabMusic.isSelected = tab == AppTab.MUSIC
        binding.btnTabLiked.isSelected = tab == AppTab.LIKED
        binding.btnTabPlaylists.isSelected = tab == AppTab.PLAYLISTS
        binding.btnTabDownloaded.isSelected = tab == AppTab.DOWNLOADED
    }

    private companion object {
        const val COMPACT_HEIGHT_DP = 700
        const val SHORT_HEIGHT_DP = 840

        val FILTER_CHIPS = mapOf(
            R.id.chipAll to SearchFilter.ALL,
            R.id.chipMusic to SearchFilter.MUSIC,
            R.id.chipPlaylists to SearchFilter.PLAYLISTS,
            R.id.chipYouTubeMusic to SearchFilter.YOUTUBE_MUSIC
        )
    }
}

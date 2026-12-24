package com.youtubelite.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.download.DownloadState
import com.youtubelite.app.download.DownloadTask
import com.youtubelite.app.player.VolumeSkipController
import com.youtubelite.app.settings.GestureMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val vm: MainViewModel by viewModels()
    private lateinit var adapter: TrackAdapter
    private lateinit var twoFingerHelper: TwoFingerGestureHelper

    private lateinit var searchPanel: SearchPanel
    private lateinit var volumeKeys: VolumeSkipController
    private val compact by lazy { resources.configuration.screenHeightDp < COMPACT_HEIGHT_DP }
    private var gestureMode = GestureMode.SYSTEM
    private var touchInPad = false
    private var inPlaylist = false
    private var listPlace: Parcelable? = null
    private var seeking = false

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
        if (spoken.isEmpty()) return@registerForActivityResult // cancelou ou não falou nada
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
        // Com o teclado aberto, o espaço do player vai para as pesquisas.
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
            onAddPlaylistClick = { track -> showAddToPlaylistDialog(track) }
        )
        binding.rvTracks.layoutManager = LinearLayoutManager(this)
        binding.rvTracks.adapter = adapter
        binding.rvTracks.setHasFixedSize(true)
        volumeKeys = VolumeSkipController(this, onNext = { vm.playNext() }, onPrevious = { vm.playPrevious() })
        binding.gesturePad.onNext = { vm.playNext() }
        binding.gesturePad.onPrevious = { vm.playPrevious() }

        twoFingerHelper = TwoFingerGestureHelper(
            onTwoFingerDown = { vm.playNext() },
            onTwoFingerUp = { vm.playPrevious() }
        )

        if (compact) useCompactLayout()
        setupListeners()
        setupSearch()
        setupPlayerSwipeGesture()
        setupPlayerAccessibilityActions()
        observeState()
    }

    /** Tela baixa: o que ocupava linhas inteiras vai para a fileira de ações, e a lista ganha o espaço. */
    private fun useCompactLayout() {
        fun move(view: View, position: Int) {
            (view.parent as ViewGroup).removeView(view)
            view.layoutParams = LinearLayout.LayoutParams(
                view.layoutParams.width.takeIf { it > 0 } ?: LinearLayout.LayoutParams.WRAP_CONTENT,
                view.layoutParams.height
            ).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
            binding.listActions.addView(view, position)
        }
        move(binding.groupFilters, 0)
        listOf(binding.swAutoNext, binding.btnConnect, binding.btnSettings).forEach { move(it, -1) }
        binding.tvAppTitle.isVisible = false
        binding.boxSearch.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToBottom = ConstraintLayout.LayoutParams.UNSET
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        }
    }

    override fun onStart() {
        super.onStart()
        gestureMode = YoutubeLiteApp.from(this).settings.gestureMode
        binding.gesturePad.isVisible = gestureMode == GestureMode.PLAYER
        vm.onSettingsChanged()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val direction = volumeDirection(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) volumeKeys.onTap(direction) else volumeKeys.step(direction)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        volumeDirection(keyCode) != null || super.onKeyUp(keyCode, event)

    /** Nulo quando a tecla deve seguir o caminho normal do Android. */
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
        if (touchInPad) return super.dispatchTouchEvent(ev) // a área de gestos cuida de um ou dois dedos
        if (twoFingerHelper.onTouchEvent(ev)) {
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                // O primeiro dedo já tinha tocado em algo: avisa que o toque não vale mais.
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

        binding.btnSelectMode.setOnClickListener { vm.toggleSelectionMode() }
        binding.btnDownloadSelected.setOnClickListener { vm.downloadSelectedTracks() }
        binding.btnDownloadPlaylist.setOnClickListener { vm.downloadCurrentPlaylist() }
        binding.btnSelectAll.setOnClickListener { vm.selectAll() }
        binding.btnPlayAll.setOnClickListener { vm.playFirst() }
        binding.btnBack.setOnClickListener { vm.closePlaylist() }
        binding.btnCancelDownload.setOnClickListener { confirmCancelDownload() }
        binding.btnRetryDownload.setOnClickListener { vm.resumeDownloads() }
        binding.btnDownloadDetails.setOnClickListener { showPendingDownloads() }
        binding.btnOpenFolder.setOnClickListener { startActivity(Intent(this, OpenFolderActivity::class.java)) }
        binding.btnDismissDownload.setOnClickListener { vm.dismissDownloads() }
        binding.groupFilters.setOnCheckedStateChangeListener { _, ids ->
            FILTER_CHIPS[ids.firstOrNull()]?.let(vm::setFilter)
        }
        binding.btnCreatePlaylist.setOnClickListener { showCreatePlaylistDialog() }

        binding.btnPrevPage.setOnClickListener { vm.prevPage() }
        binding.btnNextPage.setOnClickListener { vm.nextPage() }

        binding.btnPrevTrack.setOnClickListener { vm.playPrevious() }
        binding.btnNextTrack.setOnClickListener { vm.playNext() }
        binding.btnPlayPause.setOnClickListener { vm.togglePlay() }
        binding.btnStop.setOnClickListener { vm.stop() }
        binding.btnLikeTrack.setOnClickListener {
            vm.likeCurrentTrack { _, msg -> toast(msg) }
        }

        binding.swAutoNext.setOnCheckedChangeListener { _, isChecked ->
            vm.setAutoNext(isChecked)
        }

        binding.sbPosition.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // Pelo leitor de tela não há "soltar o dedo": vale na hora.
                if (seeking) {
                    showPosition(vm.timeline.copy(positionMs = progress.toLong()))
                } else {
                    vm.seekTo(progress.toLong())
                    describePosition(vm.timeline.copy(positionMs = progress.toLong()))
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                vm.seekTo(bar.progress.toLong())
            }
        })
    }

    private fun setupSearch() {
        searchPanel = SearchPanel(binding, YoutubeLiteApp.from(this).searchHistory) { query ->
            binding.etSearch.setText(query)
            submitSearch()
        }
        onBackPressedDispatcher.addCallback(this, closePlaylistOnBack)
        onBackPressedDispatcher.addCallback(this, closeSearchOnBack) // a última registrada responde primeiro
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

    /** Ao abrir a busca, mostra o histórico inteiro; ao digitar, só o que combina. */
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
            vm.search(query) // só avisa que falta digitar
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPlayerSwipeGesture() {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > abs(dy) && abs(dx) > 80 && abs(velocityX) > 150) {
                    if (dx < 0) vm.playNext()
                    else vm.playPrevious()
                    return true
                }
                return false
            }
        })
        binding.playerCard.setOnTouchListener { _, event ->
            // Aceita o toque inicial; sem isso o Android não manda o resto do gesto.
            gd.onTouchEvent(event) || event.actionMasked == MotionEvent.ACTION_DOWN
        }
    }

    private fun setupPlayerAccessibilityActions() {
        val delegate = object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isScrollable = true
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
                info.addAction(
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        R.id.btnNextTrack,
                        getString(R.string.a11y_next_song)
                    )
                )
                info.addAction(
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        R.id.btnPrevTrack,
                        getString(R.string.a11y_previous_song)
                    )
                )
            }

            override fun performAccessibilityAction(
                host: View,
                action: Int,
                args: Bundle?
            ): Boolean {
                return when (action) {
                    AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD,
                    R.id.btnNextTrack -> {
                        vm.playNext()
                        true
                    }
                    AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
                    R.id.btnPrevTrack -> {
                        vm.playPrevious()
                        true
                    }
                    else -> super.performAccessibilityAction(host, action, args)
                }
            }
        }
        ViewCompat.setAccessibilityDelegate(binding.tvNowPlaying, delegate)
        ViewCompat.setAccessibilityDelegate(binding.btnPlayPause, delegate)
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.state.collect(::render) }
                launch {
                    while (true) {
                        if (!seeking) showPosition(vm.timeline)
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
        renderDownload(s.downloadProgress)
        renderPlayer(s.nowPlaying)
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

        adapter.selectionMode = s.selectionMode
        adapter.selectedUrls = s.selected.keys
        adapter.playingUrl = s.nowPlaying.track?.url.orEmpty()
        val newPage = adapter.currentList != s.items
        val rows = binding.rvTracks.layoutManager
        if (s.collection != null && !inPlaylist) listPlace = rows?.onSaveInstanceState()
        val returnTo = if (s.collection == null && inPlaylist) listPlace else null
        inPlaylist = s.collection != null
        adapter.submitList(s.items) {
            // Ao voltar de uma playlist, a lista reaparece no ponto em que estava.
            if (returnTo != null) rows?.onRestoreInstanceState(returnTo)
            else if (newPage) binding.rvTracks.scrollToPosition(0)
        }

        binding.btnSelectMode.isVisible = s.selectionMode || s.items.any { it.isPlayable }
        binding.btnSelectMode.setTextIfChanged(
            getString(if (s.selectionMode) R.string.select_cancel_btn else R.string.select_mode_btn)
        )
        val selCount = s.selected.size
        binding.btnDownloadSelected.isVisible = s.selectionMode && selCount > 0
        binding.btnDownloadSelected.setTextIfChanged(getString(R.string.download_selected_btn) + " ($selCount)")
        val playlistReady = s.collection != null && !s.selectionMode && s.items.isNotEmpty()
        binding.btnPlayAll.isVisible = playlistReady
        binding.btnDownloadPlaylist.isVisible = playlistReady
        binding.btnSelectAll.isVisible = s.selectionMode
        binding.btnCreatePlaylist.isVisible = s.connected && !s.selectionMode && s.collection == null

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

    private fun renderDownload(dp: DownloadProgress) {
        binding.panelDownload.isVisible = dp.active || dp.message.isNotBlank()
        binding.tvDownloadStatus.setTextIfChanged(dp.message)
        binding.pbDownload.isVisible = dp.active
        binding.pbDownload.setProgressCompat(dp.percent, false)
        binding.btnCancelDownload.isVisible = dp.active
        binding.btnRetryDownload.isVisible = dp.unfinishedCount > 0
        binding.btnRetryDownload.setTextIfChanged(
            getString(if (dp.failedCount > 0) R.string.retry_downloads else R.string.resume_downloads)
        )
        binding.btnDownloadDetails.isVisible = dp.unfinishedCount > 0
        binding.btnOpenFolder.isVisible = !dp.active && dp.completedCount > 0
        binding.btnDismissDownload.isVisible = !dp.active && dp.unfinishedCount == 0
    }

    private fun renderPlayer(now: NowPlaying) {
        val track = now.track
        binding.tvNowPlaying.setTextIfChanged(track?.title ?: getString(R.string.nothing_playing))
        val detail = track?.channel.orEmpty()
        binding.tvArtist.setTextIfChanged(detail)
        binding.tvArtist.isVisible = detail.isNotBlank()
        binding.tvPlayerError.isVisible = now.error.isNotBlank()
        binding.tvPlayerError.setTextIfChanged(now.error)

        val art = track?.thumbnail.orEmpty()
        if (binding.ivNowPlaying.tag != art) {
            binding.ivNowPlaying.tag = art
            binding.ivNowPlaying.load(art.ifBlank { null })
        }

        binding.rowSeek.isVisible = track != null
        binding.btnStop.isEnabled = track != null
        binding.btnLikeTrack.isEnabled = track != null
        binding.btnPlayPause.setIconResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play)
        val label = getString(if (now.playing) R.string.pause_btn else R.string.play_btn)
        if (binding.btnPlayPause.contentDescription != label) binding.btnPlayPause.contentDescription = label
    }

    /** A barra trabalha em milissegundos, com a duração medida pelo player. */
    private fun showPosition(t: Timeline) {
        val bar = binding.sbPosition
        val total = t.durationMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        bar.isEnabled = t.seekable
        if (bar.max != total) {
            bar.max = total
            bar.keyProgressIncrement = (total / 20).coerceAtLeast(1)
        }
        if (!seeking) bar.progress = t.positionMs.toInt()
        bar.secondaryProgress = t.bufferedMs.toInt()
        binding.tvPosition.setTextIfChanged(SpokenTime.clock(t.positionMs))
        binding.tvDuration.setTextIfChanged(if (t.durationMs > 0) SpokenTime.clock(t.durationMs) else "--:--")
        // A mudança a cada segundo não pode interromper o leitor de tela enquanto ele está na barra.
        if (!bar.isAccessibilityFocused) describePosition(t)
    }

    private fun describePosition(t: Timeline) = ViewCompat.setStateDescription(
        binding.sbPosition,
        if (t.durationMs > 0) getString(R.string.seek_state, spoken(t.positionMs), spoken(t.durationMs))
        else spoken(t.positionMs)
    )

    private fun spoken(ms: Long): String {
        val t = SpokenTime.of(ms)
        return listOf(R.plurals.hours to t.hours, R.plurals.minutes to t.minutes, R.plurals.seconds to t.seconds)
            .filter { (unit, n) -> n > 0 || unit == R.plurals.seconds }
            .joinToString(" ") { (unit, n) -> resources.getQuantityString(unit, n, n) }
    }

    /** Escrever o mesmo texto de novo faria o leitor de tela repetir o aviso. */
    private fun TextView.setTextIfChanged(value: String) {
        if (text.toString() != value) text = value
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
    }

    private fun confirmCancelDownload() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cancel_download_question)
            .setItems(arrayOf(getString(R.string.cancel_keep), getString(R.string.cancel_discard))) { _, which ->
                vm.cancelDownload(keepPartial = which == 0)
            }
            .setNegativeButton(R.string.keep_downloading, null)
            .show()
    }

    /** Músicas que falharam ou foram paradas, com o motivo; tocar numa oferece retomar ou remover. */
    private fun showPendingDownloads() {
        val pending = vm.pendingDownloads
        if (pending.isEmpty()) return
        val lines = pending.map { "${it.track.title}: ${pendingReason(it)}" }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_details)
            .setItems(lines.toTypedArray()) { _, which -> askPendingAction(pending[which]) }
            .setPositiveButton(R.string.retry_downloads) { _, _ -> vm.resumeDownloads() }
            .setNegativeButton(R.string.close_webview, null)
            .setNeutralButton(R.string.remove_all_pending) { _, _ -> vm.removePendingDownloads() }
            .show()
    }

    private fun pendingReason(task: DownloadTask): String {
        val reason = if (task.state == DownloadState.PAUSED) getString(R.string.paused_item) else task.error
        val percent = (task.fraction * 100).toInt()
        return if (percent > 0) "$reason, $percent% baixado" else reason
    }

    private fun askPendingAction(task: DownloadTask) {
        MaterialAlertDialogBuilder(this)
            .setTitle(task.track.title)
            .setMessage(pendingReason(task))
            .setPositiveButton(R.string.resume_downloads) { _, _ -> vm.resumeDownloads(task.id) }
            .setNegativeButton(R.string.remove_download) { _, _ -> vm.removeDownload(task.id) }
            .setNeutralButton(R.string.close_webview, null)
            .show()
    }

    private fun showCreatePlaylistDialog() = askPlaylistName(R.string.create_playlist_btn, R.string.create) { name ->
        vm.createPlaylist(name) { ok, msg -> if (!ok) toast(msg) }
    }

    private fun showAddToPlaylistDialog(track: TrackItem) {
        val pls = vm.state.value.userPlaylists
        if (pls.isEmpty()) {
            askPlaylistName(R.string.create_and_add_title, R.string.create_and_add) { name ->
                vm.createPlaylist(name) { ok, idOrError ->
                    if (ok) vm.addTrackToPlaylist(idOrError, track) { _, msg -> toast(msg) } else toast(idOrError)
                }
            }
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.choose_playlist)
            .setItems(pls.map { it.title }.toTypedArray()) { _, which ->
                vm.addTrackToPlaylist(pls[which].id, track) { _, msg -> toast(msg) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askPlaylistName(title: Int, confirm: Int, onName: (String) -> Unit) {
        val input = EditText(this).apply { setHint(R.string.playlist_name_hint) }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(confirm) { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onName)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private companion object {
        const val COMPACT_HEIGHT_DP = 700

        val FILTER_CHIPS = mapOf(
            R.id.chipAll to SearchFilter.ALL,
            R.id.chipMusic to SearchFilter.MUSIC,
            R.id.chipPlaylists to SearchFilter.PLAYLISTS,
            R.id.chipYouTubeMusic to SearchFilter.YOUTUBE_MUSIC
        )
    }
}

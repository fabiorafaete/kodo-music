package com.youtubelite.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.settings.Catalog
import com.youtubelite.app.voice.AssistantService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val vm: MainViewModel by viewModels()
    private lateinit var twoFingerHelper: TwoFingerGestureHelper

    private lateinit var searchPanel: SearchPanel
    internal lateinit var playerPanel: PlayerPanel
    private lateinit var downloadPanel: DownloadPanel
    private lateinit var listPanel: ListPanel
    private val short by lazy { resources.configuration.screenHeightDp < SHORT_HEIGHT_DP }
    private val compact by lazy { resources.configuration.screenHeightDp < COMPACT_HEIGHT_DP }
    private var touchInPad = false

    /** The screen reader may be turned on or off with the app open. */
    private val accessibility by lazy { getSystemService(AccessibilityManager::class.java) }
    private val screenReaderListener = AccessibilityManager.TouchExplorationStateChangeListener(::showGesturePad)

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

    private val microphone = MicrophoneAccess(this, ::toast) { AssistantService.ask(this) }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // With the keyboard open, the space of the player goes to the searches.
        binding.rootContainer.avoidSystemBars { keyboard -> playerPanel.keyboardOpen = keyboard }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        twoFingerHelper = TwoFingerGestureHelper(
            onTwoFingerDown = { vm.playPrevious() },
            onTwoFingerUp = { vm.playNext() }
        )

        playerPanel = PlayerPanel(binding, vm, ::toast, { vm.hasVideo }, ::openVideo)
        downloadPanel = DownloadPanel(binding, vm) { startActivity(Intent(this, OpenFolderActivity::class.java)) }
        listPanel = ListPanel(binding, vm, PlaylistDialogs(this, vm, ::toast), compact, ::openVideo) { tab ->
            if (searchPanel.isOpen) closeSearch()
            vm.selectTab(tab, searchIsEmpty = binding.etSearch.text.isBlank())
        }
        UpdateDialogs(this, YoutubeLiteApp.from(this).updater)
        binding.btnAssistant.setOnClickListener { microphone.ask() }

        if (short) moveToActions(binding.swAutoNext)
        if (compact) useCompactLayout()
        setupListeners()
        setupSearch()
        observeState()
        if (savedInstanceState == null) reopenVideo()
    }

    private fun openVideo() = startActivity(Intent(this, VideoActivity::class.java))

    /** The app was closed while a video was open: comes back to it, paused where it stopped. */
    private fun reopenVideo() {
        val app = YoutubeLiteApp.from(this)
        if (!app.settings.videoOpen) return
        app.settings.videoOpen = false
        if (app.queueStore.hasQueue) openVideo()
    }

    /** Short screen: what took whole rows goes to the row of actions, and the list gains the space. */
    private fun useCompactLayout() {
        listOf(binding.btnAssistant, binding.btnCatalog, binding.btnConnect, binding.btnSettings).forEach { moveToActions(it) }
        binding.tvAppTitle.isVisible = false
        binding.boxSearch.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToBottom = ConstraintLayout.LayoutParams.UNSET
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        }
    }

    private fun moveToActions(view: View) {
        (view.parent as ViewGroup).removeView(view)
        view.layoutParams = LinearLayout.LayoutParams(
            view.layoutParams.width.takeIf { it > 0 } ?: LinearLayout.LayoutParams.WRAP_CONTENT,
            view.layoutParams.height
        ).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
        binding.listActions.addView(view)
    }

    override fun onStart() {
        super.onStart()
        showGesturePad(accessibility.isTouchExplorationEnabled)
        accessibility.addTouchExplorationStateChangeListener(screenReaderListener)
        AssistantService.resume(this)
        YoutubeLiteApp.from(this).updater.checkQuietly()
    }

    override fun onStop() {
        accessibility.removeTouchExplorationStateChangeListener(screenReaderListener)
        super.onStop()
    }

    private fun showGesturePad(screenReader: Boolean) {
        binding.gesturePad.isVisible = GestureSupport.needsPad(Build.MANUFACTURER.orEmpty(), screenReader)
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

        binding.btnCatalog.setOnClickListener {
            if (searchPanel.isOpen) closeSearch()
            vm.changeCatalog()
        }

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
                voiceLauncher.launch(getString(
                    if (vm.state.value.catalog == Catalog.YOUTUBE) R.string.voice_prompt_videos else R.string.voice_prompt
                ))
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
        // The search that was open when the app was closed.
        if (binding.etSearch.text.isBlank()) binding.etSearch.setText(vm.state.value.query)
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
        if (query.isBlank() && vm.state.value.tab !in MainViewModel.WITH_OWN_SEARCH) {
            vm.search(query) // only says that something must be typed
            binding.etSearch.requestFocus()
            return
        }
        closeSearch()
        vm.search(query)
    }

    private fun confirmDisconnect() {
        MaterialAlertDialogBuilder(this)
            .setTitle(vm.state.value.accountName.ifBlank { getString(R.string.app_name) })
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
        listPanel.render(s)
        closePlaylistOnBack.isEnabled = s.collection != null
        downloadPanel.render(s.downloadProgress)
        playerPanel.render(s.nowPlaying)
        binding.swAutoNext.isChecked = s.autoNext
    }

    private fun renderSession(s: MainUiState) {
        val (label, description) = when {
            s.sessionExpired -> getString(R.string.reconnect_btn) to getString(R.string.reconnect_desc)
            s.connected && s.accountName.isNotBlank() ->
                s.accountName to getString(R.string.connected_as_desc, s.accountName)
            s.connected -> getString(R.string.connected_btn) to getString(R.string.connected_desc)
            else -> getString(R.string.connect_btn) to getString(R.string.connect_title)
        }
        binding.btnConnect.setTextIfChanged(label)
        binding.btnConnect.contentDescription = description
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val COMPACT_HEIGHT_DP = 700
        const val SHORT_HEIGHT_DP = 840
    }
}

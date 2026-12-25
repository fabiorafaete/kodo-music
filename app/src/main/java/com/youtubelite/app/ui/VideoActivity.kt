package com.youtubelite.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.databinding.ActivityVideoBinding
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.player.PlayerConnection
import com.youtubelite.app.player.VideoQuality
import com.youtubelite.app.tv.TvDevice
import com.youtubelite.app.tv.TvFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The picture of what is playing. The player stays in the service: closing this screen, or leaving the app, only turns the
 * picture off, and the sound goes on.
 */
class VideoActivity : AppCompatActivity() {
    private lateinit var b: ActivityVideoBinding
    private lateinit var player: PlayerConnection
    private lateinit var seekRow: SeekRow
    private val settings by lazy { YoutubeLiteApp.from(this).settings }
    private val screenReader by lazy { getSystemService(AccessibilityManager::class.java) }

    private var fullScreen = false
    private var now = NowPlaying()
    private var searchingTv: Job? = null
    private val hideControls = Runnable { showControls(false) }
    private val tellSoundOnly = Runnable { b.tvVideoStatus.isVisible = true }

    private val leaveFullScreen = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = useFullScreen(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        b = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.videoRoot.avoidSystemBars()
        onBackPressedDispatcher.addCallback(this, leaveFullScreen)
        player = PlayerConnection(this) { render(it) }
        seekRow = SeekRow(b.sbVideoPosition, b.tvVideoPosition, b.tvVideoDuration, { player.timeline }, player::seekTo)
        setupButtons()
        setupVolume()
        useFullScreen(savedInstanceState?.getBoolean(KEY_FULL_SCREEN) == true)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    seekRow.refresh()
                    showVolume()
                    delay(500)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        player.showVideo(true)
        player.attach(b.svVideo)
    }

    /** Without a screen there is no picture: the decoder and its memory are released at once. */
    override fun onStop() {
        player.detach(b.svVideo)
        player.showVideo(false)
        b.videoRoot.removeCallbacks(hideControls)
        // Saved only after the screen worked: a failure while opening it cannot repeat in every launch.
        settings.videoOpen = !isFinishing
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_FULL_SCREEN, fullScreen)
    }

    override fun onDestroy() {
        b.videoRoot.removeCallbacks(tellSoundOnly)
        player.release()
        super.onDestroy()
    }

    private fun setupButtons() {
        b.btnCloseVideo.setOnClickListener { finish() }
        b.btnVideoPlay.setOnClickListener { player.togglePlay() }
        b.btnVideoNext.setOnClickListener { player.next() }
        b.btnVideoPrevious.setOnClickListener { player.previous() }
        b.btnVideoBack.setOnClickListener { player.seekBy(-SKIP_MS) }
        b.btnVideoForward.setOnClickListener { player.seekBy(SKIP_MS) }
        b.btnFullScreen.setOnClickListener { useFullScreen(!fullScreen) }
        b.btnQuality.setOnClickListener { chooseQuality() }
        b.btnTv.setOnClickListener { searchTvs() }
        b.videoGestures.apply {
            useAsVideo()
            onNext = { player.next() }
            onPrevious = { player.previous() }
            setOnClickListener { if (fullScreen) showControls(!b.videoPanel.isVisible) }
        }
    }

    // --- What is playing ---

    private fun render(now: NowPlaying) {
        this.now = now
        val track = now.track
        b.tvVideoTitle.setTextIfChanged(track?.title ?: getString(R.string.nothing_playing))
        b.tvVideoChannel.setTextIfChanged(track?.channel.orEmpty())
        b.tvVideoChannel.isVisible = !track?.channel.isNullOrBlank()
        val live = track?.live == true
        b.rowVideoSeek.isVisible = track != null && !live
        b.btnVideoBack.isEnabled = !live
        b.btnVideoForward.isEnabled = !live
        b.btnVideoPlay.setIconResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play)
        val label = getString(if (now.playing) R.string.pause_btn else R.string.play_btn)
        if (b.btnVideoPlay.contentDescription != label) b.btnVideoPlay.contentDescription = label
        b.pbVideo.isVisible = now.buffering

        val picture = player.picture
        b.videoBox.setVideoSize(picture.width, picture.height, picture.pixelRatio)
        b.ivVideoCover.isVisible = !picture.visible
        val art = track?.thumbnail.orEmpty()
        if (b.ivVideoCover.tag != art) {
            b.ivVideoCover.tag = art
            b.ivVideoCover.load(art.ifBlank { null })
        }
        b.btnQuality.isVisible = picture.qualities.size > 1
        showQuality()
        val tvLabel = if (now.tv.isBlank()) getString(R.string.watch_on_tv) else getString(R.string.watching_on_tv, now.tv)
        if (b.btnTv.contentDescription != tvLabel) b.btnTv.contentDescription = tvLabel
        renderStatus(now, soundOnly = now.playing && !now.buffering && !picture.available)
        // The screen stays on while there is something to see.
        if (now.playing && now.tv.isBlank() && picture.available) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun renderStatus(now: NowPlaying, soundOnly: Boolean) {
        b.videoRoot.removeCallbacks(tellSoundOnly)
        val message = when {
            searchingTv?.isActive == true -> getString(R.string.tv_searching)
            now.error.isNotBlank() -> now.error
            now.tv.isNotBlank() -> getString(R.string.tv_showing, now.tv)
            else -> ""
        }
        if (message.isEmpty() && soundOnly) {
            b.tvVideoStatus.setTextIfChanged(getString(R.string.video_sound_only))
            // While the picture is being opened the song also has none: only then it is worth saying.
            if (!b.tvVideoStatus.isVisible) b.videoRoot.postDelayed(tellSoundOnly, SOUND_ONLY_AFTER_MS)
            return
        }
        b.tvVideoStatus.setTextIfChanged(message)
        b.tvVideoStatus.isVisible = message.isNotEmpty()
    }

    // --- TV ---

    /** The list only appears complete: one that grew under the finger would confuse who hears it. */
    private fun searchTvs() {
        if (searchingTv?.isActive == true) return
        searchingTv = lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                buildList { runCatching { TvFinder.find(::add) } }
            }
            searchingTv = null
            render(now)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) chooseTv(found)
        }
        render(now)
    }

    @VisibleForTesting
    internal fun chooseTv(found: List<TvDevice>) {
        val options = buildList<Pair<String, () -> Unit>> {
            if (now.tv.isNotBlank()) add(getString(R.string.tv_back_to_phone) to { player.showInTv(null) })
            found.forEach { add(it.name to { player.showInTv(it.location) }) }
            add(getString(R.string.tv_mirror) to ::mirrorScreen)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (found.isEmpty()) R.string.tv_none else R.string.watch_on_tv)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** For the TVs that only mirror: Android does it, for the whole phone. */
    private fun mirrorScreen() = try {
        startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.tv_no_mirror, Toast.LENGTH_LONG).show()
    }

    // --- Resolution ---

    private fun nameOf(quality: Int) =
        if (quality == VideoQuality.AUTO) getString(R.string.quality_auto) else getString(R.string.quality_lines, quality)

    private fun showQuality() {
        val name = nameOf(settings.videoQuality)
        b.btnQuality.setTextIfChanged(name)
        val label = getString(R.string.quality_label, name)
        if (b.btnQuality.contentDescription != label) b.btnQuality.contentDescription = label
    }

    private fun chooseQuality() {
        val options = listOf(VideoQuality.AUTO) + player.picture.qualities.sortedDescending()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.quality_title)
            .setSingleChoiceItems(
                options.map(::nameOf).toTypedArray(), options.indexOf(settings.videoQuality)
            ) { dialog, which ->
                settings.videoQuality = options[which]
                showQuality()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // --- Volume ---

    private fun setupVolume() = b.sbVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) player.setVolume(progress)
            ViewCompat.setStateDescription(bar, getString(R.string.volume_state, progress * 100 / bar.max.coerceAtLeast(1)))
        }

        override fun onStartTrackingTouch(bar: SeekBar) = b.videoRoot.run { removeCallbacks(hideControls); Unit }
        override fun onStopTrackingTouch(bar: SeekBar) = hideControlsSoon()
    })

    private fun showVolume() {
        val (volume, max) = player.volume
        if (b.sbVolume.isPressed || max <= 0) return
        if (b.sbVolume.max != max) b.sbVolume.max = max
        if (b.sbVolume.progress != volume) b.sbVolume.progress = volume
    }

    // --- Full screen ---

    private fun useFullScreen(on: Boolean) {
        fullScreen = on
        leaveFullScreen.isEnabled = on
        val picture = player.picture
        requestedOrientation = when {
            !on || picture.height > picture.width -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT // Shorts are already standing
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        WindowCompat.getInsetsController(window, b.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
        // In full screen the picture goes behind the controls.
        b.videoBox.updateLayoutParams<LayoutParams> {
            topToTop = if (on) LayoutParams.PARENT_ID else LayoutParams.UNSET
            topToBottom = if (on) LayoutParams.UNSET else b.videoTop.id
            bottomToBottom = if (on) LayoutParams.PARENT_ID else LayoutParams.UNSET
            bottomToTop = if (on) LayoutParams.UNSET else b.videoPanel.id
        }
        b.btnFullScreen.setIconResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        b.btnFullScreen.contentDescription =
            getString(if (on) R.string.fullscreen_exit else R.string.fullscreen_enter)
        showControls(true)
    }

    private fun showControls(show: Boolean) {
        val visible = show || !fullScreen
        b.videoTop.isVisible = visible
        b.videoPanel.isVisible = visible
        if (visible) hideControlsSoon()
    }

    /** Never with a screen reader: the person would lose the control under the finger. */
    private fun hideControlsSoon() {
        b.videoRoot.removeCallbacks(hideControls)
        if (fullScreen && !screenReader.isTouchExplorationEnabled) b.videoRoot.postDelayed(hideControls, HIDE_AFTER_MS)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (b.videoPanel.visibility == View.VISIBLE) hideControlsSoon()
    }

    private companion object {
        const val KEY_FULL_SCREEN = "full_screen"
        const val SKIP_MS = 10_000L
        const val HIDE_AFTER_MS = 4_000L
        const val SOUND_ONLY_AFTER_MS = 4_000L
    }
}

package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import coil.load
import com.youtubelite.app.R
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.player.Timeline
import com.youtubelite.app.text.SpokenTime
import kotlin.math.abs

/** The player at the bottom of the main screen: buttons, position bar, gestures and what is playing. */
class PlayerPanel(
    private val b: ActivityMainBinding,
    private val vm: MainViewModel,
    private val say: (String) -> Unit
) {
    private val context = b.root.context
    private var seeking = false

    init {
        setupButtons()
        setupSeekBar()
        setupPlayerSwipeGesture()
        setupPlayerAccessibilityActions()
    }

    /** Called while the screen is visible, a few times per second. */
    fun refreshPosition() {
        if (!seeking) showPosition(vm.timeline)
    }

    private fun setupButtons() {
        b.gesturePad.onNext = { vm.playNext() }
        b.gesturePad.onPrevious = { vm.playPrevious() }
        b.btnPrevTrack.setOnClickListener { vm.playPrevious() }
        b.btnNextTrack.setOnClickListener { vm.playNext() }
        b.btnPlayPause.setOnClickListener { vm.togglePlay() }
        b.btnStop.setOnClickListener { vm.stop() }
        b.btnLikeTrack.setOnClickListener {
            vm.likeCurrentTrack { _, msg -> say(msg) }
        }
    }

    private fun setupSeekBar() {
        b.sbPosition.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // A screen reader has no "finger up": it takes effect at once.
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPlayerSwipeGesture() {
        val gd = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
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
        b.playerCard.setOnTouchListener { _, event ->
            // Accept the first touch; otherwise Android does not send the rest of the gesture.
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
                        context.getString(R.string.a11y_next_song)
                    )
                )
                info.addAction(
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        R.id.btnPrevTrack,
                        context.getString(R.string.a11y_previous_song)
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
        ViewCompat.setAccessibilityDelegate(b.tvNowPlaying, delegate)
        ViewCompat.setAccessibilityDelegate(b.btnPlayPause, delegate)
    }

    fun render(now: NowPlaying) {
        val track = now.track
        b.tvNowPlaying.setTextIfChanged(track?.title ?: context.getString(R.string.nothing_playing))
        val live = track?.live == true
        val detail = listOf(if (live) context.getString(R.string.kind_live) else "", track?.channel.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" • ")
        b.tvArtist.setTextIfChanged(detail)
        b.tvArtist.isVisible = detail.isNotBlank()
        b.tvPlayerError.isVisible = now.error.isNotBlank()
        b.tvPlayerError.setTextIfChanged(now.error)

        val art = track?.thumbnail.orEmpty()
        if (b.ivNowPlaying.tag != art) {
            b.ivNowPlaying.tag = art
            b.ivNowPlaying.load(art.ifBlank { null })
        }

        b.rowSeek.isVisible = track != null && !live // a broadcast has no position to choose
        b.btnStop.isEnabled = track != null
        b.btnLikeTrack.isEnabled = track != null
        b.btnPlayPause.setIconResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play)
        val label = context.getString(if (now.playing) R.string.pause_btn else R.string.play_btn)
        if (b.btnPlayPause.contentDescription != label) b.btnPlayPause.contentDescription = label
    }

    /** The bar works in milliseconds, with the duration measured by the player. */
    internal fun showPosition(t: Timeline) {
        val bar = b.sbPosition
        val total = t.durationMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        bar.isEnabled = t.seekable
        if (bar.max != total) {
            bar.max = total
            bar.keyProgressIncrement = (total / 20).coerceAtLeast(1)
        }
        if (!seeking) bar.progress = t.positionMs.toInt()
        bar.secondaryProgress = t.bufferedMs.toInt()
        b.tvPosition.setTextIfChanged(SpokenTime.clock(t.positionMs))
        b.tvDuration.setTextIfChanged(if (t.durationMs > 0) SpokenTime.clock(t.durationMs) else "--:--")
        // The change every second must not interrupt the screen reader while it is on the bar.
        if (!bar.isAccessibilityFocused) describePosition(t)
    }

    private fun describePosition(t: Timeline) = ViewCompat.setStateDescription(
        b.sbPosition,
        if (t.durationMs > 0) context.getString(R.string.seek_state, spoken(t.positionMs), spoken(t.durationMs))
        else spoken(t.positionMs)
    )

    private fun spoken(ms: Long): String {
        val t = SpokenTime.of(ms)
        return listOf(R.plurals.hours to t.hours, R.plurals.minutes to t.minutes, R.plurals.seconds to t.seconds)
            .filter { (unit, n) -> n > 0 || unit == R.plurals.seconds }
            .joinToString(" ") { (unit, n) -> context.resources.getQuantityString(unit, n, n) }
    }
}

package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.youtubelite.app.R
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.player.Timeline
import kotlin.math.abs

/** The player at the bottom of the main screen: buttons, position bar, gestures and what is playing. */
class PlayerPanel(
    private val b: ActivityMainBinding,
    private val vm: MainViewModel,
    private val say: (String) -> Unit,
    /** Whether songs have picture now: the person can turn it off. */
    private val hasVideo: () -> Boolean,
    openVideo: () -> Unit
) {
    private val context = b.root.context

    /** There is no room for the player and the keyboard. */
    var keyboardOpen = false
        set(value) {
            field = value
            showCard()
        }
    private var hasTrack = false
    private var isVideo = false

    private val seekRow = SeekRow(b.sbPosition, b.tvPosition, b.tvDuration, { vm.timeline }, vm::seekTo)

    init {
        setupButtons()
        b.btnVideo.setOnClickListener { openVideo() }
        setupPlayerSwipeGesture()
        setupPlayerAccessibilityActions()
    }

    /** Called while the screen is visible, a few times per second. */
    fun refreshPosition() = seekRow.refresh()

    private fun showCard() {
        b.playerCard.isVisible = hasTrack && !keyboardOpen
    }

    private fun close() {
        vm.closePlayer()
        say(context.getString(R.string.player_closed))
        // The button goes away: the screen reader goes on from the list instead of from nowhere.
        b.tvStatus.performAccessibilityAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    private fun setupButtons() {
        b.btnClosePlayer.setOnClickListener { close() }
        b.gesturePad.onNext = { vm.playNext() }
        b.gesturePad.onPrevious = { vm.playPrevious() }
        b.btnPrevTrack.setOnClickListener { vm.playPrevious() }
        b.btnNextTrack.setOnClickListener { vm.playNext() }
        b.btnPlayPause.setOnClickListener { vm.togglePlay() }
        b.btnLikeTrack.setOnClickListener {
            vm.likeCurrentTrack { _, msg -> say(msg) }
        }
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
                        context.getString(if (isVideo) R.string.next_video else R.string.a11y_next_song)
                    )
                )
                info.addAction(
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                        R.id.btnPrevTrack,
                        context.getString(if (isVideo) R.string.previous_video else R.string.a11y_previous_song)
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

    private fun useWordsOf(video: Boolean) {
        isVideo = video
        b.gesturePad.useWordsOf(video)
        b.sbPosition.describeIfChanged(context.getString(if (video) R.string.seek_label_video else R.string.seek_label))
        b.btnNextTrack.describeIfChanged(context.getString(if (video) R.string.next_video else R.string.next_track))
        b.btnPrevTrack.describeIfChanged(context.getString(if (video) R.string.previous_video else R.string.prev_track))
    }

    fun render(now: NowPlaying) {
        val track = now.track
        hasTrack = track != null
        showCard()
        useWordsOf(video = track?.video == true)
        b.tvNowPlaying.setTextIfChanged(track?.title ?: context.getString(R.string.nothing_playing))
        val live = track?.live == true
        val detail = listOf(if (live) context.getString(R.string.kind_live) else "", track?.channel.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" • ")
        b.tvArtist.setTextIfChanged(detail)
        b.tvArtist.isVisible = detail.isNotBlank()
        b.tvPlayerTv.isVisible = now.tv.isNotBlank()
        if (now.tv.isNotBlank()) b.tvPlayerTv.setTextIfChanged(context.getString(R.string.tv_showing, now.tv))
        b.tvPlayerError.isVisible = now.error.isNotBlank()
        b.tvPlayerError.setTextIfChanged(now.error)

        b.ivNowPlaying.showCover(track?.thumbnail.orEmpty())

        b.rowSeek.isVisible = track != null && !live // a broadcast has no position to choose
        b.btnLikeTrack.isEnabled = track != null
        // Invisible and not gone: keeps "play" in the middle. With a TV, it is the way to disconnect it.
        b.btnVideo.visibility = if (track != null && (hasVideo() || now.tv.isNotBlank())) View.VISIBLE else View.INVISIBLE
        b.btnPlayPause.showPlaying(now.playing)
    }

    internal fun showPosition(t: Timeline) = seekRow.show(t)
}

package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.widget.AppCompatTextView
import com.youtubelite.app.R

/**
 * Player area that changes tracks on any device, with or without a screen reader.
 *
 * With TalkBack on, Android often delivers a two-finger drag to the app as a one-finger one, so the
 * direction counts here, not the number of fingers. The area also presents itself as an adjustable
 * control: with the focus on it, the adjust gestures of the screen reader change tracks as well.
 */
class GesturePad @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatTextView(context, attrs) {

    var onNext: () -> Unit = {}
    var onPrevious: () -> Unit = {}

    private val swipe = SwipeTracker(minDistancePx = 40 * resources.displayMetrics.density)
    private var hint = R.string.gesture_pad_hint
    private var nextLabel = R.string.a11y_next_song
    private var previousLabel = R.string.a11y_previous_song

    /** The gestures are the same; the words say what they change. */
    fun useWordsOf(video: Boolean) {
        hint = if (video) R.string.video_area_hint else R.string.gesture_pad_hint
        nextLabel = if (video) R.string.next_video else R.string.a11y_next_song
        previousLabel = if (video) R.string.previous_video else R.string.a11y_previous_song
    }

    @SuppressLint("ClickableViewAccessibility") // not a button; the screen reader uses the actions below
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = (0 until event.pointerCount).map(event::getX).average().toFloat()
        val y = (0 until event.pointerCount).map(event::getY).average().toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                swipe.start(x, y)
            }
            // The center between the fingers jumps when one comes or goes: measure again from there.
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> swipe.skipNextDistance()
            MotionEvent.ACTION_MOVE -> when (swipe.move(x, y)) {
                SwipeTracker.Swipe.NEXT -> onNext()
                SwipeTracker.Swipe.PREVIOUS -> onPrevious()
                null -> Unit
            }
            MotionEvent.ACTION_UP -> if (hasOnClickListeners() && swipe.isTap(x, y)) performClick()
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, 2f, 1f
        )
        // Without this the screen reader would say "50 percent".
        info.stateDescription = context.getString(hint)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(R.id.btnNextTrack, context.getString(nextLabel))
        )
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(R.id.btnPrevTrack, context.getString(previousLabel))
        )
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, R.id.btnNextTrack -> onNext()
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, R.id.btnPrevTrack -> onPrevious()
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val value = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 1f) ?: 1f
                if (value > 1f) onNext() else if (value < 1f) onPrevious()
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}

/**
 * Who needs the area. Two fingers anywhere on the screen work on every phone while no screen reader is on; with one,
 * the gesture may not reach the app whole. Realme, Oppo and OnePlus share the system where this was seen.
 */
object GestureSupport {
    private val BRANDS = setOf("realme", "oppo", "oneplus")

    fun needsPad(manufacturer: String, screenReader: Boolean): Boolean =
        screenReader || manufacturer.trim().lowercase() in BRANDS
}

/** Recognizes a drag: up or left goes forward, as in the apps of short videos; down or right goes back. */
class SwipeTracker(private val minDistancePx: Float) {
    enum class Swipe { NEXT, PREVIOUS }

    private var startX = 0f
    private var startY = 0f
    private var done = false
    private var restart = false

    fun start(x: Float, y: Float) {
        startX = x
        startY = y
        done = false
        restart = false
    }

    /** The finger left without choosing a direction. */
    fun isTap(x: Float, y: Float): Boolean = !done && !restart &&
        maxOf(kotlin.math.abs(x - startX), kotlin.math.abs(y - startY)) < minDistancePx / 2

    fun skipNextDistance() {
        restart = true
    }

    /** Returns the direction only once per touch. */
    fun move(x: Float, y: Float): Swipe? {
        if (done) return null
        if (restart) {
            startX = x
            startY = y
            restart = false
            return null
        }
        val dx = x - startX
        val dy = y - startY
        if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) < minDistancePx) return null
        done = true
        val forward = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) dx < 0 else dy < 0
        return if (forward) Swipe.NEXT else Swipe.PREVIOUS
    }
}

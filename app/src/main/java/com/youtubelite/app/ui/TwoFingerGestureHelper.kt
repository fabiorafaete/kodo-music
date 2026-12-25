package com.youtubelite.app.ui

import android.view.MotionEvent
import kotlin.math.abs

/**
 * Detects 2-finger vertical swipes anywhere on screen when TalkBack is not intercepting:
 * - 2 fingers up -> next track
 * - 2 fingers down -> previous track
 * The same directions as one finger in [GesturePad].
 */
class TwoFingerGestureHelper(
    private val minSwipePx: Float = 90f,
    private val onTwoFingerDown: () -> Unit,
    private val onTwoFingerUp: () -> Unit
) {
    private var tracking = false
    private var startY0 = 0f
    private var startY1 = 0f
    private var triggered = false

    fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 2) {
                    tracking = true
                    triggered = false
                    startY0 = ev.getY(0)
                    startY1 = ev.getY(1)
                    return true
                } else if (ev.pointerCount > 2) {
                    tracking = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (tracking && !triggered && ev.pointerCount == 2) {
                    val dy0 = ev.getY(0) - startY0
                    val dy1 = ev.getY(1) - startY1
                    val avgDy = (dy0 + dy1) / 2f
                    if ((dy0 > 0 && dy1 > 0 || dy0 < 0 && dy1 < 0) && abs(avgDy) >= minSwipePx) {
                        triggered = true
                        tracking = false
                        if (avgDy > 0) onTwoFingerDown() else onTwoFingerUp()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                val wasTracking = tracking
                if (ev.pointerCount <= 2) {
                    tracking = false
                    triggered = false
                }
                if (wasTracking) return true
            }
        }
        return false
    }
}

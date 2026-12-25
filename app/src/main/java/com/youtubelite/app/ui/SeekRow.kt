package com.youtubelite.app.ui

import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.youtubelite.app.R
import com.youtubelite.app.player.Timeline
import com.youtubelite.app.text.SpokenTime

/** The position bar with its two times, the same in the player of songs and in the one of videos. */
class SeekRow(
    private val bar: SeekBar,
    private val position: TextView,
    private val duration: TextView,
    private val timeline: () -> Timeline,
    private val seekTo: (Long) -> Unit
) {
    private val context = bar.context
    private var seeking = false

    init {
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // A screen reader has no "finger up": it takes effect at once.
                if (seeking) {
                    show(timeline().copy(positionMs = progress.toLong()))
                } else {
                    seekTo(progress.toLong())
                    describe(timeline().copy(positionMs = progress.toLong()))
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                seekTo(bar.progress.toLong())
            }
        })
    }

    /** Called while the screen is visible, a few times per second. */
    fun refresh() {
        if (!seeking) show(timeline())
    }

    /** The bar works in milliseconds, with the duration measured by the player. */
    fun show(t: Timeline) {
        val total = t.durationMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        bar.isEnabled = t.seekable
        if (bar.max != total) {
            bar.max = total
            bar.keyProgressIncrement = (total / 20).coerceAtLeast(1)
        }
        // Without a duration any position would fill the bar.
        val known = t.durationMs > 0
        if (!seeking) bar.progress = if (known) t.positionMs.toInt() else 0
        bar.secondaryProgress = if (known) t.bufferedMs.toInt() else 0
        position.setTextIfChanged(SpokenTime.clock(t.positionMs))
        duration.setTextIfChanged(if (t.durationMs > 0) SpokenTime.clock(t.durationMs) else "--:--")
        // The change every second must not interrupt the screen reader while it is on the bar.
        if (!bar.isAccessibilityFocused) describe(t)
    }

    private fun describe(t: Timeline) = ViewCompat.setStateDescription(
        bar,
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

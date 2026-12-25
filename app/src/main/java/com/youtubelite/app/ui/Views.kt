package com.youtubelite.app.ui

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout
import coil.load
import com.google.android.material.button.MaterialButton
import com.youtubelite.app.R

/** Writing the same text again would make the screen reader repeat it. */
fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

/** The same for what only the screen reader says. */
fun View.describeIfChanged(label: String) {
    if (contentDescription != label) contentDescription = label
}

/** Loading the same picture again would make it blink. */
fun ImageView.showCover(address: String, fade: Boolean = false) {
    if (tag == address) return
    tag = address
    load(address.ifBlank { null }) { crossfade(fade) }
}

/** The one button that plays and pauses, in both players. */
fun MaterialButton.showPlaying(playing: Boolean) {
    setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    describeIfChanged(context.getString(if (playing) R.string.pause_btn else R.string.play_btn))
}

/** Buttons that do not fit side by side are stacked, and Android hides the last ones when the content is long. */
fun AlertDialog.showAllButtons() {
    val panel = findViewById<ViewGroup>(androidx.appcompat.R.id.buttonPanel) ?: return
    panel.doOnLayout {
        val needed = panel.getChildAt(0)?.measuredHeight ?: 0
        if (panel.height < needed) panel.post { panel.minimumHeight = needed }
    }
}

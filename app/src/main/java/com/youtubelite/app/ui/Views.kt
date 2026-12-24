package com.youtubelite.app.ui

import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnLayout

/** Writing the same text again would make the screen reader repeat it. */
fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

/** Buttons that do not fit side by side are stacked, and Android hides the last ones when the content is long. */
fun AlertDialog.showAllButtons() {
    val panel = findViewById<ViewGroup>(androidx.appcompat.R.id.buttonPanel) ?: return
    panel.doOnLayout {
        val needed = panel.getChildAt(0)?.measuredHeight ?: 0
        if (panel.height < needed) panel.post { panel.minimumHeight = needed }
    }
}

package com.youtubelite.app.ui

import android.widget.TextView

/** Writing the same text again would make the screen reader repeat it. */
fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

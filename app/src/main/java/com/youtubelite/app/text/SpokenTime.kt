package com.youtubelite.app.text

/** Song time: short on the screen ("1:05") and split into parts for the screen reader. */
data class SpokenTime(val hours: Int, val minutes: Int, val seconds: Int) {
    companion object {
        fun of(ms: Long): SpokenTime {
            val total = (ms.coerceAtLeast(0L) / 1000L).toInt()
            return SpokenTime(total / 3600, total % 3600 / 60, total % 60)
        }

        fun clock(ms: Long): String = of(ms).let {
            if (it.hours > 0) "%d:%02d:%02d".format(it.hours, it.minutes, it.seconds)
            else "%d:%02d".format(it.minutes, it.seconds)
        }
    }
}

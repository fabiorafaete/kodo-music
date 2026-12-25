package com.youtubelite.app.settings

/** What the lists of the main screen show: any video of YouTube, or the songs of YouTube Music. */
enum class Catalog {
    YOUTUBE, YOUTUBE_MUSIC;

    val other: Catalog get() = if (this == YOUTUBE) YOUTUBE_MUSIC else YOUTUBE
}

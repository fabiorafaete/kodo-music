package com.youtubelite.app.player

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.settings.NativeFeatures

/** The resolutions as the person knows them: 360p, 720p... */
object VideoQuality {
    /** The player chooses by the network. */
    const val AUTO = 0

    /** A wide film of "1080p" has fewer lines than that, so the name comes from the format of YouTube. */
    private val NAMES = mapOf(
        160 to 144, 133 to 240, 134 to 360, 135 to 480, 136 to 720, 298 to 720, 137 to 1080, 299 to 1080
    )

    fun nameOf(formatId: String?, width: Int, height: Int): Int =
        NAMES[formatId?.toIntOrNull()] ?: minOf(width, height).coerceAtLeast(0)

    /** Position of the best one up to [wanted]; when all are above it, the smallest. -1 for the automatic choice. */
    fun pick(names: List<Int>, wanted: Int): Int {
        if (wanted == AUTO || names.isEmpty()) return -1
        val best = names.filter { it <= wanted }.maxOrNull() ?: names.min()
        return names.lastIndexOf(best)
    }
}

object VideoRules {
    /** What was chosen among the videos of YouTube is always a video; the rest are songs, which may be only heard. */
    fun allowed(source: ListSource?, songsWithoutVideo: Boolean): Boolean =
        NativeFeatures.VIDEO && (source?.kind in VIDEOS || !songsWithoutVideo)

    private val VIDEOS = setOf(ListSource.Kind.SEARCH, ListSource.Kind.VIDEO_HOME)
}

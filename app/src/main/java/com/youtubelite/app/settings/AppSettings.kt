package com.youtubelite.app.settings

import android.content.SharedPreferences
import android.net.Uri
import com.youtubelite.app.update.UpdateChannel

/** What the installed native library can do. Change it here when the library gains the feature. */
object NativeFeatures {
    /** Feeds `music_search` and `music_browse`. */
    const val YOUTUBE_MUSIC_SEARCH = true

    /** The field `streams`, with every resolution. */
    const val VIDEO = true
}

class AppSettings(private val prefs: SharedPreferences) {
    var playlistsOnlyOnWifi: Boolean
        get() = prefs.getBoolean("wifi_only", false)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()

    /** Adjusts the sound for Bluetooth speakers and TVs. Off = always as recorded. */
    var speakerSound: Boolean
        get() = prefs.getBoolean(KEY_SPEAKER_SOUND, true)
        set(value) = prefs.edit().putBoolean(KEY_SPEAKER_SOUND, value).apply()

    /** Turns down the songs recorded too loud, which distort. Off = always as recorded. */
    var steadyVolume: Boolean
        get() = prefs.getBoolean(KEY_STEADY_VOLUME, true)
        set(value) = prefs.edit().putBoolean(KEY_STEADY_VOLUME, value).apply()

    /** The lists of the main screen. */
    var catalog: Catalog
        get() = enum("catalog", Catalog.YOUTUBE)
        set(value) = prefs.edit().putString("catalog", value.name).apply()

    /** The tab and the search that were open, to come back to them. */
    var lastTab: String
        get() = prefs.getString("last_tab", "").orEmpty()
        set(value) = prefs.edit().putString("last_tab", value).apply()

    var lastQuery: String
        get() = prefs.getString("last_query", "").orEmpty()
        set(value) = prefs.edit().putString("last_query", value).apply()

    /** The app was left with the video screen open. */
    var videoOpen: Boolean
        get() = prefs.getBoolean("video_open", false)
        set(value) = prefs.edit().putBoolean("video_open", value).apply()

    /** Songs are only heard, never watched. Does not change the videos of YouTube. */
    var songsWithoutVideo: Boolean
        get() = prefs.getBoolean(KEY_SONGS_WITHOUT_VIDEO, false)
        set(value) = prefs.edit().putBoolean(KEY_SONGS_WITHOUT_VIDEO, value).apply()

    /** Lines of the picture, or 0 for the automatic choice. */
    var videoQuality: Int
        get() = prefs.getInt(KEY_VIDEO_QUALITY, 0)
        set(value) = prefs.edit().putInt(KEY_VIDEO_QUALITY, value).apply()

    /** The assistant listens for its name. Off until the person turns it on. */
    var assistant: Boolean
        get() = prefs.getBoolean("assistant", false)
        set(value) = prefs.edit().putBoolean("assistant", value).apply()

    /** The practice of the first time was done or skipped. */
    var assistantConfigured: Boolean
        get() = prefs.getBoolean("assistant_configured", false)
        set(value) = prefs.edit().putBoolean("assistant_configured", value).apply()

    var updateChannel: UpdateChannel
        get() = enum("update_channel", UpdateChannel.DEFAULT)
        set(value) = prefs.edit().putString("update_channel", value.name).apply()

    var skippedVersion: String
        get() = prefs.getString("skipped_version", "").orEmpty()
        set(value) = prefs.edit().putString("skipped_version", value).apply()

    var lastUpdateCheckMs: Long
        get() = prefs.getLong("last_update_check", 0L)
        set(value) = prefs.edit().putLong("last_update_check", value).apply()

    /** Folder chosen by the person; null = Music/Kodo Music. */
    var downloadFolder: Uri?
        get() = prefs.getString("folder", null)?.let(Uri::parse)
        set(value) = prefs.edit().putString("folder", value?.toString()).apply()

    fun addListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(l)

    fun removeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(l)

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        prefs.getString(key, null)?.let { saved -> enumValues<T>().find { it.name == saved } } ?: default

    companion object {
        const val KEY_SPEAKER_SOUND = "speaker_sound"
        const val KEY_STEADY_VOLUME = "steady_volume"
        const val KEY_SONGS_WITHOUT_VIDEO = "songs_without_video"
        const val KEY_VIDEO_QUALITY = "video_quality"
    }
}

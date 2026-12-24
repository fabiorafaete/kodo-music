package com.youtubelite.app.settings

import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import com.youtubelite.app.BuildConfig
import com.youtubelite.app.update.UpdateChannel

enum class AudioQuality { BALANCED, ECONOMY, MAXIMUM }

/** How to change tracks by gesture. Buttons and screen reader actions work in every mode. */
enum class GestureMode { SYSTEM, PLAYER, VOLUME }

/** What the installed native library can do. Change it here when the library gains the feature. */
object NativeFeatures {
    /** The library returns a single audio (AAC, ~128 kbps); it cannot choose another one yet. */
    const val QUALITY_SELECTION = false

    /** Feeds `music_search` and `music_browse`. */
    const val YOUTUBE_MUSIC_SEARCH = true
}

class AppSettings(
    private val prefs: SharedPreferences,
    private val manufacturer: String = Build.MANUFACTURER.orEmpty()
) {
    var quality: AudioQuality
        get() = if (NativeFeatures.QUALITY_SELECTION) enum("quality", AudioQuality.BALANCED) else AudioQuality.BALANCED
        set(value) = prefs.edit().putString("quality", value.name).apply()

    var parallelDownloads: Int
        get() = prefs.getInt("parallel", 2).coerceIn(1, 3)
        set(value) = prefs.edit().putInt("parallel", value.coerceIn(1, 3)).apply()

    var playlistsOnlyOnWifi: Boolean
        get() = prefs.getBoolean("wifi_only", false)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()

    var youtubeMusicSearch: Boolean
        get() = NativeFeatures.YOUTUBE_MUSIC_SEARCH && prefs.getBoolean("yt_music", true)
        set(value) = prefs.edit().putBoolean("yt_music", value).apply()

    var gestureMode: GestureMode
        get() = enum(KEY_GESTURES, defaultGestureMode(manufacturer))
        set(value) = prefs.edit().putString(KEY_GESTURES, value.name).apply()

    /** Adjusts the sound for Bluetooth speakers and TVs. Off = always as recorded. */
    var speakerSound: Boolean
        get() = prefs.getBoolean(KEY_SPEAKER_SOUND, true)
        set(value) = prefs.edit().putBoolean(KEY_SPEAKER_SOUND, value).apply()

    var updateChannel: UpdateChannel
        get() = enum("update_channel", UpdateChannel.defaultFor(BuildConfig.VERSION_NAME))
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
        const val KEY_GESTURES = "gestures"
        const val KEY_SPEAKER_SOUND = "speaker_sound"

        /** On these brands the two-finger gesture does not reach the app whole with a screen reader on. */
        fun defaultGestureMode(manufacturer: String): GestureMode =
            if (manufacturer.lowercase() in setOf("realme", "oppo")) GestureMode.PLAYER else GestureMode.SYSTEM
    }
}

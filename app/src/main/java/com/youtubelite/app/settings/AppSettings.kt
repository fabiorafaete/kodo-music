package com.youtubelite.app.settings

import android.content.SharedPreferences
import android.net.Uri
import android.os.Build

enum class AudioQuality { BALANCED, ECONOMY, MAXIMUM }

/** Como trocar de faixa por gesto. Botões e ações do leitor de tela funcionam em todos os modos. */
enum class GestureMode { SYSTEM, PLAYER, VOLUME }

/** O que a biblioteca nativa instalada sabe fazer. Mude aqui quando ela ganhar a função. */
object NativeFeatures {
    /** A biblioteca devolve um único áudio (AAC de ~128 kbps); ainda não aceita escolher outro. */
    const val QUALITY_SELECTION = false

    /** Feeds `music_search` e `music_browse`. */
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

    /** Pasta escolhida pela pessoa; nulo = Music/Music Lite. */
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

        /** Nestas marcas o gesto de dois dedos não chega inteiro ao app com o leitor de tela ligado. */
        fun defaultGestureMode(manufacturer: String): GestureMode =
            if (manufacturer.lowercase() in setOf("realme", "oppo")) GestureMode.PLAYER else GestureMode.SYSTEM
    }
}

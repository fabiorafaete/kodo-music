package com.youtubelite.app.voice

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The names are the ones of `voice/src/intent.rs`. */
enum class VoiceAction {
    NONE, PLAY, PLAY_HERE, PLAY_ITEM, PLAY_LIKED, PLAY_DOWNLOADED, PLAY_RECOMMENDED, NEXT, PREVIOUS, NEXT_PLAYLIST,
    PREVIOUS_PLAYLIST, PAUSE, RESUME, STOP, RESTART, SEEK_FORWARD, SEEK_BACK, VOLUME_UP, VOLUME_DOWN, VOLUME_SET,
    SHUFFLE_ON, SHUFFLE_OFF, NOW_PLAYING, LIKE, DOWNLOAD, CANCEL, ASSISTANT_OFF, HELP, NOT_MUSIC
}

enum class VoiceKind { ANY, SONG, PLAYLIST, ARTIST, ALBUM }

data class VoiceCommand(
    val action: VoiceAction,
    val kind: VoiceKind = VoiceKind.ANY,
    /** What to look for, as the person said it. */
    val query: String = "",
    /** Only when the person said "[title] de [artist]". */
    val title: String = "",
    val artist: String = "",
    /** Position, times, seconds or percent, as the action says. */
    val number: Int = 0,
    /** The name of the assistant is in what was heard. */
    val named: Boolean = false
)

/** Something that can be played, as the ranking sees it. */
data class Candidate(val title: String, val artist: String, val kind: VoiceKind, val local: Boolean)

/** [score] goes from 0 to 1: how much of what was said is in the candidate at [index]. */
data class Ranked(val index: Int, val score: Double)

/** What crosses to the native library and back. A strange answer is no command, never a failure. */
object VoiceJson {
    fun readings(all: List<String>): String = JSONArray(all).toString()

    fun command(json: String): VoiceCommand = try {
        val o = JSONObject(json)
        VoiceCommand(
            action = named<VoiceAction>(o.getString("action")) ?: VoiceAction.NONE,
            kind = named<VoiceKind>(o.optString("kind")) ?: VoiceKind.ANY,
            query = o.optString("query"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            number = o.optLong("number").coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            named = o.optBoolean("named")
        )
    } catch (_: JSONException) {
        VoiceCommand(VoiceAction.NONE)
    }

    fun request(command: VoiceCommand, candidates: List<Candidate>): String = JSONObject()
        .put("query", command.query)
        .put("title", command.title)
        .put("artist", command.artist)
        .put("kind", command.kind.name.lowercase())
        .put("candidates", JSONArray(candidates.map {
            JSONObject().put("title", it.title).put("artist", it.artist).put("kind", it.kind.name.lowercase())
                .put("local", it.local)
        }))
        .toString()

    fun ranked(json: String, count: Int): List<Ranked> = try {
        val all = JSONArray(json)
        (0 until all.length()).map(all::getJSONObject).map { Ranked(it.getInt("index"), it.getDouble("score")) }
            .filter { it.index in 0 until count }
    } catch (_: JSONException) {
        emptyList()
    }

    private inline fun <reified T : Enum<T>> named(name: String): T? =
        enumValues<T>().find { it.name.equals(name, ignoreCase = true) }
}

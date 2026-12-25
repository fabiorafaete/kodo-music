package com.youtubelite.app.voice

import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the assistant can move in the player. `PlayerConnection` does it for real. */
interface MusicControl {
    val tracks: List<TrackItem>
    val index: Int
    val source: ListSource?
    val positionMs: Long
    fun play(found: Found)
    fun continueWith(found: Found)
    fun playItem(index: Int)
    fun next()
    fun previous()
    fun pause()
    fun resume()
    fun stop()
    fun seekTo(ms: Long)
    fun setShuffle(on: Boolean)
}

/** What the assistant can do besides the music. */
interface PhoneControl {
    /** From 0 to 100. */
    var volume: Int
    val connected: Boolean
    suspend fun like(track: TrackItem): String
    suspend fun download(track: TrackItem): String
    fun turnAssistantOff()
}

/**
 * Does what was asked and returns what to say. When the music itself is the answer it says nothing, so that nobody waits
 * for a sentence to hear a song.
 */
class VoiceActions(
    private val music: MusicControl,
    private val phone: PhoneControl,
    private val finder: MusicFinder,
    private val scope: CoroutineScope
) {

    suspend fun execute(command: VoiceCommand): String {
        when (command.action) {
            VoiceAction.PLAY -> return play(command)
            VoiceAction.PLAY_HERE -> return playHere(command)
            VoiceAction.PLAY_ITEM -> return playItem(command.number)
            VoiceAction.PLAY_LIKED ->
                return if (phone.connected) openList(ListSource.Kind.LIKED) else InterfaceText.CONNECT_FOR_LIKED
            VoiceAction.PLAY_DOWNLOADED -> return playDownloaded()
            VoiceAction.PLAY_RECOMMENDED -> return openList(ListSource.Kind.HOME)
            VoiceAction.NEXT -> return skip(command.number.coerceAtLeast(1))
            VoiceAction.PREVIOUS -> return skip(-command.number.coerceAtLeast(1))
            VoiceAction.NEXT_PLAYLIST -> return changePlaylist(1)
            VoiceAction.PREVIOUS_PLAYLIST -> return changePlaylist(-1)
            VoiceAction.PAUSE -> music.pause()
            VoiceAction.RESUME -> if (music.tracks.isEmpty()) return openList(ListSource.Kind.HOME) else music.resume()
            VoiceAction.STOP -> music.stop()
            VoiceAction.RESTART -> withMusic { music.seekTo(0); music.resume() }?.let { return it }
            VoiceAction.SEEK_FORWARD -> seekBy(command.number)?.let { return it }
            VoiceAction.SEEK_BACK -> seekBy(-command.number)?.let { return it }
            VoiceAction.VOLUME_UP -> phone.volume = (phone.volume + VOLUME_STEP).coerceAtMost(100)
            VoiceAction.VOLUME_DOWN -> phone.volume = (phone.volume - VOLUME_STEP).coerceAtLeast(0)
            VoiceAction.VOLUME_SET -> phone.volume = command.number.coerceIn(0, 100)
            VoiceAction.SHUFFLE_ON -> return withMusic { music.setShuffle(true) } ?: InterfaceText.SHUFFLE_ON
            VoiceAction.SHUFFLE_OFF -> return withMusic { music.setShuffle(false) } ?: InterfaceText.SHUFFLE_OFF
            VoiceAction.NOW_PLAYING -> return current()?.let { InterfaceText.nowPlaying(it.title, MusicFinder.artistOf(it)) }
                ?: InterfaceText.NOTHING_IN_QUEUE
            VoiceAction.LIKE -> return current()?.let { phone.like(it) } ?: InterfaceText.NOTHING_IN_QUEUE
            VoiceAction.DOWNLOAD -> return current()?.let { phone.download(it) } ?: InterfaceText.NOTHING_IN_QUEUE
            VoiceAction.ASSISTANT_OFF -> {
                phone.turnAssistantOff()
                return InterfaceText.ASSISTANT_OFF
            }
            VoiceAction.HELP -> return InterfaceText.ASSISTANT_HELP
            VoiceAction.NOT_MUSIC -> return InterfaceText.ONLY_MUSIC
            VoiceAction.CANCEL, VoiceAction.NONE -> Unit
        }
        return ""
    }

    private fun current(): TrackItem? = music.tracks.getOrNull(music.index)

    /** What to say when there is no song to act on; null when it was done. */
    private inline fun withMusic(action: () -> Unit): String? {
        if (music.tracks.isEmpty()) return InterfaceText.NOTHING_IN_QUEUE
        action()
        return null
    }

    private fun seekBy(seconds: Int): String? =
        withMusic { music.seekTo((music.positionMs + seconds * 1_000L).coerceAtLeast(0)) }

    private fun skip(steps: Int): String = withMusic {
        when (steps) {
            1 -> music.next()
            -1 -> music.previous()
            else -> music.playItem(Math.floorMod(music.index + steps, music.tracks.size))
        }
    }.orEmpty()

    private suspend fun play(command: VoiceCommand): String {
        val found = finder.find(command)
        if (found != null) {
            music.play(found)
            follow(found)
            return if (found.guessed) InterfaceText.playlist(found.playlist) else ""
        }
        if (command.kind != VoiceKind.PLAYLIST) return InterfaceText.notFound(command.query)
        val other = finder.neighbour(music.source, 1) ?: return InterfaceText.notFound(command.query)
        music.play(other)
        return InterfaceText.playingInstead(command.query, other.playlist)
    }

    /** What comes after a song found alone. The song does not wait for it. */
    private fun follow(found: Found) {
        if (found.relatedTo.isBlank()) return
        scope.launch {
            val more = finder.related(found.relatedTo) ?: return@launch
            if (current()?.url == found.tracks.single().url) music.continueWith(more)
        }
    }

    private fun playHere(command: VoiceCommand): String {
        val index = finder.inQueue(command, music.tracks) ?: return InterfaceText.notFoundHere(command.query)
        music.playItem(index)
        return ""
    }

    private fun playItem(number: Int): String = withMusic {
        val count = music.tracks.size
        val place = if (number == Int.MAX_VALUE) count else number
        if (place !in 1..count) return InterfaceText.onlySongsInList(count)
        music.playItem(place - 1)
    }.orEmpty()

    private suspend fun changePlaylist(steps: Int): String {
        val found = finder.neighbour(music.source, steps) ?: return InterfaceText.NO_OTHER_PLAYLIST
        music.play(found)
        return InterfaceText.playlist(found.playlist)
    }

    private suspend fun playDownloaded(): String {
        music.play(finder.downloaded() ?: return InterfaceText.NOTHING_DOWNLOADED)
        return ""
    }

    private suspend fun openList(kind: ListSource.Kind): String {
        val found = finder.open(ListSource(kind)) ?: return InterfaceText.LOAD_FAILED
        music.play(found)
        return ""
    }

    private companion object {
        const val VOLUME_STEP = 10
    }
}

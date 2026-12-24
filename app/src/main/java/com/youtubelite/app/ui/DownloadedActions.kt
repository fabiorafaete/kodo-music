package com.youtubelite.app.ui

import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the person does with the downloaded playlists. The answer goes to the status and to [state]. */
class DownloadedActions(
    private val library: DownloadLibrary,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainUiState>,
    /** Reads the list on the screen again. */
    private val refresh: suspend () -> Unit
) {
    fun rename(list: TrackItem, name: String) {
        scope.launch {
            if (!withContext(Dispatchers.IO) { library.rename(list, name) }) return@launch
            val newName = name.trim()
            state.update {
                val open = it.collection?.takeIf { open -> open.browseId == list.browseId }
                if (open == null) it else it.copy(collection = open.copy(title = newName))
            }
            refresh()
            say(InterfaceText.playlistRenamed(newName))
        }
    }

    fun findOtherPlaylists(track: TrackItem, onFound: (List<String>) -> Unit) {
        val list = state.value.collection ?: return
        scope.launch { onFound(withContext(Dispatchers.IO) { library.otherPlaylistsWith(track, list) }) }
    }

    fun remove(track: TrackItem) {
        val list = state.value.collection ?: return
        scope.launch {
            val removed = withContext(Dispatchers.IO) { library.remove(track, list) }
            if (removed) refresh()
            say(if (removed) InterfaceText.songRemoved(track.title) else InterfaceText.REMOVE_FAILED)
        }
    }

    private fun say(message: String) = state.update { it.copy(statusText = message) }
}

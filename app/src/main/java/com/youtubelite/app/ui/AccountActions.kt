package com.youtubelite.app.ui

import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.text.InterfaceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the person does in the account: likes and playlists. The answer goes to the status and to [state]. */
class AccountActions(
    private val repo: MediaRepository,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainUiState>
) {
    fun like(item: TrackItem?, onDone: (Boolean, String) -> Unit) {
        if (item == null || !item.hasVideoId) {
            onDone(false, InterfaceText.NO_VALID_SONG)
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) { repo.likeTrack(item.id) }
            if (res.ok) {
                state.update { it.copy(statusText = InterfaceText.liked(item.title)) }
                onDone(true, if (item.video) InterfaceText.VIDEO_LIKED else InterfaceText.LIKED)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.CONNECT_TO_LIKE })
            }
        }
    }

    fun createPlaylist(title: String, onDone: (Boolean, String) -> Unit) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { repo.createPlaylist(title) }
            if (res.ok) {
                val pls = withContext(Dispatchers.IO) { repo.loadUserPlaylists() }
                state.update { it.copy(userPlaylists = pls, statusText = InterfaceText.playlistCreated(title)) }
                onDone(true, res.playlistId)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.CONNECT_FIRST })
            }
        }
    }

    fun addToPlaylist(playlistId: String, track: TrackItem, onDone: (Boolean, String) -> Unit) {
        if (!track.hasVideoId) {
            onDone(false, InterfaceText.INVALID_ID)
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) { repo.addTrackToPlaylist(playlistId, track.id) }
            if (res.ok) {
                state.update { it.copy(statusText = InterfaceText.addedToPlaylist(track.title)) }
                onDone(true, if (track.video) InterfaceText.VIDEO_ADDED else InterfaceText.ADDED)
            } else {
                onDone(false, res.error.ifBlank { InterfaceText.ADD_FAILED })
            }
        }
    }
}

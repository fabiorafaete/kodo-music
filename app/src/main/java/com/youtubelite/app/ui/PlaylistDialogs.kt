package com.youtubelite.app.ui

import android.content.Context
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.data.TrackItem

/** Creating playlists in the account and adding songs to them. */
class PlaylistDialogs(private val context: Context, private val vm: MainViewModel, private val say: (String) -> Unit) {

    fun create() = askPlaylistName(R.string.create_playlist_btn, R.string.create) { name ->
        vm.createPlaylist(name) { ok, msg -> if (!ok) say(msg) }
    }

    fun add(track: TrackItem) {
        val pls = vm.state.value.userPlaylists
        if (pls.isEmpty()) {
            askPlaylistName(R.string.create_and_add_title, R.string.create_and_add) { name ->
                vm.createPlaylist(name) { ok, idOrError ->
                    if (ok) vm.addTrackToPlaylist(idOrError, track) { _, msg -> say(msg) } else say(idOrError)
                }
            }
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.choose_playlist)
            .setItems(pls.map { it.title }.toTypedArray()) { _, which ->
                vm.addTrackToPlaylist(pls[which].id, track) { _, msg -> say(msg) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askPlaylistName(title: Int, confirm: Int, onName: (String) -> Unit) {
        val input = EditText(context).apply { setHint(R.string.playlist_name_hint) }
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(confirm) { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onName)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

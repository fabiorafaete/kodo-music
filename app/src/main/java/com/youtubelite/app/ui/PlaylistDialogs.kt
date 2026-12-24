package com.youtubelite.app.ui

import android.content.Context
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.text.InterfaceText

/** Creating playlists in the account and adding songs to them; renaming and emptying the downloaded ones. */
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

    fun rename(list: TrackItem) =
        askPlaylistName(R.string.rename_playlist, R.string.rename, list.title) { name -> vm.downloaded.rename(list, name) }

    fun removeFromPhone(track: TrackItem) = vm.downloaded.findOtherPlaylists(track) { others ->
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.remove_from_phone_question)
            .setMessage(
                if (others.isEmpty()) InterfaceText.removeSong(track.title)
                else InterfaceText.removeFromListOnly(track.title, others)
            )
            .setPositiveButton(R.string.remove_download) { _, _ -> vm.downloaded.remove(track) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askPlaylistName(title: Int, confirm: Int, current: String = "", onName: (String) -> Unit) {
        val input = EditText(context).apply {
            id = R.id.etPlaylistName
            setHint(R.string.playlist_name_hint)
            setSingleLine()
            setText(current)
            setSelection(text.length)
        }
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

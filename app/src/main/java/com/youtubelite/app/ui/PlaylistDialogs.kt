package com.youtubelite.app.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.databinding.DialogPlaylistNameBinding
import com.youtubelite.app.text.InterfaceText

/** Creating playlists in the account and adding songs to them; renaming and emptying the downloaded ones. */
class PlaylistDialogs(private val context: Context, private val vm: MainViewModel, private val say: (String) -> Unit) {

    fun create() = askPlaylistName(R.string.create_playlist_btn, R.string.create) { name ->
        vm.createPlaylist(name) { ok, msg -> if (!ok) say(msg) }
    }

    fun add(track: TrackItem) {
        val pls = vm.state.value.userPlaylists
        if (pls.isEmpty()) {
            askPlaylistName(
                if (track.video) R.string.create_and_add_video_title else R.string.create_and_add_title, R.string.create_and_add
            ) { name ->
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

    /** What can be done with a downloaded playlist. */
    fun options(list: TrackItem) {
        val names = arrayOf(context.getString(R.string.rename_playlist), context.getString(R.string.remove_playlist))
        MaterialAlertDialogBuilder(context)
            .setTitle(list.title)
            .setItems(names) { _, which -> if (which == 0) rename(list) else removePlaylist(list) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun removePlaylist(list: TrackItem) = vm.downloaded.countRemoval(list) { count ->
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.remove_playlist_question)
            .setMessage(InterfaceText.removePlaylist(list.title, count.deleted, count.shared))
            .setPositiveButton(R.string.remove_download) { _, _ -> vm.downloaded.removePlaylist(list) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun rename(list: TrackItem) =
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
        val view = DialogPlaylistNameBinding.inflate(LayoutInflater.from(context))
        val input = view.etPlaylistName
        input.setText(current)
        input.setSelection(current.length)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view.root)
            .setPositiveButton(confirm) { _, _ -> onName(input.text.toString().trim()) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        // The person came here to type: the keyboard is already open.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        input.requestFocus()
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.isEnabled = current.isNotBlank()
        input.doAfterTextChanged { save.isEnabled = !it.isNullOrBlank() }
        input.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) save.performClick() }
        }
    }
}

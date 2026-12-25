package com.youtubelite.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.tv.TvDevice
import com.youtubelite.app.tv.TvFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The button of the TV: with none, finds the ones of the home network; with one, disconnects it or changes to another. */
class TvChooser(
    private val activity: AppCompatActivity,
    /** Null for the phone. */
    private val showIn: (TvDevice?) -> Unit,
    private val now: () -> NowPlaying,
    private val onSearchChanged: () -> Unit
) {
    private var searchJob: Job? = null
    val searching: Boolean get() = searchJob?.isActive == true

    fun open() {
        val now = now()
        when {
            now.connectingTo.isNotBlank() -> ask(
                activity.getString(R.string.tv_connecting, now.connectingTo),
                listOf(activity.getString(R.string.tv_give_up) to { showIn(null) }, searchAgain(R.string.tv_change))
            )
            now.tv.isNotBlank() -> ask(
                activity.getString(R.string.tv_connected, now.tv),
                listOf(activity.getString(R.string.tv_disconnect) to ::disconnect, searchAgain(R.string.tv_change))
            )
            else -> search()
        }
    }

    private fun searchAgain(label: Int) = activity.getString(label) to ::search

    private fun disconnect() {
        showIn(null)
        Toast.makeText(activity, R.string.tv_disconnected, Toast.LENGTH_SHORT).show()
    }

    /** The list only appears complete: one that grew under the finger would confuse who hears it. */
    private fun search() {
        if (searching) return
        searchJob = activity.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                buildList { runCatching { TvFinder.find(::add) } }
            }
            searchJob = null
            onSearchChanged()
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) choose(found)
        }
        onSearchChanged()
    }

    @VisibleForTesting
    internal fun choose(found: List<TvDevice>) {
        val options = buildList<Pair<String, () -> Unit>> {
            found.forEach { add(it.name to { showIn(it) }) }
            if (found.isEmpty()) add(searchAgain(R.string.tv_search_again))
            add(activity.getString(R.string.tv_mirror) to ::mirrorScreen)
        }
        ask(activity.getString(if (found.isEmpty()) R.string.tv_none else R.string.watch_on_tv), options)
    }

    private fun ask(title: String, options: List<Pair<String, () -> Unit>>) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** For the TVs that only mirror: Android does it, for the whole phone. */
    private fun mirrorScreen() = try {
        activity.startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(activity, R.string.tv_no_mirror, Toast.LENGTH_LONG).show()
    }
}

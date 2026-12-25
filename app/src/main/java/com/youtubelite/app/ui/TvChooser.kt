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
import com.youtubelite.app.tv.TvDevice
import com.youtubelite.app.tv.TvFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds the TVs of the home network and lets the person choose where to watch. */
class TvChooser(
    private val activity: AppCompatActivity,
    /** The address of the TV, or null for the phone. */
    private val showIn: (String?) -> Unit,
    /** Name of the TV that is showing the video, or empty. */
    private val current: () -> String,
    private val onSearchChanged: () -> Unit
) {
    private var search: Job? = null
    val searching: Boolean get() = search?.isActive == true

    /** The list only appears complete: one that grew under the finger would confuse who hears it. */
    fun open() {
        if (searching) return
        search = activity.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                buildList { runCatching { TvFinder.find(::add) } }
            }
            search = null
            onSearchChanged()
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) choose(found)
        }
        onSearchChanged()
    }

    @VisibleForTesting
    internal fun choose(found: List<TvDevice>) {
        val options = buildList<Pair<String, () -> Unit>> {
            if (current().isNotBlank()) add(activity.getString(R.string.tv_back_to_phone) to { showIn(null) })
            found.forEach { add(it.name to { showIn(it.location) }) }
            add(activity.getString(R.string.tv_mirror) to ::mirrorScreen)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (found.isEmpty()) R.string.tv_none else R.string.watch_on_tv)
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

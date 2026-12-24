package com.youtubelite.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import com.youtubelite.app.BuildConfig
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.databinding.ActivitySettingsBinding
import com.youtubelite.app.settings.AudioQuality
import com.youtubelite.app.settings.GestureMode
import com.youtubelite.app.settings.NativeFeatures
import com.youtubelite.app.update.UpdateChannel

/** Every choice takes effect at once; there is no save button. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var b: ActivitySettingsBinding
    private val app by lazy { YoutubeLiteApp.from(this) }
    private val settings by lazy { app.settings }

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) useFolder(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.settingsRoot.avoidSystemBars()
        b.btnCloseSettings.setOnClickListener { finish() }

        b.rbGestureSystem.text = option(R.string.gesture_system, R.string.gesture_system_desc)
        b.rbGesturePlayer.text = option(R.string.gesture_player, R.string.gesture_player_desc)
        b.rbGestureVolume.text = option(R.string.gesture_volume, R.string.gesture_volume_desc)
        b.groupGestures.bind(
            mapOf(
                R.id.rbGestureSystem to GestureMode.SYSTEM,
                R.id.rbGesturePlayer to GestureMode.PLAYER,
                R.id.rbGestureVolume to GestureMode.VOLUME
            ), settings.gestureMode
        ) { settings.gestureMode = it }

        b.swSpeakerSound.isChecked = settings.speakerSound
        b.swSpeakerSound.setOnCheckedChangeListener { _, on -> settings.speakerSound = on }

        b.rbQualityEconomy.isEnabled = NativeFeatures.QUALITY_SELECTION
        b.rbQualityMaximum.isEnabled = NativeFeatures.QUALITY_SELECTION
        b.tvQualityHelp.isVisible = !NativeFeatures.QUALITY_SELECTION
        b.groupQuality.bind(
            mapOf(
                R.id.rbQualityBalanced to AudioQuality.BALANCED,
                R.id.rbQualityEconomy to AudioQuality.ECONOMY,
                R.id.rbQualityMaximum to AudioQuality.MAXIMUM
            ), settings.quality
        ) { settings.quality = it }

        b.groupParallel.bind(
            mapOf(R.id.rbParallel1 to 1, R.id.rbParallel2 to 2, R.id.rbParallel3 to 3), settings.parallelDownloads
        ) {
            settings.parallelDownloads = it
            app.downloads.refresh()
        }

        b.swWifiOnly.isChecked = settings.playlistsOnlyOnWifi
        b.swWifiOnly.setOnCheckedChangeListener { _, on ->
            settings.playlistsOnlyOnWifi = on
            app.downloads.refresh()
        }
        b.swYouTubeMusic.isVisible = NativeFeatures.YOUTUBE_MUSIC_SEARCH
        b.swYouTubeMusic.isChecked = settings.youtubeMusicSearch
        b.swYouTubeMusic.setOnCheckedChangeListener { _, on -> settings.youtubeMusicSearch = on }

        b.btnChooseFolder.setOnClickListener {
            try {
                folderPicker.launch(settings.downloadFolder)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.folder_unavailable, Toast.LENGTH_LONG).show()
            }
        }
        b.btnResetFolder.setOnClickListener {
            forgetFolder()
            showFolder()
        }
        showFolder()
        setupUpdates()
    }

    private fun setupUpdates() {
        UpdateDialogs(this, app.updater)
        b.tvVersion.text = getString(R.string.app_version, BuildConfig.VERSION_NAME)
        b.groupChannel.bind(
            mapOf(R.id.rbChannelStable to UpdateChannel.STABLE, R.id.rbChannelAlpha to UpdateChannel.ALPHA),
            settings.updateChannel
        ) { settings.updateChannel = it }
        b.btnCheckUpdate.setOnClickListener { app.updater.check(manual = true) }
    }

    private fun useFolder(uri: Uri) {
        if (uri != settings.downloadFolder) forgetFolder()
        contentResolver.takePersistableUriPermission(uri, ACCESS)
        settings.downloadFolder = uri
        showFolder()
    }

    private fun forgetFolder() {
        settings.downloadFolder?.let { old ->
            runCatching { contentResolver.releasePersistableUriPermission(old, ACCESS) }
        }
        settings.downloadFolder = null
    }

    private fun showFolder() {
        val folder = settings.downloadFolder
        b.tvFolder.text = folder?.let { DocumentsContract.getTreeDocumentId(it).substringAfter(':').ifBlank { it.path } }
            ?: getString(R.string.folder_default)
        b.btnResetFolder.isVisible = folder != null
    }

    /** Name and explanation in the same button: the screen reader says both at once. */
    private fun option(name: Int, description: Int): CharSequence = SpannableStringBuilder(getString(name))
        .append('\n')
        .inSpans(
            RelativeSizeSpan(0.85f), ForegroundColorSpan(ContextCompat.getColor(this, R.color.text_secondary))
        ) { append(getString(description)) }

    private fun <T> RadioGroup.bind(options: Map<Int, T>, current: T, onPick: (T) -> Unit) {
        check(options.entries.first { it.value == current }.key)
        setOnCheckedChangeListener { _, id -> options[id]?.let(onPick) }
    }

    private companion object {
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

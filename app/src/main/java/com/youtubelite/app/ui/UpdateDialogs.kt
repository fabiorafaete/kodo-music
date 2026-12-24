package com.youtubelite.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.BuildConfig
import com.youtubelite.app.R
import com.youtubelite.app.databinding.DialogUpdateBinding
import com.youtubelite.app.text.InterfaceText
import com.youtubelite.app.update.AppUpdater
import com.youtubelite.app.update.Release
import com.youtubelite.app.update.UpdateState
import kotlinx.coroutines.launch

/** Shows the update on whatever screen is in front. Create it in `onCreate`. */
class UpdateDialogs(private val activity: AppCompatActivity, private val updater: AppUpdater) {
    private var dialog: AlertDialog? = null
    private var progress: DialogUpdateBinding? = null
    private var waitingPermission: Release? = null

    private val permission = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val release = waitingPermission ?: return@registerForActivityResult
        waitingPermission = null
        if (activity.packageManager.canRequestPackageInstalls()) updater.download(release)
        else toast(InterfaceText.UPDATE_NEEDS_PERMISSION)
    }

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    updater.state.collect(::render)
                } finally {
                    close() // the next screen in front shows it again
                }
            }
        }
    }

    private fun render(state: UpdateState) {
        if (state !is UpdateState.Downloading && state !is UpdateState.Working) close()
        when (state) {
            UpdateState.Idle -> Unit
            UpdateState.Checking -> toast(InterfaceText.UPDATE_CHECKING)
            is UpdateState.Available -> offer(state.release)
            is UpdateState.NeedsPermission -> askPermission(state.release)
            is UpdateState.Downloading -> showProgress(
                spoken = InterfaceText.updateProgress(state.percent / SPEAK_EVERY * SPEAK_EVERY),
                percent = state.percent,
                detail = if (state.total > 0) InterfaceText.updateSize(state.received, state.total) else ""
            )
            is UpdateState.Working -> showProgress(
                state.message, percent = 100, detail = "", cancelable = state.message == InterfaceText.UPDATE_CONFIRM
            )
            is UpdateState.Confirm -> {
                updater.onConfirmationShown()
                activity.startActivity(state.screen)
            }
            is UpdateState.Message -> {
                updater.dismiss()
                toast(state.text)
            }
        }
    }

    private fun offer(release: Release) {
        val versions = activity.getString(R.string.update_versions, release.version, BuildConfig.VERSION_NAME)
        val warning = if (release.preRelease) "\n" + activity.getString(R.string.update_alpha_warning) else ""
        val notes = release.notes.ifBlank { activity.getString(R.string.update_no_notes) }
        show(
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_available)
                .setMessage("$versions$warning\n\n$notes")
                .setPositiveButton(R.string.update_install) { _, _ -> updater.download(release) }
                .setNegativeButton(R.string.update_later) { _, _ -> updater.dismiss() }
                .setNeutralButton(R.string.update_skip) { _, _ -> updater.skip(release) }
                .setOnCancelListener { updater.dismiss() }
        )
    }

    private fun askPermission(release: Release) = show(
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_permission_title)
            .setMessage(R.string.update_permission_text)
            .setPositiveButton(R.string.update_permission_open) { _, _ ->
                updater.dismiss()
                waitingPermission = release
                try {
                    permission.launch(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                    )
                } catch (_: ActivityNotFoundException) {
                    toast(InterfaceText.UPDATE_NEEDS_PERMISSION)
                }
            }
            .setNegativeButton(R.string.update_later) { _, _ -> updater.dismiss() }
            .setOnCancelListener { updater.dismiss() }
    )

    private fun showProgress(spoken: String, percent: Int, detail: String, cancelable: Boolean = true) {
        val view = progress ?: DialogUpdateBinding.inflate(activity.layoutInflater).also { created ->
            show(
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.update_title)
                    .setView(created.root)
                    .setCancelable(false)
                    .setNegativeButton(R.string.cancel) { _, _ -> updater.cancel() }
            )
            dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            progress = created
        }
        // Spoken every 10 percent only: this text is a live region. The bar and the number move freely.
        view.tvUpdateStatus.setTextIfChanged(spoken)
        view.pbUpdate.setProgressCompat(percent, false)
        view.tvUpdateDetail.text = if (detail.isBlank()) "" else "$percent% ($detail)"
        dialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = cancelable
    }

    private fun show(builder: MaterialAlertDialogBuilder) {
        close()
        dialog = builder.show().apply { showAllButtons() }
    }

    private fun close() {
        dialog?.setOnCancelListener(null)
        dialog?.dismiss()
        dialog = null
        progress = null
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val SPEAK_EVERY = 10
    }
}

package com.youtubelite.app.ui

import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.download.DownloadState
import com.youtubelite.app.download.DownloadTask
import com.youtubelite.app.text.InterfaceText

/** Progress of the downloads on the main screen, and the questions about canceling and pending ones. */
class DownloadPanel(private val b: ActivityMainBinding, private val vm: MainViewModel, openFolder: () -> Unit) {
    private val context = b.root.context

    init {
        b.btnCancelDownload.setOnClickListener { confirmCancelDownload() }
        b.btnRetryDownload.setOnClickListener { vm.resumeDownloads() }
        b.btnDownloadDetails.setOnClickListener { showPendingDownloads() }
        b.btnOpenFolder.setOnClickListener { openFolder() }
        b.btnDismissDownload.setOnClickListener { vm.dismissDownloads() }
    }

    fun render(dp: DownloadProgress) {
        b.panelDownload.isVisible = dp.active || dp.message.isNotBlank()
        b.tvDownloadStatus.setTextIfChanged(dp.message)
        b.pbDownload.isVisible = dp.active
        b.pbDownload.setProgressCompat(dp.percent, false)
        b.btnCancelDownload.isVisible = dp.active
        b.btnRetryDownload.isVisible = dp.unfinishedCount > 0
        b.btnRetryDownload.setTextIfChanged(
            context.getString(if (dp.failedCount > 0) R.string.retry_downloads else R.string.resume_downloads)
        )
        b.btnDownloadDetails.isVisible = dp.unfinishedCount > 0
        b.btnOpenFolder.isVisible = !dp.active && dp.completedCount > 0
        b.btnDismissDownload.isVisible = !dp.active && dp.completedCount + dp.failedCount > 0
    }

    private fun confirmCancelDownload() {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.cancel_download_question)
            .setItems(arrayOf(context.getString(R.string.cancel_keep), context.getString(R.string.cancel_discard))) { _, which ->
                vm.cancelDownload(keepPartial = which == 0)
            }
            .setNegativeButton(R.string.keep_downloading, null)
            .show()
    }

    /** Songs that failed or were paused, with the reason; tapping one offers to resume or remove it. */
    private fun showPendingDownloads() {
        val pending = vm.pendingDownloads
        if (pending.isEmpty()) return
        val lines = pending.map { "${it.track.title}: ${pendingReason(it)}" }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.download_details)
            .setItems(lines.toTypedArray()) { _, which -> askPendingAction(pending[which]) }
            .setPositiveButton(R.string.retry_downloads) { _, _ -> vm.resumeDownloads() }
            .setNegativeButton(R.string.close_webview, null)
            .setNeutralButton(R.string.remove_all_pending) { _, _ -> vm.removePendingDownloads() }
            .show()
            .showAllButtons()
    }

    private fun pendingReason(task: DownloadTask): String {
        val reason = if (task.state == DownloadState.PAUSED) context.getString(R.string.paused_item) else task.error
        val percent = (task.fraction * 100).toInt()
        return if (percent > 0) InterfaceText.percentDownloaded(reason, percent) else reason
    }

    private fun askPendingAction(task: DownloadTask) {
        MaterialAlertDialogBuilder(context)
            .setTitle(task.track.title)
            .setMessage(pendingReason(task))
            .setPositiveButton(R.string.resume_downloads) { _, _ -> vm.resumeDownloads(task.id) }
            .setNegativeButton(R.string.remove_download) { _, _ -> vm.removeDownload(task.id) }
            .setNeutralButton(R.string.close_webview, null)
            .show()
            .showAllButtons()
    }
}

package com.youtubelite.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.IntentCompat
import com.youtubelite.app.YoutubeLiteApp
import java.io.File
import java.io.IOException

/** Android refuses another signature too; checking before gives a clear message and no scary screen. */
class ApkVerifier(private val context: Context) : UpdateVerifier {

    override fun isTrusted(apk: File): Boolean {
        val manager = context.packageManager
        val found = manager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = signersOf(found)
        return found.packageName == installed.packageName &&
            found.longVersionCode > installed.longVersionCode &&
            signers.isNotEmpty() && signers == signersOf(installed)
    }

    private fun signersOf(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners.orEmpty().mapTo(HashSet()) { it.toCharsString() }
}

class ApkInstaller(private val context: Context) : UpdateInstaller {

    override val isAllowed: Boolean get() = context.packageManager.canRequestPackageInstalls()

    override fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // Android 12+: an app that updates itself may skip the confirmation after the first time.
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
                session.commit(resultIntent(id).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e as? IOException ?: IOException(e)
        }
    }

    /** Mutable because Android writes the result into it; explicit, so nobody else receives it. */
    private fun resultIntent(id: Int): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(
            context, id, Intent(context, InstallResultReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable
        )
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = YoutubeLiteApp.from(context).updater
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let(updater::onConfirmationNeeded) ?: updater.onInstallResult(canceled = false)
            PackageInstaller.STATUS_SUCCESS -> updater.dismiss()
            else -> updater.onInstallResult(canceled = status == PackageInstaller.STATUS_FAILURE_ABORTED)
        }
    }
}

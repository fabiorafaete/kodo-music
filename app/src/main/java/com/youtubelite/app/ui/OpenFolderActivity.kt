package com.youtubelite.app.ui

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.download.MediaPublisher

/** Sem tela própria: abre a pasta dos downloads no gerenciador de arquivos que o celular tiver. */
class OpenFolderActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tree = YoutubeLiteApp.from(this).settings.downloadFolder
        val folder = if (tree != null) {
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        } else {
            DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:Music/${MediaPublisher.DEFAULT_FOLDER}")
        }
        val opened = open(view(folder)) || open(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        if (!opened) Toast.makeText(this, R.string.no_file_manager, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun view(folder: Uri) = Intent(Intent.ACTION_VIEW)
        .setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun open(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    }
}

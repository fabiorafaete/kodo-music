package com.youtubelite.app.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.MediaPublisher
import com.youtubelite.app.text.SpokenTime

/** What the library needs to know about the files of the phone. */
class PhoneFiles(private val context: Context) {

    fun exists(uri: String): Boolean = runCatching {
        context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true }
    }.getOrNull() ?: false

    /** False when Android refuses, as with a file of another installation of the app. */
    fun delete(uri: String): Boolean = runCatching {
        val address = Uri.parse(uri)
        if (DocumentsContract.isDocumentUri(context, address)) {
            DocumentsContract.deleteDocument(context.contentResolver, address)
        } else {
            context.contentResolver.delete(address, null, null) > 0
        }
    }.getOrDefault(false)

    /** Songs this app put in its folder, with the current name of the app or the old one. Android shows an app its own files without permission. */
    fun downloadedByOlderVersions(): List<TrackItem> = runCatching {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DURATION
        )
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns,
            "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?) AND " +
                "${MediaStore.Audio.Media.OWNER_PACKAGE_NAME} = ?",
            arrayOf("%/${MediaPublisher.DEFAULT_FOLDER}/%", "%/${MediaPublisher.OLD_FOLDER}/%", context.packageName),
            MediaStore.Audio.Media.DATE_ADDED
        )?.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, rows.getLong(0).toString())
                    val ms = rows.getLong(2)
                    add(
                        TrackItem(
                            id = "", title = rows.getString(1).substringBeforeLast('.'), url = uri.toString(),
                            duration = if (ms > 0) SpokenTime.clock(ms) else ""
                        )
                    )
                }
            }
        }
    }.getOrNull().orEmpty()
}

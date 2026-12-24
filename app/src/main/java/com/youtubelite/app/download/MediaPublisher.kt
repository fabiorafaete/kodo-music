package com.youtubelite.app.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/** Puts the song in the chosen folder or, without one (or if it is gone), in Music/Kodo Music. */
class MediaPublisher(private val context: Context, private val folder: () -> Uri?) : Publisher {

    override fun isPlayable(file: File, expectedSec: Long): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            val audio = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .find { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return false
            val seconds = if (audio.containsKey(MediaFormat.KEY_DURATION)) {
                audio.getLong(MediaFormat.KEY_DURATION) / 1_000_000
            } else 0L
            expectedSec <= 0 || seconds <= 0 || seconds >= expectedSec * 9 / 10
        } catch (_: Exception) {
            true // size and format were already checked; here the device could not read it
        } finally {
            extractor.release()
        }
    }

    override fun publish(file: File, title: String, type: AudioType): String {
        val name = AudioFiles.sanitizeFileName(title) + "." + type.extension
        val chosen = folder()
        val saved = chosen?.let { toFolder(it, file, name, type) } ?: toMusicLibrary(file, name, type)
        return saved.toString()
    }

    private fun toFolder(tree: Uri, file: File, name: String, type: AudioType): Uri? {
        val resolver = context.contentResolver
        var created: Uri? = null
        return try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            created = DocumentsContract.createDocument(resolver, parent, type.mime, name) ?: return null
            copy(file, created)
            created
        } catch (_: Exception) { // folder deleted, card removed or permission revoked
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            null
        }
    }

    private fun toMusicLibrary(file: File, name: String, type: AudioType): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, type.mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$DEFAULT_FOLDER")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        var uri: Uri? = null
        try {
            uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("no access to the music library")
            copy(file, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            // Never leave half a file in the music library.
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            throw e as? IOException ?: IOException(e)
        }
    }

    private fun copy(file: File, target: Uri) {
        val out = context.contentResolver.openOutputStream(target) ?: throw IOException("no access to the file")
        out.use { file.inputStream().use { input -> input.copyTo(it, 256 * 1024) } }
    }

    companion object {
        const val DEFAULT_FOLDER = "Kodo Music"

        /** The folder when the app was called Music Lite. Its songs stay there. */
        const val OLD_FOLDER = "Music Lite"
    }
}

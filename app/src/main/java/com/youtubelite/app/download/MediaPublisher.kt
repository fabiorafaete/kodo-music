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

/** Põe a música na pasta escolhida ou, sem escolha (ou se ela sumiu), em Music/Music Lite. */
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
            true // tamanho e formato já foram conferidos; aqui é o aparelho que não soube ler
        } finally {
            extractor.release()
        }
    }

    override fun publish(file: File, title: String, type: AudioType) {
        val name = AudioFiles.sanitizeFileName(title) + "." + type.extension
        val chosen = folder()
        if (chosen != null && toFolder(chosen, file, name, type)) return
        toMusicLibrary(file, name, type)
    }

    private fun toFolder(tree: Uri, file: File, name: String, type: AudioType): Boolean {
        val resolver = context.contentResolver
        var created: Uri? = null
        return try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            created = DocumentsContract.createDocument(resolver, parent, type.mime, name) ?: return false
            copy(file, created)
            true
        } catch (_: Exception) { // pasta apagada, cartão retirado ou permissão desfeita
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            false
        }
    }

    private fun toMusicLibrary(file: File, name: String, type: AudioType) {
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
                ?: throw IOException("sem acesso à biblioteca de músicas")
            copy(file, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // Não deixa arquivo pela metade na biblioteca de músicas.
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            throw e as? IOException ?: IOException(e)
        }
    }

    private fun copy(file: File, target: Uri) {
        val out = context.contentResolver.openOutputStream(target) ?: throw IOException("sem acesso ao arquivo")
        out.use { file.inputStream().use { input -> input.copyTo(it, 256 * 1024) } }
    }

    companion object {
        const val DEFAULT_FOLDER = "Music Lite"
    }
}

package com.kodomusic.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.net.SocketTimeoutException

/**
 * Some connections to the audio servers are never answered, sometimes for minutes. The first try gives up early; the
 * second one goes to the [SecondServer], if there is one, and is patient, so that a slow network has the time it needs.
 */
@OptIn(UnstableApi::class)
class QuickConnectSource(private val quick: DataSource, private val patient: DataSource) : DataSource {
    private var current = quick

    override fun open(dataSpec: DataSpec): Long {
        current = quick
        val silence = try {
            return quick.open(dataSpec)
        } catch (e: HttpDataSource.HttpDataSourceException) {
            // Interrupted: the person already went to another song.
            if (e.cause !is SocketTimeoutException || Thread.currentThread().isInterrupted) throw e
            e
        }
        runCatching { quick.close() }
        current = patient
        val other = SecondServer.of(dataSpec.uri) ?: return patient.open(dataSpec)
        try {
            return patient.open(dataSpec.withUri(other))
        } catch (_: HttpDataSource.InvalidResponseCodeException) {
            throw silence // the refusal of the other server says nothing about the address
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current.read(buffer, offset, length)
    override fun getUri(): Uri? = current.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders
    override fun close() = current.close()

    override fun addTransferListener(transferListener: TransferListener) {
        quick.addTransferListener(transferListener)
        patient.addTransferListener(transferListener)
    }

    companion object {
        /** For each address of the server. Android repeats a lost request after 1 s, so one loss still fits. */
        internal const val QUICK_MS = 1_500

        /** Who skips videos notices each second, and there is no long reserve yet: the second server is asked sooner. */
        internal const val VIDEO_MS = 800
        internal const val PATIENT_MS = 8_000
        internal const val READ_MS = 12_000

        fun factory(quickMs: Int = QUICK_MS): DataSource.Factory {
            val quick = http(quickMs)
            val patient = http(PATIENT_MS)
            return DataSource.Factory { QuickConnectSource(quick.createDataSource(), patient.createDataSource()) }
        }

        private fun http(connectMs: Int) = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(connectMs)
            .setReadTimeoutMs(READ_MS)
    }
}

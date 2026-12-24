package com.youtubelite.app.download

import com.youtubelite.app.download.DownloadException.Kind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Baixa para um arquivo parcial, sempre a partir do que ele já tem (`Range`). Pede em blocos porque o
 * servidor de mídia limita a velocidade de pedidos sem fim definido.
 */
class RangeDownloader(
    private val chunkBytes: Long = 8L * 1024 * 1024,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000
) {
    suspend fun download(
        url: String,
        headers: Map<String, String>,
        part: File,
        onProgress: (bytes: Long, total: Long) -> Unit
    ) {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (fetchChunk(url, headers, part, onProgress)) return
        }
    }

    /** Verdadeiro quando o arquivo ficou completo. */
    private suspend fun fetchChunk(
        url: String,
        headers: Map<String, String>,
        part: File,
        onProgress: (Long, Long) -> Unit
    ): Boolean = coroutineScope {
        val offset = part.length()
        val conn = URL(url).openConnection() as HttpURLConnection
        // Cancelar precisa derrubar a conexão: a leitura em andamento não percebe sozinha.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                conn.disconnect()
            }
        }
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) conn.setRequestProperty(k, v) }
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Range", "bytes=$offset-${offset + chunkBytes - 1}")
            when (val status = conn.responseCode) {
                206 -> {
                    val range = ContentRange.parse(conn.getHeaderField("Content-Range"))
                    if (range == null || range.start != offset) {
                        part.delete()
                        throw DownloadException(Kind.BAD_SOURCE, "Resposta inesperada do servidor")
                    }
                    val size = copy(conn, part, offset, range.total, onProgress)
                    if (size <= range.end) throw interrupted()
                    size >= range.total
                }
                200 -> { // o servidor ignorou o pedido de continuar: vem tudo de novo
                    val total = conn.contentLengthLong
                    val size = copy(conn, part, 0, total, onProgress)
                    if (size < total) throw interrupted()
                    true
                }
                416 -> {
                    val total = ContentRange.totalOf(conn.getHeaderField("Content-Range"))
                    if (total != null && total == offset && offset > 0) return@coroutineScope true
                    part.delete()
                    throw DownloadException(Kind.BAD_SOURCE, "O arquivo mudou no servidor")
                }
                429 -> throw DownloadException(
                    Kind.NETWORK, "Muitos pedidos seguidos",
                    retryAfterSec = conn.getHeaderField("Retry-After")?.toIntOrNull() ?: 30
                )
                in 400..499 -> throw DownloadException(Kind.BAD_SOURCE, "O servidor recusou o download ($status)")
                else -> throw DownloadException(Kind.NETWORK, "O servidor falhou ($status)")
            }
        } catch (e: IOException) {
            coroutineContext.ensureActive() // cancelado: a conexão caiu porque nós a fechamos
            if (part.parentFile?.usableSpace == 0L) throw DownloadException(Kind.PERMANENT, NO_SPACE, cause = e)
            throw DownloadException(Kind.NETWORK, "A conexão caiu", cause = e)
        } finally {
            closer.cancel()
        }
    }

    private suspend fun copy(
        conn: HttpURLConnection,
        part: File,
        from: Long,
        total: Long,
        onProgress: (Long, Long) -> Unit
    ): Long {
        val context = currentCoroutineContext()
        if (total > 0 && (part.parentFile?.usableSpace ?: Long.MAX_VALUE) < (total - from) + total + SPARE_BYTES) {
            throw DownloadException(Kind.PERMANENT, NO_SPACE) // o parcial mais a cópia final
        }
        var size = from
        FileOutputStream(part, from > 0).use { out ->
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    context.ensureActive()
                    val read = input.read(buf)
                    if (read < 0) break
                    out.write(buf, 0, read)
                    size += read
                    onProgress(size, total.coerceAtLeast(0))
                }
            }
        }
        return size
    }

    private fun interrupted() = DownloadException(Kind.NETWORK, "A conexão caiu")

    private companion object {
        const val NO_SPACE = "Sem espaço no celular"
        const val SPARE_BYTES = 20L * 1024 * 1024
    }
}

data class ContentRange(val start: Long, val end: Long, val total: Long) {
    companion object {
        private val FULL = Regex("""bytes (\d+)-(\d+)/(\d+)""")
        private val UNSATISFIED = Regex("""bytes \*/(\d+)""")

        fun parse(header: String?): ContentRange? = header?.let(FULL::matchEntire)
            ?.destructured?.let { (s, e, t) -> ContentRange(s.toLong(), e.toLong(), t.toLong()) }

        fun totalOf(header: String?): Long? = header?.let(UNSATISFIED::matchEntire)?.groupValues?.get(1)?.toLong()
    }
}

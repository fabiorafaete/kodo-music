package com.youtubelite.app.download

import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.download.DownloadException.Kind
import com.youtubelite.app.player.RetryRules
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

/** Baixa uma música inteira ou lança `DownloadException`. */
interface Fetcher {
    suspend fun fetch(task: DownloadTask, onProgress: (bytes: Long, total: Long) -> Unit)

    /** Apaga o que ficou pela metade. */
    fun discard(id: String)
}

/** Entrega o arquivo pronto na pasta de destino. */
interface Publisher {
    /** Falso quando o conteúdo não é um áudio que toque até o fim. */
    fun isPlayable(file: File, expectedSec: Long): Boolean

    @Throws(IOException::class)
    fun publish(file: File, title: String, type: AudioType)
}

class TrackFetcher(
    private val extract: (String) -> ExtractResult,
    private val publisher: Publisher,
    private val dir: File,
    private val http: RangeDownloader = RangeDownloader()
) : Fetcher {

    override suspend fun fetch(task: DownloadTask, onProgress: (Long, Long) -> Unit) {
        dir.mkdirs()
        val source = resolve(task)
        currentCoroutineContext().ensureActive()

        val part = partOf(task.id)
        val mark = markOf(task.id)
        val address = source.urlAudio.ifBlank { source.urlVideo }
        val fingerprint = fingerprint(address)
        // Continuar só serve se for exatamente o mesmo arquivo do outro lado.
        if (!mark.exists() || mark.readText() != fingerprint) {
            part.delete()
            mark.writeText(fingerprint)
        }
        http.download(address, source.headers, part, onProgress)

        val type = AudioFiles.detect(part)
        if (type == null || !publisher.isPlayable(part, source.durationSec)) {
            discard(task.id)
            throw DownloadException(Kind.BAD_SOURCE, "O arquivo chegou com defeito")
        }
        currentCoroutineContext().ensureActive()
        try {
            publisher.publish(part, task.track.title, type)
        } catch (e: IOException) {
            throw DownloadException(Kind.PERMANENT, "Não foi possível gravar na pasta de destino", cause = e)
        }
        discard(task.id)
    }

    override fun discard(id: String) {
        partOf(id).delete()
        markOf(id).delete()
    }

    private fun partOf(id: String) = File(dir, "$id.part")
    private fun markOf(id: String) = File(dir, "$id.src")

    private fun resolve(task: DownloadTask): ExtractResult {
        val url = task.track.url
        val first = extracted(if (task.needsOtherSource) RetryRules.retryUrl(url, task.attempts) else url)
        if (first.urlAudio.isNotBlank()) return first
        // Só veio o vídeo com áudio junto: antes de baixar tudo isso, tenta achar o áudio separado.
        val other = runCatching { extracted(RetryRules.retryUrl(url, task.attempts + 1)) }.getOrNull()
        val best = other?.takeIf { it.urlAudio.isNotBlank() } ?: first
        val address = best.urlAudio.ifBlank { best.urlVideo }
        if (address.isBlank()) throw DownloadException(Kind.PERMANENT, "Música indisponível")
        if (RetryRules.isHls(address)) {
            throw DownloadException(Kind.PERMANENT, "Transmissão ao vivo não pode ser baixada")
        }
        return best
    }

    private fun extracted(url: String): ExtractResult {
        val res = extract(url)
        if (res.ok) return res
        val kind = when {
            NativeError.isTransient(res.errorCode) -> Kind.NETWORK
            res.errorCode in RETRY_ELSEWHERE -> Kind.BAD_SOURCE
            else -> Kind.PERMANENT
        }
        val message = NativeError.message(res.errorCode, res.errorDetail).ifBlank { "Música indisponível" }
        throw DownloadException(kind, message, res.retryAfterSec)
    }

    companion object {
        private val RETRY_ELSEWHERE = setOf(
            NativeError.SSL_TLS, NativeError.HTTP_FORBIDDEN, NativeError.CAPTCHA,
            NativeError.PARSE_FAILED, NativeError.INTERNAL
        )

        /** O endereço muda a cada pedido; formato, tamanho e versão identificam o arquivo. */
        fun fingerprint(address: String): String {
            val query = address.substringAfter('?', "").split('&')
            val parts = listOf("itag", "clen", "lmt").map { key -> query.find { it.startsWith("$key=") }.orEmpty() }
            return if (parts.any { it.startsWith("clen=") }) parts.joinToString("&") else address
        }
    }
}

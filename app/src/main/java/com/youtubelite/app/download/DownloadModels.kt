package com.youtubelite.app.download

import com.youtubelite.app.data.TrackItem
import java.security.MessageDigest

/** PAUSED: parada pela pessoa, com o parcial guardado. FAILED: esgotou as tentativas, idem. */
enum class DownloadState { QUEUED, RUNNING, PAUSED, FAILED, DONE }

data class DownloadTask(
    val track: TrackItem,
    val fromPlaylist: Boolean = false,
    val state: DownloadState = DownloadState.QUEUED,
    val bytes: Long = 0,
    val total: Long = 0,
    val attempts: Int = 0,
    /** Antes deste instante a fila não tenta de novo. */
    val retryAt: Long = 0,
    /** O endereço anterior foi recusado ou veio estragado: pedir outro à biblioteca. */
    val needsOtherSource: Boolean = false,
    val error: String = ""
) {
    /** Serve de nome de arquivo temporário, por isso só letras, números, `-` e `_`. */
    val id: String = if (VIDEO_ID.matches(track.id)) track.id else sha1(track.url)

    val isActive: Boolean get() = state == DownloadState.QUEUED || state == DownloadState.RUNNING
    val isUnfinished: Boolean get() = state == DownloadState.PAUSED || state == DownloadState.FAILED

    val fraction: Float get() = when {
        state == DownloadState.DONE -> 1f
        total > 0 -> (bytes.toFloat() / total).coerceIn(0f, 1f)
        else -> 0f
    }

    private companion object {
        val VIDEO_ID = Regex("[\\w-]{11}")
        fun sha1(text: String): String = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/** Resumo da fila, pronto para a tela e a notificação. */
data class DownloadProgress(
    val active: Boolean = false,
    /** Há transferência agora; falso enquanto espera a rede ou a próxima tentativa. */
    val running: Boolean = false,
    val totalCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val pausedCount: Int = 0,
    val percent: Int = 0,
    val message: String = ""
) {
    val unfinishedCount: Int get() = failedCount + pausedCount

    companion object {
        fun of(tasks: List<DownloadTask>, net: NetState, wifiOnly: Boolean): DownloadProgress {
            if (tasks.isEmpty()) return DownloadProgress()
            val running = tasks.filter { it.state == DownloadState.RUNNING }
            val active = tasks.any { it.isActive }
            val done = tasks.count { it.state == DownloadState.DONE }
            val failed = tasks.count { it.state == DownloadState.FAILED }
            val paused = tasks.count { it.state == DownloadState.PAUSED }
            val n = tasks.size
            val message = when {
                running.size == 1 -> "Baixando ${(done + failed + paused + 1).coerceAtMost(n)} de $n: ${running[0].track.title}"
                running.isNotEmpty() -> "Baixando ${running.size} músicas. $done de $n prontas"
                active && !net.online -> "Sem internet. O download continua quando ela voltar"
                active && wifiOnly && !net.wifi && tasks.none { it.state == DownloadState.QUEUED && !it.fromPlaylist } ->
                    "Esperando o Wi-Fi para continuar. $done de $n prontas"
                active -> "Tentando de novo em instantes. $done de $n prontas"
                else -> summary(done, failed, paused)
            }
            return DownloadProgress(
                active = active,
                running = running.isNotEmpty(),
                totalCount = n,
                completedCount = done,
                failedCount = failed,
                pausedCount = paused,
                percent = (tasks.sumOf { it.fraction.toDouble() } * 100 / n).toInt().coerceIn(0, 100),
                message = message
            )
        }

        private fun summary(done: Int, failed: Int, paused: Int) = buildList {
            if (done > 0) add(if (done == 1) "1 música baixada" else "$done músicas baixadas")
            if (failed > 0) add(if (failed == 1) "1 falhou" else "$failed falharam")
            if (paused > 0) add(if (paused == 1) "1 parada" else "$paused paradas")
        }.joinToString(", ")
    }
}

data class NetState(val online: Boolean, val wifi: Boolean)

/** Por que um download não terminou; decide se e como tentar de novo. */
class DownloadException(
    val kind: Kind,
    message: String,
    val retryAfterSec: Int = 0,
    cause: Throwable? = null
) : Exception(message, cause) {
    enum class Kind {
        /** Rede instável: tenta de novo do ponto em que parou. */
        NETWORK,

        /** Endereço vencido, recusado ou arquivo estragado: tenta por outro caminho. */
        BAD_SOURCE,

        /** Não adianta insistir (vídeo removido, sem espaço, conta exigida). */
        PERMANENT
    }
}

object DownloadRetry {
    const val MAX_ATTEMPTS = 5
    private const val MAX_DELAY_MS = 60_000L

    /** 2, 4, 8, 16... segundos, ou o que o servidor pedir, se for mais. */
    fun delayMs(attempt: Int, retryAfterSec: Int = 0): Long =
        (1_000L shl attempt.coerceIn(1, 6)).coerceAtLeast(retryAfterSec * 1_000L).coerceAtMost(
            maxOf(MAX_DELAY_MS, retryAfterSec.coerceAtMost(600) * 1_000L)
        )
}

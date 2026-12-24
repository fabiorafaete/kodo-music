package com.youtubelite.app.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import android.net.Uri
import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.NativeError
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class StreamUnavailableException(val code: Int, message: String) : IOException(message)

/** O endereço é uma lista HLS (ao vivo): precisa ser aberto por outro leitor do player. */
class HlsStreamException(val url: String) : IOException("HLS")

/** Troca o endereço interno da música pelo endereço real do áudio, no momento em que o player abre. */
@OptIn(UnstableApi::class)
class StreamResolver(private val extract: (String) -> ExtractResult) : ResolvingDataSource.Resolver {
    private val refusals = ConcurrentHashMap<String, Int>()
    private val stale = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var hlsHeaders: Map<String, String> = emptyMap()

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val trackUrl = TrackMediaItems.trackUrl(dataSpec.uri)
            ?: return dataSpec.buildUpon().setHttpRequestHeaders(hlsHeaders).build()
        val fresh = stale.contains(trackUrl)
        val res = extract(if (fresh) RetryRules.retryUrl(trackUrl, refusals[trackUrl] ?: 1) else trackUrl)
        if (!res.ok) {
            throw StreamUnavailableException(
                res.errorCode, NativeError.message(res.errorCode, res.errorDetail)
            )
        }
        stale.remove(trackUrl)
        val address = res.urlAudio.ifBlank { res.urlVideo }
        if (address.isBlank()) throw StreamUnavailableException(NativeError.NO_MEDIA, "Música indisponível")
        val headers = res.headers.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        if (RetryRules.isHls(address)) {
            hlsHeaders = headers
            throw HlsStreamException(address)
        }
        return dataSpec.buildUpon().setUri(address).setHttpRequestHeaders(headers).build()
    }

    /** O servidor recusou o endereço: na próxima abertura, pede outro em vez de usar o guardado. */
    fun onRefused(uri: Uri) {
        val trackUrl = TrackMediaItems.trackUrl(uri) ?: return
        refusals.merge(trackUrl, 1, Int::plus)
        stale.add(trackUrl)
    }

    fun onPlaying(uri: Uri?) {
        val trackUrl = uri?.let(TrackMediaItems::trackUrl) ?: return
        refusals.remove(trackUrl)
    }
}

/** Decisões de nova tentativa, sem dependência do Android para poderem ser testadas. */
object RetryRules {
    const val MAX_REFUSALS = 3
    /** Com espera de até 15 s, cobre vários minutos sem rede (elevador, túnel, troca de Wi-Fi). */
    const val MAX_NETWORK_RETRIES = 30
    private const val MAX_DELAY_MS = 15_000L

    fun networkDelayMs(errorCount: Int): Long? =
        if (errorCount > MAX_NETWORK_RETRIES) null
        else (1_000L shl (errorCount - 1).coerceIn(0, 4)).coerceAtMost(MAX_DELAY_MS)

    fun refusalDelayMs(errorCount: Int): Long? = if (errorCount > MAX_REFUSALS) null else 300L

    fun isRefusal(httpStatus: Int): Boolean = httpStatus in intArrayOf(401, 403, 404, 410)

    /** A biblioteca nativa entende `ytl_alt` como "o anterior falhou, tente por outro caminho". */
    fun retryUrl(url: String, attempt: Int): String =
        url + (if ('?' in url) '&' else '?') + "ytl_alt=" + attempt.coerceIn(1, 9)

    fun isHls(url: String): Boolean =
        url.substringBefore('?').contains(".m3u8") || url.contains("/manifest/hls")
}

@OptIn(UnstableApi::class)
class StreamErrorPolicy(private val onRefused: (Uri) -> Unit) : DefaultLoadErrorHandlingPolicy() {

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = info.exception
        val delay = when {
            error is HlsStreamException -> null
            error is StreamUnavailableException ->
                if (NativeError.isTransient(error.code)) RetryRules.networkDelayMs(info.errorCount) else null
            error is HttpDataSource.InvalidResponseCodeException && RetryRules.isRefusal(error.responseCode) -> {
                onRefused(info.loadEventInfo.dataSpec.uri)
                RetryRules.refusalDelayMs(info.errorCount)
            }
            error is HttpDataSource.HttpDataSourceException -> RetryRules.networkDelayMs(info.errorCount)
            else -> return super.getRetryDelayMsFor(info)
        }
        return delay ?: androidx.media3.common.C.TIME_UNSET
    }

    // Enquanto houver nova tentativa marcada, o player espera em vez de desistir da música.
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = RetryRules.MAX_NETWORK_RETRIES
}

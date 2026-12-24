package com.youtubelite.app.data

data class TrackItem(
    val id: String,
    val title: String,
    val url: String,
    val duration: String = "",
    val channel: String = "",
    /** Abre uma lista de músicas (playlist, álbum ou artista) em vez de tocar direto. */
    val isPlaylist: Boolean = false,
    val browseId: String = "",
    val thumbnail: String = ""
) {
    val isPlayable: Boolean get() = !isPlaylist && url.isNotBlank()
    val hasVideoId: Boolean get() = id.length == 11

    val kind: ItemKind get() = when {
        !isPlaylist -> ItemKind.MUSIC
        browseId.startsWith("MPRE") -> ItemKind.ALBUM
        browseId.startsWith("UC") -> ItemKind.ARTIST
        else -> ItemKind.PLAYLIST
    }
}

enum class ItemKind { MUSIC, PLAYLIST, ALBUM, ARTIST }

/** De onde vem uma lista paginada; permite pedir a página seguinte sem depender da tela. */
data class ListSource(val kind: Kind, val arg: String = "") {
    enum class Kind { HOME, LIKED, SEARCH, PLAYLISTS, COLLECTION, SEARCH_ALL, MUSIC_SEARCH }

    companion object {
        fun of(kind: String, arg: String): ListSource? =
            Kind.entries.find { it.name == kind }?.let { ListSource(it, arg) }
    }
}

data class SearchPage(
    val ok: Boolean,
    val items: List<TrackItem>,
    val hasMore: Boolean,
    val nextCursor: String,
    val error: String = "",
    val errorCode: Int = 0
) {
    val needsLogin: Boolean get() = !ok && errorCode == NativeError.LOGIN_REQUIRED
}

data class ExtractResult(
    val ok: Boolean,
    val urlVideo: String,
    val urlAudio: String,
    val isMuxed: Boolean,
    val headers: Map<String, String>,
    val title: String,
    val errorCode: Int,
    val errorDetail: String,
    val durationSec: Long = 0,
    val retryAfterSec: Int = 0
)

data class SessionStatus(
    val connected: Boolean,
    val cookieCount: Int
)

data class PlaylistSummary(
    val id: String,
    val title: String
)

data class PlaylistActionResult(
    val ok: Boolean,
    val playlistId: String = "",
    val error: String = ""
)

/** Códigos de erro da biblioteca nativa (`types.rs`) que o app trata de modo especial. */
object NativeError {
    const val NO_INTERNET = 3
    const val NETWORK_TIMEOUT = 4
    const val SSL_TLS = 5
    const val CONNECTION_RESET = 6
    const val HTTP_FORBIDDEN = 7
    const val HTTP_NOT_FOUND = 8
    const val RATE_LIMITED = 9
    const val LOGIN_REQUIRED = 10
    const val AGE_OR_GEO = 11
    const val CAPTCHA = 12
    const val LIVE = 13
    const val NO_MEDIA = 14
    const val PARSE_FAILED = 15
    const val INTERNAL = 18

    /** Passageiro: vale a pena esperar e tentar de novo. */
    fun isTransient(code: Int): Boolean =
        code == NO_INTERNET || code == NETWORK_TIMEOUT || code == CONNECTION_RESET || code == RATE_LIMITED

    /** A biblioteca explica os erros em inglês; aqui vira uma frase útil para quem usa. */
    fun message(code: Int, detail: String): String = when (code) {
        NO_INTERNET, CONNECTION_RESET -> "Sem conexão com a internet"
        NETWORK_TIMEOUT -> "A internet demorou para responder"
        RATE_LIMITED -> "Muitos pedidos seguidos. Espere um pouco e tente de novo"
        LOGIN_REQUIRED -> "Conecte sua conta para continuar"
        AGE_OR_GEO -> "Conteúdo restrito por idade ou região"
        NO_MEDIA, HTTP_NOT_FOUND -> "Música indisponível"
        SSL_TLS -> "Falha na conexão segura. Confira a data e a hora do celular"
        HTTP_FORBIDDEN, CAPTCHA -> "O YouTube recusou o pedido. Tente de novo mais tarde"
        LIVE -> "Transmissão ao vivo não é suportada aqui"
        PARSE_FAILED -> "O YouTube mudou o formato da resposta. Atualize o app"
        else -> detail
    }
}

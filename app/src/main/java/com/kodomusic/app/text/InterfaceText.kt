package com.kodomusic.app.text

/**
 * Every Portuguese sentence that Kotlin code builds for the person. Texts of layouts and of code with a
 * `Context` live in `strings.xml`. No other file may contain interface text (see `ProjectRulesTest`).
 */
object InterfaceText {
    // Errors
    const val NO_CONNECTION = "Sem conexão com a internet"
    const val SLOW_NETWORK = "A internet demorou para responder"
    const val RATE_LIMITED = "Muitos pedidos seguidos. Espere um pouco e tente de novo"
    const val LOGIN_REQUIRED = "Conecte sua conta para continuar"
    const val AGE_OR_GEO = "Conteúdo restrito por idade ou região"
    const val SONG_UNAVAILABLE = "Música indisponível"
    const val INSECURE_CONNECTION = "Falha na conexão segura. Confira a data e a hora do celular"
    const val REFUSED = "O YouTube recusou o pedido. Tente de novo mais tarde"
    const val LIVE_ENDED = "Esta transmissão ao vivo terminou"
    const val LIVE_UNSUPPORTED = "Transmissão ao vivo não é suportada aqui"
    const val FORMAT_CHANGED = "O YouTube mudou o formato da resposta. Atualize o app"
    const val LIBRARY_UNAVAILABLE = "Função indisponível nesta versão da biblioteca"
    const val INVALID_ANSWER = "Resposta inválida"
    const val INVALID_ID = "ID do vídeo inválido"
    const val TV_FAILED = "A TV não abriu o vídeo. Veja se ela está ligada, na mesma rede Wi-Fi, e se pede permissão na tela"
    const val TV_NO_VIDEO = "Este vídeo não pode ir para a TV"
    const val TV_NOT_READY = "O vídeo não carregou para a TV. Verifique a internet e tente de novo"
    const val CANNOT_PLAY = "Não foi possível tocar esta música"
    private const val CANNOT_PLAY_VIDEO = "Não foi possível abrir este vídeo"
    private const val VIDEO_UNAVAILABLE = "Vídeo indisponível"

    /** The service does not know what the person chose: a video is not called a song. */
    fun playbackError(reason: String, video: Boolean) = when {
        !video -> reason
        reason == CANNOT_PLAY -> CANNOT_PLAY_VIDEO
        reason == SONG_UNAVAILABLE -> VIDEO_UNAVAILABLE
        else -> reason
    }

    // Lists
    const val READY = "Pronto"
    const val SEARCHING = "Buscando..."
    const val LOADING = "Carregando..."
    const val LOAD_FAILED = "Falha ao carregar"
    const val NOTHING_FOUND = "Nada encontrado"
    const val TYPE_A_VIDEO = "Digite o nome do vídeo para buscar"
    const val CONNECT_FOR_VIDEOS = "Busque um vídeo ou conecte sua conta para ver os recomendados"

    /** What each page of the "Shorts" tab looks for before the person searches. */
    val SHORTS_SUBJECTS = listOf(
        "#shorts", "humor", "música", "curiosidades", "futebol", "receitas", "animais fofos", "sertanejo", "tecnologia",
        "histórias", "dicas", "viagem"
    )
    const val TYPE_A_SONG = "Digite o nome da música para buscar"
    const val CONNECT_FOR_LIKED = "Conecte sua conta para ver curtidas"
    const val CONNECT_FOR_LIKED_VIDEOS = "Conecte sua conta para ver os vídeos curtidos"
    const val CONNECT_FOR_PLAYLISTS = "Busque uma playlist ou conecte sua conta para ver as suas"
    const val EMPTY_PLAYLIST = "Playlist vazia ou indisponível"
    const val DISCONNECTED = "Desconectado"

    /**
     * What each page of the "Ao vivo" tab looks for before the person searches: first in YouTube, then in YouTube Music.
     * The filter of YouTube finds nothing with long sentences, and the stations of artists need the word "estação".
     */
    /** What finds more broadcasts of any subject, after the ones that YouTube recommends. */
    const val ANY_LIVE = "ao vivo"
    val LIVE_SUBJECTS: List<Pair<String, String>> = listOf(
        "sertanejo 24h" to "estação sertanejo ao vivo",
        "rádio música ao vivo 24 horas" to "rádio música ao vivo 24 horas",
        "show ao vivo agora" to "show ao vivo agora",
        "forró 24h" to "estação forró ao vivo",
        "rádio pagode 24h" to "rádio pagode 24h",
        "louvor gospel ao vivo" to "louvor gospel ao vivo",
        "rock ao vivo 24/7" to "rock ao vivo 24/7",
        "pop hits live radio" to "pop hits live radio",
        "mpb ao vivo" to "estação mpb ao vivo",
        "funk rap ao vivo" to "estação funk ao vivo",
        "eletrônica house live radio" to "eletrônica house live radio",
        "lofi hip hop radio" to "lofi hip hop radio",
        "jazz live radio" to "jazz live radio"
    )
    /** Names that the recognizer of Portuguese does not expect. It is told them before it listens. */
    val FOREIGN_NAMES = listOf(
        "Giulia Be", "Billie Eilish", "Lady Gaga", "Michael Jackson", "Taylor Swift", "Ed Sheeran", "Justin Bieber",
        "Rihanna", "Beyoncé", "Adele", "Bruno Mars", "The Weeknd", "Coldplay", "Maroon 5", "Imagine Dragons", "Linkin Park",
        "Guns N' Roses", "Queen", "The Beatles", "Pink Floyd", "Nirvana", "Metallica", "AC/DC", "Bon Jovi", "Aerosmith",
        "Red Hot Chili Peppers", "Eminem", "Drake", "Post Malone", "Dua Lipa", "Ariana Grande", "Katy Perry", "Miley Cyrus",
        "Shawn Mendes", "Sam Smith", "Harry Styles", "One Direction", "Olivia Rodrigo", "Sabrina Carpenter", "Lana Del Rey",
        "Whitney Houston", "Celine Dion", "Mariah Carey", "Madonna", "Elton John", "Phil Collins", "Bee Gees", "ABBA",
        "Bob Marley", "Scorpions", "U2", "Evanescence", "David Guetta", "Alok", "Shakira", "Bad Bunny", "Luis Fonsi", "BTS"
    )
    const val NOTHING_LIVE = "Nenhuma transmissão ao vivo encontrada agora"
    /** The reasons that say what the person can do. The others are technical. */
    val PLAYBACK_REASONS get() = setOf(
        LOGIN_REQUIRED, SONG_UNAVAILABLE, RATE_LIMITED, AGE_OR_GEO, REFUSED, LIVE_ENDED, LIVE_UNSUPPORTED
    )
    fun liveNow(n: Int) = if (n == 1) "1 transmissão ao vivo" else "$n transmissões ao vivo"

    fun items(n: Int) = if (n == 1) "1 item" else "$n itens"
    fun songs(n: Int) = if (n == 1) "1 música" else "$n músicas"
    fun songsOnPage(n: Int) = "${songs(n)} nesta página"

    // Downloaded playlists
    const val SINGLE_SONGS = "Músicas avulsas"
    const val NOTHING_DOWNLOADED = "Nenhuma música baixada. Baixe uma playlist para ouvir sem internet"
    fun playlists(n: Int) = if (n == 1) "1 playlist baixada" else "$n playlists baixadas"
    fun downloadedSongs(available: Int, wanted: Int) =
        if (available >= wanted) songs(available) else "$available de ${songs(wanted)}"

    const val REMOVE_FAILED = "O Android não deixou apagar o arquivo. A música continua no celular"
    fun songRemoved(title: String) = "Removida: $title"
    fun playlistRemoved(name: String) = "Playlist removida: $name"
    fun playlistPartlyRemoved(kept: Int) =
        "O Android não deixou apagar ${songs(kept)}. O resto da playlist foi removido"
    fun removePlaylist(name: String, deleted: Int, shared: Int) = buildList {
        add("A playlist $name vai sair do celular.")
        if (deleted > 0) add(if (deleted == 1) "1 música vai ser apagada." else "$deleted músicas vão ser apagadas.")
        if (shared == 1) add("1 música continua, porque também está em outra playlist baixada.")
        if (shared > 1) add("$shared músicas continuam, porque também estão em outras playlists baixadas.")
    }.joinToString(" ")
    fun playlistRenamed(name: String) = "Playlist renomeada: $name"
    fun removeSong(title: String) = "$title vai ser apagada do celular."
    fun removeFromListOnly(title: String, others: List<String>) =
        "$title sai desta playlist, mas o arquivo continua no celular, porque também está em ${others.joinToString(", ")}."

    // Account actions
    const val NO_VALID_SONG = "Nenhuma música válida tocando"
    const val LIKED = "Música curtida"
    const val VIDEO_LIKED = "Vídeo curtido"
    const val CONNECT_TO_LIKE = "Conecte sua conta para curtir"
    const val CONNECT_FIRST = "Conecte sua conta primeiro"
    const val ADDED = "Adicionada à playlist"
    const val VIDEO_ADDED = "Adicionado à playlist"
    const val ADD_FAILED = "Erro ao adicionar à playlist"
    fun liked(title: String) = "Curtida: $title"
    fun playlistCreated(title: String) = "Playlist criada: $title"
    fun addedToPlaylist(title: String) = "Adicionada à playlist: $title"
    fun select(title: String) = "Selecionar $title"

    // Downloads
    const val DOWNLOAD_STARTED = "Download iniciado"
    const val ALREADY_QUEUED = "Esta música já está na fila"
    const val ALREADY_DOWNLOADED = "Já está no celular. Veja em Baixadas"
    const val DOWNLOAD_FAILED = "Falha ao baixar"
    const val BROKEN_FILE = "O arquivo chegou com defeito"
    const val CANNOT_WRITE = "Não foi possível gravar na pasta de destino"
    const val LIVE_NOT_DOWNLOADABLE = "Transmissão ao vivo não pode ser baixada"
    const val UNEXPECTED_ANSWER = "Resposta inesperada do servidor"
    const val FILE_CHANGED = "O arquivo mudou no servidor"
    const val TOO_MANY_REQUESTS = "Muitos pedidos seguidos"
    const val CONNECTION_DROPPED = "A conexão caiu"
    const val NO_SPACE = "Sem espaço no celular"
    const val FALLBACK_FILE_NAME = "musica"
    fun serverRefused(status: Int) = "O servidor recusou o download ($status)"
    fun serverFailed(status: Int) = "O servidor falhou ($status)"
    fun downloads(message: String) = "Downloads: $message"
    fun preparingPlaylist(title: String) = "Preparando a playlist $title"
    fun partOfPlaylistQueued(n: Int) =
        "Só ${songs(n)} entraram na fila. Toque em Baixar todas para buscar o resto"
    fun percentDownloaded(reason: String, percent: Int) = "$reason, $percent% baixado"
    fun downloadingOne(position: Int, total: Int, title: String) = "Baixando $position de $total: $title"
    fun downloadingMany(running: Int, done: Int, total: Int) = "Baixando $running músicas. ${ready(done, total)}"
    const val WAITING_NETWORK = "Sem internet. O download continua quando ela voltar"
    fun waitingWifi(done: Int, total: Int) = "Esperando o Wi-Fi para continuar. ${ready(done, total)}"
    fun retryingSoon(done: Int, total: Int) = "Tentando de novo em instantes. ${ready(done, total)}"
    private fun ready(done: Int, total: Int) = "$done de $total prontas"

    fun downloadSummary(done: Int, failed: Int, paused: Int) = buildList {
        if (done > 0) add(if (done == 1) "1 música baixada" else "$done músicas baixadas")
        if (failed > 0) add(if (failed == 1) "1 falhou" else "$failed falharam")
        if (paused > 0) add(if (paused == 1) "1 parada" else "$paused paradas")
    }.joinToString(", ")

    // Assistant
    const val ASSISTANT_OFF = "Assistente desativado"
    const val ASSISTANT_HELP = "Diga Kodo e, por exemplo: toque Evidências de Chitãozinho e Xororó, " +
        "toque a playlist forró, próxima, anterior, próxima playlist, pula para a música 5, pausa, continua, " +
        "aumenta o volume, modo aleatório, ou que música é essa"
    const val ONLY_MUSIC = "Eu só cuido da música"
    const val NOTHING_IN_QUEUE = "Nenhuma música na fila"
    const val NO_OTHER_PLAYLIST = "Não encontrei outra playlist"
    const val SHUFFLE_ON = "Modo aleatório ativado"
    const val SHUFFLE_OFF = "Modo aleatório desativado"
    fun nowPlaying(title: String, artist: String) = if (artist.isBlank()) title else "$title, de $artist"
    fun playlist(name: String) = "Playlist $name"
    fun notFound(query: String) = "Não encontrei $query"
    fun notFoundHere(query: String) = "Não encontrei $query nesta playlist"
    fun playingInstead(query: String, playlist: String) = "Não encontrei a playlist $query. Tocando $playlist"
    fun onlySongsInList(n: Int) = "Esta lista tem ${songs(n)}"

    // App update
    const val UPDATE_CHECKING = "Verificando atualizações"
    const val UPDATE_CHECK_FAILED = "Não foi possível verificar atualizações agora. Tente mais tarde"
    const val UPDATE_CURRENT = "Você já está na versão mais recente"
    const val UPDATE_CURRENT_ALPHA = "Ainda não há versão estável mais nova que a sua, que é de testes"
    const val UPDATE_VERIFYING = "Conferindo a segurança da atualização"
    const val UPDATE_INSTALLING = "Instalando. O app vai fechar para terminar"
    const val UPDATE_CONFIRM = "Confirme a instalação na tela do Android"
    const val UPDATE_CANCELED = "Atualização cancelada"
    const val UPDATE_INCOMPLETE = "Esta versão ainda não foi publicada por completo. Tente mais tarde"
    const val UPDATE_NOT_TRUSTED = "O arquivo baixado não é uma versão oficial do app e foi apagado"
    const val UPDATE_REFUSED = "O Android não instalou a atualização. A versão atual continua funcionando"
    const val UPDATE_NEEDS_PERMISSION = "Falta permitir que o Kodo Music instale atualizações"
    fun updateProgress(percent: Int) = "Baixando atualização: $percent%"
    fun updateSize(received: Long, total: Long) = "${megabytes(received)} de ${megabytes(total)} MB"
    private fun megabytes(bytes: Long) = "${bytes / 1_000_000},${bytes / 100_000 % 10}"
}

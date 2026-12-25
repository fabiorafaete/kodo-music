package com.youtubelite.app.voice

import java.text.Normalizer

/** How long to wait for more words: a complete order is done at once, one that may go on is not cut in the middle. */
object OrderTiming {
    /** After a partial reading. Null waits for the recognizer to say that the person stopped. */
    fun settleMs(action: VoiceAction): Long? = when (action) {
        VoiceAction.PAUSE, VoiceAction.STOP, VoiceAction.RESTART, VoiceAction.CANCEL, VoiceAction.ASSISTANT_OFF,
        VoiceAction.SHUFFLE_ON, VoiceAction.SHUFFLE_OFF -> 150L
        VoiceAction.PREVIOUS_PLAYLIST, VoiceAction.NEXT_PLAYLIST, VoiceAction.LIKE, VoiceAction.DOWNLOAD,
        VoiceAction.NOW_PLAYING, VoiceAction.HELP -> 250L
        // "next" may become "next playlist", and "volume up" may get a number.
        VoiceAction.NEXT, VoiceAction.PREVIOUS, VoiceAction.VOLUME_UP, VoiceAction.VOLUME_DOWN -> 550L
        else -> null
    }

    const val REST_MS = 100L

    /**
     * Whether what was heard stops before the name: "toca", "toca a playlist", "toca as melhores da". Some of these are
     * orders by themselves ("toca" goes on with the music), so they are done if nothing else is said.
     */
    fun mayGoOn(readings: List<String>, action: VoiceAction): Boolean {
        val said = plain(readings.firstOrNull() ?: return false)
        return when (action) {
            VoiceAction.RESUME, VoiceAction.NEXT_PLAYLIST -> ONLY_VERB.containsMatchIn(said)
            VoiceAction.NONE -> ONLY_VERB.containsMatchIn(said) || said.substringAfterLast(' ') in WISHES
            VoiceAction.PLAY -> said.substringAfterLast(' ') in LINKS
            else -> false
        }
    }

    /** Lower case and without accents, as the native library compares words. */
    private fun plain(text: String) =
        Normalizer.normalize(text.trim().lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "")

    private val ACCENTS = Regex("\\p{Mn}")
    private val ONLY_VERB = Regex(
        "(^|\\s)(toca|toque|procura|procure|busca|busque|pesquisa|pesquise|encontra|encontre|coloca|coloque|bota|bote)" +
            "(\\s(a|o|as|os))?(\\s(musicas?|cancao|playlist|album|banda|dupla|artista|cantora?))?$"
    )
    private val WISHES = setOf("tocar", "ouvir", "escutar", "procurar", "buscar", "pesquisar", "encontrar", "quero", "colocar")
    private val LINKS = setOf("de", "do", "da", "dos", "das", "com")

    /** After the person stopped: the last reading of a name is often better than the partial ones. */
    fun lastReadingMs(action: VoiceAction): Long = when (action) {
        VoiceAction.PLAY, VoiceAction.PLAY_HERE -> 600L
        VoiceAction.NONE -> 350L // only the name: the person waits for the sound to speak
        else -> 120L
    }
}

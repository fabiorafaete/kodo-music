package com.youtubelite.app.player

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

/** Why a song did not play, for the system log. Only codes and kinds of errors: addresses may carry tokens. */
object FailureReport {
    fun of(error: PlaybackException): String {
        val causes = generateSequence<Throwable>(error) { it.cause }.drop(1).take(MAX_CAUSES).joinToString(" < ") {
            when (it) {
                is StreamUnavailableException -> "library ${it.code}"
                is HttpDataSource.InvalidResponseCodeException -> "HTTP ${it.responseCode}"
                else -> it.javaClass.simpleName
            }
        }
        return "player ${error.errorCode}: ${causes.ifEmpty { "no cause" }}"
    }

    private const val MAX_CAUSES = 5
}

package com.youtubelite.app

import androidx.media3.common.PlaybackException
import com.youtubelite.app.player.FailureReport
import com.youtubelite.app.player.StreamUnavailableException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FailureReportTest {
    private fun report(cause: Throwable?) = FailureReport.of(PlaybackException("secret", cause, 2000))

    @Test
    fun saysTheCodeOfTheLibraryAndNeverTheMessage() {
        val refused = IOException("https://a/?token=secret", StreamUnavailableException(7, "secret"))
        assertEquals("player 2000: IOException < library 7", report(refused))
    }

    @Test
    fun errorWithoutCauseStillHasItsCode() = assertEquals("player 2000: no cause", report(null))
}

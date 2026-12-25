package com.youtubelite.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.player.StreamErrorPolicy
import com.youtubelite.app.player.StreamUnavailableException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamErrorPolicyTest {
    private val song = DataSpec(Uri.parse("https://a/song"))
    private val changed = mutableListOf<Uri>()
    private val policy = StreamErrorPolicy { changed += it }

    private fun delayAfter(error: IOException, count: Int) = policy.getRetryDelayMsFor(
        LoadErrorInfo(LoadEventInfo(1, song, 0), MediaLoadData(C.DATA_TYPE_MEDIA), error, count)
    )

    private fun connection(cause: IOException) =
        HttpDataSource.HttpDataSourceException(cause, song, 2001, HttpDataSource.HttpDataSourceException.TYPE_OPEN)

    @Test
    fun silenceAndLackOfInternetKeepTheAddress() {
        for (cause in listOf(SocketTimeoutException(), UnknownHostException())) {
            assertEquals(listOf(1_000L, 2_000L, 4_000L), (1..3).map { delayAfter(connection(cause), it) })
        }
        assertEquals(emptyList<Uri>(), changed)
    }

    @Test
    fun refusedAddressIsReplaced() {
        val refused = HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), song, ByteArray(0))
        assertEquals(300, delayAfter(refused, 1))
        assertEquals(listOf(song.uri), changed)
    }

    @Test
    fun unavailableSongIsNotRepeated() {
        assertEquals(C.TIME_UNSET, delayAfter(StreamUnavailableException(NativeError.NO_MEDIA, ""), 1))
        assertEquals(1_000, delayAfter(StreamUnavailableException(NativeError.NETWORK_TIMEOUT, ""), 1))
    }

    /** The player would drop that resolution for a minute instead of asking for a new address. */
    @Test
    fun refusedPieceOfVideoIsRepeatedInTheSameResolution() {
        val options = LoadErrorHandlingPolicy.FallbackOptions(1, 0, 6, 0)
        fun fallback(status: Int, count: Int) = policy.getFallbackSelectionFor(
            options,
            LoadErrorInfo(
                LoadEventInfo(1, song, 0), MediaLoadData(C.DATA_TYPE_MEDIA),
                HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(), song, ByteArray(0)), count
            )
        )
        assertNull(fallback(403, 1))
        assertNotNull("asking again did not help", fallback(403, 4))
        assertNotNull(fallback(503, 1))
    }
}

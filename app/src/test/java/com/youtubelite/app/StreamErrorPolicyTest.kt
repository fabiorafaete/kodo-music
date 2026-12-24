package com.youtubelite.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import com.youtubelite.app.data.NativeError
import com.youtubelite.app.player.StreamErrorPolicy
import com.youtubelite.app.player.StreamUnavailableException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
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
    fun silentServerIsChangedOnlyWhenItRepeats() {
        val silence = connection(SocketTimeoutException())
        assertEquals(1_000, delayAfter(silence, 1))
        assertEquals(emptyList<Uri>(), changed)
        assertEquals(2_000, delayAfter(silence, 2))
        assertEquals(listOf(song.uri), changed)
        delayAfter(silence, 3)
        assertEquals(1, changed.size)
    }

    @Test
    fun withoutInternetTheAddressIsKept() {
        (1..4).forEach { delayAfter(connection(UnknownHostException()), it) }
        assertEquals(emptyList<Uri>(), changed)
    }

    @Test
    fun unavailableSongIsNotRepeated() {
        assertEquals(C.TIME_UNSET, delayAfter(StreamUnavailableException(NativeError.NO_MEDIA, ""), 1))
        assertEquals(1_000, delayAfter(StreamUnavailableException(NativeError.NETWORK_TIMEOUT, ""), 1))
    }
}

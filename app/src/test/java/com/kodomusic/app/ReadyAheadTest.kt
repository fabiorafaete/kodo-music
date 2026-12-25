package com.kodomusic.app

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.kodomusic.app.data.ExtractResult
import com.kodomusic.app.data.NativeError
import com.kodomusic.app.data.TrackItem
import com.kodomusic.app.player.ReadyAhead
import com.kodomusic.app.player.SharedAnswers
import com.kodomusic.app.player.StreamResolver
import com.kodomusic.app.player.TrackMediaItems
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadyAheadTest {
    private fun result(code: Int = 0) = ExtractResult(code == 0, "v", "a", true, emptyMap(), "", code, "")

    /** Each question waits here until the test lets it be answered. */
    private class Questions : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        val size get() = pending.size
        override fun dispatch(context: CoroutineContext, block: Runnable) { pending += block }
        fun answerOne() = pending.removeFirst().run()
        fun answerAll() { while (pending.isNotEmpty()) answerOne() }
    }

    private val questions = Questions()
    private val asked = mutableListOf<String>()
    private var answer: (String) -> ExtractResult? = { result() }
    private val ahead = ReadyAhead(CoroutineScope(Dispatchers.Unconfined), questions) { asked += it; answer(it) }

    @Test
    fun nextOnesAreAskedInOrderAndFewAtATime() {
        ahead.follow(listOf("1", "2", "3", "4"))
        assertEquals(ReadyAhead.AT_ONCE, questions.size)
        questions.answerAll()
        assertEquals(listOf("1", "2", "3", "4"), asked)
    }

    @Test
    fun skippedOnesAreNotAskedAndNobodyIsAskedTwiceAtOnce() {
        ahead.follow(listOf("1", "2", "3", "4"))
        ahead.follow(listOf("2", "5", "6"))
        assertEquals("a new list does not open more questions", ReadyAhead.AT_ONCE, questions.size)
        questions.answerAll()
        assertEquals(listOf("1", "2", "5", "6"), asked)
    }

    @Test
    fun emptyListStopsAsking() {
        ahead.follow(listOf("1", "2", "3"))
        ahead.follow(emptyList())
        questions.answerAll()
        assertEquals(listOf("1", "2"), asked)
    }

    @Test
    fun withoutInternetItDoesNotInsistUntilTheNextSkip() {
        answer = { result(NativeError.RATE_LIMITED) }
        ahead.follow(listOf("1", "2", "3", "4"))
        questions.answerAll()
        assertEquals(listOf("1", "2"), asked)
        answer = { result() }
        ahead.follow(listOf("1", "2"))
        questions.answerAll()
        assertEquals("a failure of the network is not of the video", listOf("1", "2", "1", "2"), asked)
    }

    @Test
    fun refusedVideoIsNotAskedAgainAndDoesNotStopTheOthers() {
        answer = { if (it == "1") result(NativeError.NO_MEDIA) else if (it == "2") throw IOException() else result() }
        repeat(2) {
            ahead.follow(listOf("1", "2", "3"))
            questions.answerAll()
        }
        assertEquals(listOf("1", "2", "3", "2", "3"), asked)
    }

    @Test
    fun followsTheOrderOfNextAndStopsAtTheEnd() {
        val player = ExoPlayer.Builder(KodoMusicApp.instance).build()
        try {
            assertEquals("empty queue", emptyList<String>(), ReadyAhead.next(player))
            val items = (0..9).map { TrackMediaItems.toMediaItem(TrackItem("abcdefghi0$it", "T$it", "https://x/$it")) }
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.setMediaItems(items, 2, 0)
            assertEquals((3..7).map { "https://x/$it" }, ReadyAhead.next(player))
            player.seekTo(8, 0)
            assertEquals(listOf("https://x/9"), ReadyAhead.next(player))
            player.seekTo(9, 0)
            assertEquals(emptyList<String>(), ReadyAhead.next(player))
        } finally {
            player.release()
        }
    }

    @Test
    fun songOnThePhoneIsNotAsked() {
        val resolver = StreamResolver({ "content://1".takeIf { _ -> it == "here" } }, { asked += it; result() })
        assertNull(resolver.warmUp("here"))
        assertTrue(resolver.warmUp("https://x/1")!!.ok)
        assertEquals(listOf("https://x/1"), asked)
    }

    // --- One question for each address ---

    private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }

    @Test
    fun playerWaitsForTheQuestionAlreadyMadeEvenWhenAnotherGivesUp() {
        val times = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val answers = SharedAnswers(threads) { times.incrementAndGet(); started.countDown(); release.await(); result() }
        val gaveUp = CountDownLatch(1)
        val first = thread { runCatching { answers("1") }.onFailure { gaveUp.countDown() } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        first.interrupt() // the player went to another video
        assertTrue(gaveUp.await(5, TimeUnit.SECONDS))
        var got: ExtractResult? = null
        val second = thread { got = answers("1") }
        while (second.state != Thread.State.WAITING) Thread.sleep(5)
        release.countDown()
        second.join(5_000)
        assertTrue(got!!.ok)
        assertEquals(1, times.get())
    }

    @Test
    fun answerIsNotKeptAndTheErrorReachesWhoAsked() {
        val times = AtomicInteger()
        val answers = SharedAnswers({ it.run() }) { if (times.incrementAndGet() == 1) throw IOException("x") else result() }
        assertEquals("x", assertThrows(IOException::class.java) { answers("1") }.message)
        assertTrue(answers("1").ok)
        assertTrue(answers("1").ok)
        assertEquals("the native library is who keeps it", 3, times.get())
    }
}

package com.youtubelite.app

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.PlaybackService
import com.youtubelite.app.ui.MainActivity
import com.youtubelite.app.ui.MainUiState
import com.youtubelite.app.ui.MainViewModel
import com.youtubelite.app.ui.AppTab
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.settings.Catalog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import org.junit.Assert.assertTrue
import org.junit.Before
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

abstract class ScreenTestBase {
    protected val songs = (1..8).map {
        TrackItem("abcdefghij$it".takeLast(11), "Música número $it", "https://x/$it", "3:3$it", "Artista $it")
    }
    protected val playlist = TrackItem("", "Rock nacional", "", isPlaylist = true, browseId = "VLPL1", channel = "Ana")

    /** The simulator does not connect media services; the screen must work without the player. */
    @Before
    fun noMediaService() = shadowOf(YoutubeLiteApp.instance)
        .declareComponentUnbindable(ComponentName(YoutubeLiteApp.instance, PlaybackService::class.java))

    /** Android keeps the first app of the process for every view model; here each test has its own app. */
    @Before
    fun forgetTheAppOfTheTestBefore() = ViewModelProvider.AndroidViewModelFactory::class.java
        .getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)

    protected var catalog = Catalog.YOUTUBE_MUSIC

    protected fun open(change: (MainUiState) -> MainUiState): MainActivity {
        YoutubeLiteApp.instance.settings.catalog = catalog
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        waitForAccount(a)
        set(a, change)
        return a
    }

    /** The account is read in another thread: on a busy computer it arrived later and undid what the test had set. */
    private fun waitForAccount(a: MainActivity) {
        val work = ViewModelProvider(a)[MainViewModel::class.java].viewModelScope.coroutineContext.job.children
        val limit = System.currentTimeMillis() + 5_000
        // Only the one that follows the downloads never ends.
        while (work.count() > 1 && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
        assertTrue("still running: ${work.count()}", work.count() <= 1)
    }

    @Suppress("UNCHECKED_CAST")
    protected fun set(a: MainActivity, change: (MainUiState) -> MainUiState) {
        val vm = ViewModelProvider(a)[MainViewModel::class.java]
        val field = MainViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        val flow = field.get(vm) as MutableStateFlow<MainUiState>
        // The first load (which fails without the native library) must end before.
        val limit = System.currentTimeMillis() + 5_000
        while (flow.value.loading && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
        flow.value = change(flow.value)
        idle()
    }

    /** The list compares its rows in another thread: on a busy computer they arrive later. */
    protected fun rowOf(a: MainActivity, title: String): View {
        val list = a.findViewById<RecyclerView>(R.id.rvTracks)
        val limit = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < limit) {
            (0 until list.childCount).map(list::getChildAt)
                .find { it.findViewById<TextView>(R.id.tvTrackTitle).text.toString() == title }?.let { return it }
            Thread.sleep(10)
            idle()
        }
        throw AssertionError("no row with $title")
    }

    protected fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    protected fun playing(s: MainUiState, song: TrackItem = songs[0]) = s.copy(
        tab = AppTab.MUSIC, query = "rock", items = songs.take(2) + playlist + songs.drop(2),
        nowPlaying = NowPlaying(song, playing = true), statusText = "9 itens"
    )

    protected fun shot(a: android.app.Activity, name: String) {
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream()
            .use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun checkTargets(root: View) {
        val min = 48 * root.resources.displayMetrics.density - 1
        fun walk(v: View) {
            if (!v.isShown) return
            if (v.isClickable && v.isEnabled && v !is RecyclerView) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault(v.javaClass.simpleName)
                assertTrue("$name is ${v.height}px high", v.height >= min)
                val label = v.contentDescription ?: (v as? TextView)?.let { it.text.ifEmpty { it.hint } }
                assertTrue("$name has no label", !label.isNullOrBlank())
            }
            if (v is ViewGroup) (0 until v.childCount).forEach { walk(v.getChildAt(it)) }
        }
        walk(root)
    }
}

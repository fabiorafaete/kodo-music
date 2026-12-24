package com.youtubelite.app

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadProgress
import com.youtubelite.app.player.PlaybackService
import com.youtubelite.app.settings.GestureMode
import com.youtubelite.app.ui.GesturePad
import com.youtubelite.app.ui.MainActivity
import com.youtubelite.app.ui.MainUiState
import com.youtubelite.app.ui.MainViewModel
import com.youtubelite.app.ui.AppTab
import com.youtubelite.app.ui.NowPlaying
import com.youtubelite.app.ui.SettingsActivity
import com.youtubelite.app.ui.Timeline
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h873dp-xxhdpi")
class ScreenTest {
    private val songs = (1..8).map {
        TrackItem("abcdefghij$it".takeLast(11), "Música número $it", "https://x/$it", "3:3$it", "Artista $it")
    }
    private val playlist = TrackItem("", "Rock nacional", "", isPlaylist = true, browseId = "VLPL1", channel = "Ana")

    /** O simulador não conecta serviços de mídia; a tela precisa funcionar sem o player ligado. */
    @Before
    fun noMediaService() = shadowOf(YoutubeLiteApp.instance)
        .declareComponentUnbindable(ComponentName(YoutubeLiteApp.instance, PlaybackService::class.java))

    private fun open(change: (MainUiState) -> MainUiState): MainActivity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        set(a, change)
        return a
    }

    @Suppress("UNCHECKED_CAST")
    private fun set(a: MainActivity, change: (MainUiState) -> MainUiState) {
        val vm = ViewModelProvider(a)[MainViewModel::class.java]
        val field = MainViewModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
        val flow = field.get(vm) as MutableStateFlow<MainUiState>
        // A carga inicial (que falha, sem biblioteca nativa) precisa terminar antes.
        val limit = System.currentTimeMillis() + 5_000
        while (flow.value.loading && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
        flow.value = change(flow.value)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))

    private fun playing(s: MainUiState, song: TrackItem = songs[0]) = s.copy(
        tab = AppTab.MUSIC, query = "rock", items = songs.take(2) + playlist + songs.drop(2),
        nowPlaying = NowPlaying(song, playing = true), showYouTubeMusic = true, statusText = "9 itens"
    )

    private fun shot(a: android.app.Activity, name: String) {
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/telas").apply { mkdirs() }.resolve("$name.png").outputStream()
            .use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun checkTargets(root: View) {
        val min = 48 * root.resources.displayMetrics.density - 1
        fun walk(v: View) {
            if (!v.isShown) return
            if (v.isClickable && v.isEnabled && v !is RecyclerView) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault(v.javaClass.simpleName)
                assertTrue("$name tem ${v.height}px de altura", v.height >= min)
                val label = v.contentDescription ?: (v as? TextView)?.let { it.text.ifEmpty { it.hint } }
                assertTrue("$name sem rótulo", !label.isNullOrBlank())
            }
            if (v is ViewGroup) (0 until v.childCount).forEach { walk(v.getChildAt(it)) }
        }
        walk(root)
    }

    private fun checkMain(name: String, minListDp: Int) {
        YoutubeLiteApp.instance.settings.gestureMode = GestureMode.PLAYER
        val a = open(::playing)
        shot(a, name)
        checkTargets(a.findViewById(R.id.rootContainer))
        val density = a.resources.displayMetrics.density
        val list = a.findViewById<View>(R.id.boxList).height / density
        assertTrue("lista com $list dp", list >= minListDp)
        val card = a.findViewById<View>(R.id.playerCard)
        assertTrue(card.bottom <= a.findViewById<View>(R.id.rootContainer).height)

        set(a) { it.copy(collection = playlist, items = songs, downloadProgress = DownloadProgress(
            completedCount = 5, failedCount = 1, totalCount = 6, percent = 90, message = "5 músicas baixadas, 1 falhou")) }
        shot(a, "$name-playlist")
        listOf(R.id.btnPlayAll, R.id.btnDownloadPlaylist, R.id.btnSelectMode, R.id.btnBack, R.id.btnRetryDownload)
            .forEach { assertTrue(a.resources.getResourceEntryName(it), a.findViewById<View>(it).isShown) }
        checkTargets(a.findViewById(R.id.rootContainer))
        val left = a.findViewById<View>(R.id.boxList).height / density
        assertTrue("lista da playlist com $left dp", left >= 56)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun telaPequena() = checkMain("pequena", 60)

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi")
    fun telaComum() = checkMain("comum", 200)

    @Test @Config(qualifiers = "w800dp-h1280dp-hdpi")
    fun tablet() = checkMain("tablet", 400)

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi", fontScale = 1.5f)
    fun letraGrande() = checkMain("letra-grande", 100)

    @Test
    fun trocarDeFaixaNaoAvisaOLeitorDeTela() {
        val a = open(::playing)
        val title = a.findViewById<TextView>(R.id.tvNowPlaying)
        val rows = a.findViewById<RecyclerView>(R.id.rvTracks)
        fun row(i: Int) = rows.findViewHolderForAdapterPosition(i)!!.itemView.findViewById<View>(R.id.llTrackBody)
        val before = row(1)
        set(a) { playing(it, songs[1]) }
        assertEquals("Música número 2", title.text.toString())
        generateSequence<View>(title) { it.parent as? View }.forEach {
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, it.accessibilityLiveRegion)
        }
        assertTrue("a linha foi recriada e o foco se perderia", before === row(1))
        assertNull(row(1).stateDescription) // publicar isto na View geraria fala
        assertEquals("Tocando agora", info(row(1)).stateDescription)
        assertNull(info(row(0)).stateDescription)
    }

    private fun info(v: View): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().also {
        v.onInitializeAccessibilityNodeInfo(it)
        v.accessibilityDelegate?.onInitializeAccessibilityNodeInfo(v, it)
    }

    @Test
    fun rotulosDizemOTipoEOsAntigosContinuam() {
        val a = open(::playing)
        val rows = a.findViewById<RecyclerView>(R.id.rvTracks)
        fun label(i: Int) = rows.findViewHolderForAdapterPosition(i)!!.itemView
            .findViewById<View>(R.id.llTrackBody).contentDescription.toString()
        assertEquals("Música número 1, Música, Artista 1 • 3:31", label(0))
        assertEquals("Rock nacional, Playlist, Ana", label(2))
        fun text(id: Int) = a.findViewById<View>(id).contentDescription
        assertEquals("Próxima faixa", text(R.id.btnNextTrack))
        assertEquals("Faixa anterior", text(R.id.btnPrevTrack))
        assertEquals("Pausar", text(R.id.btnPlayPause))
        val actions = info(a.findViewById(R.id.tvNowPlaying)).actionList.mapNotNull { it.label?.toString() }
        assertTrue(actions.toString(), actions.containsAll(listOf("Próxima música", "Música anterior")))
    }

    @Test
    fun areaDeGestosRespondeAoLeitorDeTela() {
        val pad = GesturePad(androidx.appcompat.view.ContextThemeWrapper(YoutubeLiteApp.instance, R.style.Theme_YoutubeLite))
        val got = mutableListOf<String>()
        pad.onNext = { got += "+" }
        pad.onPrevious = { got += "-" }
        assertEquals("android.widget.SeekBar", info(pad).className)
        pad.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        pad.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        pad.performAccessibilityAction(R.id.btnNextTrack, null)
        assertEquals(listOf("+", "-", "+"), got)
    }

    @Test
    fun barraUsaMilissegundosReais() {
        val a = open(::playing)
        val show = MainActivity::class.java.getDeclaredMethod("showPosition", Timeline::class.java).apply { isAccessible = true }
        show.invoke(a, Timeline(61_500, 213_089, 90_000, seekable = true))
        val bar = a.findViewById<SeekBar>(R.id.sbPosition)
        assertEquals(listOf(213_089, 61_500, 90_000), listOf(bar.max, bar.progress, bar.secondaryProgress))
        assertEquals("3:33", a.findViewById<TextView>(R.id.tvDuration).text.toString())
        assertEquals("1 minuto 1 segundo de 3 minutos 33 segundos", bar.stateDescription.toString())
        show.invoke(a, Timeline(0, 100_000, 0, seekable = false))
        assertTrue(bar.max == 100_000 && !bar.isEnabled)
    }

    @Test
    fun volumeSoEInterceptadoNoModoEscolhido() {
        val settings = YoutubeLiteApp.instance.settings
        settings.gestureMode = GestureMode.VOLUME
        val a = open(::playing)
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)
        assertTrue(a.onKeyDown(down.keyCode, down))
        settings.gestureMode = GestureMode.SYSTEM
        val b = open(::playing)
        assertTrue(!b.onKeyDown(down.keyCode, down))
    }

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi")
    fun configuracoesGravamNaHora() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle()
        shot(a, "configuracoes")
        val s = YoutubeLiteApp.instance.settings
        a.findViewById<View>(R.id.rbGestureVolume).performClick()
        a.findViewById<View>(R.id.rbParallel3).performClick()
        a.findViewById<View>(R.id.swWifiOnly).performClick()
        assertEquals(listOf(GestureMode.VOLUME, 3, true), listOf(s.gestureMode, s.parallelDownloads, s.playlistsOnlyOnWifi))
        assertTrue(!a.findViewById<View>(R.id.rbQualityEconomy).isEnabled)
    }
}

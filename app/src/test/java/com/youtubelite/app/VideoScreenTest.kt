package com.youtubelite.app

import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.youtubelite.app.data.QueueSnapshot
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.player.Timeline
import com.youtubelite.app.settings.Catalog
import com.youtubelite.app.tv.TvDevice
import com.youtubelite.app.ui.GesturePad
import com.youtubelite.app.ui.SeekRow
import com.youtubelite.app.ui.SwipeTracker
import com.youtubelite.app.ui.TvChooser
import com.youtubelite.app.ui.TwoFingerGestureHelper
import com.youtubelite.app.ui.VideoActivity
import com.youtubelite.app.ui.VideoFit
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h760dp-xxhdpi")
class VideoScreenTest : ScreenTestBase() {
    private val settings get() = YoutubeLiteApp.instance.settings

    private fun video(): ActivityController<VideoActivity> =
        Robolectric.buildActivity(VideoActivity::class.java).setup().also { idle() }

    private fun checkScreen(name: String) {
        val a = video().get()
        // The quality only shows with a video open: here it is forced, for the row to have everything.
        a.findViewById<View>(R.id.btnQuality).visibility = View.VISIBLE
        idle()
        shot(a, name)
        checkTargets(a.findViewById(R.id.videoRoot))
        val root = a.findViewById<View>(R.id.videoRoot)
        listOf(R.id.btnVideoPrevious, R.id.btnVideoNext, R.id.btnQuality, R.id.btnFullScreen, R.id.sbVolume).forEach {
            val at = IntArray(2).also(a.findViewById<View>(it)::getLocationInWindow)
            val view = a.findViewById<View>(it)
            val label = a.resources.getResourceEntryName(it)
            assertTrue(label, at[0] >= 0 && at[0] + view.width <= root.width && at[1] + view.height <= root.height)
        }
        assertTrue(a.findViewById<View>(R.id.sbVolume).width > 100)
    }

    @Test fun commonPhone() = checkScreen("video")
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun smallPhone() = checkScreen("video-small")
    @Test @Config(qualifiers = "w360dp-h760dp-xxhdpi", fontScale = 1.5f) fun largeFont() = checkScreen("video-large-font")
    @Test @Config(qualifiers = "w760dp-h360dp-land-xxhdpi") fun lyingDown() = checkScreen("video-land")

    @Test
    fun fullScreenHidesTheControlsAndATouchBringsThemBack() {
        val a = video().get()
        val panel = a.findViewById<View>(R.id.videoPanel)
        val button = a.findViewById<View>(R.id.btnFullScreen)
        assertEquals("Tela cheia", button.contentDescription)
        button.performClick()
        assertEquals("Sair da tela cheia", button.contentDescription)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation)
        idle()
        assertEquals(a.findViewById<View>(R.id.videoRoot).height, a.findViewById<View>(R.id.videoBox).height)
        shadowOf(a.mainLooper).idleFor(Duration.ofSeconds(5))
        assertFalse(panel.isShown)
        a.findViewById<View>(R.id.videoGestures).performClick()
        assertTrue(panel.isShown)
        a.onBackPressedDispatcher.onBackPressed()
        assertFalse("back only leaves the full screen", a.isFinishing)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.requestedOrientation)
        shadowOf(a.mainLooper).idleFor(Duration.ofSeconds(5))
        assertTrue("outside the full screen they stay", panel.isShown)
    }

    @Test
    fun controlsNeverLeaveWithAScreenReader() {
        shadowOf(YoutubeLiteApp.instance.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        val a = video().get()
        a.findViewById<View>(R.id.btnFullScreen).performClick()
        shadowOf(a.mainLooper).idleFor(Duration.ofSeconds(30))
        assertTrue(a.findViewById<View>(R.id.videoPanel).isShown)
    }

    @Test
    fun oneFingerChangesTheVideoAsInShortVideoApps() {
        val a = video().get()
        val pad = a.findViewById<GesturePad>(R.id.videoGestures)
        val done = mutableListOf<String>()
        pad.onNext = { done += "next" }
        pad.onPrevious = { done += "previous" }
        pad.setOnClickListener { done += "tap" }
        fun touch(vararg y: Float) = y.forEachIndexed { i, at ->
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; y.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val now = SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, action, 200f, at, 0).let { pad.onTouchEvent(it); it.recycle() }
        }
        touch(900f, 500f, 100f)
        touch(100f, 500f, 900f)
        touch(500f, 501f, 501f)
        assertEquals("one change for each drag", listOf("next", "previous", "tap"), done)

        done.clear()
        val info = AccessibilityNodeInfo.obtain().also(pad::onInitializeAccessibilityNodeInfo)
        assertEquals("Arraste para cima para o próximo vídeo, para baixo para o anterior", info.stateDescription)
        assertTrue(info.actionList.map { it.label }.containsAll(listOf("Próximo vídeo", "Vídeo anterior")))
        pad.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        pad.performAccessibilityAction(R.id.btnPrevTrack, null)
        assertEquals(listOf("next", "previous"), done)
    }

    @Test
    fun songsAndVideosHaveTheSameDirections() {
        fun drag(dx: Float, dy: Float) = SwipeTracker(40f).also { it.start(0f, 0f) }.move(dx, dy)
        assertEquals(SwipeTracker.Swipe.NEXT, drag(0f, -50f))
        assertEquals(SwipeTracker.Swipe.PREVIOUS, drag(0f, 50f))
        assertEquals(SwipeTracker.Swipe.NEXT, drag(-50f, 0f))
        assertNull(drag(0f, -30f))

        val got = mutableListOf<String>()
        val helper = TwoFingerGestureHelper(onTwoFingerDown = { got += "down" }, onTwoFingerUp = { got += "up" })
        fun two(action: Int, y: Float) = MotionEvent.obtain(0, 0, action, 2,
            Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } },
            Array(2) { i -> MotionEvent.PointerCoords().apply { x = i * 200f; this.y = y } }, 0, 0, 1f, 1f, 0, 0, 0, 0)
            .let { helper.onTouchEvent(it); it.recycle() }
        two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 900f)
        two(MotionEvent.ACTION_MOVE, 500f)
        assertEquals(listOf("up"), got)

        val pad = open { it }.findViewById<GesturePad>(R.id.gesturePad)
        val info = AccessibilityNodeInfo.obtain().also(pad::onInitializeAccessibilityNodeInfo)
        assertEquals("Arraste para cima para a próxima música, para baixo para a anterior", info.stateDescription)
    }

    @Test
    fun pictureFitsWithoutStretching() {
        assertEquals(1600 to 900, VideoFit.inside(1600, 2000, 16f / 9))
        assertEquals("a standing video in a lying screen", 562 to 1000, VideoFit.inside(2000, 1000, 9f / 16))
        assertEquals(0 to 0, VideoFit.inside(0, 0, 1.5f))
    }

    // --- Opening it ---

    private val opened get() = shadowOf(YoutubeLiteApp.instance).nextStartedActivity?.component?.className

    @Test
    fun videoOpensTheScreenAndSongDoesNot() {
        catalog = Catalog.YOUTUBE
        val clip = songs[0].copy(title = "Um vídeo", video = true)
        val a = open { it.copy(items = listOf(clip, songs[1])) }
        opened // the screens opened until here
        rowOf(a, songs[1].title).findViewById<View>(R.id.llTrackBody).performClick()
        assertNull(opened)
        rowOf(a, "Um vídeo").findViewById<View>(R.id.llTrackBody).performClick()
        assertEquals(VideoActivity::class.java.name, opened)
    }

    @Test
    fun buttonOfThePlayerFollowsTheChoiceOfThePerson() {
        val a = open { it }
        val button = a.findViewById<View>(R.id.btnVideo)
        assertFalse("nothing is playing", button.isShown)
        set(a, ::playing)
        assertTrue(button.isShown)
        assertEquals("Ver vídeo", button.contentDescription)
        settings.songsWithoutVideo = true
        set(a) { it.copy(nowPlaying = NowPlaying(songs[1])) }
        assertFalse(button.isShown)
        set(a) { it.copy(catalog = Catalog.YOUTUBE) }
        assertTrue("videos are not songs", button.isShown)
    }

    @Test
    fun appLeftInAVideoComesBackToItOnce() {
        val screen = video()
        screen.pause().stop()
        assertTrue("left for another app", settings.videoOpen)
        YoutubeLiteApp.instance.queueStore.save(QueueSnapshot(songs, 0, 5_000))
        opened
        open { it }
        assertEquals(VideoActivity::class.java.name, opened)
        assertFalse(settings.videoOpen)
        open { it }
        assertNull(opened)

        val closed = video()
        closed.get().findViewById<View>(R.id.btnCloseVideo).performClick()
        closed.pause().stop()
        assertFalse("closed by the person", settings.videoOpen)
    }

    @Test
    fun barIsEmptyUntilTheDurationIsKnown() {
        val a = video().get()
        val bar = a.findViewById<SeekBar>(R.id.sbVideoPosition)
        val row = SeekRow(bar, a.findViewById(R.id.tvVideoPosition), a.findViewById(R.id.tvVideoDuration), { Timeline() }, {})
        row.show(Timeline(positionMs = 30_000, bufferedMs = 40_000))
        assertEquals(0 to 0, bar.progress to bar.secondaryProgress)
        row.show(Timeline(30_000, 60_000, 40_000, seekable = true))
        assertEquals(30_000 to 60_000, bar.progress to bar.max)
    }

    // --- TV ---

    @Test
    fun tvsAreAListToChooseFrom() {
        val a = video().get()
        assertEquals("Assistir na TV", a.findViewById<View>(R.id.btnTv).contentDescription)
        a.tvChooser.choose(listOf(TvDevice("Sala", "http://192.168.0.5/a"), TvDevice("Quarto", "http://192.168.0.6/a")))
        idle()
        fun options() = (ShadowDialog.getLatestDialog() as AlertDialog).listView.adapter.let { l -> (0 until l.count).map(l::getItem) }
        assertEquals(listOf<Any>("Sala", "Quarto", "Espelhar a tela do celular"), options())
        opened
        (ShadowDialog.getLatestDialog() as AlertDialog).listView.performItemClick(null, 2, 2)
        assertEquals(Settings.ACTION_CAST_SETTINGS, shadowOf(a).nextStartedActivity.action)
        a.tvChooser.choose(emptyList())
        idle()
        assertEquals("mirroring is there without any TV", listOf<Any>("Procurar de novo", "Espelhar a tela do celular"), options())
    }

    @Test
    fun aConnectedTvIsDisconnectedWithoutSearching() {
        val a = video().get()
        val asked = mutableListOf<TvDevice?>()
        var now = NowPlaying(songs[0], tv = "Sala")
        val chooser = TvChooser(a, { asked += it }, { now }) {}
        fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
        fun options() = dialog().listView.adapter.let { l -> (0 until l.count).map(l::getItem) }
        chooser.open()
        idle()
        assertFalse(chooser.searching)
        assertEquals(listOf<Any>("Desconectar e continuar no celular", "Trocar de TV"), options())
        dialog().listView.performItemClick(null, 0, 0)
        assertEquals(listOf<TvDevice?>(null), asked)
        assertEquals("Desconectado da TV", ShadowToast.getTextOfLatestToast())

        now = NowPlaying(songs[0], connectingTo = "Quarto")
        chooser.open()
        idle()
        assertEquals(listOf<Any>("Cancelar a conexão", "Trocar de TV"), options())
        dialog().listView.performItemClick(null, 0, 0)
        assertEquals(listOf<TvDevice?>(null, null), asked)

        val sala = TvDevice("Sala", "http://192.168.0.5/a")
        chooser.choose(listOf(sala))
        idle()
        dialog().listView.performItemClick(null, 0, 0)
        assertEquals(sala, asked.last())
    }

    @Test
    fun screensSayWhereTheVideoIs() {
        val a = video().get()
        val button = a.findViewById<View>(R.id.btnTv)
        val status = a.findViewById<TextView>(R.id.tvVideoStatus)
        a.render(NowPlaying(songs[0], connectingTo = "Sala"))
        assertEquals("Conectando à TV Sala", status.text.toString())
        assertEquals("Conectando à TV Sala", button.contentDescription)
        a.render(NowPlaying(songs[0], playing = true, tv = "Sala"))
        assertEquals("Na TV Sala", status.text.toString())
        assertEquals("Conectado à TV Sala. Desconectar ou trocar", button.contentDescription)
        idle()
        shot(a, "video-tv")
        a.render(NowPlaying(songs[0], playing = true))
        assertEquals("Assistir na TV", button.contentDescription)
        assertFalse(status.isShown)

        settings.songsWithoutVideo = true
        val main = open { playing(it).copy(nowPlaying = NowPlaying(songs[0], playing = true, tv = "Sala")) }
        val line = main.findViewById<TextView>(R.id.tvPlayerTv)
        assertEquals("Na TV Sala", line.text.toString())
        assertTrue("the way to disconnect", line.isShown && main.findViewById<View>(R.id.btnVideo).isShown)
        shot(main, "main-tv")
        set(main, ::playing)
        assertFalse(line.isShown)
    }

    @Test
    fun titleChangesInSilence() {
        val a = video().get()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, a.findViewById<TextView>(R.id.tvVideoTitle).accessibilityLiveRegion)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, a.findViewById<TextView>(R.id.tvVideoStatus).accessibilityLiveRegion)
    }
}

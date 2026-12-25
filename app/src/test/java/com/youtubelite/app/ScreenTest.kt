package com.youtubelite.app

import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.appcompat.app.AlertDialog
import com.youtubelite.app.ui.MainViewModel
import androidx.lifecycle.ViewModelProvider
import android.os.ParcelFileDescriptor
import android.net.Uri
import android.database.Cursor
import android.content.ContentValues
import android.content.ContentProvider
import android.view.KeyEvent
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertFalse
import android.view.accessibility.AccessibilityManager
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.datasource.DataSpec
import com.youtubelite.app.data.ExtractResult
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.player.StreamResolver
import com.youtubelite.app.player.TrackMediaItems
import com.youtubelite.app.update.AppUpdater
import com.youtubelite.app.update.Release
import com.youtubelite.app.update.UpdateChannel
import com.youtubelite.app.update.UpdateState
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import android.widget.CompoundButton
import com.youtubelite.app.ui.MainActivity
import com.youtubelite.app.ui.AppTab
import com.youtubelite.app.ui.GesturePad
import com.youtubelite.app.player.NowPlaying
import com.youtubelite.app.ui.SettingsActivity
import com.youtubelite.app.player.Timeline
import com.youtubelite.app.settings.Catalog
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What the screens do, for eyes and for the screen reader. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h873dp-xxhdpi")
class ScreenTest : ScreenTestBase() {
    @Test
    fun trackChangeIsSilentForTheScreenReader() {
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
        assertTrue("the row was recreated and the focus would be lost", before === row(1))
        assertNull(row(1).stateDescription) // setting this on the View would make it speak
        assertEquals("Tocando agora", info(row(1)).stateDescription)
        assertNull(info(row(0)).stateDescription)
    }

    @Test
    fun theAssistantIsOffAndNeedsTheMicrophone() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val button = a.findViewById<CompoundButton>(R.id.swAssistant)
        val settings = YoutubeLiteApp.instance.settings
        assertEquals("Assistente Kodo", button.text.toString())
        assertFalse(button.isChecked || settings.assistant)
        button.performClick() // this simulator has no speech recognizer
        assertFalse("it cannot look on while it is off", button.isChecked || settings.assistant)
        assertEquals("Este celular não tem reconhecimento de voz", ShadowToast.getTextOfLatestToast())
        // The permission was taken away in the settings of Android.
        settings.assistant = true
        Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse(settings.assistant)
    }

    @Test
    fun theButtonOfTheAssistantDoesNotTurnItOn() {
        val button = open { it }.findViewById<TextView>(R.id.btnAssistant)
        assertEquals("Falar com o Kodo", button.text.toString())
        button.performClick() // this simulator has no speech recognizer
        assertEquals("Este celular não tem reconhecimento de voz", ShadowToast.getTextOfLatestToast())
        assertFalse(YoutubeLiteApp.instance.settings.assistant)
    }

    @Test
    fun broadcastsSayTheyAreLiveAndHaveNoDownloadNorPosition() {
        val radio = songs[0].copy(title = "Rádio 24 horas", duration = "", live = true)
        val a = open { it.copy(tab = AppTab.LIVE, items = listOf(radio), nowPlaying = NowPlaying(radio, playing = true)) }
        val row = rowOf(a, "Rádio 24 horas")
        assertEquals("Rádio 24 horas, Ao vivo, Artista 1", row.findViewById<View>(R.id.llTrackBody).contentDescription)
        listOf(row.findViewById(R.id.btnDownloadItem), a.findViewById<View>(R.id.btnSelectMode), a.findViewById(R.id.rowSeek))
            .forEach { assertTrue(it.resources.getResourceEntryName(it.id), !it.isShown) }
        assertTrue(a.findViewById<View>(R.id.btnTabLive).isSelected)
        assertEquals("Ao vivo", a.findViewById<TextView>(R.id.btnTabLive).text.toString())
        assertEquals("Ao vivo • Artista 1", a.findViewById<TextView>(R.id.tvArtist).text.toString())
        shot(a, "live")
        set(a) { it.copy(items = songs, nowPlaying = NowPlaying(songs[0], playing = true)) }
        assertTrue(a.findViewById<View>(R.id.rowSeek).isShown)
    }

    private fun dialogShot(name: String) {
        idle()
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screens/dialog-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun info(v: View): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().also {
        v.onInitializeAccessibilityNodeInfo(it)
        v.accessibilityDelegate?.onInitializeAccessibilityNodeInfo(v, it)
    }

    @Test
    fun labelsSayTheKindAndOldOnesStay() {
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
    fun thePlayerIsOnlyThereWithSomethingToPlayAndCanBeClosed() {
        val a = open { it }
        val card = a.findViewById<View>(R.id.playerCard)
        assertFalse("nothing was opened yet", card.isShown)
        set(a, ::playing)
        assertTrue(card.isShown)
        val close = a.findViewById<View>(R.id.btnClosePlayer)
        assertEquals("Fechar player", close.contentDescription)
        a.playerPanel.keyboardOpen = true
        assertFalse(card.isShown)
        a.playerPanel.keyboardOpen = false
        assertTrue(card.isShown)
        close.performClick()
        assertEquals("Player fechado", ShadowToast.getTextOfLatestToast())
        set(a) { it.copy(nowPlaying = NowPlaying()) }
        assertFalse(card.isShown)
        a.playerPanel.keyboardOpen = false
        assertFalse("the keyboard does not bring it back", card.isShown)
        shot(a, "player-closed")
    }

    @Test
    fun aVideoIsNotCalledASong() {
        val a = open(::playing)
        fun label(id: Int) = a.findViewById<View>(id).contentDescription
        fun names() = listOf(R.id.sbPosition, R.id.btnNextTrack, R.id.btnPrevTrack).map(::label)
        fun actions() = info(a.findViewById(R.id.tvNowPlaying)).actionList.mapNotNull { it.label?.toString() }
        val ofSongs = listOf("Posição da música", "Próxima faixa", "Faixa anterior")
        assertEquals(ofSongs, names())
        set(a) { it.copy(nowPlaying = NowPlaying(songs[1].copy(video = true), playing = true)) }
        assertEquals(listOf("Posição do vídeo", "Próximo vídeo", "Vídeo anterior"), names())
        assertTrue(actions().containsAll(listOf("Próximo vídeo", "Vídeo anterior")))
        assertEquals(
            "Arraste para cima para o próximo vídeo, para baixo para o anterior",
            info(a.findViewById(R.id.gesturePad)).stateDescription
        )
        set(a) { it.copy(nowPlaying = NowPlaying(songs[2], playing = true)) }
        assertEquals(ofSongs, names())
        assertTrue(actions().containsAll(listOf("Próxima música", "Música anterior")))

        val liked = a.findViewById<TextView>(R.id.btnTabLiked)
        assertEquals("Curtidas", liked.text.toString())
        set(a) { it.copy(catalog = Catalog.YOUTUBE) }
        assertEquals("Curtidos", liked.text.toString())
    }

    @Test
    fun gesturePadAnswersTheScreenReader() {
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
    fun seekBarUsesRealMilliseconds() {
        val a = open(::playing)
        a.playerPanel.showPosition(Timeline(61_500, 213_089, 90_000, seekable = true))
        val bar = a.findViewById<SeekBar>(R.id.sbPosition)
        assertEquals(listOf(213_089, 61_500, 90_000), listOf(bar.max, bar.progress, bar.secondaryProgress))
        assertEquals("3:33", a.findViewById<TextView>(R.id.tvDuration).text.toString())
        assertEquals("1 minuto 1 segundo de 3 minutos 33 segundos", bar.stateDescription.toString())
        a.playerPanel.showPosition(Timeline(0, 100_000, 0, seekable = false))
        assertTrue(bar.max == 100_000 && !bar.isEnabled)
    }

    @Test
    fun gestureAreaFollowsTheScreenReaderAndVolumeKeysAreOfTheSystem() {
        val a = open(::playing)
        val pad = a.findViewById<View>(R.id.gesturePad)
        assertFalse(pad.isShown)
        val reader = shadowOf(a.getSystemService(AccessibilityManager::class.java))
        reader.setTouchExplorationEnabled(true)
        idle()
        assertTrue("turned on with the app open", pad.isShown)
        reader.setTouchExplorationEnabled(false)
        idle()
        assertFalse(pad.isShown)
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)
        assertFalse(a.onKeyDown(down.keyCode, down))
    }

    @Test @Config(qualifiers = "w393dp-h873dp-xxhdpi")
    fun settingsAreSavedAtOnce() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle()
        shot(a, "settings")
        val s = YoutubeLiteApp.instance.settings
        a.findViewById<View>(R.id.swWifiOnly).performClick()
        assertTrue(s.playlistsOnlyOnWifi)
        a.findViewById<View>(R.id.swSpeakerSound).performClick()
        a.findViewById<View>(R.id.rbChannelStable).performClick()
        assertEquals(false to UpdateChannel.STABLE, s.speakerSound to s.updateChannel)
        assertTrue("on until the person turns it off", s.steadyVolume)
        a.findViewById<View>(R.id.swSteadyVolume).performClick()
        assertFalse("songs have video until the person turns it off", s.songsWithoutVideo)
        a.findViewById<View>(R.id.swSongsWithoutVideo).performClick()
        assertTrue(s.songsWithoutVideo)
        assertFalse(s.steadyVolume)
        checkTargets(a.findViewById(R.id.settingsRoot))
        val scroll = a.findViewById<View>(R.id.btnCheckUpdate).let { generateSequence(it) { v -> v.parent as? View }
            .first { v -> v is androidx.core.widget.NestedScrollView } }
        scroll.scrollTo(0, 100_000)
        shot(a, "settings-end")
    }

    @Test
    fun topShowsTheNameOfTheAccount() {
        val a = open { it.copy(connected = true, accountName = "Maria Aparecida de Albuquerque Cavalcanti") }
        val button = a.findViewById<TextView>(R.id.btnConnect)
        assertEquals("Maria Aparecida de Albuquerque Cavalcanti", button.text.toString())
        assertEquals("Conta conectada: Maria Aparecida de Albuquerque Cavalcanti. Toque para desconectar",
            button.contentDescription.toString())
        assertTrue("a long name keeps one row and leaves the title", button.lineCount == 1 &&
            button.left >= a.findViewById<View>(R.id.tvAppTitle).let { it.left + (it as TextView).layout.getLineWidth(0) })
        checkTargets(a.findViewById(R.id.rootContainer))
        shot(a, "account")
        set(a) { it.copy(accountName = "") }
        assertEquals("Conectado", button.text.toString())
        set(a) { it.copy(connected = false) }
        assertEquals("Conectar" to "Conectar conta", button.text.toString() to button.contentDescription.toString())
    }

    @Test
    fun youtubeIsTheFirstChoiceAndTheButtonGoesToYouTubeMusicAndBack() {
        assertEquals(Catalog.YOUTUBE, YoutubeLiteApp.instance.settings.catalog)
        catalog = Catalog.YOUTUBE
        val clip = TrackItem("abcdefghi01", "Um vídeo", "https://x/1", "3:00", "Canal", video = true)
        val a = open { it.copy(tab = AppTab.SHORTS, items = listOf(clip)) }
        val vm = ViewModelProvider(a)[MainViewModel::class.java]
        val row = rowOf(a, "Um vídeo")
        assertEquals("Um vídeo, Vídeo, Canal • 3:00", row.findViewById<View>(R.id.llTrackBody).contentDescription)
        assertFalse("only songs are kept on the phone", row.findViewById<View>(R.id.btnDownloadItem).isShown)
        fun label(id: Int) = a.findViewById<TextView>(id).let { it.contentDescription ?: it.text.ifEmpty { it.hint } }.toString()
        assertEquals("Modo YouTube. Mudar para YouTube Music", label(R.id.btnCatalog))
        assertEquals("Vídeos" to "Buscar vídeo ou playlist", label(R.id.btnTabMusic) to label(R.id.etSearch))
        shot(a, "youtube")

        a.findViewById<View>(R.id.btnCatalog).performClick()
        idle()
        assertEquals("the tab does not exist there", AppTab.HOME, vm.state.value.tab)
        assertEquals("Modo YouTube Music. Mudar para YouTube", label(R.id.btnCatalog))
        assertEquals("Músicas" to "Buscar música ou playlist", label(R.id.btnTabMusic) to label(R.id.etSearch))
        assertEquals("kept for the next time", Catalog.YOUTUBE_MUSIC, YoutubeLiteApp.instance.settings.catalog)
        a.findViewById<View>(R.id.btnCatalog).performClick()
        assertEquals(Catalog.YOUTUBE, vm.state.value.catalog)
    }

    @Test
    fun appOpensInTheListThatWasOpen() {
        val s = YoutubeLiteApp.instance.settings
        s.lastTab = AppTab.SHORTS.name
        s.lastQuery = "gatos"
        catalog = Catalog.YOUTUBE
        val a = open { it }
        val state = ViewModelProvider(a)[MainViewModel::class.java].state.value
        assertEquals(AppTab.SHORTS to "gatos", state.tab to state.query)
        assertEquals("gatos", a.findViewById<TextView>(R.id.etSearch).text.toString())
        catalog = Catalog.YOUTUBE_MUSIC
        val other = open { it }
        assertEquals("Shorts are not there", AppTab.HOME, ViewModelProvider(other)[MainViewModel::class.java].state.value.tab)
    }

    @Test
    fun emptySearchBoxEndsTheSearchWhenChangingTabs() {
        val a = open { it.copy(connected = false, tab = AppTab.MUSIC, query = "rock") }
        val vm = ViewModelProvider(a)[MainViewModel::class.java]
        val box = a.findViewById<TextView>(R.id.etSearch)
        box.text = "rock"
        a.findViewById<View>(R.id.btnTabPlaylists).performClick()
        assertEquals("rock", vm.state.value.query)
        box.text = ""
        a.findViewById<View>(R.id.btnTabMusic).performClick()
        idle()
        assertEquals("" to "Digite o nome da música para buscar", vm.state.value.query to vm.state.value.statusText)
        set(a) { it.copy(connected = true) }
        a.findViewById<View>(R.id.btnTabMusic).performClick()
        assertTrue("with an account, loads instead of asking to type", vm.state.value.loading)
    }

    @Test
    fun downloadedTabListsPlaylistsAndOpensWithoutNetwork() {
        val a = open { it }
        // The simulator gives the view models the application of the first test, not of this one.
        val app = ViewModelProvider(a)[MainViewModel::class.java].getApplication<YoutubeLiteApp>()
        val rock = playlist.copy(channel = "")
        app.library.addToPlaylist(rock, songs)
        songs.take(6).forEach { song ->
            File(YoutubeLiteApp.instance.filesDir, song.id).writeText("x")
            app.library.onDownloaded(song, "content://songs/${song.id}")
        }
        Robolectric.setupContentProvider(SongFiles::class.java, "songs")
        val rows = a.findViewById<RecyclerView>(R.id.rvTracks)
        fun waitFor(count: Int) {
            val limit = System.currentTimeMillis() + 5_000
            while (rows.adapter!!.itemCount != count && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
            val status = a.findViewById<TextView>(R.id.tvStatus).text
            assertEquals("$status, library: ${app.library.page(ListSource(ListSource.Kind.DOWNLOADED)).items}",
                count, rows.adapter!!.itemCount)
        }
        fun body(i: Int) = rows.findViewHolderForAdapterPosition(i)!!.itemView.findViewById<View>(R.id.llTrackBody)
        a.findViewById<View>(R.id.btnTabDownloaded).performClick()
        waitFor(1)
        assertEquals("Rock nacional, Playlist, 6 de 8 músicas", body(0).contentDescription.toString())
        assertEquals("1 playlist baixada", a.findViewById<TextView>(R.id.tvStatus).text.toString())
        shot(a, "downloaded")
        body(0).performClick()
        waitFor(6)
        assertEquals("6 músicas", a.findViewById<TextView>(R.id.tvStatus).text.toString())
        assertTrue(a.findViewById<View>(R.id.btnPlayAll).isShown)
        assertTrue(!a.findViewById<View>(R.id.btnDownloadPlaylist).isShown)
        assertTrue(!rows.findViewHolderForAdapterPosition(0)!!.itemView.findViewById<View>(R.id.btnDownloadItem).isShown)
        shot(a, "downloaded-open")

        fun button(i: Int, id: Int) = rows.findViewHolderForAdapterPosition(i)!!.itemView.findViewById<View>(id)
        assertTrue(!button(0, R.id.btnAddPlaylist).isShown)
        assertEquals("Remover do celular: Música número 1", button(0, R.id.btnRemoveItem).contentDescription)
        fun answer() {
            val limit = System.currentTimeMillis() + 5_000
            while (ShadowDialog.getLatestDialog()?.isShowing != true && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
            (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        }
        button(0, R.id.btnRemoveItem).performClick()
        answer()
        waitFor(5)
        assertTrue("the file is gone", !File(YoutubeLiteApp.instance.filesDir, songs[0].id).exists())
        idle()
        assertEquals("Removida: Música número 1", a.findViewById<TextView>(R.id.tvStatus).text.toString())

        fun choose(option: Int) = (ShadowDialog.getLatestDialog() as AlertDialog).listView.let {
            it.performItemClick(it.getChildAt(option), option, option.toLong()); idle()
        }
        a.findViewById<View>(R.id.btnCollectionOptions).performClick()
        choose(0)
        dialogShot("rename")
        ShadowDialog.getLatestDialog().findViewById<TextView>(R.id.etPlaylistName).let {
            assertEquals("Rock nacional", it.text.toString())
            val save = (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE)
            it.text = "  "
            assertTrue("a blank name cannot be saved", !save.isEnabled)
            it.text = "Para dormir"
            assertTrue(save.isEnabled)
        }
        answer()
        val limit = System.currentTimeMillis() + 5_000
        val name = a.findViewById<TextView>(R.id.tvCollectionTitle)
        while (name.text.toString() != "Para dormir" && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
        assertEquals("Para dormir", name.text.toString())
        a.findViewById<View>(R.id.btnBack).performClick()
        waitFor(1)
        while (!body(0).contentDescription.startsWith("Para dormir") && System.currentTimeMillis() < limit) { Thread.sleep(10); idle() }
        assertEquals("Para dormir, Playlist, 5 de 7 músicas", body(0).contentDescription.toString())
        assertEquals("Opções da playlist: Para dormir", button(0, R.id.btnPlaylistOptions).contentDescription)
        checkTargets(a.findViewById(R.id.rootContainer))

        button(0, R.id.btnPlaylistOptions).performClick()
        dialogShot("options")
        choose(1)
        val asked = ShadowDialog.getLatestDialog()
        val end = System.currentTimeMillis() + 5_000
        while (ShadowDialog.getLatestDialog() === asked && !asked.isShowing && System.currentTimeMillis() < end) { Thread.sleep(10); idle() }
        assertEquals("A playlist Para dormir vai sair do celular. 5 músicas vão ser apagadas.",
            ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString())
        answer()
        waitFor(0)
        idle()
        assertEquals("Playlist removida: Para dormir", a.findViewById<TextView>(R.id.tvStatus).text.toString())
        assertTrue(songs.none { File(YoutubeLiteApp.instance.filesDir, it.id).exists() })
    }

    @Test
    fun downloadedSongPlaysFromTheFile() {
        val asked = mutableListOf<String>()
        val resolver = StreamResolver({ url -> "content://media/1".takeIf { url == songs[0].url } }, { url ->
            asked += url
            ExtractResult(true, "", "https://host/audio", false, emptyMap(), "", 0, "", loudnessDb = 6.8)
        }, { 3.5 })
        fun loudness(song: TrackItem) = resolver.loudnessOf(TrackMediaItems.toMediaItem(song).localConfiguration!!.uri)
        assertEquals("not opened yet", 0.0, loudness(songs[0]), 0.0)
        fun resolve(song: TrackItem) = resolver.resolveDataSpec(
            DataSpec(TrackMediaItems.toMediaItem(song).localConfiguration!!.uri)
        ).uri.toString()
        assertEquals("content://media/1", resolve(songs[0]))
        assertTrue("no request for a song on the phone", asked.isEmpty())
        assertEquals("https://host/audio", resolve(songs[1]))
        assertEquals(listOf(3.5, 6.8), listOf(loudness(songs[0]), loudness(songs[1])))
        assertEquals(0.0, resolver.loudnessOf(null), 0.0)
    }

    @Test
    fun refusedClearerSoundGoesBackToTheUsualOne() {
        val asked = mutableListOf<String>()
        val resolver = StreamResolver({ null }, { url ->
            asked += url
            ExtractResult(true, "", "https://host/aac", false, emptyMap(), "", 0, "", urlAudioHigh = "https://host/opus")
        })
        val uri = TrackMediaItems.toMediaItem(songs[0]).localConfiguration!!.uri
        fun open(position: Long = 0) =
            resolver.resolveDataSpec(DataSpec.Builder().setUri(uri).setPosition(position).build()).uri.toString()
        assertEquals("https://host/opus", open())
        assertEquals("https://host/opus", open(5_000))
        resolver.onRefused(uri)
        assertEquals("https://host/aac", open())
        assertTrue("another address was asked for", "ytl_alt" in asked.last())
        resolver.onPlaying(uri)
        assertEquals("the same file until the end", listOf("https://host/aac", "https://host/aac"), listOf(open(5_000), open()))
    }

    @Test
    fun updateDialogSpeaksEveryTenPercent() {
        val updater = YoutubeLiteApp.instance.updater
        val field = AppUpdater::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val flow = field.get(updater) as MutableStateFlow<UpdateState>
        open(::playing)
        val release = Release("9.0.0", "- Novidade", false, "https://x/a", "https://x/s")
        fun dialog() = ShadowDialog.getLatestDialog()
        fun text(id: Int) = dialog().findViewById<TextView>(id)!!.text.toString()
        flow.value = UpdateState.Available(release.copy(notes = "- Novidade\n".repeat(60))); idle()
        listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL).forEach {
            val button = (dialog() as AlertDialog).getButton(it)
            val seen = Rect()
            assertTrue("${button.text} is cut", button.getLocalVisibleRect(seen) && seen.height() == button.height)
        }
        flow.value = UpdateState.Available(release); idle()
        assertTrue(text(android.R.id.message).contains("Versão nova: 9.0.0") && text(android.R.id.message).contains("Novidade"))
        val spoken = (0..100).map { flow.value = UpdateState.Downloading(release, it * 100_000L, 10_000_000L); idle(); text(R.id.tvUpdateStatus) }
        assertEquals(11, spoken.distinct().size)
        assertEquals("Baixando atualização: 100%", spoken.last())
        assertEquals("100% (10,0 de 10,0 MB)", text(R.id.tvUpdateDetail))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, dialog().findViewById<View>(R.id.tvUpdateDetail)!!.accessibilityLiveRegion)
        flow.value = UpdateState.Idle; idle()
        assertTrue(!dialog().isShowing)
    }
}

/** Stands for the music library of Android. */
class SongFiles : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
        File(context!!.filesDir, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY
    )
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) =
        if (File(context!!.filesDir, uri.lastPathSegment!!).delete()) 1 else 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
}

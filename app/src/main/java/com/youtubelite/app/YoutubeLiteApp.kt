package com.youtubelite.app

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import com.youtubelite.app.data.CookieStorage
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.NativeGateway
import com.youtubelite.app.data.RulesCache
import com.youtubelite.app.data.SearchHistory
import com.youtubelite.app.data.SessionManager
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadEngine
import com.youtubelite.app.download.DownloadService
import com.youtubelite.app.download.DownloadStore
import com.youtubelite.app.download.MediaPublisher
import com.youtubelite.app.download.NetworkMonitor
import com.youtubelite.app.download.PlaylistCollector
import com.youtubelite.app.download.TrackFetcher
import com.youtubelite.app.player.QueueStore
import com.youtubelite.app.session.SessionRenewJob
import com.youtubelite.app.session.WebViewCookieRenewer
import com.youtubelite.app.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Guarda o que precisa viver mais que as telas: sessão, downloads, histórico e fila. */
class YoutubeLiteApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val native = NativeGateway()
    val repo = MediaRepository(native)
    val settings by lazy { AppSettings(getSharedPreferences("settings", MODE_PRIVATE)) }
    val session by lazy { SessionManager(repo, CookieStorage(this), WebViewCookieRenewer(this)) }
    val downloads by lazy {
        val dir = File(filesDir, "downloads")
        DownloadEngine(
            scope = appScope,
            fetcher = TrackFetcher(repo::extractDirectUrl, MediaPublisher(this) { settings.downloadFolder }, dir),
            store = DownloadStore(File(dir, "queue.json")),
            network = NetworkMonitor(this).state,
            parallel = { settings.parallelDownloads },
            wifiOnly = { settings.playlistsOnlyOnWifi },
            onWork = { DownloadService.run(this) }
        )
    }
    val queueStore by lazy { QueueStore(this) }
    val searchHistory by lazy {
        val prefs = getSharedPreferences("search_history", MODE_PRIVATE)
        SearchHistory(
            read = { prefs.getString("entries", "").orEmpty() },
            write = { prefs.edit().putString("entries", it).apply() }
        )
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        RulesCache.dropIfAppChanged(filesDir, packageManager.getPackageInfo(packageName, 0).longVersionCode)
        native.init(filesDir.absolutePath, Locale.getDefault().toLanguageTag())
        session.restore()
        if (session.isConnected) SessionRenewJob.schedule(this)
    }

    /** Baixa todas as páginas da playlist; continua mesmo se a tela for fechada. */
    fun downloadPlaylist(playlist: TrackItem, onDone: (PlaylistCollector.Result) -> Unit) {
        appScope.launch {
            val collector = PlaylistCollector({ source, cursor ->
                withContext(Dispatchers.IO) { session.loadPage(source, cursor) }
            })
            val id = playlist.browseId.ifBlank { playlist.id }
            val result = collector.collect(id) { downloads.enqueue(it, fromPlaylist = true) }
            withContext(Dispatchers.Main) { onDone(result) }
        }
    }

    fun onConnected() = SessionRenewJob.schedule(this)

    fun disconnect() {
        SessionRenewJob.cancel(this)
        session.disconnect()
        // Sem isto, a renovação silenciosa conectaria a conta de novo.
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
    }

    companion object {
        /** Para os poucos pontos em que o Android não entrega um contexto. */
        lateinit var instance: YoutubeLiteApp
            private set

        fun from(context: Context) = context.applicationContext as YoutubeLiteApp
    }
}

package com.youtubelite.app

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.youtubelite.app.data.AccountReader
import com.youtubelite.app.data.CookieStorage
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.NativeGateway
import com.youtubelite.app.data.RulesCache
import com.youtubelite.app.data.SearchHistory
import com.youtubelite.app.data.SearchPage
import com.youtubelite.app.data.SessionManager
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.download.DownloadEngine
import com.youtubelite.app.download.DownloadService
import com.youtubelite.app.download.DownloadStore
import com.youtubelite.app.download.MediaPublisher
import com.youtubelite.app.download.NetworkMonitor
import com.youtubelite.app.download.PlaylistCollector
import com.youtubelite.app.download.TrackFetcher
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.library.PhoneFiles
import com.youtubelite.app.player.QueueStore
import com.youtubelite.app.session.SessionRenewJob
import com.youtubelite.app.session.WebViewCookieRenewer
import com.youtubelite.app.settings.AppSettings
import com.youtubelite.app.update.ApkInstaller
import com.youtubelite.app.update.ApkVerifier
import com.youtubelite.app.update.AppUpdater
import com.youtubelite.app.update.GitHubReleases
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Holds what must outlive the screens: session, downloads, library, history, queue and updates. */
class YoutubeLiteApp : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val native = NativeGateway()
    val repo = MediaRepository(native)
    val settings by lazy { AppSettings(getSharedPreferences("settings", MODE_PRIVATE)) }
    val session by lazy { SessionManager(repo, CookieStorage(this), WebViewCookieRenewer(this), AccountReader()) }
    val library by lazy {
        val files = PhoneFiles(this)
        DownloadLibrary(File(filesDir, "library.json"), files::exists, files::downloadedByOlderVersions, files::delete)
    }
    val updater by lazy {
        AppUpdater(
            scope = appScope,
            currentVersion = BuildConfig.VERSION_NAME,
            source = GitHubReleases(BuildConfig.UPDATE_REPOSITORY),
            settings = settings,
            dir = File(filesDir, "update"),
            verifier = ApkVerifier(this),
            installer = ApkInstaller(this)
        )
    }
    val downloads by lazy {
        val dir = File(filesDir, "downloads")
        DownloadEngine(
            scope = appScope,
            fetcher = TrackFetcher(
                repo::extractDirectUrl, MediaPublisher(this) { settings.downloadFolder }, dir,
                onPublished = library::onDownloaded
            ),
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

    /** What is on the phone answers without network or account; the rest comes from the server. */
    suspend fun loadPage(source: ListSource, cursor: String): SearchPage =
        if (source.kind == ListSource.Kind.DOWNLOADED) library.page(source) else session.loadPage(source, cursor)

    /** Queues what is not on the phone yet; [playlist] is where the songs were chosen, if in one. */
    fun download(tracks: List<TrackItem>, playlist: TrackItem?, onQueued: (Int) -> Unit) {
        appScope.launch {
            val queued = withContext(Dispatchers.IO) { queueMissing(tracks, playlist) }
            withContext(Dispatchers.Main) { onQueued(queued) }
        }
    }

    private fun queueMissing(tracks: List<TrackItem>, playlist: TrackItem?): Int {
        if (playlist != null) library.addToPlaylist(playlist, tracks)
        return downloads.enqueue(tracks.filter { library.localUri(it.url) == null }, fromPlaylist = playlist != null)
    }

    /** Downloads every page of the playlist; goes on even if the screen is closed. */
    fun downloadPlaylist(playlist: TrackItem, onDone: (result: PlaylistCollector.Result, queued: Int) -> Unit) {
        appScope.launch {
            val collector = PlaylistCollector({ source, cursor ->
                withContext(Dispatchers.IO) { session.loadPage(source, cursor) }
            })
            val id = playlist.browseId.ifBlank { playlist.id }
            var queued = 0
            val result = collector.collect(id) { tracks ->
                queued += withContext(Dispatchers.IO) { queueMissing(tracks, playlist) }
            }
            withContext(Dispatchers.Main) { onDone(result, queued) }
        }
    }

    /** YouTube lets covers be kept for two hours only; kept longer, they also show up offline. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this).respectCacheHeaders(false).build()

    fun onConnected() = SessionRenewJob.schedule(this)

    fun disconnect() {
        SessionRenewJob.cancel(this)
        session.disconnect()
        // Without this, the silent renewal would connect the account again.
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
    }

    companion object {
        /** For the few places where Android does not provide a context. */
        lateinit var instance: YoutubeLiteApp
            private set

        fun from(context: Context) = context.applicationContext as YoutubeLiteApp
    }
}

package com.youtubelite.app

import android.content.Context
import com.youtubelite.app.settings.AppSettings
import com.youtubelite.app.update.AppUpdater
import com.youtubelite.app.update.Checksums
import com.youtubelite.app.update.GitHubReleases
import com.youtubelite.app.update.Release
import com.youtubelite.app.update.SemVer
import com.youtubelite.app.update.UpdateChannel
import com.youtubelite.app.update.UpdateInstaller
import com.youtubelite.app.update.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Imitates GitHub: fixed answers by path, `Range`, and one dropped connection on request. */
private class FakeGitHub {
    private val socket = ServerSocket(0)
    val base = "http://127.0.0.1:${socket.localPort}"
    val files = HashMap<String, ByteArray>()
    val asked = CopyOnWriteArrayList<String>()
    @Volatile var dropAfter = -1

    init {
        thread(isDaemon = true) {
            while (true) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use(::serve) } }
            }
        }
    }

    private fun serve(c: Socket) {
        val lines = generateSequence(c.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        val path = lines[0].split(' ')[1].substringBefore('?')
        val range = lines.find { it.startsWith("Range:") }?.substringAfter("bytes=")
        asked += path + (range?.let { " " + it.substringBefore('-') } ?: "")
        val body = files[path]
        val out = c.getOutputStream()
        if (body == null) {
            out.write("HTTP/1.1 404 X\r\nContent-Length: 0\r\n\r\n".toByteArray())
        } else if (range == null) {
            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body)
        } else {
            val from = range.substringBefore('-').toInt()
            if (from >= body.size) {
                out.write("HTTP/1.1 416 X\r\nContent-Range: bytes */${body.size}\r\nContent-Length: 0\r\n\r\n".toByteArray())
            } else {
                out.write(("HTTP/1.1 206 X\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}\r\n" +
                    "Content-Length: ${body.size - from}\r\n\r\n").toByteArray())
                val cut = dropAfter
                dropAfter = -1
                out.write(body, from, if (cut >= 0) cut else body.size - from)
            }
        }
        out.flush()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = FakeGitHub()
    private val apk = ByteArray(200_000) { (it * 7 % 253).toByte() }
    private val installed = CopyOnWriteArrayList<ByteArray>()
    private var allowed = true
    private var trusted = true
    private lateinit var settings: AppSettings

    @Before
    fun prepare() {
        settings = AppSettings(YoutubeLiteApp.instance.getSharedPreferences("update_test", Context.MODE_PRIVATE), "x")
        publish("1.5.0")
    }

    @After fun end() = scope.cancel()

    private fun publish(vararg versions: String, sumsVersion: String = versions.last(), content: ByteArray = apk) {
        val hash = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        server.files["/repos/me/app/releases"] = versions.joinToString(",", "[", "]") { v ->
            """{"tag_name":"v$v","draft":false,"prerelease":${'-' in v},"body":"## [$v]\n\n### Novo\n\n- **Aba** Baixadas",
              "assets":[{"name":"KodoMusic.apk","browser_download_url":"${server.base}/apk"},
                        {"name":"SHA256SUMS","browser_download_url":"${server.base}/sums"}]}"""
        }.toByteArray()
        server.files["/apk"] = content
        server.files["/sums"] = "# KodoMusic $sumsVersion\n$hash  KodoMusic.apk\n".toByteArray()
    }

    private fun updater(current: String = "1.4.0") = AppUpdater(
        scope, current, GitHubReleases("me/app", server.base, server.base), settings, File(tmp.root, "update"),
        verifier = { trusted },
        installer = object : UpdateInstaller {
            override val isAllowed get() = allowed
            override fun install(apk: File) { installed += apk.readBytes() }
        },
        retryDelayMs = { 5L }
    )

    private inline fun <reified T : UpdateState> AppUpdater.await(): T {
        val limit = System.currentTimeMillis() + 5_000
        while (state.value !is T) {
            if (System.currentTimeMillis() > limit) fail("expected ${T::class.simpleName}, was ${state.value}")
            Thread.sleep(5)
        }
        return state.value as T
    }

    private fun until(ok: () -> Boolean) {
        val limit = System.currentTimeMillis() + 5_000
        while (!ok()) { if (System.currentTimeMillis() > limit) fail("timeout"); Thread.sleep(5) }
    }

    @Test
    fun versionsFollowSemanticOrder() {
        val ordered = listOf("1.4.0-alpha.2", "1.4.0-alpha.10", "1.4.0", "1.4.1", "1.10.0", "2.0.0").map { SemVer.parse(it)!! }
        assertEquals(ordered, ordered.shuffled().sorted())
        listOf("", "native-libs", "1.2.x", "v").forEach { assertEquals(null, SemVer.parse(it)) }
    }

    @Test
    fun testChannelIsTheDefaultAndTheChoiceIsKept() {
        assertEquals(UpdateChannel.ALPHA, settings.updateChannel)
        publish("1.5.0", "1.6.0-alpha.1")
        val u = updater()
        u.check(manual = true)
        assertEquals("1.6.0-alpha.1", u.await<UpdateState.Available>().release.version)
        settings.updateChannel = UpdateChannel.STABLE
        Thread.sleep(20)
        val stable = updater()
        stable.check(manual = true)
        assertEquals("1.5.0", stable.await<UpdateState.Available>().release.version)
    }

    @Test
    fun channelChoosesTheReleaseAndNotesArePlain() {
        publish("1.5.0", "1.6.0-alpha.1", "1.4.9")
        val all = Release.parseAll(String(server.files.getValue("/repos/me/app/releases")))
        assertEquals("1.5.0", Release.newest(all, UpdateChannel.STABLE)!!.version)
        assertEquals("1.6.0-alpha.1", Release.newest(all, UpdateChannel.ALPHA)!!.version)
        assertEquals("Novo\n\n- Aba Baixadas", all.first().notes)
        assertTrue(Release.parseAll("""[{"tag_name":"native-libs"},{"tag_name":"v9.0.0","draft":true}]""").isEmpty())
        assertEquals("", Checksums.parse("<html>").version)
    }

    @Test
    fun downloadsWithProgressResumesAndInstalls() {
        server.dropAfter = 120_000
        val u = updater()
        u.check(manual = true)
        val release = u.await<UpdateState.Available>().release
        u.download(release)
        until { installed.isNotEmpty() }
        assertArrayEquals(apk, installed.single())
        assertTrue("continued from the drop: ${server.asked}", "/apk 120000" in server.asked)
        assertEquals(60, UpdateState.Downloading(release, 120_000, 200_000).percent)
        assertEquals(0, UpdateState.Downloading(release).percent)
        u.onInstallResult(canceled = true)
        assertEquals("Atualização cancelada", u.await<UpdateState.Message>().text)
    }

    @Test
    fun wrongFileNeverReachesTheInstaller() {
        fun refused() {
            val u = updater()
            u.check(manual = true)
            u.download(u.await<UpdateState.Available>().release)
            assertTrue(u.await<UpdateState.Message>().text.contains("não é uma versão oficial"))
            assertTrue(File(tmp.root, "update").listFiles()!!.isEmpty())
        }
        publish("1.5.0", content = apk.copyOf().also { it[5] = 1 })
        refused()
        publish("1.5.0", sumsVersion = "1.4.0") // an old list offered as a new version
        refused()
        publish("1.5.0")
        trusted = false // another signing key
        refused()
        assertTrue(installed.isEmpty())
    }

    @Test
    fun quietCheckOnlySpeaksWhenThereIsSomethingNew() {
        val current = updater("1.5.0")
        current.check(manual = false)
        until { settings.lastUpdateCheckMs > 0 }
        assertEquals(UpdateState.Idle, current.state.value)
        val requests = server.asked.size
        updater().checkQuietly()
        Thread.sleep(50)
        assertEquals("checked a moment ago", requests, server.asked.size)

        settings.lastUpdateCheckMs = 0
        val u = updater()
        u.checkQuietly()
        u.skip(u.await<UpdateState.Available>().release)
        settings.lastUpdateCheckMs = 0
        Thread.sleep(20)
        u.checkQuietly()
        until { settings.lastUpdateCheckMs > 0 }
        assertEquals(UpdateState.Idle, u.state.value)

        server.files.clear() // the repository does not exist yet
        until { u.check(manual = true); u.state.value is UpdateState.Message }
        assertTrue((u.state.value as UpdateState.Message).text.startsWith("Não foi possível verificar"))
    }

    @Test
    fun permissionIsAskedBeforeDownloading() {
        allowed = false
        val u = updater()
        u.check(manual = true)
        u.download(u.await<UpdateState.Available>().release)
        val release = u.await<UpdateState.NeedsPermission>().release
        assertTrue(server.asked.none { it.startsWith("/apk") })
        allowed = true
        Thread.sleep(20)
        u.download(release)
        until { installed.isNotEmpty() }
    }

    /** GitHub refuses the API when many people share the internet address. */
    @Test
    fun feedOfTheSiteReplacesARefusedApi() {
        server.files.remove("/repos/me/app/releases")
        fun entry(tag: String, notes: String) = "<entry><id>tag:github.com,2008:Repository/1/$tag</id>" +
            "<title>Kodo Music</title><content type=\"html\">$notes</content></entry>"
        server.files["/me/app/releases.atom"] = ("<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
            entry("v1.6.0-alpha.1", "") +
            entry("v1.5.0", "&lt;h2&gt;[1.5.0]&lt;/h2&gt;\n&lt;h3&gt;Novo&lt;/h3&gt;\n&lt;ul&gt;&lt;li&gt;Som &amp;amp; voz&lt;/li&gt;&lt;/ul&gt;") +
            entry("native-libs", "") + "</feed>").toByteArray()
        server.files["/me/app/releases/download/v1.5.0/KodoMusic.apk"] = server.files.getValue("/apk")
        server.files["/me/app/releases/download/v1.5.0/SHA256SUMS"] = server.files.getValue("/sums")
        settings.updateChannel = UpdateChannel.STABLE
        val u = updater()
        u.check(manual = true)
        val release = u.await<UpdateState.Available>().release
        assertEquals("1.5.0" to "Novo\n- Som & voz", release.version to release.notes)
        u.download(release)
        until { installed.isNotEmpty() }
        assertArrayEquals(apk, installed.single())

        server.files["/me/app/releases.atom"] = "<html>".toByteArray()
        val broken = updater()
        broken.check(manual = true)
        assertTrue(broken.await<UpdateState.Message>().text.startsWith("Não foi possível verificar"))
    }
}

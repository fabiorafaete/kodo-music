package com.youtubelite.app

import com.youtubelite.app.data.CookieCodec
import com.youtubelite.app.data.ListSource
import com.youtubelite.app.data.MediaRepository
import com.youtubelite.app.data.SessionManager
import com.youtubelite.app.data.SessionStore
import com.youtubelite.app.session.YouTubeCookies
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val LOGIN = "SAPISID=a1; SID=s1; SIDCC=c1"

private class MemoryStore(var cookies: String = "") : SessionStore {
    override fun save(cookies: String) { this.cookies = cookies }
    override fun load() = cookies
    override fun clear() { cookies = ""; lastRenewalMs = 0; accountName = "" }
    override var accountName = ""
    override var lastRenewalMs = 0L
}

/** Imitates the in-memory cookies of the native library. */
private class JarBridge : FakeBridge() {
    val jar = sortedMapOf<String, String>()
    var refuseUntilSidIs: String? = null

    override fun setCookies(platform: String, rawCookies: String): Int {
        jar += CookieCodec.parseHeader(rawCookies)
        return jar.size
    }

    override fun clearCookies(platform: String): Int { jar.clear(); return 0 }
    override fun getCookies(platform: String) = jar.entries.joinToString("") { "${it.key}\t${it.value}\n" }
    override fun ytFeed(feed: String, cursor: String): String =
        if (refuseUntilSidIs != null && jar["SID"] != refuseUntilSidIs) {
            """{"ok":false,"errorCode":10,"error":"session expired"}"""
        } else super.ytFeed(feed, cursor)
}

class SessionTest {
    private val store = MemoryStore()
    private val bridge = JarBridge()
    private var fresh = ""
    private var renewals = 0
    private var now = 1_000_000_000L
    private val session = SessionManager(MediaRepository(bridge), store, {
        renewals++
        delay(10)
        fresh
    }, { askedName(it) }, { now++ })
    private var askedName: (String) -> String = { "" }

    @Test
    fun accountNameIsKeptAndLeavesWithTheAccount() {
        assertEquals("not connected", "", session.refreshAccountName())
        session.connect(LOGIN)
        askedName = { "Ana Lima" }
        assertEquals("Ana Lima", session.refreshAccountName())
        askedName = { "" } // no network
        assertEquals("Ana Lima", session.refreshAccountName())
        session.connect("SAPISID=a2; SID=s2")
        assertEquals("another account", "", session.accountName)
        askedName = { session.disconnect(); "Ana Lima" }
        assertEquals("disconnected while asking", "", session.refreshAccountName())
        assertEquals("", session.accountName)
    }

    @Test
    fun sessionComesBackAfterRestart() {
        assertTrue(session.connect(LOGIN))
        bridge.jar.clear() // the process died
        session.restore()
        assertEquals("s1", bridge.jar["SID"])
    }

    @Test
    fun incompleteLoginKeepsTheCurrentSession() {
        session.connect(LOGIN)
        assertFalse(session.connect("SAPISID=novo; PREF=x"))
        assertEquals("a1", bridge.jar["SAPISID"])
        assertEquals(LOGIN, store.cookies)
    }

    @Test
    fun keepsCookiesRotatedByTheServer() {
        session.connect(LOGIN)
        bridge.jar["SIDCC"] = "c2"
        session.persistRotated()
        assertEquals("c2", CookieCodec.parseHeader(store.cookies)["SIDCC"])
    }

    @Test
    fun lateAnswerDoesNotReconnect() {
        session.connect(LOGIN)
        session.disconnect()
        bridge.setCookies("youtube", LOGIN)
        session.persistRotated()
        assertEquals("", store.cookies)
    }

    @Test
    fun expiredSessionRenewsSilentlyAndRepeatsTheRequest() = runTest {
        session.connect(LOGIN)
        bridge.refuseUntilSidIs = "s2"
        fresh = "SAPISID=a2; SID=s2"
        val page = session.loadPage(ListSource(ListSource.Kind.LIKED), "")
        assertTrue(page.ok)
        assertEquals(1, renewals)
        assertEquals("s2", CookieCodec.parseHeader(store.cookies)["SID"])
    }

    @Test
    fun failedRenewalKeepsTheSessionAndReports() = runTest {
        session.connect(LOGIN)
        bridge.refuseUntilSidIs = "s2"
        val page = session.loadPage(ListSource(ListSource.Kind.LIKED), "")
        assertTrue(page.needsLogin)
        assertEquals(LOGIN, store.cookies)
    }

    @Test
    fun simultaneousRequestsRenewOnce() = runTest {
        session.connect(LOGIN)
        fresh = "SAPISID=a2; SID=s2"
        assertEquals(listOf(true, true, true), List(3) { async { session.renew() } }.awaitAll())
        assertEquals(1, renewals)
    }

    @Test
    fun renewsOnlyAfterTheInterval() = runTest {
        session.connect(LOGIN)
        fresh = "SAPISID=a2; SID=s2"
        assertFalse(session.renewIfStale())
        now += SessionManager.RENEW_INTERVAL_MS
        assertTrue(session.renewIfStale())
    }

    @Test
    fun withoutAccountNothingOpens() = runTest {
        assertFalse(session.renew())
        assertEquals(0, renewals)
    }

    @Test
    fun cookiesAreUniqueAndMayContainEquals() {
        assertEquals("a=2; b=x==", CookieCodec.merge("a=1; b=x==", " a=2 ;; =z; c="))
        assertFalse(CookieCodec.hasLogin("SAPISID=1")) // "SAPISID=" contains "SID=", but it is not the SID
        assertTrue(CookieCodec.hasLogin("__Secure-3PAPISID=1; __Secure-3PSID=2"))
    }

    @Test
    fun onlyAYouTubePageEndsTheLogin() {
        assertTrue(YouTubeCookies.isYouTubePage("https://m.youtube.com/?app=m#x"))
        for (u in listOf(
            null, "", "https://accounts.google.com/x?continue=https://www.youtube.com/",
            "https://accounts.youtube.com/accounts/SetSID", "https://youtube.com.exemplo.net/", "http://www.youtube.com/"
        )) assertFalse("$u", YouTubeCookies.isYouTubePage(u))
    }
}

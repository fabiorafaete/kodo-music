package com.youtubelite.app.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Tells whose session it is; returns empty if it cannot. */
fun interface AccountNames {
    fun nameOf(cookies: String): String
}

/**
 * Asks YouTube Music for its account menu, where the name of the account is. The native library does not have this
 * request. The cookies go only to YouTube, over HTTPS.
 */
class AccountReader(
    private val baseUrl: String = ORIGIN,
    private val now: () -> Long = System::currentTimeMillis
) : AccountNames {

    override fun nameOf(cookies: String): String = try {
        parseName(request(cookies))
    } catch (_: IOException) {
        ""
    }

    private fun request(cookies: String): String {
        val conn = URL("$baseUrl/youtubei/v1/account/account_menu?prettyPrint=false").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false // the cookies must not follow to another address
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Goog-AuthUser", "0")
            conn.setRequestProperty("Cookie", cookies)
            conn.setRequestProperty("Authorization", authorization(cookies, now() / 1000))
            conn.outputStream.use { it.write(body(now()).toByteArray()) }
            if (conn.responseCode != 200) throw IOException("account menu answered ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val ORIGIN = "https://music.youtube.com"
        private const val TIMEOUT_MS = 12_000
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun parseName(json: String): String = try {
            find(JSONObject(json), "activeAccountHeaderRenderer")?.optJSONObject("accountName")?.let(::textOf).orEmpty()
        } catch (_: JSONException) {
            ""
        }

        /** The signature that the page itself sends: proves that the cookies are ours without repeating them. */
        fun authorization(cookies: String, seconds: Long): String {
            val all = CookieCodec.parseHeader(cookies)
            val key = all["SAPISID"] ?: all["__Secure-3PAPISID"].orEmpty()
            val hash = MessageDigest.getInstance("SHA-1").digest("$seconds $key $ORIGIN".toByteArray())
            return "SAPISIDHASH ${seconds}_" + hash.joinToString("") { "%02x".format(it) }
        }

        private fun body(nowMs: Long): String {
            val day = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(nowMs))
            val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.$day.01.00")
            return JSONObject().put("context", JSONObject().put("client", client)).toString()
        }

        private fun textOf(text: JSONObject): String {
            val runs = text.optJSONArray("runs") ?: return text.optString("simpleText").trim()
            return (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") }.trim()
        }

        /** The place of the header changes between versions of the page; its name does not. */
        private fun find(node: Any?, name: String): JSONObject? = when (node) {
            is JSONObject -> node.optJSONObject(name) ?: node.keys().asSequence().firstNotNullOfOrNull { find(node.opt(it), name) }
            is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { find(node.opt(it), name) }
            else -> null
        }
    }
}

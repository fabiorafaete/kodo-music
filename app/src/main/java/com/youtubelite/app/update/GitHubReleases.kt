package com.youtubelite.app.update

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Release(
    /** Without the `v` of the tag. */
    val version: String,
    val notes: String,
    val preRelease: Boolean,
    val apkUrl: String,
    val checksumsUrl: String
) {
    /** False while the files of the release are still being sent. */
    val isComplete: Boolean get() = apkUrl.isNotBlank() && checksumsUrl.isNotBlank()

    companion object {
        const val APK_NAME = "KodoMusic.apk"
        const val CHECKSUMS_NAME = "SHA256SUMS"

        /** Drafts and tags that are not versions are left out. */
        fun parseAll(json: String): List<Release> {
            val all = JSONArray(json)
            return (0 until all.length()).map(all::getJSONObject).mapNotNull { j ->
                val version = SemVer.parse(j.optString("tag_name"))
                if (version == null || j.optBoolean("draft")) return@mapNotNull null
                val assets = j.optJSONArray("assets") ?: JSONArray()
                val urls = (0 until assets.length()).map(assets::getJSONObject)
                    .associate { it.optString("name") to it.optString("browser_download_url") }
                Release(
                    version = j.getString("tag_name").removePrefix("v"),
                    notes = plainNotes(j.optString("body")),
                    preRelease = j.optBoolean("prerelease") || version.isPreRelease,
                    apkUrl = urls[APK_NAME].orEmpty(),
                    checksumsUrl = urls[CHECKSUMS_NAME].orEmpty()
                )
            }
        }

        /** The highest version, not the last published: a fix for 1.0 may come out after 1.1. */
        fun newest(releases: List<Release>, channel: UpdateChannel): Release? = releases
            .filter { channel == UpdateChannel.ALPHA || !it.preRelease }
            .maxByOrNull { SemVer.parse(it.version)!! }

        /** The notes are Markdown; a dialog (and a screen reader) needs plain sentences. */
        private fun plainNotes(markdown: String): String = markdown.lines()
            .filterNot { it.startsWith("## ") }
            .joinToString("\n") { it.trimStart('#', ' ').replace("**", "").replace("`", "") }
            .replace(Regex("\n{3,}"), "\n\n").trim()
    }
}

/** Reads the published releases. Public repository: no token, and none may ever be put in the app. */
class GitHubReleases(
    private val repository: String,
    private val apiUrl: String = "https://api.github.com",
    private val webUrl: String = "https://github.com"
) {

    /**
     * Without a token, the API answers 60 times an hour for each internet address, and mobile operators give the same
     * address to many people. The feed of the site has the same versions without that limit.
     */
    @Throws(IOException::class)
    fun list(): List<Release> = try {
        Release.parseAll(get("$apiUrl/repos/$repository/releases?per_page=30", "application/vnd.github+json"))
    } catch (_: IOException) {
        val site = "$webUrl/$repository/releases"
        ReleaseFeed.parse(get("$site.atom", "application/atom+xml"), "$site/download")
    }

    @Throws(IOException::class)
    fun text(url: String): String = get(url, "text/plain, */*")

    private fun get(url: String, accept: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", "KodoMusic")
            if (conn.responseCode != 200) throw IOException("GitHub answered ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 12_000
    }
}

/** `SHA256SUMS`: the first line is `# KodoMusic 1.0.0`, the others are `hash  file`. */
data class Checksums(val version: String, val hashes: Map<String, String>) {
    companion object {
        fun parse(text: String): Checksums {
            val lines = text.lines().map { it.trim().split(Regex("\\s+")) }
            return Checksums(
                version = lines.firstOrNull { it.size == 3 && it[0] == "#" && it[1] == "KodoMusic" }?.get(2).orEmpty(),
                hashes = lines.filter { it.size == 2 && it[0].matches(Regex("[0-9a-fA-F]{64}")) }
                    .associate { it[1].removePrefix("*") to it[0].lowercase() }
            )
        }
    }
}

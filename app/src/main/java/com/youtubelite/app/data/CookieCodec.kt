package com.youtubelite.app.data

/** Converts cookies between the HTTP header ("a=1; b=2") and the native library format ("a\t1\n"). */
object CookieCodec {

    fun parseHeader(header: String): Map<String, String> = parse(header.split(';'), '=')

    fun parseNativeDump(dump: String): Map<String, String> = parse(dump.lines(), '\t')

    /** Joins headers without repeated names; the last value wins. */
    fun merge(vararg headers: String): String =
        toHeader(headers.fold(emptyMap()) { acc, h -> acc + parseHeader(h) })

    fun toHeader(cookies: Map<String, String>): String =
        cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }

    /** The cookies the native library needs to sign its requests. */
    fun hasLogin(cookies: Map<String, String>): Boolean =
        ("SAPISID" in cookies || "__Secure-3PAPISID" in cookies) &&
            ("SID" in cookies || "__Secure-3PSID" in cookies)

    fun hasLogin(header: String): Boolean = hasLogin(parseHeader(header))

    /** Stays the same while the account is the same; the other cookies change all the time. */
    fun accountKey(header: String): String =
        parseHeader(header).let { it["SAPISID"] ?: it["__Secure-3PAPISID"].orEmpty() }

    private fun parse(parts: List<String>, separator: Char): Map<String, String> = buildMap {
        for (part in parts) {
            val at = part.indexOf(separator)
            if (at <= 0) continue
            val name = part.substring(0, at).trim()
            val value = part.substring(at + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) put(name, value)
        }
    }
}

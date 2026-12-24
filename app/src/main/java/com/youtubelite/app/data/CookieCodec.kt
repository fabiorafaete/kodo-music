package com.youtubelite.app.data

/** Converte cookies entre o cabeçalho HTTP ("a=1; b=2") e o formato da biblioteca nativa ("a\t1\n"). */
object CookieCodec {

    fun parseHeader(header: String): Map<String, String> = parse(header.split(';'), '=')

    fun parseNativeDump(dump: String): Map<String, String> = parse(dump.lines(), '\t')

    /** Junta cabeçalhos sem repetir nomes; o último valor vale. */
    fun merge(vararg headers: String): String =
        toHeader(headers.fold(emptyMap()) { acc, h -> acc + parseHeader(h) })

    fun toHeader(cookies: Map<String, String>): String =
        cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }

    /** Os mesmos cookies que a biblioteca nativa exige para assinar os pedidos. */
    fun hasLogin(cookies: Map<String, String>): Boolean =
        ("SAPISID" in cookies || "__Secure-3PAPISID" in cookies) &&
            ("SID" in cookies || "__Secure-3PSID" in cookies)

    fun hasLogin(header: String): Boolean = hasLogin(parseHeader(header))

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

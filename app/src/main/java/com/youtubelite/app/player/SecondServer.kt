package com.youtubelite.app.player

import android.net.Uri

/**
 * The address of a song names two groups of servers (`mn`) and the number to use in the second one (`fvip`). Both have
 * the same file. Asking the native library again does not help: it always gets the first server, the nearest one.
 */
object SecondServer {
    private const val DOMAIN = ".googlevideo.com"
    private val GROUP = Regex("sn-[a-z0-9-]+")
    private val NUMBER = Regex("[0-9]{1,3}")

    /** The same song in the other server; null when the address does not name one. */
    fun of(address: Uri): Uri? {
        val host = address.host ?: return null
        if (!host.endsWith(DOMAIN)) return null
        val group = address.getQueryParameter("mn")?.split(',')?.getOrNull(1)?.takeIf(GROUP::matches) ?: return null
        val number = address.getQueryParameter("fvip")?.takeIf(NUMBER::matches) ?: return null
        val other = "rr$number---$group$DOMAIN"
        return if (other == host) null else address.buildUpon().encodedAuthority(other).build()
    }
}

package com.youtubelite.app.data

import java.io.File

/**
 * The library keeps the downloaded rules and prefers them to the built-in ones when their version is the
 * same or higher, with the old update address. After an app update, the new built-in ones must win.
 */
object RulesCache {
    fun dropIfAppChanged(dir: File, appVersion: Long) {
        val mark = File(dir, "rules_app_version")
        val current = appVersion.toString()
        if (runCatching { mark.readText() }.getOrNull() == current) return
        File(dir, "rules.json").delete()
        File(dir, "rules_meta.json").delete()
        runCatching { mark.writeText(current) }
    }
}

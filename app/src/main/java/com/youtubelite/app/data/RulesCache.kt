package com.youtubelite.app.data

import java.io.File

/**
 * A biblioteca guarda as regras baixadas e as prefere às embutidas quando a versão é igual ou maior,
 * junto com o endereço de atualização antigo. Depois de atualizar o app, valem as embutidas novas.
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

package org.lsposed.lspatch.config

import java.io.File
import org.lsposed.lspatch.lspApp

/**
 * Persists the latest real in-process self-test JSON report posted by a patched app
 * to ManagerConfigProvider ("reportSelfTest").
 */
object AppSelfTestStore {

    private fun dir(): File {
        val d = File(lspApp.filesDir, "app_selftests")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun fileFor(packageName: String): File {
        val safe = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(dir(), "$safe.json")
    }

    fun getJson(packageName: String): String? {
        val f = fileFor(packageName)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun putJson(packageName: String, json: String) {
        if (json.isBlank()) return
        runCatching { fileFor(packageName).writeText(json) }
    }

    fun lastUpdatedMillis(packageName: String): Long {
        val f = fileFor(packageName)
        return if (f.exists()) f.lastModified() else 0L
    }
}

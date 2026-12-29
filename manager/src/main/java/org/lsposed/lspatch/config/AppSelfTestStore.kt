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

    fun formatAsText(packageName: String, json: String): String {
        return runCatching {
            val root = org.json.JSONObject(json)
            val sb = StringBuilder()
            sb.appendLine("LSPatch Runtime Verification Log")
            sb.appendLine("Package: $packageName")
            sb.appendLine("PID: ${root.optInt("pid")} | API: ${root.optInt("api")} | Source: ${root.optString("source")}")
            sb.appendLine("Time: ${root.optString("time")}")
            sb.appendLine()
            val checks = root.optJSONArray("checks")
            if (checks != null) {
                for (i in 0 until checks.length()) {
                    val c = checks.optJSONObject(i) ?: continue
                    val section = c.optString("section")
                    val status = c.optString("status")
                    val name = c.optString("name")
                    val detail = c.optString("detail")
                    val expected = c.optString("expected")
                    val actual = c.optString("actual")
                    sb.appendLine("[$section] [$status] $name: $detail")
                    if (expected.isNotEmpty() || actual.isNotEmpty()) {
                        sb.appendLine("    expected=$expected | actual=$actual")
                    }
                }
            }
            sb.toString()
        }.getOrElse { json }
    }
}

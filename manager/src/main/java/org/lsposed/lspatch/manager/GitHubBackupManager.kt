package org.lsposed.lspatch.manager

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.lsposed.lspatch.lspApp
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class GitHubBackupEntry(
    val assetId: Long,
    val name: String,
    val sizeBytes: Long,
    val updatedAt: String,
)

/**
 * Stores per-app backup archives in a single private GitHub repository using one Release
 * per package name (`pkg-<packageName>`) and backup `.zip` files as Release assets (up to 2 GB).
 */
object GitHubBackupManager {
    private const val PREFS = "lspatch_github_backup"
    private const val LEGACY_FOLDERSYNC_PREFS = "lspatch_foldersync"
    private const val KEY_REPO = "repo"
    private const val KEY_TOKEN = "token"
    private const val KEY_CONNECTED = "connected"
    private const val KEY_OVERWRITE_BACKUP = "overwrite_backup"

    private const val API_BASE = "https://api.github.com"
    private const val UPLOADS_BASE = "https://uploads.github.com"
    private const val TAG_PREFIX = "pkg-"

    private fun prefs() = lspApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getRepo(): String = prefs().getString(KEY_REPO, null).orEmpty()

    fun setRepo(repo: String) {
        prefs().edit().putString(KEY_REPO, repo.trim()).apply()
    }

    fun getToken(): String = prefs().getString(KEY_TOKEN, null).orEmpty()

    fun setToken(token: String) {
        prefs().edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun isOverwriteEnabled(): Boolean {
        val p = prefs()
        if (p.contains(KEY_OVERWRITE_BACKUP)) {
            return p.getBoolean(KEY_OVERWRITE_BACKUP, false)
        }
        return lspApp.getSharedPreferences(LEGACY_FOLDERSYNC_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_OVERWRITE_BACKUP, false)
    }

    fun setOverwriteEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(KEY_OVERWRITE_BACKUP, enabled).apply()
    }

    fun isConnected(): Boolean =
        prefs().getBoolean(KEY_CONNECTED, false) &&
            parseRepo(getRepo()) != null &&
            getToken().isNotBlank()

    fun disconnect() {
        prefs().edit().putBoolean(KEY_CONNECTED, false).apply()
    }

    private fun parseRepo(raw: String): Pair<String, String>? {
        val cleaned = raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = cleaned.split('/')
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return parts[0] to parts[1]
    }

    private fun requireConfig(): Pair<String, String> {
        val (owner, repo) = parseRepo(getRepo())
            ?: throw IllegalArgumentException("Enter repository as owner/repo")
        val token = getToken()
        require(token.isNotBlank()) { "Enter your GitHub Personal Access Token" }
        return "$owner/$repo" to token
    }

    private fun tagForPackage(packageName: String): String = "$TAG_PREFIX$packageName"

    suspend fun connectAndVerify(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (slug, token) = requireConfig()
            val repoJson = apiRequest("GET", "/repos/$slug", token)
            val perms = repoJson.optJSONObject("permissions")
            if (perms != null && !perms.optBoolean("push", false) && !perms.optBoolean("admin", false)) {
                throw IllegalStateException("Token needs write/push access to $slug")
            }
            // GitHub Releases cannot be created in a completely empty repo without a commit.
            ensureRepoInitialized(slug, token)
            prefs().edit()
                .putString(KEY_REPO, slug)
                .putBoolean(KEY_CONNECTED, true)
                .apply()
            slug
        }
    }

    private fun ensureRepoInitialized(slug: String, token: String) {
        val hasCommits = runCatching {
            apiRequestArray("GET", "/repos/$slug/commits?per_page=1", token)
        }.isSuccess
        if (!hasCommits) {
            val contentB64 = Base64.encodeToString(
                "# LSPatch Cloud Backups\n\nManaged by LSPatch Manager. Backups are stored per package in Releases.\n"
                    .toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
            val body = JSONObject()
                .put("message", "Initialize LSPatch backups repository")
                .put("content", contentB64)
            apiRequest("PUT", "/repos/$slug/contents/README.md", token, body)
        }
    }

    private fun getReleaseByTagOrNull(slug: String, token: String, tag: String): JSONObject? {
        val url = URL("$API_BASE/repos/$slug/releases/tags/${enc(tag)}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connectTimeout = 15000
            readTimeout = 20000
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code == 404) return null
        if (code !in 200..299) throw IllegalStateException("GitHub HTTP $code: $text")
        return JSONObject(text)
    }

    private fun findOrCreateRelease(slug: String, token: String, packageName: String): JSONObject {
        val tag = tagForPackage(packageName)
        getReleaseByTagOrNull(slug, token, tag)?.let { return it }

        ensureRepoInitialized(slug, token)
        val payload = JSONObject()
            .put("tag_name", tag)
            .put("name", packageName)
            .put("body", "LSPatch cloud backups for `$packageName`.")
            .put("draft", false)
            .put("prerelease", false)
        return apiRequest("POST", "/repos/$slug/releases", token, payload)
    }

    suspend fun listBackups(packageName: String): Result<List<GitHubBackupEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val release = getReleaseByTagOrNull(slug, token, tagForPackage(packageName))
                    ?: return@runCatching emptyList()
                val assets = release.optJSONArray("assets") ?: return@runCatching emptyList()
                val out = ArrayList<GitHubBackupEntry>(assets.length())
                for (i in 0 until assets.length()) {
                    val obj = assets.getJSONObject(i)
                    val name = obj.optString("name")
                    if (!name.endsWith(".zip", ignoreCase = true)) continue
                    out += GitHubBackupEntry(
                        assetId = obj.getLong("id"),
                        name = name,
                        sizeBytes = obj.optLong("size", 0L),
                        updatedAt = obj.optString("updated_at"),
                    )
                }
                out.sortedByDescending { it.updatedAt }
            }
        }

    suspend fun uploadBackup(packageName: String, zipFile: File): Result<GitHubBackupEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val release = findOrCreateRelease(slug, token, packageName)
                val releaseId = release.getLong("id")
                val targetName = if (isOverwriteEnabled()) "backup.zip" else zipFile.name

                // GitHub rejects duplicate asset names on a release, so delete matching asset first.
                val assets = release.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val obj = assets.getJSONObject(i)
                        if (obj.optString("name") == targetName) {
                            val oldId = obj.getLong("id")
                            apiDelete("/repos/$slug/releases/assets/$oldId", token)
                        }
                    }
                }

                val uploadUrl = URL("$UPLOADS_BASE/repos/$slug/releases/$releaseId/assets?name=${enc(targetName)}")
                val conn = (uploadUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("Content-Type", "application/zip")
                    setFixedLengthStreamingMode(zipFile.length())
                    connectTimeout = 20000
                    readTimeout = 180000
                }
                conn.outputStream.use { out ->
                    zipFile.inputStream().use { input -> input.copyTo(out) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IllegalStateException("GitHub upload HTTP $code: $text")
                val res = JSONObject(text)
                GitHubBackupEntry(
                    assetId = res.getLong("id"),
                    name = res.optString("name", targetName),
                    sizeBytes = res.optLong("size", zipFile.length()),
                    updatedAt = res.optString("updated_at"),
                )
            }
        }

    suspend fun downloadBackup(assetId: Long, destFile: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val apiConn = (URL("$API_BASE/repos/$slug/releases/assets/$assetId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    connectTimeout = 20000
                    readTimeout = 120000
                }
                val code = apiConn.responseCode
                val downloadConn = if (code in 300..399) {
                    val redirect = apiConn.getHeaderField("Location")
                        ?: throw IllegalStateException("Missing redirect URL from GitHub")
                    (URL(redirect).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 20000
                        readTimeout = 180000
                    }
                } else {
                    apiConn
                }
                val finalCode = downloadConn.responseCode
                if (finalCode !in 200..299) {
                    val err = downloadConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("GitHub download HTTP $finalCode: $err")
                }
                downloadConn.inputStream.use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                }
                destFile
            }
        }

    suspend fun deleteBackup(assetId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (slug, token) = requireConfig()
            apiDelete("/repos/$slug/releases/assets/$assetId", token)
        }
    }

    suspend fun renameBackup(assetId: Long, newName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (slug, token) = requireConfig()
            val clean = newName.trim().let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }
            val body = JSONObject().put("name", clean)
            apiRequest("PATCH", "/repos/$slug/releases/assets/$assetId", token, body)
            Unit
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun apiRequest(method: String, path: String, token: String, body: JSONObject? = null): JSONObject {
        val conn = (URL("$API_BASE$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connectTimeout = 15000
            readTimeout = 30000
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        if (body != null) {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("GitHub HTTP $code: $text")
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun apiRequestArray(method: String, path: String, token: String): JSONArray {
        val conn = (URL("$API_BASE$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connectTimeout = 15000
            readTimeout = 30000
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("GitHub HTTP $code: $text")
        return JSONArray(text)
    }

    private fun apiDelete(path: String, token: String) {
        val conn = (URL("$API_BASE$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connectTimeout = 15000
            readTimeout = 30000
        }
        val code = conn.responseCode
        if (code !in 200..299 && code != 404) {
            val text = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw IllegalStateException("GitHub delete HTTP $code: $text")
        }
    }
}

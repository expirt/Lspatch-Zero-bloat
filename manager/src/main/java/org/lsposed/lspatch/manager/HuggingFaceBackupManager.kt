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
import java.security.MessageDigest

data class HuggingFaceBackupEntry(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val oid: String,
    val isLfs: Boolean,
    val updatedAt: String,
)

/**
 * Stores per-app backup archives in a single private Hugging Face Dataset repository (100 GB free),
 * organized into real folders by package name (`<packageName>/<backup>.zip`).
 */
object HuggingFaceBackupManager {
    private const val PREFS = "lspatch_hf_backup"
    private const val KEY_REPO = "repo"
    private const val KEY_TOKEN = "token"
    private const val KEY_CONNECTED = "connected"
    private const val KEY_OVERWRITE = "overwrite_backup"

    private const val HF_BASE = "https://huggingface.co"

    private fun prefs() = lspApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getRepo(): String = prefs().getString(KEY_REPO, null).orEmpty()

    fun setRepo(repo: String) {
        prefs().edit().putString(KEY_REPO, repo.trim()).apply()
    }

    fun getToken(): String = prefs().getString(KEY_TOKEN, null).orEmpty()

    fun setToken(token: String) {
        prefs().edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun isOverwriteEnabled(): Boolean = prefs().getBoolean(KEY_OVERWRITE, false)

    fun setOverwriteEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(KEY_OVERWRITE, enabled).apply()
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
            .removePrefix("https://huggingface.co/datasets/")
            .removePrefix("https://huggingface.co/")
            .trim('/')
        val parts = cleaned.split('/')
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return parts[0] to parts[1]
    }

    private fun requireConfig(): Pair<String, String> {
        val (owner, repo) = parseRepo(getRepo())
            ?: throw IllegalArgumentException("Enter repository as username/repo-name")
        val token = getToken()
        require(token.isNotBlank()) { "Enter your Hugging Face Access Token (hf_...)" }
        return "$owner/$repo" to token
    }

    suspend fun connectAndVerify(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (slug, token) = requireConfig()
            val repoName = slug.substringAfter('/')
            val (code, text) = httpGet("$HF_BASE/api/datasets/$slug", token)
            if (code == 404) {
                // Auto-create private dataset repository if it does not exist yet.
                val createPayload = JSONObject()
                    .put("name", repoName)
                    .put("type", "dataset")
                    .put("private", true)
                val (cCode, cText) = httpJson("POST", "$HF_BASE/api/repos/create", token, createPayload)
                if (cCode !in 200..299 && cCode != 409) {
                    throw IllegalStateException("Hugging Face create repo HTTP $cCode: $cText")
                }
            } else if (code !in 200..299) {
                throw IllegalStateException("Hugging Face HTTP $code: $text")
            }
            prefs().edit()
                .putString(KEY_REPO, slug)
                .putBoolean(KEY_CONNECTED, true)
                .apply()
            slug
        }
    }

    suspend fun listBackups(packageName: String): Result<List<HuggingFaceBackupEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val encodedPkg = encodePath(packageName)
                val (code, text) = httpGet("$HF_BASE/api/datasets/$slug/tree/main/$encodedPkg?expand=true", token)
                if (code == 404) return@runCatching emptyList()
                if (code !in 200..299) throw IllegalStateException("Hugging Face HTTP $code: $text")

                val arr = JSONArray(text)
                val out = ArrayList<HuggingFaceBackupEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (obj.optString("type") != "file") continue
                    val path = obj.optString("path")
                    val name = path.substringAfterLast('/')
                    if (!name.endsWith(".zip", ignoreCase = true)) continue
                    val lfsObj = obj.optJSONObject("lfs")
                    val oid = lfsObj?.optString("oid").orEmpty().ifBlank { obj.optString("oid") }
                    val size = lfsObj?.optLong("size", obj.optLong("size", 0L)) ?: obj.optLong("size", 0L)
                    val date = obj.optJSONObject("lastCommit")?.optString("date").orEmpty()
                        .ifBlank { obj.optString("lastModified").orEmpty() }
                    out += HuggingFaceBackupEntry(
                        path = path,
                        name = name,
                        sizeBytes = size,
                        oid = oid,
                        isLfs = lfsObj != null,
                        updatedAt = date,
                    )
                }
                out.sortedByDescending { it.updatedAt }
            }
        }

    suspend fun uploadBackup(packageName: String, zipFile: File): Result<HuggingFaceBackupEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val targetName = if (isOverwriteEnabled()) "backup.zip" else zipFile.name
                val remotePath = "$packageName/$targetName"
                val fileSize = zipFile.length()

                val sampleBytes = ByteArray(minOf(512L, fileSize).toInt())
                if (sampleBytes.isNotEmpty()) {
                    zipFile.inputStream().use { it.read(sampleBytes) }
                }
                val preuploadBody = JSONObject().put(
                    "files",
                    JSONArray().put(
                        JSONObject()
                            .put("path", remotePath)
                            .put("size", fileSize)
                            .put("sample", Base64.encodeToString(sampleBytes, Base64.NO_WRAP))
                    )
                )
                val (preCode, preText) = httpJson(
                    "POST",
                    "$HF_BASE/api/datasets/$slug/preupload/main",
                    token,
                    preuploadBody,
                )
                if (preCode !in 200..299) {
                    throw IllegalStateException("Hugging Face preupload HTTP $preCode: $preText")
                }

                val preJson = JSONObject(preText)
                val filesArr = preJson.optJSONArray("files")
                val mode = filesArr?.optJSONObject(0)?.optString("uploadMode", "lfs") ?: "lfs"
                val sha256 = sha256Hex(zipFile)

                val ndjson = StringBuilder()
                ndjson.append(
                    JSONObject()
                        .put("key", "header")
                        .put("value", JSONObject().put("summary", "Backup $remotePath"))
                        .toString()
                ).append('\n')

                val isLfs = mode == "lfs"
                if (isLfs) {
                    uploadLfsObject(slug, token, zipFile, sha256, fileSize)
                    ndjson.append(
                        JSONObject()
                            .put("key", "lfsFile")
                            .put(
                                "value",
                                JSONObject()
                                    .put("path", remotePath)
                                    .put("algo", "sha256")
                                    .put("oid", sha256)
                                    .put("size", fileSize)
                            )
                            .toString()
                    ).append('\n')
                } else {
                    val b64 = Base64.encodeToString(zipFile.readBytes(), Base64.NO_WRAP)
                    ndjson.append(
                        JSONObject()
                            .put("key", "file")
                            .put(
                                "value",
                                JSONObject()
                                    .put("content", b64)
                                    .put("path", remotePath)
                                    .put("encoding", "base64")
                            )
                            .toString()
                    ).append('\n')
                }

                commitNdjson(slug, token, ndjson.toString())
                HuggingFaceBackupEntry(
                    path = remotePath,
                    name = targetName,
                    sizeBytes = fileSize,
                    oid = sha256,
                    isLfs = isLfs,
                    updatedAt = "",
                )
            }
        }

    private fun uploadLfsObject(slug: String, token: String, file: File, oid: String, size: Long) {
        val batchBody = JSONObject()
            .put("operation", "upload")
            .put(
                "transfers",
                if (size > 10L * 1024 * 1024) JSONArray().put("multipart").put("basic")
                else JSONArray().put("basic").put("multipart")
            )
            .put("hash_algo", "sha256")
            .put("ref", JSONObject().put("name", "main"))
            .put(
                "objects",
                JSONArray().put(JSONObject().put("oid", oid).put("size", size))
            )
        val conn = (URL("$HF_BASE/datasets/$slug.git/info/lfs/objects/batch").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.git-lfs+json")
            setRequestProperty("Content-Type", "application/vnd.git-lfs+json")
            connectTimeout = 20000
            readTimeout = 30000
        }
        conn.outputStream.use { it.write(batchBody.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("HF LFS batch HTTP $code: $text")

        val batchJson = JSONObject(text)
        val transfer = batchJson.optString("transfer", "basic")
        val obj = batchJson.getJSONArray("objects").getJSONObject(0)
        val actions = obj.optJSONObject("actions") ?: return // already exists on server

        val uploadAction = actions.optJSONObject("upload")
            ?: throw IllegalStateException("HF LFS response missing upload action")
        val href = uploadAction.getString("href")
        val headerObj = uploadAction.optJSONObject("header")

        if (transfer == "multipart" || (headerObj != null && headerObj.has("chunk_size"))) {
            requireNotNull(headerObj) { "HF LFS multipart response missing header" }
            val chunkSize = headerObj.optString("chunk_size").toLongOrNull()
                ?: headerObj.optLong("chunk_size", 0L)
            require(chunkSize > 0L) { "Invalid HF LFS chunk_size" }

            val partKeys = mutableListOf<String>()
            val keys = headerObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.all { it.isDigit() } && k.isNotEmpty()) partKeys += k
            }
            partKeys.sortBy { it.toInt() }

            val completedParts = JSONArray()
            file.inputStream().use { input ->
                for (partKey in partKeys) {
                    val partNo = partKey.toInt()
                    val partUrl = headerObj.getString(partKey)
                    val offset = (partNo - 1).toLong() * chunkSize
                    val toWrite = minOf(chunkSize, size - offset)
                    val putConn = (URL(partUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "PUT"
                        doOutput = true
                        setFixedLengthStreamingMode(toWrite)
                        connectTimeout = 20000
                        readTimeout = 300000
                    }
                    putConn.outputStream.use { out ->
                        val buf = ByteArray(16384)
                        var left = toWrite
                        while (left > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                    val pCode = putConn.responseCode
                    if (pCode !in 200..299) {
                        val err = putConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        throw IllegalStateException("HF multipart part $partNo HTTP $pCode: $err")
                    }
                    val etag = putConn.getHeaderField("ETag")?.trim('"').orEmpty()
                    completedParts.put(
                        JSONObject()
                            .put("partNumber", partNo)
                            .put("etag", etag)
                    )
                }
            }

            // Complete multipart upload by POSTing to uploadAction.href.
            val completeBody = JSONObject()
                .put("oid", oid)
                .put("parts", completedParts)
            val cConn = (URL(href).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Accept", "application/vnd.git-lfs+json")
                setRequestProperty("Content-Type", "application/vnd.git-lfs+json")
                connectTimeout = 20000
                readTimeout = 60000
            }
            cConn.outputStream.use { it.write(completeBody.toString().toByteArray(Charsets.UTF_8)) }
            val cCode = cConn.responseCode
            if (cCode !in 200..299) {
                val err = cConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("HF multipart complete HTTP $cCode: $err")
            }
        } else {
            val putConn = (URL(href).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setFixedLengthStreamingMode(size)
                if (headerObj != null) {
                    val keys = headerObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        setRequestProperty(k, headerObj.getString(k))
                    }
                }
                connectTimeout = 20000
                readTimeout = 180000
            }
            putConn.outputStream.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            }
            val putCode = putConn.responseCode
            if (putCode !in 200..299) {
                val err = putConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("HF LFS upload HTTP $putCode: $err")
            }
        }

        actions.optJSONObject("verify")?.let { verify ->
            val vHref = verify.getString("href")
            val vBody = JSONObject().put("oid", oid).put("size", size)
            val (vCode, vText) = httpJson("POST", vHref, token, vBody)
            if (vCode !in 200..299) throw IllegalStateException("HF LFS verify HTTP $vCode: $vText")
        }
    }

    suspend fun downloadBackup(remotePath: String, destFile: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val encodedPath = encodePath(remotePath)
                var currentUrl = "$HF_BASE/datasets/$slug/resolve/main/$encodedPath"
                var sendAuth = true
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        if (sendAuth) setRequestProperty("Authorization", "Bearer $token")
                        connectTimeout = 20000
                        readTimeout = 180000
                    }
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 5) {
                        val loc = conn.getHeaderField("Location")
                            ?: throw IllegalStateException("Missing redirect URL from Hugging Face")
                        currentUrl = loc
                        sendAuth = loc.startsWith(HF_BASE)
                        redirects++
                    } else {
                        break
                    }
                }
                val finalCode = conn.responseCode
                if (finalCode !in 200..299) {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Hugging Face download HTTP $finalCode: $err")
                }
                conn.inputStream.use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                }
                destFile
            }
        }

    suspend fun deleteBackup(remotePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (slug, token) = requireConfig()
            val ndjson = StringBuilder()
                .append(
                    JSONObject()
                        .put("key", "header")
                        .put("value", JSONObject().put("summary", "Delete $remotePath"))
                        .toString()
                ).append('\n')
                .append(
                    JSONObject()
                        .put("key", "deletedFile")
                        .put("value", JSONObject().put("path", remotePath))
                        .toString()
                ).append('\n')
            commitNdjson(slug, token, ndjson.toString())
        }
    }

    suspend fun renameBackup(entry: HuggingFaceBackupEntry, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (slug, token) = requireConfig()
                val clean = newName.trim().let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }
                val folder = entry.path.substringBeforeLast('/', "")
                val newPath = if (folder.isBlank()) clean else "$folder/$clean"
                if (newPath == entry.path) return@runCatching

                if (entry.isLfs && entry.oid.isNotBlank()) {
                    // Instant zero-bandwidth LFS pointer move + delete old path in one commit.
                    val ndjson = StringBuilder()
                        .append(
                            JSONObject()
                                .put("key", "header")
                                .put("value", JSONObject().put("summary", "Rename ${entry.name} to $clean"))
                                .toString()
                        ).append('\n')
                        .append(
                            JSONObject()
                                .put("key", "lfsFile")
                                .put(
                                    "value",
                                    JSONObject()
                                        .put("path", newPath)
                                        .put("algo", "sha256")
                                        .put("oid", entry.oid)
                                        .put("size", entry.sizeBytes)
                                )
                                .toString()
                        ).append('\n')
                        .append(
                            JSONObject()
                                .put("key", "deletedFile")
                                .put("value", JSONObject().put("path", entry.path))
                                .toString()
                        ).append('\n')
                    commitNdjson(slug, token, ndjson.toString())
                } else {
                    val tmp = File(lspApp.cacheDir, "hf_mv_${System.currentTimeMillis()}.zip")
                    try {
                        downloadBackup(entry.path, tmp).getOrThrow()
                        val pkg = folder.ifBlank { entry.path }
                        uploadBackup(pkg, File(tmp.parentFile, clean).also { tmp.renameTo(it) }).getOrThrow()
                        deleteBackup(entry.path).getOrThrow()
                    } finally {
                        tmp.delete()
                    }
                }
            }
        }

    private fun commitNdjson(slug: String, token: String, ndjson: String) {
        val conn = (URL("$HF_BASE/api/datasets/$slug/commit/main").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/x-ndjson")
            connectTimeout = 20000
            readTimeout = 60000
        }
        conn.outputStream.use { it.write(ndjson.trimEnd('\n').toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("Hugging Face commit HTTP $code: $text")
    }

    private fun httpGet(urlStr: String, token: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15000
            readTimeout = 30000
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        return code to text
    }

    private fun httpJson(method: String, urlStr: String, token: String?, body: JSONObject): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            doOutput = true
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 15000
            readTimeout = 30000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        return code to text
    }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16384)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

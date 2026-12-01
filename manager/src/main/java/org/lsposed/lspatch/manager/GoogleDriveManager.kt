package org.lsposed.lspatch.manager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.lsposed.lspatch.lspApp
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

data class DriveBackupEntry(
    val fileId: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedTime: String,
)

/**
 * Native Google Drive REST API v3 client using OAuth 2.0 PKCE with a loopback
 * `127.0.0.1` redirect listener (no Google Play Services dependency).
 */
object GoogleDriveManager {

    private const val PREFS = "lspatch_gdrive"
    private const val KEY_CLIENT_ID = "client_id"
    private const val KEY_CLIENT_SECRET = "client_secret"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_EXPIRY = "expiry_ms"
    private const val KEY_OVERWRITE = "overwrite_backup"

    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"

    private fun prefs() = lspApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getClientId(): String = prefs().getString(KEY_CLIENT_ID, "") ?: ""

    fun setClientId(clientId: String) {
        prefs().edit().putString(KEY_CLIENT_ID, clientId.trim()).apply()
    }

    fun getClientSecret(): String = prefs().getString(KEY_CLIENT_SECRET, "") ?: ""

    fun setClientSecret(clientSecret: String) {
        prefs().edit().putString(KEY_CLIENT_SECRET, clientSecret.trim()).apply()
    }

    fun isOverwriteEnabled(): Boolean = prefs().getBoolean(KEY_OVERWRITE, false)

    fun setOverwriteEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(KEY_OVERWRITE, enabled).apply()
    }

    fun isConnected(): Boolean = !prefs().getString(KEY_REFRESH_TOKEN, null).isNullOrBlank()

    fun disconnect() {
        prefs().edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_EXPIRY)
            .apply()
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    /**
     * Starts OAuth2 PKCE flow: opens the system browser and listens on a temporary
     * `127.0.0.1` loopback socket for Google's redirect with the authorization `code`.
     */
    suspend fun signIn(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clientId = getClientId()
            require(clientId.isNotBlank()) { "Please enter your Google Cloud OAuth Client ID first" }

            val verifier = generateCodeVerifier()
            val challenge = generateCodeChallenge(verifier)

            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            server.soTimeout = 180_000
            val port = server.localPort
            val redirectUri = "http://127.0.0.1:$port"

            val authUri = Uri.parse(AUTH_URL).buildUpon()
                .appendQueryParameter("client_id", clientId)
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPE)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("access_type", "offline")
                .appendQueryParameter("prompt", "consent")
                .build()

            withContext(Dispatchers.Main) {
                val intent = Intent(Intent.ACTION_VIEW, authUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }

            var code: String? = null
            var authError: String? = null
            server.use { srv ->
                srv.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val requestLine = reader.readLine() ?: ""
                    val path = requestLine.split(" ").getOrNull(1) ?: ""
                    val parsed = Uri.parse("http://127.0.0.1$path")
                    code = parsed.getQueryParameter("code")
                    authError = parsed.getQueryParameter("error")

                    val html = if (code != null) {
                        "<html><body><h2>LSPatch connected to Google Drive!</h2><p>You can close this tab and return to LSPatch.</p></body></html>"
                    } else {
                        "<html><body><h2>Authorization failed</h2><p>${authError ?: "Unknown error"}</p></body></html>"
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.length}\r\nConnection: close\r\n\r\n$html"
                    sock.getOutputStream().write(resp.toByteArray(StandardCharsets.UTF_8))
                    sock.getOutputStream().flush()
                }
            }

            if (code.isNullOrBlank()) {
                throw IllegalStateException("Google sign-in failed: ${authError ?: "No authorization code received"}")
            }

            exchangeCodeForTokens(clientId, code!!, verifier, redirectUri)
        }
    }

    private fun exchangeCodeForTokens(clientId: String, code: String, verifier: String, redirectUri: String) {
        val clientSecret = getClientSecret()
        val secretPart = if (clientSecret.isNotBlank()) "&client_secret=${enc(clientSecret)}" else ""
        val body = "client_id=${enc(clientId)}" +
            secretPart +
            "&code=${enc(code)}" +
            "&code_verifier=${enc(verifier)}" +
            "&redirect_uri=${enc(redirectUri)}" +
            "&grant_type=authorization_code"

        val json = postForm(TOKEN_URL, body)
        val access = json.getString("access_token")
        val refresh = json.optString("refresh_token", "")
        val expiresIn = json.optLong("expires_in", 3600L)

        prefs().edit().apply {
            putString(KEY_ACCESS_TOKEN, access)
            if (refresh.isNotBlank()) putString(KEY_REFRESH_TOKEN, refresh)
            putLong(KEY_EXPIRY, System.currentTimeMillis() + (expiresIn - 60) * 1000L)
            apply()
        }
    }

    private fun getValidAccessToken(): String {
        val p = prefs()
        val cached = p.getString(KEY_ACCESS_TOKEN, null)
        val expiry = p.getLong(KEY_EXPIRY, 0L)
        if (!cached.isNullOrBlank() && System.currentTimeMillis() < expiry) {
            return cached
        }
        val refresh = p.getString(KEY_REFRESH_TOKEN, null)
            ?: throw IllegalStateException("Google Drive is not connected")
        val clientId = getClientId()
        require(clientId.isNotBlank()) { "Missing Google Drive Client ID" }

        val clientSecret = getClientSecret()
        val secretPart = if (clientSecret.isNotBlank()) "&client_secret=${enc(clientSecret)}" else ""
        val body = "client_id=${enc(clientId)}$secretPart&refresh_token=${enc(refresh)}&grant_type=refresh_token"
        val json = postForm(TOKEN_URL, body)
        val access = json.getString("access_token")
        val expiresIn = json.optLong("expires_in", 3600L)
        p.edit()
            .putString(KEY_ACCESS_TOKEN, access)
            .putLong(KEY_EXPIRY, System.currentTimeMillis() + (expiresIn - 60) * 1000L)
            .apply()
        return access
    }

    private fun findOrCreateFolder(token: String, name: String, parentId: String? = null): String {
        val qParts = mutableListOf(
            "name='${name.replace("'", "\\'")}'",
            "mimeType='application/vnd.google-apps.folder'",
            "trashed=false",
        )
        if (parentId != null) qParts.add("'$parentId' in parents")
        val q = enc(qParts.joinToString(" and "))
        val listJson = getJson("$DRIVE_FILES_URL?q=$q&fields=files(id,name)", token)
        val files = listJson.optJSONArray("files")
        if (files != null && files.length() > 0) {
            return files.getJSONObject(0).getString("id")
        }

        val meta = JSONObject().apply {
            put("name", name)
            put("mimeType", "application/vnd.google-apps.folder")
            if (parentId != null) {
                put("parents", org.json.JSONArray().put(parentId))
            }
        }
        val created = postJson(DRIVE_FILES_URL, meta.toString(), token)
        return created.getString("id")
    }

    suspend fun listBackups(packageName: String): Result<List<DriveBackupEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getValidAccessToken()
            val rootId = findOrCreateFolder(token, "LSPatch Backups")
            val pkgId = findOrCreateFolder(token, packageName, rootId)
            val q = enc("'$pkgId' in parents and trashed=false")
            val json = getJson(
                "$DRIVE_FILES_URL?q=$q&orderBy=modifiedTime desc&fields=files(id,name,size,modifiedTime)",
                token,
            )
            val arr = json.optJSONArray("files") ?: return@runCatching emptyList()
            val out = mutableListOf<DriveBackupEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "")
                if (name.endsWith(".zip", ignoreCase = true)) {
                    out += DriveBackupEntry(
                        fileId = obj.getString("id"),
                        name = name,
                        sizeBytes = obj.optString("size", "0").toLongOrNull() ?: 0L,
                        modifiedTime = obj.optString("modifiedTime", ""),
                    )
                }
            }
            out
        }
    }

    suspend fun uploadBackup(
        packageName: String,
        localFile: File,
        overwrite: Boolean = isOverwriteEnabled(),
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getValidAccessToken()
            val rootId = findOrCreateFolder(token, "LSPatch Backups")
            val pkgId = findOrCreateFolder(token, packageName, rootId)
            val targetName = if (overwrite) "backup.zip" else localFile.name

            if (overwrite) {
                val q = enc("'$pkgId' in parents and name='backup.zip' and trashed=false")
                val existing = getJson("$DRIVE_FILES_URL?q=$q&fields=files(id)", token).optJSONArray("files")
                if (existing != null && existing.length() > 0) {
                    val existingId = existing.getJSONObject(0).getString("id")
                    val conn = (URL("https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=media").openConnection() as HttpURLConnection).apply {
                        requestMethod = "PATCH"
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Content-Type", "application/zip")
                    }
                    conn.outputStream.use { out -> FileInputStream(localFile).use { it.copyTo(out) } }
                    val code = conn.responseCode
                    val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.readText().orEmpty()
                    if (code !in 200..299) throw IllegalStateException("Drive update failed ($code): $respText")
                    return@runCatching JSONObject(respText).getString("id")
                }
            }

            val boundary = "lspatch_${System.currentTimeMillis()}"
            val meta = JSONObject().apply {
                put("name", targetName)
                put("parents", org.json.JSONArray().put(pkgId))
            }.toString()

            val conn = (URL(DRIVE_UPLOAD_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            }
            conn.outputStream.use { out ->
                val header = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
                    "--$boundary\r\nContent-Type: application/zip\r\n\r\n"
                out.write(header.toByteArray(StandardCharsets.UTF_8))
                FileInputStream(localFile).use { it.copyTo(out) }
                out.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            val code = conn.responseCode
            val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Drive upload failed ($code): $respText")
            }
            JSONObject(respText).getString("id")
        }
    }

    suspend fun downloadBackup(fileId: String, destFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getValidAccessToken()
            val conn = (URL("$DRIVE_FILES_URL/$fileId?alt=media").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw IllegalStateException("Drive download failed ($code): $err")
            }
            conn.inputStream.use { input ->
                FileOutputStream(destFile).use { output -> input.copyTo(output) }
            }
            destFile
        }
    }

    suspend fun deleteBackup(fileId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getValidAccessToken()
            val conn = (URL("$DRIVE_FILES_URL/$fileId").openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = conn.responseCode
            if (code !in 200..299 && code != 204) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw IllegalStateException("Drive delete failed ($code): $err")
            }
        }
    }

    suspend fun renameBackup(fileId: String, newName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = newName.trim()
            require(clean.isNotEmpty()) { "Name cannot be empty" }
            val finalName = if (clean.endsWith(".zip", ignoreCase = true)) clean else "$clean.zip"
            val token = getValidAccessToken()
            val meta = JSONObject().put("name", finalName).toString()
            val conn = (URL("$DRIVE_FILES_URL/$fileId").openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(meta) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw IllegalStateException("Drive rename failed ($code): $err")
            }
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun postForm(urlStr: String, body: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(body) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) throw IllegalStateException("OAuth error ($code): $text")
        return JSONObject(text)
    }

    private fun getJson(urlStr: String, token: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) throw IllegalStateException("Drive API error ($code): $text")
        return JSONObject(text)
    }

    private fun postJson(urlStr: String, jsonBody: String, token: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(jsonBody) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) throw IllegalStateException("Drive API error ($code): $text")
        return JSONObject(text)
    }
}

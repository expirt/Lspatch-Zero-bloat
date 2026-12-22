package org.lsposed.lspatch.manager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.lsposed.lspatch.lspApp
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

data class RcloneBackupEntry(
    val name: String,
    val sizeBytes: Long,
    val modTime: String,
)

data class RcloneAccount(
    val name: String,
    val type: String,
)

/**
 * Localhost HTTP CONNECT proxy that resolves DNS through Android's system resolver
 * (`InetAddress.getByName`), bypassing Go's static `/etc/resolv.conf` `[::1]:53` failure.
 */
private object RcloneLocalProxy {
    private const val TAG = "LSPatch-RcloneProxy"
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var port: Int = 0

    @Synchronized
    fun ensureStarted(): Int {
        val current = serverSocket
        if (current != null && !current.isClosed && port > 0) return port

        val ss = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        executor.execute {
            while (!ss.isClosed) {
                try {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                } catch (t: Throwable) {
                    if (!ss.isClosed) Log.w(TAG, "Proxy accept error: ${t.message}")
                }
            }
        }
        Log.i(TAG, "Started Android DNS proxy for rclone on 127.0.0.1:$port")
        return port
    }

    private fun handleClient(client: Socket) {
        client.use { c ->
            c.soTimeout = 30000
            val input = BufferedInputStream(c.getInputStream())
            val output = c.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return

            while (true) {
                val h = readLine(input) ?: return
                if (h.isEmpty()) break
            }

            if (!parts[0].equals("CONNECT", ignoreCase = true)) {
                output.write("HTTP/1.1 405 Method Not Allowed\r\n\r\n".toByteArray())
                output.flush()
                return
            }

            val target = parts[1]
            val colonIdx = target.lastIndexOf(':')
            if (colonIdx <= 0) return
            val host = target.substring(0, colonIdx).trim('[', ']')
            val targetPort = target.substring(colonIdx + 1).toIntOrNull() ?: 443

            val remote = try {
                val addr = InetAddress.getByName(host)
                Socket(addr, targetPort)
            } catch (t: Throwable) {
                Log.w(TAG, "CONNECT $host:$targetPort failed: ${t.message}")
                output.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                output.flush()
                return
            }

            remote.use { r ->
                c.soTimeout = 0
                r.soTimeout = 0
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                output.flush()

                val f1 = executor.submit { pipe(input, r.getOutputStream()) }
                pipe(r.getInputStream(), output)
                runCatching { f1.get(5, TimeUnit.SECONDS) }
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            b = input.read()
        }
        return sb.toString()
    }

    private fun pipe(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Throwable) {
        }
    }
}

/**
 * Wraps the bundled `librclone.so` ARM64 binary for Google Drive (`gdrive`) and OneDrive
 * (`onedrive`), handling Android DNS proxying and system CA certificate export.
 */
object RcloneManager {
    private const val TAG = "LSPatch-Rclone"
    private const val PREFS = "lspatch_rclone"
    private const val KEY_BASE_FOLDER = "base_folder"
    private const val KEY_OVERWRITE = "overwrite_backup"

    const val REMOTE_GDRIVE = "gdrive"
    const val REMOTE_ONEDRIVE = "onedrive"
    const val REMOTE_MEGA = "mega"
    const val REMOTE_UNIFIED = "unified"

    @Volatile
    private var activeAuthProcess: Process? = null

    @Volatile
    private var caBundleReady = false

    fun cancelAuthorization() {
        activeAuthProcess?.let { proc ->
            if (proc.isAlive) proc.destroyForcibly()
        }
        activeAuthProcess = null
    }

    private fun prefs() = lspApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getBinary(context: Context = lspApp): File =
        File(context.applicationInfo.nativeLibraryDir, "librclone.so")

    fun isBinaryAvailable(context: Context = lspApp): Boolean = getBinary(context).exists()

    fun getConfigDir(context: Context = lspApp): File =
        File(context.filesDir, "rclone").apply { mkdirs() }

    fun getConfigFile(context: Context = lspApp): File =
        File(getConfigDir(context), "rclone.conf").apply {
            if (!exists()) createNewFile()
        }

    fun getBaseFolder(): String =
        prefs().getString(KEY_BASE_FOLDER, "LSPatchBackups").orEmpty().ifBlank { "LSPatchBackups" }

    fun setBaseFolder(folder: String) {
        val clean = folder.trim().trim('/').ifBlank { "LSPatchBackups" }
        prefs().edit().putString(KEY_BASE_FOLDER, clean).apply()
    }

    fun isOverwriteEnabled(): Boolean = prefs().getBoolean(KEY_OVERWRITE, false)

    fun setOverwriteEnabled(enabled: Boolean) {
        prefs().edit().putBoolean(KEY_OVERWRITE, enabled).apply()
    }

    fun isRemoteConnected(remoteName: String, context: Context = lspApp): Boolean {
        if (!isBinaryAvailable(context)) return false
        if (remoteName == REMOTE_UNIFIED) return getConnectedPoolRemotes(context).isNotEmpty()
        val conf = runCatching { getConfigFile(context).readText() }.getOrDefault("")
        return conf.contains("[$remoteName]")
    }

    fun listPoolAccounts(context: Context = lspApp): List<RcloneAccount> {
        if (!isBinaryAvailable(context)) return emptyList()
        val conf = runCatching { getConfigFile(context).readText() }.getOrDefault("")
        val accounts = mutableListOf<RcloneAccount>()
        var currentName: String? = null
        var currentType = ""
        for (rawLine in conf.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                currentName?.let { n ->
                    if (n != REMOTE_UNIFIED) accounts += RcloneAccount(n, currentType)
                }
                currentName = line.substring(1, line.length - 1).trim()
                currentType = ""
            } else if (line.startsWith("type", ignoreCase = true) && line.contains('=')) {
                currentType = line.substringAfter('=').trim()
            }
        }
        currentName?.let { n ->
            if (n != REMOTE_UNIFIED) accounts += RcloneAccount(n, currentType)
        }
        return accounts
    }

    fun nextRemoteName(providerType: String, context: Context = lspApp): String {
        val prefix = when (providerType) {
            "drive" -> REMOTE_GDRIVE
            "onedrive" -> REMOTE_ONEDRIVE
            "mega" -> REMOTE_MEGA
            else -> providerType
        }
        val existing = listPoolAccounts(context).map { it.name }.toSet()
        var idx = 1
        while ("$prefix-$idx" in existing) idx++
        return "$prefix-$idx"
    }

    fun getConnectedPoolRemotes(context: Context = lspApp): List<String> =
        listPoolAccounts(context).map { it.name }

    suspend fun syncUnifiedRemote(context: Context = lspApp): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pool = getConnectedPoolRemotes(context)
                if (pool.isEmpty()) {
                    runRclone(context, "config", "delete", REMOTE_UNIFIED, timeoutSec = 15)
                    return@runCatching emptyList()
                }
                val base = getBaseFolder()
                for (r in pool) {
                    runCatching { runRclone(context, "mkdir", "$r:$base", timeoutSec = 30) }
                }
                val upstreams = pool.joinToString(" ") { "$it:$base" }
                val (code, out) = runRclone(
                    context,
                    "config",
                    "create",
                    REMOTE_UNIFIED,
                    "union",
                    "upstreams=$upstreams",
                    "action_policy=epall",
                    "create_policy=mfs",
                    "search_policy=ff",
                    timeoutSec = 20,
                )
                if (code != 0) error(out.ifBlank { "Failed to configure union remote" })
                pool
            }
        }

    suspend fun getUnifiedSpaceInfo(context: Context = lspApp): Result<Pair<Long, Long>> =
        withContext(Dispatchers.IO) {
            runCatching {
                syncUnifiedRemote(context).getOrThrow()
                val (code, out) = runRclone(context, "about", "$REMOTE_UNIFIED:", "--json", timeoutSec = 30)
                if (code != 0) error(out.ifBlank { "Failed to query unified storage" })
                val obj = org.json.JSONObject(out)
                val free = obj.optLong("free", 0L)
                val total = obj.optLong("total", 0L)
                free to total
            }
        }

    /**
     * Exports Android's system-trusted root CAs to a PEM file so Go's static Linux
     * `crypto/x509` verifies TLS certificates without `/etc/ssl/certs/ca-certificates.crt`.
     */
    private fun ensureCaBundle(context: Context): File {
        val pemFile = File(getConfigDir(context), "cacert.pem")
        if (caBundleReady && pemFile.exists() && pemFile.length() > 0L) return pemFile

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val x509Tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: error("No X509TrustManager available on device")

        val sb = StringBuilder()
        for (cert in x509Tm.acceptedIssuers) {
            val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            sb.append("-----BEGIN CERTIFICATE-----\n")
            var i = 0
            while (i < b64.length) {
                val end = minOf(i + 64, b64.length)
                sb.append(b64, i, end).append('\n')
                i = end
            }
            sb.append("-----END CERTIFICATE-----\n")
        }
        pemFile.writeText(sb.toString())
        caBundleReady = true
        return pemFile
    }

    private fun buildCommand(
        context: Context,
        args: List<String>,
    ): ProcessBuilder {
        val bin = getBinary(context)
        require(bin.exists()) { "Bundled rclone binary not found at ${bin.absolutePath}" }
        val conf = getConfigFile(context)
        val caFile = ensureCaBundle(context)
        val proxyPort = RcloneLocalProxy.ensureStarted()
        val proxyUrl = "http://127.0.0.1:$proxyPort"

        val cmd = ArrayList<String>(args.size + 3).apply {
            add(bin.absolutePath)
            add("--config")
            add(conf.absolutePath)
            addAll(args)
        }
        return ProcessBuilder(cmd).apply {
            directory(getConfigDir(context))
            redirectErrorStream(true)
            environment().apply {
                put("HOME", getConfigDir(context).absolutePath)
                put("XDG_CONFIG_HOME", getConfigDir(context).absolutePath)
                put("XDG_CACHE_HOME", context.cacheDir.absolutePath)
                put("TMPDIR", context.cacheDir.absolutePath)
                put("SSL_CERT_FILE", caFile.absolutePath)
                put("HTTP_PROXY", proxyUrl)
                put("HTTPS_PROXY", proxyUrl)
                put("http_proxy", proxyUrl)
                put("https_proxy", proxyUrl)
                put("NO_PROXY", "127.0.0.1,localhost")
                put("no_proxy", "127.0.0.1,localhost")
            }
        }
    }

    private fun runRclone(
        context: Context,
        vararg args: String,
        timeoutSec: Long = 180,
    ): Pair<Int, String> {
        val pb = buildCommand(context, args.toList())
        val proc = pb.start()
        val out = StringBuilder()
        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                out.append(line).append('\n')
                line = reader.readLine()
            }
        }
        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            throw IllegalStateException("rclone timed out after ${timeoutSec}s")
        }
        return proc.exitValue() to out.toString().trim()
    }

    suspend fun connectMega(
        remoteName: String,
        email: String,
        password: String,
        context: Context = lspApp,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanName = remoteName.trim().removeSuffix(":").ifBlank { nextRemoteName("mega", context) }
            val cleanEmail = email.trim()
            require(cleanEmail.isNotBlank()) { "Enter your MEGA email address" }
            require(password.isNotEmpty()) { "Enter your MEGA password" }

            val (createCode, createOut) = runRclone(
                context,
                "config",
                "create",
                cleanName,
                "mega",
                "user=$cleanEmail",
                "pass=$password",
                timeoutSec = 30,
            )
            if (createCode != 0) {
                error(createOut.ifBlank { "Failed to configure MEGA remote" })
            }

            // Verify credentials immediately against MEGA servers.
            val (verifyCode, verifyOut) = runRclone(
                context,
                "about",
                "$cleanName:",
                timeoutSec = 45,
            )
            if (verifyCode != 0) {
                runRclone(context, "config", "delete", cleanName, timeoutSec = 15)
                error(verifyOut.ifBlank { "MEGA login failed ($verifyCode)" })
            }
            syncUnifiedRemote(context)
            cleanName
        }
    }

    suspend fun deleteRemote(remoteName: String, context: Context = lspApp): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = remoteName.trim().removeSuffix(":")
                val (code, out) = runRclone(context, "config", "delete", clean, timeoutSec = 15)
                if (code != 0) error(out.ifBlank { "Failed to delete remote $clean" })
                if (clean != REMOTE_UNIFIED) syncUnifiedRemote(context)
                Unit
            }
        }

    /**
     * Runs `rclone authorize <providerType>` locally, intercepts the loopback auth URL to launch
     * the system browser automatically, captures the resulting OAuth token JSON, and creates
     * `<remoteName>` in `rclone.conf`.
     */
    suspend fun authorizeAndCreateRemote(
        context: Context,
        remoteName: String,
        providerType: String,
        extraParams: Map<String, String> = emptyMap(),
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            cancelAuthorization()
            val cleanName = remoteName.trim().removeSuffix(":").ifBlank { providerType }
            val authArgs = mutableListOf("authorize", providerType, "--auth-no-open-browser")
            val customId = extraParams["client_id"].orEmpty().trim()
            val customSecret = extraParams["client_secret"].orEmpty().trim()
            if (customId.isNotBlank() && customSecret.isNotBlank()) {
                authArgs += customId
                authArgs += customSecret
            }
            val pb = buildCommand(context, authArgs)
            val proc = pb.start()
            activeAuthProcess = proc
            val fullOut = StringBuilder()
            var browserLaunched = false
            val urlRegex = Regex("""https?://127\.0\.0\.1:\d+/auth\?\S+""")

            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        fullOut.append(line).append('\n')
                        if (!browserLaunched) {
                            val match = urlRegex.find(line)
                            if (match != null) {
                                browserLaunched = true
                                val authUrl = match.value.trimEnd('"', '\'', '.', ',', ')')
                                Log.i(TAG, "Opening rclone authorize URL in browser")
                                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(viewIntent)
                            }
                        }
                        line = reader.readLine()
                    }
                }
                val done = proc.waitFor(180, TimeUnit.SECONDS)
                if (!done) {
                    proc.destroyForcibly()
                    error("Authorization timed out after 3 minutes")
                }
                val exit = proc.exitValue()
                val text = fullOut.toString()
                if (exit != 0) {
                    error(text.ifBlank { "rclone authorize failed ($exit)" })
                }
                val tokenJson = extractTokenJson(text)
                    ?: error("Could not find OAuth token in rclone output")

                val createArgs = mutableListOf("config", "create", cleanName, providerType)
                for ((k, v) in extraParams) {
                    createArgs += "$k=$v"
                }
                createArgs += "token=$tokenJson"

                val (createCode, createOut) = runRclone(context, *createArgs.toTypedArray(), timeoutSec = 30)
                if (createCode != 0) {
                    error(createOut.ifBlank { "Failed to create remote $cleanName" })
                }
                syncUnifiedRemote(context)
                cleanName
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
                if (activeAuthProcess === proc) activeAuthProcess = null
            }
        }
    }

    private fun extractTokenJson(output: String): String? {
        val startMarker = "Paste the following into your remote machine --->"
        val endMarker = "<---End paste"
        val startIdx = output.indexOf(startMarker)
        val endIdx = output.indexOf(endMarker)
        if (startIdx >= 0 && endIdx > startIdx) {
            val slice = output.substring(startIdx + startMarker.length, endIdx).trim()
            if (slice.startsWith("{") && slice.endsWith("}")) return slice
        }
        return output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("{") && it.contains("access_token") && it.endsWith("}") }
    }

    private fun remotePathFor(remoteName: String, packageName: String, fileName: String? = null): String {
        require(remoteName.isNotBlank()) { "Remote name is missing" }
        // [unified] already embeds `:<baseFolder>` inside its `upstreams`, so do not double-nest.
        if (remoteName == REMOTE_UNIFIED) {
            return if (fileName.isNullOrBlank()) {
                "$REMOTE_UNIFIED:$packageName"
            } else {
                "$REMOTE_UNIFIED:$packageName/$fileName"
            }
        }
        val base = getBaseFolder()
        return if (fileName.isNullOrBlank()) {
            "$remoteName:$base/$packageName"
        } else {
            "$remoteName:$base/$packageName/$fileName"
        }
    }

    suspend fun listBackups(
        remoteName: String,
        packageName: String,
        context: Context = lspApp,
    ): Result<List<RcloneBackupEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            if (remoteName == REMOTE_UNIFIED) syncUnifiedRemote(context).getOrThrow()
            val path = remotePathFor(remoteName, packageName)
            val (code, out) = runRclone(context, "lsjson", path, "--files-only", timeoutSec = 45)
            if (code != 0) {
                if (code == 3 || out.contains("directory not found", ignoreCase = true)) {
                    return@runCatching emptyList()
                }
                error(out.ifBlank { "rclone lsjson failed ($code)" })
            }
            val arr = JSONArray(out.ifBlank { "[]" })
            val list = ArrayList<RcloneBackupEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("Name")
                if (!name.endsWith(".zip", ignoreCase = true)) continue
                list += RcloneBackupEntry(
                    name = name,
                    sizeBytes = obj.optLong("Size", 0L),
                    modTime = obj.optString("ModTime"),
                )
            }
            list.sortedByDescending { it.modTime }
        }
    }

    suspend fun uploadBackup(
        remoteName: String,
        packageName: String,
        zipFile: File,
        context: Context = lspApp,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (remoteName == REMOTE_UNIFIED) syncUnifiedRemote(context).getOrThrow()
            val targetName = if (isOverwriteEnabled()) "backup.zip" else zipFile.name
            val dest = remotePathFor(remoteName, packageName, targetName)
            val (code, out) = runRclone(
                context,
                "copyto",
                zipFile.absolutePath,
                dest,
                timeoutSec = 600,
            )
            if (code != 0) error(out.ifBlank { "rclone upload failed ($code)" })
        }
    }

    suspend fun downloadBackup(
        remoteName: String,
        packageName: String,
        fileName: String,
        destFile: File,
        context: Context = lspApp,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val src = remotePathFor(remoteName, packageName, fileName)
            val (code, out) = runRclone(
                context,
                "copyto",
                src,
                destFile.absolutePath,
                timeoutSec = 600,
            )
            if (code != 0) error(out.ifBlank { "rclone download failed ($code)" })
            destFile
        }
    }

    suspend fun deleteBackup(
        remoteName: String,
        packageName: String,
        fileName: String,
        context: Context = lspApp,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val target = remotePathFor(remoteName, packageName, fileName)
            val (code, out) = runRclone(context, "deletefile", target, timeoutSec = 45)
            if (code != 0) error(out.ifBlank { "rclone delete failed ($code)" })
        }
    }

    suspend fun renameBackup(
        remoteName: String,
        packageName: String,
        oldName: String,
        newName: String,
        context: Context = lspApp,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanNew = newName.trim().let {
                if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip"
            }
            val src = remotePathFor(remoteName, packageName, oldName)
            val dst = remotePathFor(remoteName, packageName, cleanNew)
            val (code, out) = runRclone(context, "moveto", src, dst, timeoutSec = 45)
            if (code != 0) error(out.ifBlank { "rclone rename failed ($code)" })
        }
    }
}

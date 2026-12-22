package org.lsposed.lspatch.manager

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.lsposed.lspatch.lspApp
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

data class FolderScanStat(
    val path: String,
    val displayPath: String,
    val totalBytes: Long,
    val fileCount: Int,
    val sampleExts: List<String>,
    val depth: Int,
)

data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val tierLabel: String,
    val isLikelyFree: Boolean,
)

data class SmartScanResult(
    val folders: List<FolderScanStat>,
    val excludedPaths: Set<String>,
    val totalBytes: Long,
    val reason: String,
    val usedAi: Boolean,
)

/**
 * Privacy-safe smart backup analyzer. Scans only folder/file metadata (names, sizes, extensions) —
 * never file contents — to identify deep nested subfolders containing re-downloadable game assets,
 * caches, logs, shaders, or media packs so backups keep only small user data/saves.
 *
 * Works with Gemini API when a key is configured, and falls back to universal local heuristics
 * when offline or without a key.
 */
object GeminiBackupScanner {
    private const val PREFS = "lspatch_gemini_backup"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_MODEL = "model"
    private const val DEFAULT_MODEL = ""

    private const val EXCL_PREFIX = "excl_"
    private const val REASON_PREFIX = "reason_"
    private const val MAX_SCAN_DEPTH = 4
    private const val MAX_PROMPT_FOLDERS = 120
    private const val BIG_FOLDER_THRESHOLD_BYTES = 50L * 1024L * 1024L // 50 MB

    private val BLOAT_DIR_KEYWORDS = setOf(
        "cache", "code_cache", "no_backup", "gpucache", "shadercache", "shaders",
        "lib", "oat", "il2cpp", "obb", "dlc", "assetbundles", "bundles", "paks",
        "streamingassets", "downloads", "download", "patches", "patch", "textures",
        "audio", "music", "video", "videos", "movies", "logs", "log", "tmp", "temp",
        "crashlytics", "firebase", "analytics", "ads", "unityads", "adcache",
        "webview", "httpcache", "imgcache", "imagecache", "mediacache", "videocache",
        "resources", "res_cache", "cdn", "remote", "precache", "assetpacks", "asset_packs",
    )

    private val BLOAT_EXTENSIONS = setOf(
        "obb", "pak", "bundle", "unity3d", "unityweb", "wem", "fsb", "bnk",
        "mp4", "mkv", "avi", "webm", "bik", "so", "astc", "ktx", "dds", "pvr",
        "tmp", "log", "cache",
    )

    private val KEEP_DIR_KEYWORDS = setOf(
        "shared_prefs", "databases", "datastore", "profiles", "profile", "saves",
        "save", "savegame", "savegames", "user", "userdata", "account", "accounts",
        "auth", "session", "settings", "config", "prefs", "preferences",
    )

    private fun prefs() = lspApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getApiKey(): String = prefs().getString(KEY_API_KEY, null).orEmpty()

    fun setApiKey(key: String) {
        val trimmed = key.trim()
        val prev = getApiKey()
        val edit = prefs().edit().putString(KEY_API_KEY, trimmed)
        if (trimmed != prev) edit.remove(KEY_MODEL)
        edit.apply()
    }

    fun getModel(): String = prefs().getString(KEY_MODEL, DEFAULT_MODEL).orEmpty()

    fun setModel(model: String) {
        prefs().edit().putString(KEY_MODEL, model.trim()).apply()
    }

    fun getExcludedSubpaths(pkg: String): Set<String> {
        val raw = prefs().getString("$EXCL_PREFIX$pkg", null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            val set = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val p = normalizePath(arr.optString(i))
                if (p.isNotEmpty()) set += p
            }
            set
        }.getOrDefault(emptySet())
    }

    fun setExcludedSubpaths(pkg: String, paths: Set<String>, reason: String? = null) {
        val arr = JSONArray()
        paths.map(::normalizePath).filter { it.isNotEmpty() }.sorted().forEach { arr.put(it) }
        val edit = prefs().edit().putString("$EXCL_PREFIX$pkg", arr.toString())
        if (reason != null) {
            edit.putString("$REASON_PREFIX$pkg", reason)
        }
        edit.apply()
    }

    fun clearRules(pkg: String) {
        prefs().edit()
            .remove("$EXCL_PREFIX$pkg")
            .remove("$REASON_PREFIX$pkg")
            .apply()
    }

    fun getLastReason(pkg: String): String? = prefs().getString("$REASON_PREFIX$pkg", null)?.takeIf { it.isNotBlank() }

    fun normalizePath(raw: String): String =
        raw.trim()
            .replace('\\', '/')
            .trim('/')

    /**
     * Returns true if [entryPath] is equal to or nested inside any excluded subfolder path.
     */
    fun isExcluded(excludedSubpaths: Set<String>, entryPath: String): Boolean {
        if (excludedSubpaths.isEmpty()) return false
        val norm = normalizePath(entryPath).lowercase(Locale.US)
        if (norm.isEmpty()) return false
        for (excl in excludedSubpaths) {
            val e = normalizePath(excl).lowercase(Locale.US)
            if (e.isEmpty()) continue
            if (norm == e || norm.startsWith("$e/")) return true
        }
        return false
    }

    fun cleanupStaleTempZips() {
        runCatching {
            val cache = lspApp.cacheDir ?: return
            cache.listFiles()?.forEach { f ->
                val n = f.name
                if (f.isFile && (n.startsWith("scan_meta_") || n.startsWith("bkp_tmp_int_") || n.startsWith("bkp_internal_") || n.startsWith("bkp_merged_")) && n.endsWith(".zip")) {
                    f.delete()
                }
            }
        }
    }

    suspend fun scanAndAnalyze(
        packageName: String,
        containerPath: String? = null,
    ): Result<SmartScanResult> = withContext(Dispatchers.IO) {
        runCatching {
            val (folders, totalBytes) = scanAppMetadataTree(packageName, containerPath)
            val apiKey = getApiKey()
            if (apiKey.isNotBlank() && folders.isNotEmpty()) {
                val aiRes = runCatching { queryGemini(packageName, folders, totalBytes, apiKey) }
                if (aiRes.isSuccess) {
                    val (excluded, reason) = aiRes.getOrThrow()
                    return@runCatching SmartScanResult(
                        folders = folders,
                        excludedPaths = excluded,
                        totalBytes = totalBytes,
                        reason = reason,
                        usedAi = true,
                    )
                }
                val (fallbackExcluded, fallbackReason) = runHeuristics(folders)
                val errNote = aiRes.exceptionOrNull()?.message?.take(100).orEmpty()
                SmartScanResult(
                    folders = folders,
                    excludedPaths = fallbackExcluded,
                    totalBytes = totalBytes,
                    reason = "Gemini unavailable ($errNote). Used local smart rules: $fallbackReason",
                    usedAi = false,
                )
            } else {
                val (excluded, reason) = runHeuristics(folders)
                SmartScanResult(
                    folders = folders,
                    excludedPaths = excluded,
                    totalBytes = totalBytes,
                    reason = if (apiKey.isBlank()) {
                        "Local smart scan (add a Gemini API key for AI analysis): $reason"
                    } else {
                        reason
                    },
                    usedAi = false,
                )
            }
        }
    }

    private class MutableFolderStat(
        val path: String,
        val depth: Int,
        var totalBytes: Long = 0L,
        var fileCount: Int = 0,
        val exts: LinkedHashSet<String> = LinkedHashSet(),
    )

    private fun scanAppMetadataTree(
        packageName: String,
        containerPath: String?,
    ): Pair<List<FolderScanStat>, Long> {
        val map = LinkedHashMap<String, MutableFolderStat>()
        var grandTotal = 0L

        fun recordFile(zipStylePath: String, size: Long) {
            val norm = normalizePath(zipStylePath)
            if (norm.isEmpty()) return
            grandTotal += size
            val ext = norm.substringAfterLast('/', norm).substringAfterLast('.', "").lowercase(Locale.US)
            val parts = norm.split('/')
            if (parts.size < 2) return
            val maxDepth = minOf(parts.size - 1, MAX_SCAN_DEPTH)
            val sb = StringBuilder()
            for (d in 0 until maxDepth) {
                if (d > 0) sb.append('/')
                sb.append(parts[d])
                val dirPath = sb.toString()
                val stat = map.getOrPut(dirPath) { MutableFolderStat(dirPath, d + 1) }
                stat.totalBytes += size
                stat.fileCount++
                if (ext.isNotEmpty() && ext.length <= 12 && stat.exts.size < 5) {
                    stat.exts += ext
                }
            }
        }

        // 1. Fast in-process metadata tree scan (1 single IPC call, zero bytes zipped, 100% accurate!).
        //    Falls back to BFS listFiles (skipping app_webview*/oat recursion) on older patched apps.
        cleanupStaleTempZips()
        runCatching {
            val auth = BackupManager.authorityFor(packageName)
            val cr = lspApp.contentResolver
            val scanExtras = Bundle().apply { putInt("maxDepth", MAX_SCAN_DEPTH) }
            val fast = runCatching { cr.call(auth, "scanMetadataTree", null, scanExtras) }.getOrNull()
            if (fast?.getBoolean("ok", false) == true) {
                val paths = fast.getStringArrayList("paths") ?: emptyList()
                val sizes = fast.getLongArray("sizes") ?: LongArray(0)
                val counts = fast.getIntArray("counts") ?: IntArray(0)
                val depths = fast.getIntArray("depths") ?: IntArray(0)
                val extsList = fast.getStringArrayList("exts") ?: emptyList()
                grandTotal += fast.getLong("totalBytes", 0L)
                for (i in paths.indices) {
                    val p = paths[i]
                    val stat = map.getOrPut(p) { MutableFolderStat(p, depths.getOrElse(i) { 1 }) }
                    stat.totalBytes = sizes.getOrElse(i) { 0L }
                    stat.fileCount = counts.getOrElse(i) { 0 }
                    val extStr = extsList.getOrNull(i).orEmpty()
                    if (extStr.isNotEmpty()) {
                        extStr.split(',').filter { it.isNotBlank() }.forEach { stat.exts += it }
                    }
                }
                return@runCatching
            }

            // Fallback for older patched apps without scanMetadataTree: BFS skipping noisy webview/oat trees
            val ping = cr.call(auth, "ping", null, null)
            val dataDir = ping?.getString("dataDir")?.trimEnd('/') ?: return@runCatching
            val topDirs = cr.call(auth, "listInternalDirs", null, null)
                ?.getStringArrayList("dirs") ?: return@runCatching

            data class BfsNode(val absPath: String, val relPrefix: String, val depth: Int)
            val queue = ArrayDeque<BfsNode>()
            for (dirName in topDirs) {
                val rel = "internal/$dirName"
                map.getOrPut(rel) { MutableFolderStat(rel, 1) }
                val lowerTop = dirName.lowercase(Locale.US)
                if (lowerTop.startsWith("app_webview") || lowerTop == "oat" || lowerTop == "app_dex_opt") continue
                queue.addLast(BfsNode("$dataDir/$dirName", rel, 1))
            }

            var listCalls = 0
            val maxListCalls = 400
            while (queue.isNotEmpty() && listCalls < maxListCalls) {
                val node = queue.removeFirst()
                if (node.depth > MAX_SCAN_DEPTH + 1) continue
                listCalls++
                val res = runCatching { cr.call(auth, "listFiles", node.absPath, null) }.getOrNull() ?: continue
                if (!res.getBoolean("ok", false)) continue
                val names = res.getStringArrayList("names") ?: continue
                val paths = res.getStringArrayList("paths") ?: continue
                val types = res.getStringArrayList("types") ?: continue
                val sizes = res.getLongArray("sizes") ?: LongArray(names.size)
                for (i in names.indices) {
                    val name = names[i]
                    val childPath = paths.getOrNull(i) ?: continue
                    val isDir = types.getOrNull(i) == "D"
                    val rel = "${node.relPrefix}/$name"
                    if (isDir) {
                        if (rel.equals("internal/no_backup/lspatch", ignoreCase = true)) continue
                        val dLevel = rel.count { it == '/' }
                        if (dLevel <= MAX_SCAN_DEPTH) {
                            map.getOrPut(rel) { MutableFolderStat(rel, dLevel) }
                        }
                        if (node.depth < MAX_SCAN_DEPTH + 1) {
                            queue.addLast(BfsNode(childPath, rel, node.depth + 1))
                        }
                    } else {
                        recordFile(rel, sizes.getOrNull(i) ?: 0L)
                    }
                }
            }
        }

        // 2. Scan external / redirected container directories directly on disk (zero byte reads)
        fun walkExternal(dir: File, prefix: String, depth: Int) {
            if (!dir.exists() || !dir.isDirectory || depth > MAX_SCAN_DEPTH + 3) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                val rel = "$prefix/${child.name}"
                if (child.isDirectory) {
                    walkExternal(child, rel, depth + 1)
                } else if (child.isFile) {
                    recordFile(rel, child.length())
                }
            }
        }

        containerPath?.let { File(it) }?.takeIf { it.exists() && it.isDirectory }?.let { c ->
            walkExternal(c, "container", 1)
        }
        val extData = File("/storage/emulated/0/Android/data/$packageName")
        if (extData.exists() && extData.isDirectory) {
            walkExternal(extData, "container/${extData.name}", 1)
        }
        val extObb = File("/storage/emulated/0/Android/obb/$packageName")
        if (extObb.exists() && extObb.isDirectory) {
            walkExternal(extObb, "container/${extObb.name}", 1)
        }

        val sorted = map.values
            .map {
                FolderScanStat(
                    path = it.path,
                    displayPath = it.path,
                    totalBytes = it.totalBytes,
                    fileCount = it.fileCount,
                    sampleExts = it.exts.toList(),
                    depth = it.depth,
                )
            }
            .sortedWith(compareBy<FolderScanStat> { it.path.lowercase(Locale.US) })
        return sorted to grandTotal
    }

    private fun runHeuristics(folders: List<FolderScanStat>): Pair<Set<String>, String> {
        val excluded = LinkedHashSet<String>()
        for (f in folders) {
            val leaf = f.path.substringAfterLast('/').lowercase(Locale.US)
            if (leaf in KEEP_DIR_KEYWORDS) continue
            val segments = f.path.lowercase(Locale.US).split('/')
            val hasBloatKeyword = segments.any {
                it in BLOAT_DIR_KEYWORDS || it.startsWith("app_webview") || it == "app_dex_opt" || it == "app_textures"
            }
            val hasBloatExt = f.sampleExts.any { it in BLOAT_EXTENSIONS }
            val isHuge = f.totalBytes >= BIG_FOLDER_THRESHOLD_BYTES
            if (hasBloatKeyword || (isHuge && hasBloatExt) || (f.depth >= 2 && isHuge)) {
                excluded += f.path
            }
        }
        val pruned = pruneNestedExcludes(excluded)
        val reason = if (pruned.isEmpty()) {
            "No large cache/asset subfolders detected."
        } else {
            "Excluded ${pruned.size} cache/asset/large subfolder(s)."
        }
        return pruned to reason
    }

    private fun pruneNestedExcludes(raw: Set<String>): Set<String> {
        val sorted = raw.map(::normalizePath).filter { it.isNotEmpty() }.sortedBy { it.length }
        val kept = LinkedHashSet<String>()
        for (p in sorted) {
            val pl = p.lowercase(Locale.US)
            val covered = kept.any { k ->
                val kl = k.lowercase(Locale.US)
                pl == kl || pl.startsWith("$kl/")
            }
            if (!covered) kept += p
        }
        return kept
    }

    private fun queryGemini(
        packageName: String,
        folders: List<FolderScanStat>,
        totalBytes: Long,
        apiKey: String,
    ): Pair<Set<String>, String> {
        // Prioritize largest + shallowest folders so the prompt stays compact
        val candidateFolders = folders
            .sortedByDescending { it.totalBytes }
            .take(MAX_PROMPT_FOLDERS)
            .sortedBy { it.path }

        val sb = StringBuilder()
        sb.append("You are an Android backup optimizer. Analyze ONLY this folder metadata (no file contents) for package ")
        sb.append(packageName)
        sb.append(" (total size: ").append(formatBytes(totalBytes)).append(").\n")
        sb.append("Identify subfolders (including deep nested subfolders) that are UNNECESSARY to back up because they hold ")
        sb.append("re-downloadable game assets/DLC/OBB, caches, shaders, logs, temp files, analytics, or large media packs.\n")
        sb.append("NEVER exclude user saves, login/auth tokens, shared_prefs, databases, datastore, or small profile/settings folders.\n")
        sb.append("Return STRICT JSON only with keys:\n")
        sb.append("""{"exclude":["exact/folder/path",...],"reason":"one concise sentence"}""").append("\n\nFolders:\n")
        for (f in candidateFolders) {
            sb.append("- ").append(f.path)
                .append(" | ").append(formatBytes(f.totalBytes))
                .append(" | ").append(f.fileCount).append(" files")
            if (f.sampleExts.isNotEmpty()) {
                sb.append(" | ext: ").append(f.sampleExts.joinToString(","))
            }
            sb.append('\n')
        }

        val payload = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", sb.toString())),
                    ),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.1),
            )
        val payloadBytes = payload.toString().toByteArray(Charsets.UTF_8)
        var model = getModel()
        if (model.isBlank()) {
            model = discoverAvailableModel(apiKey, failedModel = "")
                ?: throw IllegalStateException("No generateContent model available for this API key")
            setModel(model)
        }
        var (code, text) = postGenerateContent(model, apiKey, payloadBytes)
        if (code == 404) {
            val discovered = discoverAvailableModel(apiKey, failedModel = model)
            if (discovered != null && discovered != model) {
                model = discovered
                setModel(model)
                val retry = postGenerateContent(model, apiKey, payloadBytes)
                code = retry.first
                text = retry.second
            }
        }
        if (code !in 200..299) {
            val detail = runCatching {
                JSONObject(text).optJSONObject("error")?.optString("message")
            }.getOrNull().orEmpty()
            throw IllegalStateException(
                if (detail.isNotBlank()) "HTTP $code ($model): $detail" else "HTTP $code ($model)",
            )
        }

        val root = JSONObject(text)
        val rawJsonText = root
            .optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            .orEmpty()
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val parsed = JSONObject(rawJsonText)
        val exclArr = parsed.optJSONArray("exclude") ?: JSONArray()
        val validPaths = folders.map { it.path }.toSet()
        val excluded = LinkedHashSet<String>()
        for (i in 0 until exclArr.length()) {
            val p = normalizePath(exclArr.optString(i))
            if (p in validPaths) {
                excluded += p
            }
        }
        val reason = parsed.optString("reason").ifBlank {
            "Gemini excluded ${excluded.size} unnecessary subfolder(s)."
        }
        return pruneNestedExcludes(excluded) to reason
    }

    private fun postGenerateContent(model: String, apiKey: String, payloadBytes: ByteArray): Pair<Int, String> {
        val cleanModel = model.removePrefix("models/")
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        conn.outputStream.use { it.write(payloadBytes) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        return code to text
    }

    suspend fun listAvailableModels(apiKey: String = getApiKey()): Result<List<GeminiModelOption>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(apiKey.isNotBlank()) { "Enter your Gemini API key first" }
                val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 20000
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val detail = runCatching {
                        JSONObject(text).optJSONObject("error")?.optString("message")
                    }.getOrNull().orEmpty()
                    throw IllegalStateException(
                        if (detail.isNotBlank()) "HTTP $code: $detail" else "HTTP $code",
                    )
                }
                val arr = JSONObject(text).optJSONArray("models") ?: return@runCatching emptyList()
                val versionRegex = Regex("""(\d+)(?:\.(\d+))?""")
                val skipTokens = listOf("embedding", "tts", "imagen", "veo", "aqa", "whisper", "live", "audio", "robotics", "computer-use")
                val out = mutableListOf<GeminiModelOption>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                    var supportsGenerate = false
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                    if (!supportsGenerate) continue
                    val id = obj.optString("name").removePrefix("models/").trim()
                    if (id.isEmpty()) continue
                    val lower = id.lowercase(Locale.US)
                    if (skipTokens.any { it in lower }) continue
                    val displayName = obj.optString("displayName").ifBlank { id }
                    val (tierLabel, isFree) = classifyTier(lower)
                    out += GeminiModelOption(
                        id = id,
                        displayName = displayName,
                        tierLabel = tierLabel,
                        isLikelyFree = isFree,
                    )
                }
                out.sortedWith(
                    compareByDescending<GeminiModelOption> { it.isLikelyFree }
                        .thenByDescending { opt ->
                            val m = versionRegex.find(opt.id)
                            val major = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                            val minor = m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                            major * 100 + minor
                        }
                        .thenBy { it.id },
                )
            }
        }

    /**
     * Heuristic billing hint because /v1beta/models does not expose per-key free/paid entitlement.
     */
    private fun classifyTier(lowerId: String): Pair<String, Boolean> {
        return when {
            "flash-lite" in lowerId -> "Free tier" to true
            "flash" in lowerId && "preview" !in lowerId && "exp" !in lowerId -> "Free tier" to true
            "flash" in lowerId -> "Free / limited" to true
            "gemma" in lowerId -> "Free tier" to true
            "pro" in lowerId || "ultra" in lowerId || "neon" in lowerId || "argon" in lowerId ->
                "Paid / Quota" to false
            else -> "Paid / Quota" to false
        }
    }

    /**
     * Queries the models returned by the user's API key and selects the latest versioned
     * generateContent-capable Gemini model (not hardcoded to flash or any specific tier).
     */
    private fun discoverAvailableModel(apiKey: String, failedModel: String): String? = runCatching {
        val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
        }
        if (conn.responseCode !in 200..299) return@runCatching null
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val arr = JSONObject(text).optJSONArray("models") ?: return@runCatching null
        val versionRegex = Regex("""(\d+)(?:\.(\d+))?""")
        val skipTokens = listOf("embedding", "tts", "imagen", "veo", "aqa", "whisper", "live", "audio", "robotics", "computer-use")
        val failedClean = failedModel.removePrefix("models/")
        val candidates = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
            var supportsGenerate = false
            for (j in 0 until methods.length()) {
                if (methods.optString(j) == "generateContent") {
                    supportsGenerate = true
                    break
                }
            }
            if (!supportsGenerate) continue
            val name = obj.optString("name").removePrefix("models/").trim()
            if (name.isEmpty() || name == failedClean) continue
            val lower = name.lowercase(Locale.US)
            if (skipTokens.any { it in lower }) continue
            candidates += name
        }
        if (candidates.isEmpty()) return@runCatching null
        // Sort by highest version number returned by the key (e.g. 3.0 > 2.5 > 2.0 > 1.5),
        // then prefer "-latest" or stable over preview/exp on equal version.
        candidates.maxWithOrNull(
            compareBy<String>(
                { name -> if (name.startsWith("gemini-", ignoreCase = true)) 1 else 0 },
                { name ->
                    val m = versionRegex.find(name)
                    val major = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    val minor = m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                    major * 100 + minor
                },
                { name -> if (name.contains("latest", ignoreCase = true)) 2 else if (name.contains("exp", ignoreCase = true) || name.contains("preview", ignoreCase = true)) 0 else 1 },
                { name -> name },
            ),
        )
    }.getOrNull()

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}

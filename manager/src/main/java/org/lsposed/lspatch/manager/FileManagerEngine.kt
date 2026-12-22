/*
 * Copyright (C) 2026 LSPatch Contributors
 *
 * Design informed by Material Files (https://github.com/zhanghai/MaterialFiles)
 * and VFiles (https://github.com/Victor-root/VFiles) for MIME/chooser fallback,
 * streaming UTF-8 archive handling, and atomic file transfer patterns.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.lsposed.lspatch.manager

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.config.AppFeaturesStore
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.util.LSPPackageManager
import org.lsposed.lspatch.util.ShizukuApi
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class FileSortBy {
    NAME,
    DATE,
    SIZE,
}

enum class FileBackend {
    LOCAL,
    CONTAINER,
    BACKUP_PROVIDER,
    SHIZUKU_ROOT,
}

enum class ConflictAction {
    SKIP,
    OVERWRITE,
    RENAME,
    MERGE_FOLDER,
}

data class ConflictDecision(
    val action: ConflictAction,
    val applyToAll: Boolean = false,
)

data class FileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val backend: FileBackend,
    val formattedMeta: String = "",
)

data class AppStorageShortcut(
    val packageName: String,
    val label: String,
    val isRedirected: Boolean,
    val internalDataPath: String,
    val containerPath: String?,
    val customRulePaths: List<Pair<String, String>>,
)

data class TransferProgress(
    val currentName: String,
    val processedItems: Int,
    val totalItems: Int,
)

sealed class OpenWithResult {
    data object Opened : OpenWithResult()
    data class Error(val message: String) : OpenWithResult()
}

object FileManagerEngine {

    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val MAX_TEXT_EDITOR_BYTES = 2 * 1024 * 1024 // 2 MB
    private const val TEMP_PREFIX = ".lsp_tmp_"

    private val TEXT_EXTENSIONS = setOf(
        "txt", "log", "json", "xml", "yaml", "yml", "properties", "prop",
        "conf", "cfg", "ini", "sh", "bash", "md", "csv", "tsv", "kt",
        "java", "py", "js", "ts", "html", "css", "sql", "gradle", "toml",
    )

    private val EXTRA_MIME_TYPES = mapOf(
        "apk" to "application/vnd.android.package-archive",
        "apks" to "application/zip",
        "xapk" to "application/zip",
        "apkm" to "application/zip",
        "zip" to "application/zip",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "json" to "application/json",
        "xml" to "text/xml",
        "log" to "text/plain",
        "md" to "text/markdown",
        "sh" to "text/x-shellscript",
        "pdf" to "application/pdf",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "mp4" to "video/mp4",
        "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "db" to "application/x-sqlite3",
        "sqlite" to "application/x-sqlite3",
    )

    fun defaultRootPath(): String =
        Environment.getExternalStorageDirectory().absolutePath

    fun isTextFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in TEXT_EXTENSIONS
    }

    fun detectMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        EXTRA_MIME_TYPES[ext]?.let { return it }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun shellQuote(path: String): String =
        "'" + path.replace("'", "'\\''") + "'"

    private fun isContainerPath(path: String): Boolean =
        path.startsWith("/storage/emulated/0/Containers")

    private fun resolveBackupProviderPkg(path: String): String? {
        val prefixes = listOf("/data/user/0/", "/data/data/")
        for (prefix in prefixes) {
            if (path.startsWith(prefix)) {
                val rest = path.removePrefix(prefix)
                val pkg = rest.substringBefore('/')
                if (pkg.isNotEmpty() && LSPPackageManager.appList.any { it.isLSPatched && it.app.packageName == pkg }) {
                    return pkg
                }
            }
        }
        return null
    }

    private fun backupAuthority(pkg: String): String = "$pkg.lspatch.backup"

    private val providerCacheLock = Any()
    private val listFilesSupported = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val dirCache = java.util.concurrent.ConcurrentHashMap<String, List<FileEntry>>()
    private val snapshotTreeCache = java.util.concurrent.ConcurrentHashMap<String, Map<String, List<FileEntry>>>()
    private val dateFormatter = ThreadLocal.withInitial {
        java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
    }

    private fun buildMeta(isDir: Boolean, size: Long, lastModified: Long, backend: FileBackend): String {
        val sb = StringBuilder(32)
        if (!isDir) {
            sb.append(android.text.format.Formatter.formatFileSize(lspApp, size))
            sb.append(" • ")
        }
        sb.append(dateFormatter.get()!!.format(java.util.Date(lastModified)))
        if (backend == FileBackend.SHIZUKU_ROOT) {
            sb.append(" • Shizuku")
        } else if (backend == FileBackend.BACKUP_PROVIDER) {
            sb.append(" • Provider")
        }
        return sb.toString()
    }

    fun getCachedDirectory(path: String): List<FileEntry>? = dirCache[path]

    fun invalidateDirCache(path: String? = null) {
        if (path != null) dirCache.remove(path) else dirCache.clear()
    }

    fun invalidateProviderCache(pkg: String? = null) {
        synchronized(providerCacheLock) {
            val dir = File(lspApp.cacheDir, "provider_cache")
            if (pkg != null) {
                snapshotTreeCache.keys.filter { it == pkg || it.startsWith("${pkg}__") }.forEach { snapshotTreeCache.remove(it) }
                if (dir.exists()) {
                    dir.listFiles()?.filter { it.name == "$pkg.zip" || it.name.startsWith("${pkg}__") }?.forEach { it.delete() }
                }
            } else {
                snapshotTreeCache.clear()
                if (dir.exists()) dir.deleteRecursively()
            }
        }
    }

    private fun getOrFetchProviderSnapshotZip(
        pkg: String,
        topDir: String? = null,
        forceRefresh: Boolean = false,
    ): File {
        val dir = File(lspApp.cacheDir, "provider_cache").apply { mkdirs() }
        val cacheKey = if (topDir.isNullOrBlank()) pkg else "${pkg}__${topDir}"
        val cacheZip = File(dir, "$cacheKey.zip")
        synchronized(providerCacheLock) {
            if (!forceRefresh && cacheZip.exists() && (System.currentTimeMillis() - cacheZip.lastModified()) < 300_000L) {
                return cacheZip
            }
            val tmp = File(dir, "$TEMP_PREFIX${UUID.randomUUID()}_$cacheKey.zip")
            try {
                val pfd = ParcelFileDescriptor.open(
                    tmp,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE,
                )
                val extras = Bundle().apply {
                    putParcelable("pfd", pfd)
                    if (!topDir.isNullOrBlank()) {
                        putStringArrayList("includeDirs", arrayListOf(topDir))
                    }
                }
                val res = pfd.use {
                    lspApp.contentResolver.call(backupAuthority(pkg), "backup", null, extras)
                } ?: throw IllegalStateException("$pkg did not respond to backup provider")
                if (!res.getBoolean("ok", false)) {
                    throw IllegalStateException(res.getString("error") ?: "Provider backup failed")
                }
                if (cacheZip.exists()) cacheZip.delete()
                if (!tmp.renameTo(cacheZip)) {
                    throw IllegalStateException("Failed to cache snapshot for $pkg")
                }
                return cacheZip
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    private fun topDirOf(pkg: String, fullPath: String): String? {
        val rel = fullPath
            .removePrefix("/data/user/0/$pkg")
            .removePrefix("/data/data/$pkg")
            .trim('/')
        return rel.substringBefore('/').takeIf { it.isNotEmpty() }
    }

    private fun readFromSnapshotZip(pkg: String, fullPath: String, destFile: File): Boolean {
        val rel = fullPath
            .removePrefix("/data/user/0/$pkg")
            .removePrefix("/data/data/$pkg")
            .trimStart('/')
        val targetEntry = "internal/$rel"
        val snap = getOrFetchProviderSnapshotZip(pkg, topDirOf(pkg, fullPath))
        ZipFile(snap, StandardCharsets.UTF_8).use { zf ->
            val ze = zf.getEntry(targetEntry)
                ?: throw IllegalStateException("Entry not found in app data: $rel")
            zf.getInputStream(ze).use { ins ->
                BufferedOutputStream(FileOutputStream(destFile), STREAM_BUFFER_SIZE).use { bos ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    var r: Int
                    while (ins.read(buf).also { r = it } != -1) {
                        bos.write(buf, 0, r)
                    }
                    bos.flush()
                }
            }
        }
        return true
    }

    private fun readViaBackupProvider(pkg: String, path: String, destFile: File): Boolean {
        if (listFilesSupported[pkg] == false) {
            return readFromSnapshotZip(pkg, path, destFile)
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        val callError = arrayOf<Throwable?>(null)
        val thread = Thread {
            try {
                writeFd.use { wfd ->
                    val extras = Bundle().apply { putParcelable("pfd", wfd) }
                    val res = lspApp.contentResolver.call(backupAuthority(pkg), "readToPfd", path, extras)
                    if (res == null || !res.getBoolean("ok", false)) {
                        callError[0] = IllegalStateException(res?.getString("error") ?: "readToPfd failed")
                    }
                }
            } catch (t: Throwable) {
                callError[0] = t
            } finally {
                runCatching { writeFd.close() }
                if (callError[0] != null) {
                    runCatching { readFd.close() }
                }
            }
        }
        thread.start()
        runCatching {
            BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(readFd), STREAM_BUFFER_SIZE).use { ins ->
                BufferedOutputStream(FileOutputStream(destFile), STREAM_BUFFER_SIZE).use { bos ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    var r: Int
                    while (ins.read(buf).also { r = it } != -1) {
                        bos.write(buf, 0, r)
                    }
                    bos.flush()
                }
            }
        }
        thread.join(15000)
        val err = callError[0]
        if (err != null) {
            listFilesSupported[pkg] = false
            return readFromSnapshotZip(pkg, path, destFile)
        }
        return true
    }

    private fun writeViaBackupProvider(pkg: String, destPath: String, srcFile: File): Boolean {
        if (listFilesSupported[pkg] == false) {
            throw SecurityException("Re-patch $pkg with this Manager to write internal files without root")
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        val callError = arrayOf<Throwable?>(null)
        val thread = Thread {
            try {
                readFd.use { rfd ->
                    val extras = Bundle().apply { putParcelable("pfd", rfd) }
                    val res = lspApp.contentResolver.call(backupAuthority(pkg), "writeFromPfd", destPath, extras)
                    if (res == null || !res.getBoolean("ok", false)) {
                        callError[0] = IllegalStateException(res?.getString("error") ?: "writeFromPfd failed")
                    }
                }
            } catch (t: Throwable) {
                callError[0] = t
            } finally {
                runCatching { readFd.close() }
                if (callError[0] != null) {
                    runCatching { writeFd.close() }
                }
            }
        }
        thread.start()
        runCatching {
            BufferedInputStream(FileInputStream(srcFile), STREAM_BUFFER_SIZE).use { ins ->
                BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writeFd), STREAM_BUFFER_SIZE).use { bos ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    var r: Int
                    while (ins.read(buf).also { r = it } != -1) {
                        bos.write(buf, 0, r)
                    }
                    bos.flush()
                }
            }
        }
        thread.join(30000)
        callError[0]?.let { throw it }
        return true
    }

    private fun needsShizuku(path: String): Boolean {
        if (path.startsWith("/data/user/") || path.startsWith("/data/data/")) {
            return !File(path).canRead()
        }
        val f = File(path)
        if (f.exists() && f.isDirectory && f.listFiles() == null) {
            return true
        }
        return false
    }

    fun isHiddenTempFile(name: String): Boolean = name.startsWith(TEMP_PREFIX)

    suspend fun listDirectory(
        path: String,
        sortBy: FileSortBy = FileSortBy.NAME,
        sortAsc: Boolean = true,
        showHidden: Boolean = false,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val nioPath = java.nio.file.Paths.get(path)
            val backend = if (isContainerPath(path)) FileBackend.CONTAINER else FileBackend.LOCAL
            val localEntries: List<FileEntry>? = runCatching {
                val list = ArrayList<FileEntry>(64)
                java.nio.file.Files.newDirectoryStream(nioPath).use { stream ->
                    for (child in stream) {
                        val name = child.fileName?.toString() ?: continue
                        if (isHiddenTempFile(name)) continue
                        if (!showHidden && name.startsWith(".")) continue
                        val attrs = java.nio.file.Files.readAttributes(
                            child,
                            java.nio.file.attribute.BasicFileAttributes::class.java,
                        )
                        val isDir = attrs.isDirectory
                        val sz = if (isDir) 0L else attrs.size()
                        val mtime = attrs.lastModifiedTime().toMillis()
                        list.add(
                            FileEntry(
                                name = name,
                                path = child.toAbsolutePath().toString(),
                                isDirectory = isDir,
                                size = sz,
                                lastModified = mtime,
                                backend = backend,
                                formattedMeta = buildMeta(isDir, sz, mtime, backend),
                            )
                        )
                    }
                }
                list
            }.getOrNull()

            val rawEntries: List<FileEntry> = if (localEntries != null) {
                localEntries
            } else {
                val backupPkg = resolveBackupProviderPkg(path)
                val viaProvider = if (backupPkg != null) {
                    listViaBackupProvider(backupPkg, path, showHidden)
                } else {
                    null
                }
                when {
                    viaProvider != null -> viaProvider
                    ShizukuApi.isPermissionGranted -> listViaShizuku(path, showHidden)
                    backupPkg != null -> throw SecurityException(
                        "Re-patch $backupPkg with this Manager (or grant Shizuku) to browse internal files without root"
                    )
                    else -> throw SecurityException("Cannot read $path (grant All Files Access or Shizuku)")
                }
            }

            val sorted = sortEntries(rawEntries, sortBy, sortAsc)
            dirCache[path] = sorted
            sorted
        }
    }

    private fun listViaBackupProvider(pkg: String, path: String, showHidden: Boolean): List<FileEntry>? {
        val auth = backupAuthority(pkg)
        if (listFilesSupported[pkg] != false) {
            val res = runCatching {
                lspApp.contentResolver.call(auth, "listFiles", path, null)
            }.getOrNull()

            if (res != null && res.getBoolean("ok", false)) {
                listFilesSupported[pkg] = true
                val names = res.getStringArrayList("names") ?: return emptyList()
                val paths = res.getStringArrayList("paths") ?: return emptyList()
                val types = res.getStringArrayList("types") ?: return emptyList()
                val sizes = res.getLongArray("sizes") ?: LongArray(names.size)
                val mtimes = res.getLongArray("mtimes") ?: LongArray(names.size)
                val entries = mutableListOf<FileEntry>()
                for (i in names.indices) {
                    val name = names[i]
                    if (isHiddenTempFile(name)) continue
                    if (!showHidden && name.startsWith(".")) continue
                    entries += FileEntry(
                        name = name,
                        path = paths.getOrElse(i) { "$path/$name" },
                        isDirectory = types.getOrElse(i) { "F" } == "D",
                        size = sizes.getOrElse(i) { 0L },
                        lastModified = mtimes.getOrElse(i) { 0L },
                        backend = FileBackend.BACKUP_PROVIDER,
                    )
                }
                return entries
            } else if (res == null) {
                listFilesSupported[pkg] = false
            }
        }

        // Fallback for existing patched apps:
        // 1. At package root, use fast listInternalDirs (instant, no zipping)
        val relDir = path
            .removePrefix("/data/user/0/$pkg")
            .removePrefix("/data/data/$pkg")
            .trim('/')
        val baseRoot = if (path.startsWith("/data/data/")) "/data/data/$pkg" else "/data/user/0/$pkg"
        if (relDir.isEmpty()) {
            val legacyRes = runCatching {
                lspApp.contentResolver.call(auth, "listInternalDirs", null, null)
            }.getOrNull()
            val dirs = legacyRes?.getStringArrayList("dirs")
            if (dirs != null) {
                return dirs.map { dirName ->
                    FileEntry(
                        name = dirName,
                        path = "$baseRoot/$dirName",
                        isDirectory = true,
                        size = 0L,
                        lastModified = 0L,
                        backend = FileBackend.BACKUP_PROVIDER,
                    )
                }
            }
        }

        // 2. For subfolders, fetch scoped backup snapshot and use cached parsed tree
        val topDir = relDir.substringBefore('/').takeIf { it.isNotEmpty() }
        val cacheKey = if (topDir.isNullOrBlank()) pkg else "${pkg}__${topDir}"
        val snap = runCatching { getOrFetchProviderSnapshotZip(pkg, topDir) }.getOrNull()
        if (snap != null && snap.exists()) {
            val tree = snapshotTreeCache.getOrPut(cacheKey) {
                val map = HashMap<String, MutableMap<String, FileEntry>>()
                ZipFile(snap, StandardCharsets.UTF_8).use { zf ->
                    val enum = zf.entries()
                    while (enum.hasMoreElements()) {
                        val ze = enum.nextElement()
                        val name = ze.name
                        if (!name.startsWith("internal/")) continue
                        val rel = name.removePrefix("internal/").trimEnd('/')
                        if (rel.isEmpty()) continue
                        val parts = rel.split('/')
                        var acc = ""
                        for (i in parts.indices) {
                            val parentKey = acc
                            val seg = parts[i]
                            acc = if (acc.isEmpty()) seg else "$acc/$seg"
                            val isChildDir = (i < parts.lastIndex) || ze.isDirectory
                            val fullPath = "$baseRoot/$acc"
                            val bucket = map.getOrPut(parentKey) { LinkedHashMap() }
                            val existing = bucket[seg]
                            if (existing == null || (!existing.isDirectory && isChildDir)) {
                                val sz = if (isChildDir) 0L else ze.size.coerceAtLeast(0L)
                                val mt = ze.time.takeIf { it > 0L } ?: snap.lastModified()
                                bucket[seg] = FileEntry(
                                    name = seg,
                                    path = fullPath,
                                    isDirectory = isChildDir,
                                    size = sz,
                                    lastModified = mt,
                                    backend = FileBackend.BACKUP_PROVIDER,
                                    formattedMeta = buildMeta(isChildDir, sz, mt, FileBackend.BACKUP_PROVIDER),
                                )
                            }
                        }
                    }
                }
                map.mapValues { it.value.values.toList() }
            }
            val list = tree[relDir].orEmpty()
            return if (showHidden) list else list.filter { !it.name.startsWith(".") }
        }
        return null
    }

    private suspend fun listViaShizuku(path: String, showHidden: Boolean): List<FileEntry> {
        val qPath = shellQuote(path)
        // Single batched stat invocation instead of spawning per-entry subshells
        val script = """
            if [ ! -d $qPath ]; then echo "__NOT_DIR__"; exit 1; fi
            cd $qPath || exit 1
            stat -c '%F\t%s\t%Y\t%n' * .[!.]* 2>/dev/null || true
        """.trimIndent()
        val out = ShizukuApi.runShellScript(script).orEmpty()
        if (out.contains("__NOT_DIR__")) {
            throw IllegalStateException("Directory not accessible: $path")
        }
        val entries = mutableListOf<FileEntry>()
        val base = path.trimEnd('/')
        for (line in out.lineSequence()) {
            val parts = line.split('\t', limit = 4)
            if (parts.size < 4) continue
            val isDir = parts[0].contains("directory", ignoreCase = true)
            val size = parts[1].toLongOrNull() ?: 0L
            val mtimeSec = parts[2].toLongOrNull() ?: 0L
            val name = parts[3]
            if (name == "." || name == ".." || isHiddenTempFile(name)) continue
            if (!showHidden && name.startsWith(".")) continue
            entries += FileEntry(
                name = name,
                path = "$base/$name",
                isDirectory = isDir,
                size = if (isDir) 0L else size,
                lastModified = mtimeSec * 1000L,
                backend = FileBackend.SHIZUKU_ROOT,
            )
        }
        return entries
    }

    private fun sortEntries(
        entries: List<FileEntry>,
        sortBy: FileSortBy,
        sortAsc: Boolean,
    ): List<FileEntry> {
        val comparator = Comparator<FileEntry> { a, b ->
            if (a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            val cmp = when (sortBy) {
                FileSortBy.NAME -> a.name.lowercase().compareTo(b.name.lowercase())
                FileSortBy.DATE -> a.lastModified.compareTo(b.lastModified)
                FileSortBy.SIZE -> a.size.compareTo(b.size)
            }
            if (sortAsc) cmp else -cmp
        }
        return entries.sortedWith(comparator)
    }

    suspend fun rename(entry: FileEntry, newName: String): Result<FileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            require(newName.isNotBlank() && !newName.contains('/')) { "Invalid name" }
            val src = File(entry.path)
            val parent = src.parentFile ?: throw IllegalStateException("No parent directory")
            val dest = File(parent, newName)
            if (entry.backend != FileBackend.SHIZUKU_ROOT && entry.backend != FileBackend.BACKUP_PROVIDER && src.renameTo(dest)) {
                return@runCatching entry.copy(name = newName, path = dest.absolutePath)
            }
            if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                val pkg = resolveBackupProviderPkg(entry.path)
                if (pkg != null) {
                    val extras = Bundle().apply {
                        putString("src", src.absolutePath)
                        putString("dst", dest.absolutePath)
                    }
                    val res = runCatching {
                        lspApp.contentResolver.call(backupAuthority(pkg), "rename", null, extras)
                    }.getOrNull()
                    if (res != null && res.getBoolean("ok", false)) {
                        return@runCatching entry.copy(name = newName, path = dest.absolutePath)
                    }
                    if (res == null && !ShizukuApi.isPermissionGranted) {
                        throw SecurityException("Re-patch $pkg with this Manager to rename internal files without root")
                    }
                }
            }
            if (ShizukuApi.isPermissionGranted) {
                val out = ShizukuApi.runShellScript("mv -f ${shellQuote(src.absolutePath)} ${shellQuote(dest.absolutePath)} && echo __OK__").orEmpty()
                if (out.contains("__OK__")) {
                    return@runCatching entry.copy(name = newName, path = dest.absolutePath)
                }
            }
            throw IllegalStateException("Failed to rename ${entry.name}")
        }
    }

    suspend fun delete(entries: List<FileEntry>): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            var deleted = 0
            val shizukuPaths = mutableListOf<String>()
            for (entry in entries) {
                val f = File(entry.path)
                if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                    val pkg = resolveBackupProviderPkg(entry.path)
                    val res = if (pkg != null) {
                        runCatching { lspApp.contentResolver.call(backupAuthority(pkg), "delete", entry.path, null) }.getOrNull()
                    } else null
                    if (res != null && res.getBoolean("ok", false)) {
                        deleted++
                    } else if (res != null) {
                        throw IllegalStateException(res.getString("error") ?: "Cannot delete ${entry.name}")
                    } else {
                        throw SecurityException("Re-patch ${pkg ?: "this app"} with this Manager to delete internal files without root")
                    }
                } else if (entry.backend != FileBackend.SHIZUKU_ROOT && f.exists() && f.deleteRecursively()) {
                    deleted++
                } else {
                    shizukuPaths += entry.path
                }
            }
            if (shizukuPaths.isNotEmpty()) {
                if (!ShizukuApi.isPermissionGranted) {
                    throw SecurityException("Cannot delete ${shizukuPaths.first()} without Shizuku")
                }
                val cmd = shizukuPaths.joinToString(" && ") { "rm -rf ${shellQuote(it)}" } + " && echo __OK__"
                val out = ShizukuApi.runShellScript(cmd).orEmpty()
                if (!out.contains("__OK__")) {
                    throw IllegalStateException("Shizuku delete failed: $out")
                }
                deleted += shizukuPaths.size
            }
            deleted
        }
    }

    suspend fun createDirectory(parentPath: String, name: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(name.isNotBlank() && !name.contains('/')) { "Invalid folder name" }
            val dir = File(parentPath, name)
            if (!needsShizuku(parentPath) && dir.mkdirs()) {
                return@runCatching dir
            }
            val backupPkg = resolveBackupProviderPkg(parentPath)
            if (backupPkg != null) {
                val res = lspApp.contentResolver.call(backupAuthority(backupPkg), "mkdir", dir.absolutePath, null)
                if (res != null && res.getBoolean("ok", false)) return@runCatching dir
            }
            if (ShizukuApi.isPermissionGranted) {
                val out = ShizukuApi.runShellScript("mkdir -p ${shellQuote(dir.absolutePath)} && echo __OK__").orEmpty()
                if (out.contains("__OK__")) return@runCatching dir
            }
            throw IllegalStateException("Failed to create folder $name")
        }
    }

    suspend fun createFile(parentPath: String, name: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(name.isNotBlank() && !name.contains('/')) { "Invalid file name" }
            val file = File(parentPath, name)
            if (!needsShizuku(parentPath) && file.createNewFile()) {
                return@runCatching file
            }
            val backupPkg = resolveBackupProviderPkg(parentPath)
            if (backupPkg != null) {
                val res = lspApp.contentResolver.call(backupAuthority(backupPkg), "touch", file.absolutePath, null)
                if (res != null && res.getBoolean("ok", false)) return@runCatching file
            }
            if (ShizukuApi.isPermissionGranted) {
                val out = ShizukuApi.runShellScript("touch ${shellQuote(file.absolutePath)} && echo __OK__").orEmpty()
                if (out.contains("__OK__")) return@runCatching file
            }
            throw IllegalStateException("Failed to create file $name")
        }
    }

    suspend fun readTextFile(entry: FileEntry): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val f = File(entry.path)
            if (entry.backend != FileBackend.SHIZUKU_ROOT && entry.backend != FileBackend.BACKUP_PROVIDER && f.canRead()) {
                if (f.length() > MAX_TEXT_EDITOR_BYTES) {
                    throw IllegalStateException("File exceeds 2 MB text editor limit (${f.length() / 1024} KB)")
                }
                val bytes = BufferedInputStream(FileInputStream(f), STREAM_BUFFER_SIZE).use { it.readBytes() }
                return@runCatching String(bytes, StandardCharsets.UTF_8)
            }
            if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                val pkg = resolveBackupProviderPkg(entry.path)
                if (pkg != null) {
                    if (entry.size > MAX_TEXT_EDITOR_BYTES) {
                        throw IllegalStateException("File exceeds 2 MB text editor limit")
                    }
                    val stage = File(lspApp.cacheDir, "read_stage_${UUID.randomUUID()}.tmp")
                    try {
                        readViaBackupProvider(pkg, entry.path, stage)
                        return@runCatching stage.readText(StandardCharsets.UTF_8)
                    } finally {
                        stage.delete()
                    }
                }
            }
            if (ShizukuApi.isPermissionGranted) {
                val sizeOut = ShizukuApi.runShellScript("stat -c '%s' ${shellQuote(entry.path)} 2>/dev/null || echo 0").orEmpty().trim()
                val sz = sizeOut.toLongOrNull() ?: 0L
                if (sz > MAX_TEXT_EDITOR_BYTES) {
                    throw IllegalStateException("File exceeds 2 MB text editor limit")
                }
                return@runCatching ShizukuApi.runShellScript("cat ${shellQuote(entry.path)}").orEmpty()
            }
            throw SecurityException("Cannot read ${entry.name}")
        }
    }

    suspend fun writeTextFile(entry: FileEntry, content: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val f = File(entry.path)
            if (entry.backend != FileBackend.SHIZUKU_ROOT && entry.backend != FileBackend.BACKUP_PROVIDER && (f.canWrite() || f.parentFile?.canWrite() == true)) {
                val tmp = File(f.parentFile, "$TEMP_PREFIX${UUID.randomUUID()}_${f.name}")
                try {
                    BufferedOutputStream(FileOutputStream(tmp), STREAM_BUFFER_SIZE).use { out ->
                        out.write(content.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    if (!tmp.renameTo(f)) {
                        throw IllegalStateException("Atomic rename failed for ${f.name}")
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
                return@runCatching
            }
            if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                val pkg = resolveBackupProviderPkg(entry.path)
                if (pkg != null) {
                    val stage = File(lspApp.cacheDir, "write_stage_${UUID.randomUUID()}.tmp")
                    try {
                        stage.writeText(content, StandardCharsets.UTF_8)
                        writeViaBackupProvider(pkg, entry.path, stage)
                        return@runCatching
                    } finally {
                        stage.delete()
                    }
                }
            }
            if (ShizukuApi.isPermissionGranted) {
                val stage = File(lspApp.cacheDir, "edit_stage_${UUID.randomUUID()}.tmp")
                try {
                    stage.writeText(content, StandardCharsets.UTF_8)
                    val out = ShizukuApi.runShellScript(
                        "cp ${shellQuote(stage.absolutePath)} ${shellQuote(entry.path)} && echo __OK__"
                    ).orEmpty()
                    if (!out.contains("__OK__")) throw IllegalStateException("Shizuku write failed")
                } finally {
                    stage.delete()
                }
                return@runCatching
            }
            throw SecurityException("Cannot write ${entry.name}")
        }
    }

    /**
     * Streaming ZIP compression with UTF-8 filename encoding and atomic temp-file write.
     */
    suspend fun compressToZip(
        entries: List<FileEntry>,
        destZipPath: String,
        onProgress: (TransferProgress) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val destFile = File(destZipPath)
            val parent = destFile.parentFile ?: throw IllegalStateException("Invalid destination")
            val stageDir = lspApp.cacheDir
            val tmpZip = File(stageDir, "$TEMP_PREFIX${UUID.randomUUID()}_${destFile.name}")

            val total = entries.size.coerceAtLeast(1)
            var processed = 0

            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip), STREAM_BUFFER_SIZE), StandardCharsets.UTF_8).use { zos ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    for (entry in entries) {
                        processed++
                        onProgress(TransferProgress(entry.name, processed, total))
                        if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                            val pkg = resolveBackupProviderPkg(entry.path) ?: continue
                            val rel = entry.path
                                .removePrefix("/data/user/0/$pkg")
                                .removePrefix("/data/data/$pkg")
                                .trim('/')
                            val srcPrefix = if (rel.isEmpty()) "internal/" else "internal/$rel"
                            val snap = getOrFetchProviderSnapshotZip(pkg, topDirOf(pkg, entry.path))
                            ZipFile(snap, StandardCharsets.UTF_8).use { zf ->
                                val enum = zf.entries()
                                while (enum.hasMoreElements()) {
                                    val ze = enum.nextElement()
                                    val matches = if (entry.isDirectory) {
                                        ze.name == "$srcPrefix/" || ze.name.startsWith("$srcPrefix/")
                                    } else {
                                        ze.name == srcPrefix
                                    }
                                    if (!matches) continue
                                    val outName = if (entry.isDirectory) {
                                        val suffix = ze.name.removePrefix("$srcPrefix").trimStart('/')
                                        if (suffix.isEmpty()) "${entry.name}/" else "${entry.name}/$suffix"
                                    } else {
                                        entry.name
                                    }
                                    zos.putNextEntry(ZipEntry(outName))
                                    if (!ze.isDirectory) {
                                        zf.getInputStream(ze).use { ins ->
                                            var r: Int
                                            while (ins.read(buffer).also { r = it } != -1) {
                                                zos.write(buffer, 0, r)
                                            }
                                        }
                                    }
                                    zos.closeEntry()
                                }
                            }
                        } else {
                            val src = File(entry.path)
                            if (!src.exists()) continue
                            addFileToZip(zos, src, src.name, buffer)
                        }
                    }
                }
                if (!parent.exists()) parent.mkdirs()
                if (parent.canWrite()) {
                    if (destFile.exists()) destFile.delete()
                    if (!tmpZip.renameTo(destFile)) {
                        tmpZip.copyTo(destFile, overwrite = true)
                    }
                    destFile
                } else {
                    val dstPkg = resolveBackupProviderPkg(destZipPath)
                    val wroteProvider = if (dstPkg != null) {
                        runCatching { writeViaBackupProvider(dstPkg, destZipPath, tmpZip) }.getOrDefault(false)
                    } else false
                    if (wroteProvider) {
                        destFile
                    } else {
                        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        if (!dlDir.exists()) dlDir.mkdirs()
                        val fallback = File(dlDir, destFile.name)
                        tmpZip.copyTo(fallback, overwrite = true)
                        fallback
                    }
                }
            } finally {
                if (tmpZip.exists()) tmpZip.delete()
            }
        }
    }

    private fun addFileToZip(
        zos: ZipOutputStream,
        file: File,
        entryName: String,
        buffer: ByteArray,
    ) {
        if (file.isDirectory) {
            val dirEntry = if (entryName.endsWith("/")) entryName else "$entryName/"
            zos.putNextEntry(ZipEntry(dirEntry))
            zos.closeEntry()
            val children = file.listFiles() ?: return
            for (child in children) {
                if (isHiddenTempFile(child.name)) continue
                addFileToZip(zos, child, "$dirEntry${child.name}", buffer)
            }
        } else {
            zos.putNextEntry(ZipEntry(entryName))
            BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { bis ->
                var read: Int
                while (bis.read(buffer).also { read = it } != -1) {
                    zos.write(buffer, 0, read)
                }
            }
            zos.closeEntry()
        }
    }

    /**
     * Streaming ZIP extraction with UTF-8 filename decoding, Zip-Slip protection, and atomic per-file writes.
     */
    suspend fun extractZip(
        zipPath: String,
        destDirPath: String,
        onProgress: (TransferProgress) -> Unit = {},
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val zipFile = File(zipPath)
            val destDir = File(destDirPath)
            if (!destDir.exists()) destDir.mkdirs()
            val destCanonical = destDir.canonicalPath + File.separator
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var count = 0

            ZipFile(zipFile, StandardCharsets.UTF_8).use { zf ->
                val total = zf.size().coerceAtLeast(1)
                val enum = zf.entries()
                while (enum.hasMoreElements()) {
                    val ze = enum.nextElement()
                    count++
                    onProgress(TransferProgress(ze.name, count, total))
                    val out = File(destDir, ze.name)
                    if (!out.canonicalPath.startsWith(destCanonical)) {
                        throw SecurityException("Blocked Zip-Slip entry: ${ze.name}")
                    }
                    if (ze.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        val tmp = File(out.parentFile, "$TEMP_PREFIX${UUID.randomUUID()}_${out.name}")
                        try {
                            zf.getInputStream(ze).use { ins ->
                                BufferedOutputStream(FileOutputStream(tmp), STREAM_BUFFER_SIZE).use { bos ->
                                    var r: Int
                                    while (ins.read(buffer).also { r = it } != -1) {
                                        bos.write(buffer, 0, r)
                                    }
                                    bos.flush()
                                }
                            }
                            if (out.exists()) out.delete()
                            if (!tmp.renameTo(out)) {
                                throw IllegalStateException("Failed to commit extracted file: ${out.name}")
                            }
                        } finally {
                            if (tmp.exists()) tmp.delete()
                        }
                    }
                }
            }
            count
        }
    }

    fun generateNonConflictingName(parent: File, originalName: String): File {
        val dot = originalName.lastIndexOf('.')
        val base = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = File(parent, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    /**
     * Copies or moves [sources] into [destDirPath] with conflict resolution and atomic temp-file writes.
     */
    suspend fun copyOrMove(
        sources: List<FileEntry>,
        destDirPath: String,
        isMove: Boolean,
        resolveConflict: suspend (source: FileEntry, existingDest: File) -> ConflictDecision,
        onProgress: (TransferProgress) -> Unit = {},
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val destDir = File(destDirPath)
            if (!destDir.exists()) destDir.mkdirs()

            var stickyFileAction: ConflictAction? = null
            var stickyDirAction: ConflictAction? = null
            var count = 0
            val total = sources.size.coerceAtLeast(1)
            val buffer = ByteArray(STREAM_BUFFER_SIZE)

            suspend fun decide(srcEntry: FileEntry, target: File): ConflictAction {
                val sticky = if (srcEntry.isDirectory) stickyDirAction else stickyFileAction
                if (sticky != null) return sticky
                val decision = resolveConflict(srcEntry, target)
                if (decision.applyToAll) {
                    if (srcEntry.isDirectory) stickyDirAction = decision.action
                    else stickyFileAction = decision.action
                }
                return decision.action
            }

            suspend fun copyRecursive(src: File, dst: File, backend: FileBackend): Boolean {
                if (src.isDirectory) {
                    var actualDst = dst
                    if (actualDst.exists()) {
                        val action = decide(
                            FileEntry(src.name, src.absolutePath, true, 0L, src.lastModified(), backend),
                            actualDst,
                        )
                        when (action) {
                            ConflictAction.SKIP -> return false
                            ConflictAction.RENAME -> actualDst = generateNonConflictingName(actualDst.parentFile!!, actualDst.name)
                            ConflictAction.OVERWRITE -> actualDst.deleteRecursively()
                            ConflictAction.MERGE_FOLDER -> Unit
                        }
                    }
                    if (!actualDst.exists()) actualDst.mkdirs()
                    val children = src.listFiles() ?: emptyArray()
                    for (child in children) {
                        if (isHiddenTempFile(child.name)) continue
                        copyRecursive(child, File(actualDst, child.name), backend)
                    }
                    return true
                } else {
                    var actualDst = dst
                    if (actualDst.exists()) {
                        val action = decide(
                            FileEntry(src.name, src.absolutePath, false, src.length(), src.lastModified(), backend),
                            actualDst,
                        )
                        when (action) {
                            ConflictAction.SKIP -> return false
                            ConflictAction.RENAME -> actualDst = generateNonConflictingName(actualDst.parentFile!!, actualDst.name)
                            ConflictAction.OVERWRITE, ConflictAction.MERGE_FOLDER -> Unit
                        }
                    }
                    actualDst.parentFile?.mkdirs()
                    val tmp = File(actualDst.parentFile, "$TEMP_PREFIX${UUID.randomUUID()}_${actualDst.name}")
                    try {
                        BufferedInputStream(FileInputStream(src), STREAM_BUFFER_SIZE).use { bis ->
                            BufferedOutputStream(FileOutputStream(tmp), STREAM_BUFFER_SIZE).use { bos ->
                                var r: Int
                                while (bis.read(buffer).also { r = it } != -1) {
                                    bos.write(buffer, 0, r)
                                }
                                bos.flush()
                            }
                        }
                        if (actualDst.exists()) actualDst.delete()
                        if (!tmp.renameTo(actualDst)) {
                            throw IllegalStateException("Atomic rename failed: ${actualDst.name}")
                        }
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                    return true
                }
            }

            for ((idx, entry) in sources.withIndex()) {
                onProgress(TransferProgress(entry.name, idx + 1, total))
                val srcFile = File(entry.path)
                val target = File(destDir, entry.name)

                val dstProviderPkg = resolveBackupProviderPkg(destDirPath)
                if (entry.backend == FileBackend.BACKUP_PROVIDER || (dstProviderPkg != null && !destDir.canWrite())) {
                    val srcPkg = resolveBackupProviderPkg(entry.path)
                    suspend fun transferFromProvider(e: FileEntry, dstParent: File) {
                        val dstItem = File(dstParent, e.name)
                        if (e.isDirectory) {
                            dstItem.mkdirs()
                            val children = listViaBackupProvider(srcPkg!!, e.path, showHidden = true).orEmpty()
                            for (c in children) transferFromProvider(c, dstItem)
                        } else {
                            var actualDst = dstItem
                            if (actualDst.exists()) {
                                when (decide(e, actualDst)) {
                                    ConflictAction.SKIP -> return
                                    ConflictAction.RENAME -> actualDst = generateNonConflictingName(dstParent, e.name)
                                    ConflictAction.OVERWRITE, ConflictAction.MERGE_FOLDER -> Unit
                                }
                            }
                            val tmp = File(dstParent, "$TEMP_PREFIX${UUID.randomUUID()}_${actualDst.name}")
                            try {
                                readViaBackupProvider(srcPkg!!, e.path, tmp)
                                if (actualDst.exists()) actualDst.delete()
                                if (!tmp.renameTo(actualDst)) throw IllegalStateException("Rename failed")
                            } finally {
                                if (tmp.exists()) tmp.delete()
                            }
                        }
                    }

                    suspend fun transferToProvider(src: File, dstParentPath: String) {
                        val dstItemPath = "${dstParentPath.trimEnd('/')}/${src.name}"
                        if (src.isDirectory) {
                            lspApp.contentResolver.call(backupAuthority(dstProviderPkg!!), "mkdir", dstItemPath, null)
                            for (c in src.listFiles().orEmpty()) {
                                if (!isHiddenTempFile(c.name)) transferToProvider(c, dstItemPath)
                            }
                        } else {
                            writeViaBackupProvider(dstProviderPkg!!, dstItemPath, src)
                        }
                    }

                    if (entry.backend == FileBackend.BACKUP_PROVIDER && dstProviderPkg == null && srcPkg != null) {
                        transferFromProvider(entry, destDir)
                        if (isMove) delete(listOf(entry))
                        count++
                        continue
                    } else if (dstProviderPkg != null && entry.backend != FileBackend.BACKUP_PROVIDER) {
                        transferToProvider(srcFile, destDirPath)
                        if (isMove) srcFile.deleteRecursively()
                        count++
                        continue
                    }
                }

                if (entry.backend == FileBackend.SHIZUKU_ROOT || needsShizuku(destDirPath)) {
                    if (!ShizukuApi.isPermissionGranted) {
                        throw SecurityException("Shizuku required for ${entry.path}")
                    }
                    var finalTarget = target
                    if (finalTarget.exists()) {
                        when (decide(entry, finalTarget)) {
                            ConflictAction.SKIP -> continue
                            ConflictAction.RENAME -> finalTarget = generateNonConflictingName(destDir, entry.name)
                            ConflictAction.OVERWRITE, ConflictAction.MERGE_FOLDER -> Unit
                        }
                    }
                    val tmpPath = "${destDir.absolutePath}/$TEMP_PREFIX${UUID.randomUUID()}_${finalTarget.name}"
                    val opCmd = if (isMove) {
                        "mv -f ${shellQuote(entry.path)} ${shellQuote(finalTarget.absolutePath)}"
                    } else {
                        "cp -a ${shellQuote(entry.path)} ${shellQuote(tmpPath)} && mv -f ${shellQuote(tmpPath)} ${shellQuote(finalTarget.absolutePath)}"
                    }
                    val out = ShizukuApi.runShellScript("$opCmd && echo __OK__").orEmpty()
                    if (!out.contains("__OK__")) {
                        ShizukuApi.runShellScript("rm -rf ${shellQuote(tmpPath)}")
                        throw IllegalStateException("Transfer failed for ${entry.name}")
                    }
                    count++
                } else {
                    if (isMove && srcFile.parentFile?.absolutePath == destDir.absolutePath) {
                        continue
                    }
                    if (isMove && !target.exists() && srcFile.renameTo(target)) {
                        count++
                        continue
                    }
                    if (copyRecursive(srcFile, target, entry.backend)) {
                        if (isMove) srcFile.deleteRecursively()
                        count++
                    }
                }
            }
            count
        }
    }

    /**
     * Resolves MIME type and opens the system chooser for [entry], avoiding the VFiles-documented
     * pitfall where apps with no declared specific MIME type (only wildcard) are hidden by strict queries.
     */
    suspend fun openWith(context: Context, entry: FileEntry): OpenWithResult = withContext(Dispatchers.IO) {
        runCatching {
            val readableFile: File = if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                val pkg = resolveBackupProviderPkg(entry.path)
                    ?: return@withContext OpenWithResult.Error("Cannot resolve app for ${entry.name}")
                val cacheFolder = File(context.cacheDir, "open_with").apply { mkdirs() }
                val staged = File(cacheFolder, entry.name)
                readViaBackupProvider(pkg, entry.path, staged)
                staged
            } else if (entry.backend == FileBackend.SHIZUKU_ROOT || !File(entry.path).canRead()) {
                if (!ShizukuApi.isPermissionGranted) {
                    return@withContext OpenWithResult.Error("Cannot read ${entry.name} without Shizuku")
                }
                val cacheFolder = File(context.cacheDir, "open_with").apply { mkdirs() }
                val staged = File(cacheFolder, entry.name)
                val out = ShizukuApi.runShellScript(
                    "cp ${shellQuote(entry.path)} ${shellQuote(staged.absolutePath)} && chmod 644 ${shellQuote(staged.absolutePath)} && echo __OK__"
                ).orEmpty()
                if (!out.contains("__OK__") || !staged.exists()) {
                    return@withContext OpenWithResult.Error("Failed to stage file for viewing")
                }
                staged
            } else {
                File(entry.path)
            }

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.patched",
                readableFile,
            )
            val mime = detectMimeType(entry.name)
            val pm = context.packageManager

            fun queryHandlers(type: String, flags: Int): List<android.content.pm.ResolveInfo> {
                val probe = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, type)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(probe, flags)
                }.filter { it.activityInfo.packageName != context.packageName }
            }

            val specificHandlers = queryHandlers(mime, PackageManager.MATCH_DEFAULT_ONLY)
                .ifEmpty { queryHandlers(mime, 0) }
            val effectiveMime = if (specificHandlers.isNotEmpty()) mime else "*/*"
            val fallbackHandlers = if (specificHandlers.isNotEmpty()) {
                specificHandlers
            } else {
                queryHandlers("*/*", PackageManager.MATCH_DEFAULT_ONLY).ifEmpty { queryHandlers("*/*", 0) }
            }

            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, effectiveMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(viewIntent, "Open ${entry.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val selfComp = ComponentName(context, "org.lsposed.lspatch.ui.activity.MainActivity")
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(selfComp))
            }
            withContext(Dispatchers.Main) {
                context.startActivity(chooser)
            }
            if (fallbackHandlers.isEmpty()) {
                return@withContext OpenWithResult.Opened
            }
            OpenWithResult.Opened
        }.getOrElse { OpenWithResult.Error(it.message ?: "Failed to open file") }
    }

    /**
     * Loads patched app shortcuts (real /data/data/<pkg>, redirected container, and customRule targets)
     * from the exact same config source used by StorageDashboardManager and BackupManager.
     */
    suspend fun loadAppStorageShortcuts(): List<AppStorageShortcut> = withContext(Dispatchers.IO) {
        LSPPackageManager.appList
            .filter { it.isLSPatched }
            .map { appInfo ->
                val pkg = appInfo.app.packageName
                val staticConfig = PatchInputs.configOf(appInfo)
                val isRedirected = BackupManager.isRedirectEnabled(pkg, staticConfig)
                val container = BackupManager.getEffectiveContainerPath(pkg, staticConfig)
                val internalPath = appInfo.app.dataDir ?: "/data/user/0/$pkg"

                val rawRules = staticConfig?.customRules?.toList().orEmpty()
                val resolvedRules = rawRules.mapNotNull { rule ->
                    val eq = rule.indexOf('=')
                    if (eq <= 0 || eq >= rule.length - 1) return@mapNotNull null
                    val virt = rule.substring(0, eq).trim()
                    val real = rule.substring(eq + 1).trim()
                        .replace("{pkg}", pkg)
                        .replace("{container}", container ?: "/storage/emulated/0/Containers/$pkg")
                    virt to real
                }

                AppStorageShortcut(
                    packageName = pkg,
                    label = appInfo.label,
                    isRedirected = isRedirected,
                    internalDataPath = internalPath,
                    containerPath = container,
                    customRulePaths = resolvedRules,
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}

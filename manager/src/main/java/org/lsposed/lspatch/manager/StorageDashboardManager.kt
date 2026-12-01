package org.lsposed.lspatch.manager

import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.util.LSPPackageManager
import org.lsposed.lspatch.util.ShizukuApi
import java.io.File

data class CustomRuleStorageStat(
    val rule: String,
    val realPath: String,
    val bytes: Long,
)

data class AppStorageBreakdown(
    val packageName: String,
    val label: String,
    val isRedirected: Boolean,
    val privatePath: String,
    val privateBytes: Long,
    val externalPath: String,
    val externalBytes: Long,
    val containerPath: String?,
    val customRuleStats: List<CustomRuleStorageStat>,
)

data class OrphanedContainer(
    val packageName: String,
    val path: String,
    val bytes: Long,
)

data class StorageDashboardSnapshot(
    val apps: List<AppStorageBreakdown>,
    val orphans: List<OrphanedContainer>,
)

object StorageDashboardManager {
    private const val DEFAULT_CONTAINERS_ROOT = "/storage/emulated/0/Containers"

    private fun dirSize(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun queryBackupProviderPrivateBytes(pkg: String): Long =
        runCatching {
            val res = lspApp.contentResolver.call("$pkg.lspatch.backup", "getStorageStats", null, null)
            res?.getLong("privateBytes", 0L) ?: 0L
        }.getOrDefault(0L)

    private fun queryStorageStats(appInfo: LSPPackageManager.AppInfo): StorageStats? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return runCatching {
            val ssm = lspApp.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
                ?: return null
            ssm.queryStatsForPackage(
                appInfo.app.storageUuid,
                appInfo.app.packageName,
                Process.myUserHandle(),
            )
        }.getOrNull()
    }

    private suspend fun batchDuKilobytes(paths: List<String>): Map<String, Long> {
        if (paths.isEmpty() || !ShizukuApi.isPermissionGranted) return emptyMap()
        val unique = paths.distinct()
        val script = unique.joinToString("\n") { p ->
            val q = "'" + p.replace("'", "'\\''") + "'"
            "du -sk $q 2>/dev/null"
        }
        val output = runCatching { ShizukuApi.runShellScript(script) }.getOrNull().orEmpty()
        if (output.isBlank()) return emptyMap()
        val result = HashMap<String, Long>()
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val sep = trimmed.indexOfFirst { it == '\t' || it == ' ' }
            if (sep <= 0) continue
            val kb = trimmed.substring(0, sep).trim().toLongOrNull() ?: continue
            val path = trimmed.substring(sep).trim()
            if (path.isNotEmpty()) {
                result[path] = kb * 1024L
            }
        }
        return result
    }

    suspend fun loadSnapshot(): StorageDashboardSnapshot = withContext(Dispatchers.IO) {
        val allApps = LSPPackageManager.appList.toList()
        val installedApps = allApps.filter { it.isLSPatched }
        val installedPkgs = allApps.map { it.app.packageName }.toSet()

        val shizukuNeededPaths = mutableListOf<String>()

        data class Draft(
            val pkg: String,
            val label: String,
            val isRedirected: Boolean,
            val privatePath: String,
            val privateBytes: Long,
            val externalPath: String,
            val externalBytes: Long,
            val containerPath: String?,
            val realDataDir: String,
            val extDataDir: String,
            val extObbDir: String,
        )

        val drafts = installedApps.map { appInfo ->
            val pkg = appInfo.app.packageName
            val staticConfig = PatchInputs.configOf(appInfo)
            val isRedirected = BackupManager.isRedirectEnabled(pkg, staticConfig)
            val effectiveContainer = BackupManager.getEffectiveContainerPath(pkg, staticConfig)
            val realDataDir = appInfo.app.dataDir ?: "/data/user/0/$pkg"
            val extDataDir = "/storage/emulated/0/Android/data/$pkg"
            val extObbDir = "/storage/emulated/0/Android/obb/$pkg"

            val privatePath: String
            val externalPath: String
            var privateBytes: Long
            var externalBytes: Long

            if (isRedirected && effectiveContainer != null) {
                val cDataData = "$effectiveContainer/data/data/$pkg"
                val cDataUser0 = "$effectiveContainer/data/user/0/$pkg"
                privatePath = cDataData
                externalPath = effectiveContainer

                val cPrivateBytes = dirSize(File(cDataData)) + dirSize(File(cDataUser0))
                val cTotalBytes = dirSize(File(effectiveContainer))
                privateBytes = if (cPrivateBytes > 0L) {
                    cPrivateBytes
                } else {
                    queryBackupProviderPrivateBytes(pkg).takeIf { it > 0L }
                        ?: queryStorageStats(appInfo)?.dataBytes
                        ?: 0L
                }
                val cExternalBytes = (cTotalBytes - cPrivateBytes).coerceAtLeast(0L)
                val unredirectedExtBytes = dirSize(File(extDataDir)) + dirSize(File(extObbDir))
                externalBytes = cExternalBytes + unredirectedExtBytes
            } else {
                privatePath = realDataDir
                externalPath = extDataDir

                privateBytes = queryBackupProviderPrivateBytes(pkg)
                if (privateBytes == 0L) {
                    privateBytes = queryStorageStats(appInfo)?.dataBytes ?: 0L
                }
                externalBytes = dirSize(File(extDataDir)) + dirSize(File(extObbDir))
            }

            if (privateBytes == 0L) {
                shizukuNeededPaths += realDataDir
            }
            if (externalBytes == 0L) {
                shizukuNeededPaths += extDataDir
                shizukuNeededPaths += extObbDir
            }

            Draft(
                pkg = pkg,
                label = appInfo.label,
                isRedirected = isRedirected,
                privatePath = privatePath,
                privateBytes = privateBytes,
                externalPath = externalPath,
                externalBytes = externalBytes,
                containerPath = effectiveContainer,
                realDataDir = realDataDir,
                extDataDir = extDataDir,
                extObbDir = extObbDir,
            )
        }

        val duMap = batchDuKilobytes(shizukuNeededPaths)

        val appBreakdowns = drafts.map { d ->
            val finalPrivate = if (d.privateBytes > 0L) {
                d.privateBytes
            } else {
                duMap[d.realDataDir] ?: 0L
            }
            val finalExternal = if (d.externalBytes > 0L) {
                d.externalBytes
            } else {
                (duMap[d.extDataDir] ?: 0L) + (duMap[d.extObbDir] ?: 0L)
            }
            AppStorageBreakdown(
                packageName = d.pkg,
                label = d.label,
                isRedirected = d.isRedirected,
                privatePath = d.privatePath,
                privateBytes = finalPrivate,
                externalPath = d.externalPath,
                externalBytes = finalExternal,
                containerPath = d.containerPath,
                customRuleStats = emptyList(),
            )
        }.sortedByDescending { it.privateBytes + it.externalBytes }

        val orphans = mutableListOf<OrphanedContainer>()
        val root = File(DEFAULT_CONTAINERS_ROOT)
        if (root.exists() && root.isDirectory) {
            root.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name !in installedPkgs) {
                    orphans += OrphanedContainer(
                        packageName = child.name,
                        path = child.absolutePath,
                        bytes = dirSize(child),
                    )
                }
            }
        }

        StorageDashboardSnapshot(apps = appBreakdowns, orphans = orphans.sortedByDescending { it.bytes })
    }

    suspend fun cleanOrphanedContainers(orphans: List<OrphanedContainer>): Int = withContext(Dispatchers.IO) {
        var cleaned = 0
        for (o in orphans) {
            val f = File(o.path)
            if (f.exists() && f.deleteRecursively()) {
                cleaned++
            }
        }
        cleaned
    }
}

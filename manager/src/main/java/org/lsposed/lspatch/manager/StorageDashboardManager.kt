package org.lsposed.lspatch.manager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.util.LSPPackageManager
import java.io.File

data class CustomRuleStorageStat(
    val rule: String,
    val realPath: String,
    val bytes: Long,
)

data class AppStorageBreakdown(
    val packageName: String,
    val label: String,
    val privateBytes: Long,
    val containerBytes: Long,
    val containerPath: String,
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

    suspend fun loadSnapshot(): StorageDashboardSnapshot = withContext(Dispatchers.IO) {
        val allApps = LSPPackageManager.appList.toList()
        val installedApps = allApps.filter { it.isLSPatched }
        val installedPkgs = allApps.map { it.app.packageName }.toSet()

        val appBreakdowns = installedApps.map { appInfo ->
            val pkg = appInfo.app.packageName
            val containerPath = "$DEFAULT_CONTAINERS_ROOT/$pkg"

            val privateBytes = runCatching {
                val res = lspApp.contentResolver.call("$pkg.lspatch.backup", "getStorageStats", null, null)
                res?.getLong("privateBytes", 0L) ?: 0L
            }.getOrDefault(0L)

            val containerBytes = dirSize(File(containerPath))

            AppStorageBreakdown(
                packageName = pkg,
                label = appInfo.label,
                privateBytes = privateBytes,
                containerBytes = containerBytes,
                containerPath = containerPath,
                customRuleStats = emptyList(),
            )
        }.sortedByDescending { it.containerBytes + it.privateBytes }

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

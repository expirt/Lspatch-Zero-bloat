package org.lsposed.lspatch.manager

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.config.AppFeaturesStore
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.share.FeatureConfig
import java.io.File

data class AppProfileInfo(
    val name: String,
    val isActive: Boolean,
    val hasSnapshot: Boolean,
)

object ProfileManager {
    private const val DEFAULT_PROFILE = "Default"

    private fun pkgRoot(pkg: String): File =
        File(File(lspApp.filesDir, "profiles"), pkg).apply { mkdirs() }

    private fun profileDir(pkg: String, name: String): File =
        File(pkgRoot(pkg), name).apply { mkdirs() }

    fun getActiveProfileName(pkg: String): String {
        val f = File(pkgRoot(pkg), "active_profile.txt")
        return if (f.exists()) f.readText().trim().ifBlank { DEFAULT_PROFILE } else DEFAULT_PROFILE
    }

    private fun setActiveProfileName(pkg: String, name: String) {
        File(pkgRoot(pkg), "active_profile.txt").writeText(name)
    }

    fun listProfiles(pkg: String): List<AppProfileInfo> {
        val root = pkgRoot(pkg)
        val active = getActiveProfileName(pkg)
        profileDir(pkg, DEFAULT_PROFILE)
        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()
        return dirs.map { dir ->
            AppProfileInfo(
                name = dir.name,
                isActive = dir.name == active,
                hasSnapshot = File(dir, "data.zip").exists(),
            )
        }
    }

    fun createProfile(pkg: String, name: String): Boolean {
        val clean = name.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (clean.isBlank()) return false
        val dir = profileDir(pkg, clean)
        val fc = FeatureConfig().apply {
            identitySpoofEnabled = true
            androidId = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        }
        AppFeaturesStore.get(pkg)?.let { existing ->
            fc.antiDetectionEnabled = existing.antiDetectionEnabled
            fc.hideLspatchTraces = existing.hideLspatchTraces
            fc.hidePackages = existing.hidePackages
            fc.hideDevOptions = existing.hideDevOptions
            fc.maskProcMaps = existing.maskProcMaps
        }
        File(dir, "features.json").writeText(com.google.gson.Gson().toJson(fc))
        return true
    }

    fun deleteProfile(pkg: String, name: String): Boolean {
        if (name == DEFAULT_PROFILE || name == getActiveProfileName(pkg)) return false
        return File(pkgRoot(pkg), name).deleteRecursively()
    }

    suspend fun switchProfile(
        pkg: String,
        targetProfile: String,
        containerPath: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val current = getActiveProfileName(pkg)
            if (current == targetProfile) return@runCatching "Already on '$targetProfile'"

            // 1. Snapshot current active profile
            val curDir = profileDir(pkg, current)
            val curZip = File(curDir, "data.zip")
            runCatching {
                lspApp.contentResolver.openFileDescriptor(Uri.fromFile(curZip), "w")?.use { pfd ->
                    val extras = android.os.Bundle().apply { putParcelable("pfd", pfd) }
                    lspApp.contentResolver.call("$pkg.lspatch.backup", "backup", null, extras)
                }
            }
            AppFeaturesStore.get(pkg)?.let { curFc ->
                File(curDir, "features.json").writeText(com.google.gson.Gson().toJson(curFc))
            }

            // 2. Restore target profile
            val tgtDir = profileDir(pkg, targetProfile)
            val tgtZip = File(tgtDir, "data.zip")
            if (tgtZip.exists()) {
                BackupManager.restoreApp(pkg, Uri.fromFile(tgtZip), containerPath).getOrThrow()
            } else {
                runCatching { Runtime.getRuntime().exec(arrayOf("am", "force-stop", pkg)).waitFor() }
            }

            val tgtFcFile = File(tgtDir, "features.json")
            if (tgtFcFile.exists()) {
                runCatching {
                    val fc = com.google.gson.Gson().fromJson(tgtFcFile.readText(), FeatureConfig::class.java)
                    if (fc != null) AppFeaturesStore.put(pkg, fc)
                }
            }

            setActiveProfileName(pkg, targetProfile)
            "Switched to profile '$targetProfile'"
        }
    }
}

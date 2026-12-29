package org.lsposed.lspatch.manager

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.os.BundleCompat
import org.lsposed.lspatch.config.AppFeaturesStore
import org.lsposed.lspatch.config.AppSelfTestStore
import org.lsposed.lspatch.config.Configs
import org.lsposed.lspatch.share.memedit.MemEditTargetInfo
import java.io.File

/**
 * Lightweight exported ContentProvider allowing Local-mode (dynamic) patched apps to fetch
 * their latest [org.lsposed.lspatch.share.FeatureConfig] at startup. Each caller can only read
 * the config belonging to its own calling UID/package.
 */
class ManagerConfigProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        if (method == "getAppFeatures") {
            val uid = Binder.getCallingUid()
            val pkgs = ctx.packageManager.getPackagesForUid(uid)
            val targetPkg = if (arg != null && pkgs?.contains(arg) == true) arg else pkgs?.firstOrNull()
            if (targetPkg != null) {
                val json = AppFeaturesStore.getJson(targetPkg)
                return Bundle().apply { putString("featuresJson", json ?: "") }
            }
        } else if (method == "getCustomFontFd") {
            val uid = Binder.getCallingUid()
            val pkgs = ctx.packageManager.getPackagesForUid(uid)
            val targetPkg = if (arg != null && pkgs?.contains(arg) == true) arg else pkgs?.firstOrNull()
            if (targetPkg != null) {
                val fc = AppFeaturesStore.get(targetPkg)
                val path = fc?.customFontPath?.takeIf { fc.customFontEnabled && it.isNotBlank() }
                if (path != null) {
                    val file = File(path)
                    if (file.exists() && file.isFile && file.canRead()) {
                        return runCatching {
                            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                            Bundle().apply {
                                putParcelable("pfd", pfd)
                                putString("fontStamp", "${file.lastModified()}_${file.length()}")
                            }
                        }.getOrElse { Bundle() }
                    }
                }
            }
        } else if (method == "registerMemEditAgent") {
            val uid = Binder.getCallingUid()
            val pid = Binder.getCallingPid()
            extras?.classLoader = MemEditTargetInfo::class.java.classLoader
            val agentBinder = extras?.getBinder("agent")
            val info = extras?.let {
                BundleCompat.getParcelable(it, "info", MemEditTargetInfo::class.java)
            }
            val ok = MemEditBridgeRegistry.registerAgent(uid, pid, info, agentBinder)
            return Bundle().apply { putBoolean("ok", ok) }
        } else if (method == "getMemEditRegistry") {
            if (Binder.getCallingUid() == Process.myUid()) {
                return Bundle().apply {
                    putBinder("registry", MemEditBridgeRegistry.asBinder())
                }
            }
        } else if (method == "getVerifierSettings") {
            return Bundle().apply {
                putBoolean("enabled", Configs.verifierEnabled)
                putString("logsRootDir", Configs.logsRootDir)
            }
        } else if (method == "reportSelfTest") {
            val uid = Binder.getCallingUid()
            val pkgs = ctx.packageManager.getPackagesForUid(uid)
            val targetPkg = if (arg != null && pkgs?.contains(arg) == true) arg else pkgs?.firstOrNull()
            val reportJson = extras?.getString("reportJson")
            if (!Configs.verifierEnabled) {
                return Bundle().apply { putBoolean("ok", true); putBoolean("disabled", true) }
            }
            if (targetPkg != null && !reportJson.isNullOrBlank()) {
                AppSelfTestStore.putJson(targetPkg, reportJson)
                runCatching {
                    val rootDir = File(Configs.logsRootDir.ifBlank { "/storage/emulated/0/.lspatch_logs" })
                    val appDir = File(rootDir, targetPkg).apply { if (!exists()) mkdirs() }
                    val pretty = AppSelfTestStore.formatAsText(targetPkg, reportJson)
                    File(appDir, "verify.log").writeText(pretty)
                }
                return Bundle().apply { putBoolean("ok", true) }
            }
        }
        return Bundle()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

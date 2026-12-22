package org.lsposed.lspatch.util

import org.lsposed.lspatch.util.LSPPackageManager.AppInfo
import java.io.File
import java.util.zip.ZipFile

object PairipHelper {

    fun hasPairip(app: AppInfo): Boolean {
        val ai = app.app
        val nativeDir = ai.nativeLibraryDir
        if (nativeDir != null && File(nativeDir, "libpairipcore.so").exists()) {
            return true
        }
        val paths = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
        for (p in paths) {
            try {
                ZipFile(p).use { z ->
                    val entries = z.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name
                        if (name.endsWith("/libpairipcore.so") || name == "libpairipcore.so") {
                            return true
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return false
    }
}

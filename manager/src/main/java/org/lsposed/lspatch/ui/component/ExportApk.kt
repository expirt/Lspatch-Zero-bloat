package org.lsposed.lspatch.ui.component

import org.matrix.vector.ui.show
import org.matrix.vector.ui.SnackbarTone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.R
import org.lsposed.lspatch.ui.navigation.BuiltInFilePicker
import org.lsposed.lspatch.ui.navigation.FileSelection
import org.lsposed.lspatch.ui.util.LocalSnackbarHost
import org.matrix.vector.ui.navigation.LocalNavigator
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private object PendingExport {
    var files: List<File> = emptyList()
    var outName: String = "patched.apk"
}

/** Handed back by [rememberExportApk]; call [export] with the apks to save. */
class ExportApkLauncher internal constructor(
    private val onExport: (String, List<File>) -> Unit,
) {
    fun export(label: String, files: List<File>) = onExport(label, files)
}

/**
 * Saves patched apks wherever the user asks, once, on demand.
 */
@Composable
fun rememberExportApk(): ExportApkLauncher {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current
    val running = stringResource(R.string.patch_export_running)
    val done = stringResource(R.string.patch_export_done)
    val failed = stringResource(R.string.patch_export_failed)
    val nav = LocalNavigator.current

    val pendingSelections by FileSelection.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pendingSelections) {
        val dirPath = FileSelection.consume("export_apk_dir")?.firstOrNull() ?: return@LaunchedEffect
        val files = PendingExport.files
        val outName = PendingExport.outName
        PendingExport.files = emptyList()
        if (files.isEmpty()) return@LaunchedEffect
        scope.launch {
            launch { snackbarHost.show(running, SnackbarTone.Working) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val outDir = File(dirPath)
                    if (!outDir.exists()) outDir.mkdirs()
                    val outFile = File(outDir, outName)
                    outFile.outputStream().use { output ->
                        if (files.size == 1) {
                            files.first().inputStream().use { it.copyTo(output) }
                        } else {
                            ZipOutputStream(output).use { zip ->
                                files.forEach { file ->
                                    zip.putNextEntry(ZipEntry(file.name))
                                    file.inputStream().use { it.copyTo(zip) }
                                    zip.closeEntry()
                                }
                            }
                        }
                    }
                    outFile.absolutePath
                }
            }
            val savedPath = result.getOrNull()
            snackbarHost.show(
                if (savedPath != null) "$done: $savedPath" else "$failed: ${result.exceptionOrNull()?.message ?: ""}",
                if (savedPath != null) SnackbarTone.Success else SnackbarTone.Failure,
            )
        }
    }

    return remember(nav) {
        ExportApkLauncher { label, files ->
            if (files.isEmpty()) return@ExportApkLauncher
            PendingExport.files = files
            val safe = label.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "patched" }
            PendingExport.outName = if (files.size == 1) "$safe.apk" else "$safe-apks.zip"
            nav.go(
                BuiltInFilePicker(
                    requestedBy = "export_apk_dir",
                    title = "Select Export Folder",
                    selectDirectory = true,
                )
            )
        }
    }
}

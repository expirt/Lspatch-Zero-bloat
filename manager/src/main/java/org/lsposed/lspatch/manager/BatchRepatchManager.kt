/*
 * Copyright (C) 2026 LSPatch Contributors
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

import android.content.pm.PackageInstaller
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.Patcher
import org.lsposed.lspatch.data.model.PatchOrigin
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.data.repository.PatchOutputStore
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.ui.page.rePatchRequestFor
import org.lsposed.lspatch.util.LSPPackageManager
import org.lsposed.lspatch.util.ShizukuApi
import org.lsposed.lspatch.util.ShizukuOp
import org.lsposed.patch.util.Logger
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class BatchUpdateAction {
    INSTALL_ALL,
    EXPORT_ALL,
}

data class BatchUpdateState(
    val isRunning: Boolean = false,
    val finished: Boolean = false,
    val action: BatchUpdateAction = BatchUpdateAction.INSTALL_ALL,
    val currentAppLabel: String = "",
    val currentStage: String = "",
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val succeeded: List<String> = emptyList(),
    val failed: List<Pair<String, String>> = emptyList(),
    val exportDir: String? = null,
)

object BatchRepatchManager {

    private const val TAG = "BatchRepatchManager"

    private val _state = MutableStateFlow(BatchUpdateState())
    val state: StateFlow<BatchUpdateState> = _state.asStateFlow()

    @Volatile
    var pendingExportApps: List<LSPPackageManager.AppInfo> = emptyList()

    fun dismissResult() {
        if (!_state.value.isRunning) {
            _state.value = BatchUpdateState()
        }
    }

    fun start(
        apps: List<LSPPackageManager.AppInfo>,
        action: BatchUpdateAction,
        exportDir: String? = null,
    ) {
        if (_state.value.isRunning || apps.isEmpty()) return
        _state.value = BatchUpdateState(
            isRunning = true,
            finished = false,
            action = action,
            totalCount = apps.size,
            exportDir = exportDir,
        )

        lspApp.globalScope.launch {
            val succeeded = mutableListOf<String>()
            val failed = mutableListOf<Pair<String, String>>()
            val useShizuku = if (action == BatchUpdateAction.INSTALL_ALL) {
                ShizukuApi.ensureReadyOrFallback(ShizukuOp.Install)
            } else {
                false
            }

            apps.forEachIndexed { idx, appInfo ->
                val pkg = appInfo.app.packageName
                _state.value = _state.value.copy(
                    currentIndex = idx + 1,
                    currentAppLabel = appInfo.label,
                    currentStage = "Recovering original APK…",
                )

                runCatching {
                    val request = withContext(Dispatchers.IO) {
                        rePatchRequestFor(appInfo, origin = PatchOrigin.UpdateLoader)
                    }
                    val logger = object : Logger() {
                        override fun d(msg: String) {
                            if (verbose) Log.d(TAG, "[$pkg] $msg")
                        }

                        override fun i(msg: String) {
                            Log.i(TAG, "[$pkg] $msg")
                        }

                        override fun e(msg: String) {
                            Log.e(TAG, "[$pkg] $msg")
                        }

                        override fun stage(stage: Stage, index: Int, total: Int) {
                            _state.value = _state.value.copy(
                                currentStage = "Patching (${stage.name.lowercase().replace('_', ' ')})…",
                            )
                        }
                    }

                    val files = withContext(Dispatchers.IO) {
                        Patcher.patch(logger, request)
                    }
                    if (files.isEmpty()) {
                        throw IllegalStateException("No patched APK produced")
                    }

                    if (action == BatchUpdateAction.INSTALL_ALL) {
                        _state.value = _state.value.copy(currentStage = "Installing in-place…")
                        val (status, message) = LSPPackageManager.installFiles(files, useShizuku)
                        if (status != PackageInstaller.STATUS_SUCCESS) {
                            throw IllegalStateException(message ?: "Install failed (status $status)")
                        }
                    } else {
                        val targetDir = exportDir?.let { File(it) }
                            ?: throw IllegalStateException("No export directory")
                        if (!targetDir.exists()) targetDir.mkdirs()
                        _state.value = _state.value.copy(currentStage = "Exporting…")
                        withContext(Dispatchers.IO) {
                            val safeName = appInfo.label.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            if (files.size == 1) {
                                val outFile = File(targetDir, "${safeName}-${pkg}-lspatched.apk")
                                files.first().copyTo(outFile, overwrite = true)
                            } else {
                                val outZip = File(targetDir, "${safeName}-${pkg}-lspatched.zip")
                                ZipOutputStream(outZip.outputStream()).use { zos ->
                                    files.forEach { f ->
                                        zos.putNextEntry(ZipEntry(f.name))
                                        f.inputStream().use { it.copyTo(zos) }
                                        zos.closeEntry()
                                    }
                                }
                            }
                        }
                    }

                    withContext(Dispatchers.IO) {
                        PatchInputs.discard(pkg)
                        PatchOutputStore.discard(pkg)
                    }
                    LSPPackageManager.invalidateModuleIcons(pkg)
                }.onSuccess {
                    succeeded += appInfo.label
                }.onFailure { t ->
                    Log.e(TAG, "Batch update failed for $pkg", t)
                    failed += appInfo.label to (t.message ?: "Unknown error")
                }

                _state.value = _state.value.copy(
                    succeeded = succeeded.toList(),
                    failed = failed.toList(),
                )
            }

            if (action == BatchUpdateAction.INSTALL_ALL) {
                LSPPackageManager.fetchAppList()
            }
            LSPPackageManager.cleanTmpApkDir()

            _state.value = _state.value.copy(
                isRunning = false,
                finished = true,
                currentStage = "Completed",
            )
        }
    }
}

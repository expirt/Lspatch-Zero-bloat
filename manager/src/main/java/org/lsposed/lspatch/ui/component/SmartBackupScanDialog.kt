package org.lsposed.lspatch.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.lsposed.lspatch.manager.FolderScanStat
import org.lsposed.lspatch.manager.GeminiBackupScanner
import org.lsposed.lspatch.manager.GeminiModelOption

/**
 * Dialog that scans an app's internal + external/container folder tree (metadata only, never file
 * contents), asks Gemini (or local smart heuristics if no key / offline) to exclude unnecessary
 * deep nested asset/cache subfolders, and lets the user review & save the rules per package.
 */
@Composable
fun SmartBackupScanDialog(
    pkg: String,
    containerPath: String?,
    onDismiss: () -> Unit,
    onSaved: (summary: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(GeminiBackupScanner.getApiKey()) }
    var showKeyField by remember { mutableStateOf(apiKey.isBlank()) }
    var selectedModel by remember { mutableStateOf(GeminiBackupScanner.getModel()) }
    var availableModels by remember { mutableStateOf<List<GeminiModelOption>>(emptyList()) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var folders by remember { mutableStateOf<List<FolderScanStat>>(emptyList()) }
    var totalBytes by remember { mutableStateOf(0L) }
    var excluded by remember(pkg) { mutableStateOf(GeminiBackupScanner.getExcludedSubpaths(pkg)) }
    var reason by remember(pkg) { mutableStateOf(GeminiBackupScanner.getLastReason(pkg)) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun loadModels() {
        if (apiKey.isBlank()) return
        scope.launch {
            loadingModels = true
            GeminiBackupScanner.setApiKey(apiKey)
            GeminiBackupScanner.listAvailableModels(apiKey)
                .onSuccess { list ->
                    availableModels = list
                    if (selectedModel.isBlank() && list.isNotEmpty()) {
                        selectedModel = list.first().id
                        GeminiBackupScanner.setModel(selectedModel)
                    }
                }
                .onFailure {
                    errorMsg = it.message ?: "Failed to load models"
                }
            loadingModels = false
        }
    }

    fun runScan() {
        scope.launch {
            scanning = true
            errorMsg = null
            if (apiKey.isNotBlank()) {
                GeminiBackupScanner.setApiKey(apiKey)
            }
            if (selectedModel.isNotBlank()) {
                GeminiBackupScanner.setModel(selectedModel)
            }
            GeminiBackupScanner.scanAndAnalyze(pkg, containerPath)
                .onSuccess { res ->
                    folders = res.folders
                    totalBytes = res.totalBytes
                    excluded = res.excludedPaths
                    reason = res.reason
                    selectedModel = GeminiBackupScanner.getModel()
                }
                .onFailure {
                    errorMsg = it.message ?: "Scan failed"
                }
            scanning = false
        }
    }

    LaunchedEffect(pkg) {
        if (apiKey.isNotBlank()) loadModels()
        runScan()
    }

    AlertDialog(
        onDismissRequest = { if (!scanning) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Scan Important Files Only")
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Scans folder names, sizes, and extensions only (never file contents). Uncheck unnecessary nested subfolders to skip them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { showKeyField = !showKeyField },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (apiKey.isBlank()) "Add Gemini API Key (optional)" else if (showKeyField) "Hide Gemini Key" else "Gemini Key ✓")
                    }
                    OutlinedButton(
                        enabled = !scanning,
                        onClick = { runScan() },
                    ) {
                        Text(if (scanning) "Scanning..." else "Re-scan")
                    }
                }

                if (showKeyField) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = {
                            apiKey = it
                            GeminiBackupScanner.setApiKey(it)
                            availableModels = emptyList()
                            selectedModel = GeminiBackupScanner.getModel()
                        },
                        label = { Text("Gemini API Key") },
                        placeholder = { Text("AIza...") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (apiKey.isNotBlank()) {
                    val activeOption = availableModels.firstOrNull { it.id == selectedModel }
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            enabled = !scanning && !loadingModels,
                            onClick = {
                                if (availableModels.isEmpty()) {
                                    loadModels()
                                } else {
                                    modelMenuExpanded = true
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val label = when {
                                loadingModels -> "Loading models..."
                                activeOption != null -> "${activeOption.id} • ${activeOption.tierLabel}"
                                selectedModel.isNotBlank() -> "Model: $selectedModel"
                                else -> "Pick Gemini Model (Free / Paid)"
                            }
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(
                            expanded = modelMenuExpanded,
                            onDismissRequest = { modelMenuExpanded = false },
                            modifier = Modifier.heightIn(max = 300.dp),
                        ) {
                            availableModels.forEach { opt ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = opt.id,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (opt.id == selectedModel) FontWeight.Bold else FontWeight.Normal,
                                            )
                                            Text(
                                                text = opt.tierLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (opt.isLikelyFree) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.error
                                                },
                                            )
                                        }
                                    },
                                    onClick = {
                                        selectedModel = opt.id
                                        GeminiBackupScanner.setModel(opt.id)
                                        modelMenuExpanded = false
                                        runScan()
                                    },
                                )
                            }
                        }
                    }
                    Text(
                        text = "Free/Paid labels are estimated by model family (Google's API doesn't expose per-key billing tiers).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (scanning) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator()
                            Text("Analyzing subfolders...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    errorMsg?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    reason?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (folders.isEmpty()) {
                        Text(
                            text = "No subfolders found for $pkg.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val skippedBytes = folders
                            .filter { f ->
                                val parentExcluded = excluded.any { e ->
                                    f.path != e && f.path.startsWith("$e/")
                                }
                                !parentExcluded && f.path in excluded
                            }
                            .sumOf { it.totalBytes }
                        val keptBytes = (totalBytes - skippedBytes).coerceAtLeast(0L)
                        Text(
                            text = "Skipping ${GeminiBackupScanner.formatBytes(skippedBytes)} • Keeping ~${GeminiBackupScanner.formatBytes(keptBytes)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        folders.forEach { folder ->
                            val isDirectlyExcluded = folder.path in excluded
                            val isParentExcluded = excluded.any { e ->
                                folder.path != e && folder.path.startsWith("$e/")
                            }
                            val checked = !isDirectlyExcluded && !isParentExcluded
                            val indent = ((folder.depth - 1).coerceAtLeast(0) * 14).dp
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = indent)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (checked) MaterialTheme.colorScheme.surfaceContainerLow
                                        else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                                    )
                                    .clickable(enabled = !isParentExcluded) {
                                        excluded = if (checked) {
                                            excluded + folder.path
                                        } else {
                                            excluded - folder.path
                                        }
                                    }
                                    .padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !isParentExcluded,
                                    onCheckedChange = { wantKeep ->
                                        excluded = if (!wantKeep) {
                                            excluded + folder.path
                                        } else {
                                            excluded - folder.path
                                        }
                                    },
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = folder.path.substringAfterLast('/'),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (folder.depth == 1) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${GeminiBackupScanner.formatBytes(folder.totalBytes)} • ${folder.fileCount} files",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !scanning,
                onClick = {
                    GeminiBackupScanner.setExcludedSubpaths(pkg, excluded, reason)
                    val summary = if (excluded.isEmpty()) {
                        "All subfolders included"
                    } else {
                        "Skipping ${excluded.size} subfolder(s)"
                    }
                    onSaved(summary)
                },
            ) { Text("Save Rules") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (excluded.isNotEmpty() && !scanning) {
                    TextButton(onClick = {
                        excluded = emptySet()
                        GeminiBackupScanner.clearRules(pkg)
                    }) { Text("Clear") }
                }
                TextButton(enabled = !scanning, onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

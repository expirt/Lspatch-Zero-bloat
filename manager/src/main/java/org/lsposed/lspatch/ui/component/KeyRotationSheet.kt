package org.lsposed.lspatch.ui.component

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lsposed.lspatch.signing.KeyRotationConfig

/**
 * Global signing key & uncapped APK v3 key-rotation configuration sheet.
 *
 * When enabled, the configured key (+ optional v3 lineage chain) becomes the global
 * default signing key for every app patched, retargeted, or unpatched in LSPatch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyRotationSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config = remember(context) { KeyRotationConfig.getInstance(context) }

    val enabled by config.enabled.collectAsStateWithLifecycle()
    val summary by config.summary.collectAsStateWithLifecycle()
    val chain by config.chain.collectAsStateWithLifecycle()

    var primaryName by remember { mutableStateOf(config.primaryName) }
    var primaryAlias by remember { mutableStateOf(config.primaryAlias) }
    var primaryPass by remember { mutableStateOf(config.primaryPass) }
    var primaryFormat by remember { mutableStateOf(config.primaryFormat) }

    var chainAlias by remember { mutableStateOf("") }
    var chainPass by remember { mutableStateOf("") }

    var statusText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun queryDisplayName(uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "keystore"

    fun readBytes(uri: Uri): ByteArray? =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    val primaryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Failed to read keystore")
                        val name = queryDisplayName(uri)
                        val signer = config.savePrimaryKeystore(bytes, name, primaryAlias.trim(), primaryPass)
                        primaryName = name
                        primaryAlias = signer.alias
                        primaryFormat = signer.format
                        "Global key set: $name (${signer.format}, alias=${signer.alias})"
                    }.getOrElse { "Error: ${it.message}" }
                }
                statusText = msg
                busy = false
            }
        }
    }

    val chainKeyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Failed to read keystore")
                        val name = queryDisplayName(uri)
                        val added = config.addChainKey(bytes, name, chainAlias.trim(), chainPass)
                        chainAlias = ""
                        chainPass = ""
                        "Added to chain: ${added.fileName} (${added.format}, alias=${added.alias})"
                    }.getOrElse { "Error: ${it.message}" }
                }
                statusText = msg
                busy = false
            }
        }
    }

    val lineagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = readBytes(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                config.saveLineage(bytes)
                statusText = "Imported lineage (${bytes.size} bytes)."
            } else {
                statusText = "Failed to read lineage file."
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Global Signing Key & Rotation",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Applies globally to every patch, update, and unpatch. Supports BKS (v1/v2), JKS, PKCS12 (.p12/.pfx), and .keystore.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Use as global signing key", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = enabled,
                    onCheckedChange = { config.setEnabled(it) },
                )
            }

            HorizontalDivider()

            Text("Active Global Keystore", style = MaterialTheme.typography.titleSmall)
            Text(
                text = if (primaryName.isNotBlank()) {
                    "$primaryName" + (if (primaryFormat.isNotBlank()) " · $primaryFormat" else "")
                } else {
                    "Built-in default keystore"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = primaryAlias,
                onValueChange = {
                    primaryAlias = it
                    config.primaryAlias = it.trim()
                },
                label = { Text("Alias (optional — auto-detects if blank)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = primaryPass,
                onValueChange = {
                    primaryPass = it
                    config.primaryPass = it
                },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = !busy,
                    onClick = { primaryPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                ) { Text("Pick Keystore") }
                OutlinedButton(
                    enabled = !busy && (config.hasPrimary() || config.hasLineage() || chain.isNotEmpty()),
                    onClick = {
                        config.resetToBuiltIn()
                        primaryName = ""
                        primaryAlias = ""
                        primaryPass = ""
                        primaryFormat = ""
                        statusText = "Reset to built-in default keystore."
                    },
                ) { Text("Reset") }
            }

            HorizontalDivider()

            Text(
                text = "Uncapped Key Rotation Chain (${chain.size} keys)",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Add unlimited keys (#1 → #2 → #3 → … → #N) to build or extend a v3 signing lineage.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = chainAlias,
                onValueChange = { chainAlias = it },
                label = { Text("Next key alias (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = chainPass,
                onValueChange = { chainPass = it },
                label = { Text("Next key password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                enabled = !busy,
                onClick = { chainKeyPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Text("  Add Key to Rotation Chain")
            }

            chain.forEachIndexed { idx, item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "#${idx + 1} · ${item.fileName} (${item.format} · ${item.alias})",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = item.sha1,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { config.removeChainKey(item.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove key")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = chain.size >= 2 && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val desc = config.buildUncappedLineageFromChain()
                                    primaryName = config.primaryName
                                    primaryAlias = config.primaryAlias
                                    primaryPass = config.primaryPass
                                    primaryFormat = config.primaryFormat
                                    config.setEnabled(true)
                                    "Built uncapped lineage (${chain.size} keys) & activated globally:\n$desc"
                                }.getOrElse { "Error: ${it.message}" }
                            }
                            statusText = res
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Build Lineage") }

                OutlinedButton(
                    enabled = config.hasLineage() && config.hasPrimary() && chain.isNotEmpty() && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val desc = config.extendExistingLineageWithChain()
                                    primaryName = config.primaryName
                                    primaryAlias = config.primaryAlias
                                    primaryPass = config.primaryPass
                                    primaryFormat = config.primaryFormat
                                    "Extended lineage:\n$desc"
                                }.getOrElse { "Error: ${it.message}" }
                            }
                            statusText = res
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Extend") }
            }

            OutlinedButton(
                enabled = !busy,
                onClick = { lineagePicker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Import Existing .lineage") }

            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = {
                    config.clearLineage()
                    statusText = "Cleared active signing lineage."
                }) { Text("Clear lineage") }
            }

            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

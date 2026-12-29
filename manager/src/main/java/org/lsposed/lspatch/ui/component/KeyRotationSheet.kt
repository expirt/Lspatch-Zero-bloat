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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import org.lsposed.lspatch.config.MyKeyStore
import org.lsposed.lspatch.signing.KeyRotationConfig
import org.lsposed.lspatch.signing.KeyRotationEngine

/**
 * Single unified global signing key & optional uncapped key-rotation sheet.
 *
 * Flow:
 * 1. (Optional) Add old key(s) in order (#1 -> #2 -> ...) if rotating from older key(s).
 * 2. Pick the final (new) signing key.
 * 3. Tap "Save & Apply" — automatically generates the v3 lineage when old keys are present,
 *    or sets the final key directly otherwise. Applies globally to every next patch/update/unpatch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyRotationSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config = remember(context) { KeyRotationConfig.getInstance(context) }

    val enabled by config.enabled.collectAsStateWithLifecycle()
    val summary by config.summary.collectAsStateWithLifecycle()
    val oldKeys by config.chain.collectAsStateWithLifecycle()

    var useCustom by remember { mutableStateOf(enabled) }

    // Step 1: optional old keys
    var oldAliasInput by remember { mutableStateOf("") }
    var oldPassInput by remember { mutableStateOf("") }

    // Step 2: final signing key
    var finalName by remember { mutableStateOf(config.primaryName) }
    var finalAlias by remember { mutableStateOf(config.primaryAlias) }
    var finalPass by remember { mutableStateOf(config.primaryPass) }
    var finalFormat by remember { mutableStateOf(config.primaryFormat) }

    var statusText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun queryDisplayName(uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "keystore"

    fun readBytes(uri: Uri): ByteArray? =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    val oldKeyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Failed to read keystore")
                        val name = queryDisplayName(uri)
                        val added = config.addChainKey(bytes, name, oldAliasInput.trim(), oldPassInput)
                        oldAliasInput = ""
                        oldPassInput = ""
                        "Added old key #${oldKeys.size + 1}: ${added.fileName} (${added.format})"
                    }.getOrElse { "Error: ${it.message}" }
                }
                statusText = msg
                busy = false
            }
        }
    }

    val finalKeyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Failed to read keystore")
                        val name = queryDisplayName(uri)
                        val signer = config.savePrimaryKeystore(bytes, name, finalAlias.trim(), finalPass)
                        finalName = name
                        finalAlias = signer.alias
                        finalFormat = signer.format
                        useCustom = true
                        "Final key ready: $name (${signer.format}, alias=${signer.alias})"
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
                statusText = "Imported .lineage (${bytes.size} bytes)."
            } else {
                statusText = "Failed to read .lineage file."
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
                text = "Signing key",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Applies globally to every next patch, update, and unpatch. Supports BKS, JKS, PKCS12 (.p12/.pfx), and .keystore.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Use custom signing key", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = useCustom,
                    onCheckedChange = {
                        useCustom = it
                        if (!it) {
                            config.setEnabled(false)
                            statusText = "Using built-in default keystore."
                        }
                    },
                )
            }

            if (useCustom) {
                HorizontalDivider()

                // STEP 1: Old keys (optional)
                Text(
                    text = "1. Old key(s) — optional",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Add old key(s) first in order (#1 → #2 → …) if you want key rotation. Skip this if you only have one key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = oldAliasInput,
                        onValueChange = { oldAliasInput = it },
                        label = { Text("Alias (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = oldPassInput,
                        onValueChange = { oldPassInput = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { oldKeyPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text("  Add old key")
                }

                oldKeys.forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Old #${idx + 1} · ${item.fileName} (${item.format} · ${item.alias})",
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
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove old key")
                        }
                    }
                }

                HorizontalDivider()

                // STEP 2: Final signing key
                Text(
                    text = "2. Final signing key",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (finalName.isNotBlank()) {
                        "$finalName" + (if (finalFormat.isNotBlank()) " · $finalFormat" else "")
                    } else {
                        "No key picked yet"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = finalAlias,
                        onValueChange = {
                            finalAlias = it
                            config.primaryAlias = it.trim()
                        },
                        label = { Text("Alias (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = finalPass,
                        onValueChange = {
                            finalPass = it
                            config.primaryPass = it
                        },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { finalKeyPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (finalName.isNotBlank()) "Change final key" else "Pick final key")
                }

                HorizontalDivider()

                // SAVE & APPLY
                Button(
                    enabled = config.hasPrimary() && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    // Re-validate final key with current alias/password fields
                                    val finalBytes = config.primaryKeystoreFile.readBytes()
                                    val finalSigner = KeyRotationEngine.loadSigner(
                                        finalBytes, "", finalPass, finalAlias.trim(), finalPass
                                    )
                                    config.primaryAlias = finalSigner.alias
                                    config.primaryPass = finalPass
                                    config.primaryFormat = finalSigner.format

                                    if (oldKeys.isNotEmpty()) {
                                        // Build uncapped rotation lineage: old #1 -> old #2 -> ... -> final
                                        val signers = mutableListOf<KeyRotationEngine.LoadedSigner>()
                                        for (item in oldKeys) {
                                            val f = config.chainFile(item.id)
                                            require(f.exists()) { "Missing old key file: ${item.fileName}" }
                                            signers.add(
                                                KeyRotationEngine.loadSigner(
                                                    f.readBytes(), item.format, item.password, item.alias, item.password
                                                )
                                            )
                                        }
                                        signers.add(finalSigner)
                                        KeyRotationEngine.createLineageChain(signers, config.lineageFile)

                                        // Keep oldest signer for v1+v2 alongside v3 lineage
                                        val first = oldKeys.first()
                                        config.oldKeystoreFile.writeBytes(config.chainFile(first.id).readBytes())
                                        config.oldName = first.fileName
                                        config.oldAlias = first.alias
                                        config.oldPass = first.password

                                        val desc = KeyRotationEngine.describeLineage(config.lineageFile.readBytes())
                                        config.updateSummary(desc)
                                        config.setEnabled(true)
                                        "✓ Saved & active globally (${signers.size}-key v3 rotation)\n$desc"
                                    } else {
                                        // Single custom global signing key (no rotation)
                                        config.clearOldKeystore()
                                        config.clearLineage()
                                        config.setEnabled(true)
                                        "✓ Saved & active globally: ${config.primaryName} (${finalSigner.format}, alias=${finalSigner.alias})"
                                    }
                                }.getOrElse { "Error: ${it.message}" }
                            }
                            statusText = result
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (oldKeys.isNotEmpty()) "Generate Lineage & Save" else "Save & Apply")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        enabled = !busy,
                        onClick = { lineagePicker.launch(arrayOf("*/*")) },
                    ) { Text("Import .lineage") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                config.resetToBuiltIn()
                                MyKeyStore.reset()
                                useCustom = false
                                finalName = ""
                                finalAlias = ""
                                finalPass = ""
                                finalFormat = ""
                                statusText = "Reset to built-in default keystore."
                            }
                        },
                    ) { Text("Reset to built-in") }
                }

                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

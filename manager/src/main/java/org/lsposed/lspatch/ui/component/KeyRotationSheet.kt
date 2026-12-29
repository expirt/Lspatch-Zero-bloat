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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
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
 * - Attached files are persisted and shown immediately as cards (whether picked before or after password).
 * - Alias & password inputs are persisted immediately to SharedPreferences so they are never forgotten.
 * - Status/error feedback is displayed directly above the action button.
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

    var useCustom by remember { mutableStateOf(enabled || config.hasPrimary() || oldKeys.isNotEmpty()) }

    // Step 1: optional old keys (persisted immediately)
    var oldAliasInput by remember { mutableStateOf(config.pendingOldAlias) }
    var oldPassInput by remember { mutableStateOf(config.pendingOldPass) }

    // Step 2: final signing key (persisted immediately)
    var finalName by remember { mutableStateOf(config.primaryName) }
    var finalAlias by remember { mutableStateOf(config.primaryAlias) }
    var finalPass by remember { mutableStateOf(config.primaryPass) }
    var finalFormat by remember { mutableStateOf(config.primaryFormat) }
    var finalBytesLen by remember {
        mutableStateOf(if (config.primaryKeystoreFile.exists()) config.primaryKeystoreFile.length() else 0L)
    }

    var statusText by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun queryDisplayName(uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "keystore"

    fun readBytes(uri: Uri): ByteArray? =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    fun setStatus(msg: String, error: Boolean = false) {
        statusText = msg
        statusIsError = error
    }

    val oldKeyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val pair = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Could not read file")
                        val name = queryDisplayName(uri)
                        // Always attach immediately so user sees the file even if password isn't entered yet
                        val added = config.addChainKeyRaw(bytes, name, oldAliasInput.trim(), oldPassInput)
                        // Validate right away if password was already entered
                        if (oldPassInput.isNotEmpty()) {
                            runCatching {
                                val s = KeyRotationEngine.loadSigner(bytes, "", oldPassInput, oldAliasInput.trim(), oldPassInput)
                                config.updateChainKey(
                                    added.id,
                                    s.alias,
                                    oldPassInput,
                                    s.format,
                                    KeyRotationEngine.formatDigest(s.cert.encoded, "SHA-1"),
                                )
                                "✓ Attached old key: $name (${s.format}, alias=${s.alias})" to false
                            }.getOrElse {
                                "Attached $name — check password/alias: ${it.message}" to true
                            }
                        } else {
                            "✓ Attached old key: $name (enter its alias & password below)" to false
                        }
                    }.getOrElse { "Error: ${it.message}" to true }
                }
                setStatus(pair.first, pair.second)
                busy = false
            }
        }
    }

    val finalKeyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val pair = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = readBytes(uri) ?: error("Could not read file")
                        val name = queryDisplayName(uri)
                        // Always attach immediately so the card appears right away!
                        config.savePrimaryFileOnly(bytes, name)
                        finalName = name
                        finalBytesLen = bytes.size.toLong()
                        useCustom = true

                        if (finalPass.isNotEmpty()) {
                            runCatching {
                                val s = KeyRotationEngine.loadSigner(bytes, "", finalPass, finalAlias.trim(), finalPass)
                                finalAlias = s.alias
                                finalFormat = s.format
                                config.primaryAlias = s.alias
                                config.primaryFormat = s.format
                                "✓ Attached final key: $name (${s.format}, alias=${s.alias})" to false
                            }.getOrElse {
                                finalFormat = "Check password"
                                "Attached $name — check password/alias: ${it.message}" to true
                            }
                        } else {
                            finalFormat = ""
                            "✓ Attached final key: $name (enter password below)" to false
                        }
                    }.getOrElse { "Error: ${it.message}" to true }
                }
                setStatus(pair.first, pair.second)
                busy = false
            }
        }
    }

    val lineagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = readBytes(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                config.saveLineage(bytes)
                setStatus("✓ Imported .lineage (${bytes.size} bytes)")
            } else {
                setStatus("Failed to read .lineage file.", error = true)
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
                            setStatus("Using built-in default keystore.")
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
                    text = "Pick old key(s) first in order (#1 → #2 → …) if you want key rotation. Skip this if you only have one key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = oldAliasInput,
                        onValueChange = {
                            oldAliasInput = it
                            config.pendingOldAlias = it.trim()
                        },
                        label = { Text("Old alias (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = oldPassInput,
                        onValueChange = {
                            oldPassInput = it
                            config.pendingOldPass = it
                        },
                        label = { Text("Old password") },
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
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp),
                                ) {
                                    Text(
                                        text = "Old #${idx + 1} · ${item.fileName} (${item.format})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    if (item.sha1.isNotBlank()) {
                                        Text(
                                            text = item.sha1,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(onClick = { config.removeChainKey(item.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove old key")
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = item.alias,
                                    onValueChange = { config.updateChainKey(item.id, it.trim(), item.password) },
                                    label = { Text("Alias") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = item.password,
                                    onValueChange = { config.updateChainKey(item.id, item.alias, it) },
                                    label = { Text("Password") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.weight(1f),
                                )
                            }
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

                if (finalName.isNotBlank() && finalBytesLen > 0L) {
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                            ) {
                                Text(
                                    text = "Attached: $finalName",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "${finalBytesLen / 1024} KB" +
                                        (if (finalFormat.isNotBlank()) " · $finalFormat" else "") +
                                        (if (finalAlias.isNotBlank()) " · alias: $finalAlias" else ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "No final key attached yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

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
                        label = { Text("Final alias (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = finalPass,
                        onValueChange = {
                            finalPass = it
                            config.primaryPass = it
                        },
                        label = { Text("Final password") },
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
                    Text(if (finalName.isNotBlank() && finalBytesLen > 0L) "Change final key" else "Pick final key")
                }

                HorizontalDivider()

                if (statusText.isNotBlank()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }

                Button(
                    enabled = finalBytesLen > 0L && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val pair = withContext(Dispatchers.IO) {
                                runCatching {
                                    val finalBytes = config.primaryKeystoreFile.readBytes()
                                    val finalSigner = KeyRotationEngine.loadSigner(
                                        finalBytes, "", finalPass, finalAlias.trim(), finalPass
                                    )
                                    config.primaryAlias = finalSigner.alias
                                    config.primaryPass = finalPass
                                    config.primaryFormat = finalSigner.format
                                    finalAlias = finalSigner.alias
                                    finalFormat = finalSigner.format

                                    if (oldKeys.isNotEmpty()) {
                                        val signers = mutableListOf<KeyRotationEngine.LoadedSigner>()
                                        for (item in oldKeys) {
                                            val f = config.chainFile(item.id)
                                            require(f.exists()) { "Missing old key file: ${item.fileName}" }
                                            val s = KeyRotationEngine.loadSigner(
                                                f.readBytes(), "", item.password, item.alias, item.password
                                            )
                                            config.updateChainKey(
                                                item.id,
                                                s.alias,
                                                item.password,
                                                s.format,
                                                KeyRotationEngine.formatDigest(s.cert.encoded, "SHA-1"),
                                            )
                                            signers.add(s)
                                        }
                                        signers.add(finalSigner)
                                        KeyRotationEngine.createLineageChain(signers, config.lineageFile)

                                        val first = oldKeys.first()
                                        config.oldKeystoreFile.writeBytes(config.chainFile(first.id).readBytes())
                                        config.oldName = first.fileName
                                        config.oldAlias = first.alias
                                        config.oldPass = first.password

                                        val desc = KeyRotationEngine.describeLineage(config.lineageFile.readBytes())
                                        config.updateSummary(desc)
                                        config.setEnabled(true)
                                        ("✓ Saved & active globally (${signers.size}-key v3 rotation)\n$desc") to false
                                    } else {
                                        config.clearOldKeystore()
                                        config.clearLineage()
                                        config.setEnabled(true)
                                        ("✓ Saved & active globally: ${config.primaryName} (${finalSigner.format}, alias=${finalSigner.alias})") to false
                                    }
                                }.getOrElse { "Error: ${it.message}" to true }
                            }
                            setStatus(pair.first, pair.second)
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
                                finalBytesLen = 0L
                                oldAliasInput = ""
                                oldPassInput = ""
                                setStatus("Reset to built-in default keystore.")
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
            } else if (statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

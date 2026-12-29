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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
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
import java.io.File

/**
 * Universal APK v3 Signing Key Rotation & Lineage sheet, accessible from the
 * Options / Appearance sheet on the Home screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyRotationSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config = remember(context) { KeyRotationConfig.getInstance(context) }

    val enabled by config.enabled.collectAsStateWithLifecycle()
    val summary by config.summary.collectAsStateWithLifecycle()

    var primaryName by remember { mutableStateOf(config.primaryName) }
    var primaryAlias by remember { mutableStateOf(config.primaryAlias) }
    var primaryPass by remember { mutableStateOf(config.primaryPass) }

    var oldName by remember { mutableStateOf(config.oldName) }
    var oldAlias by remember { mutableStateOf(config.oldAlias) }
    var oldPass by remember { mutableStateOf(config.oldPass) }

    var statusText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun queryDisplayName(uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"
    }

    fun readBytes(uri: Uri): ByteArray? =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

    val primaryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = readBytes(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                val name = queryDisplayName(uri)
                config.savePrimaryKeystore(bytes, name)
                primaryName = name
                statusText = "Loaded primary keystore: $name"
            } else {
                statusText = "Failed to read primary keystore file."
            }
        }
    }

    val oldPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = readBytes(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                val name = queryDisplayName(uri)
                config.saveOldKeystore(bytes, name)
                oldName = name
                statusText = "Loaded previous keystore: $name"
            } else {
                statusText = "Failed to read previous keystore file."
            }
        }
    }

    val lineagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = readBytes(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                config.saveLineage(bytes)
                statusText = "Loaded signing lineage (${bytes.size} bytes)."
            } else {
                statusText = "Failed to read lineage file."
            }
        }
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            statusText = "Signing & verifying APK…"
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = queryDisplayName(uri)
                        val tmpIn = File(context.cacheDir, "kr_in.apk")
                        val bytes = readBytes(uri) ?: error("Cannot read APK")
                        tmpIn.writeBytes(bytes)
                        val outDir = File("/storage/emulated/0/Download").apply { mkdirs() }
                        val baseName = name.removeSuffix(".apk")
                        val outApk = File(outDir, "${baseName}_rotated.apk")
                        config.primaryAlias = primaryAlias.trim()
                        config.primaryPass = primaryPass
                        config.oldAlias = oldAlias.trim()
                        config.oldPass = oldPass
                        val verifyReport = config.signAndVerifyApk(tmpIn, outApk)
                        tmpIn.delete()
                        "Saved: ${outApk.absolutePath}\n\n$verifyReport"
                    }.getOrElse { "Error: ${it.message}" }
                }
                statusText = result
                busy = false
            }
        }
    }

    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Key Rotation",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Universal APK v3 signing key rotation & lineage (from Keystore Manager). Supports BKS v2, JKS, and PKCS12.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Enable universal rotation", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = enabled,
                    onCheckedChange = { config.setEnabled(it) },
                )
            }

            HorizontalDivider()

            Text("Primary (Newest) Keystore", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (primaryName.isNotBlank()) primaryName else "None selected",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { primaryPicker.launch(arrayOf("*/*")) }) {
                    Text("Pick")
                }
            }
            OutlinedTextField(
                value = primaryAlias,
                onValueChange = {
                    primaryAlias = it
                    config.primaryAlias = it.trim()
                },
                label = { Text("Primary alias") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = primaryPass,
                onValueChange = {
                    primaryPass = it
                    config.primaryPass = it
                },
                label = { Text("Primary password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider()

            Text(
                text = "Previous (Old) Keystore (Optional)",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Include to keep v1+v2 signing alongside v3 lineage. Leave empty for v3-only rotation (Android 9+).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (oldName.isNotBlank()) oldName else "None",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (oldName.isNotBlank()) {
                    TextButton(onClick = {
                        config.clearOldKeystore()
                        oldName = ""
                        oldAlias = ""
                        oldPass = ""
                        statusText = "Cleared previous keystore."
                    }) { Text("Clear") }
                }
                OutlinedButton(onClick = { oldPicker.launch(arrayOf("*/*")) }) {
                    Text("Pick")
                }
            }
            if (oldName.isNotBlank()) {
                OutlinedTextField(
                    value = oldAlias,
                    onValueChange = {
                        oldAlias = it
                        config.oldAlias = it.trim()
                    },
                    label = { Text("Previous alias") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = oldPass,
                    onValueChange = {
                        oldPass = it
                        config.oldPass = it
                    },
                    label = { Text("Previous password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider()

            Text("Signing Lineage (.lineage)", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { lineagePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                ) { Text("Import Lineage") }
                OutlinedButton(
                    enabled = config.hasOld() && config.hasPrimary() && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { config.generateLineageFromConfigured() }
                                    .getOrElse { "Error: ${it.message}" }
                            }
                            statusText = res
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Generate") }
            }
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = {
                    config.clearLineage()
                    statusText = "Cleared signing lineage."
                }) { Text("Clear lineage") }
            }

            Spacer(Modifier.height(4.dp))

            Button(
                enabled = config.hasPrimary() && !busy,
                onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "Working…" else "Sign & Verify APK…")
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

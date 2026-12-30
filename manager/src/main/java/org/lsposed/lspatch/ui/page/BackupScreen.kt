package org.lsposed.lspatch.ui.page

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.launch
import org.lsposed.lspatch.data.model.PatchMode
import org.lsposed.lspatch.data.model.mode
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.manager.BackupEntry
import org.lsposed.lspatch.manager.BackupManager
import org.lsposed.lspatch.ui.appearance.LSPSettings
import org.lsposed.lspatch.ui.component.rememberAppIcon
import org.lsposed.lspatch.ui.util.LocalSnackbarHost
import org.lsposed.lspatch.util.LSPPackageManager
import org.matrix.vector.ui.PanelEmptyState
import org.matrix.vector.ui.SnackbarTone
import org.matrix.vector.ui.navigation.Navigator
import org.matrix.vector.ui.show

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(navigator: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current

    val backupDirUri by LSPSettings.backupDirUri.collectAsState()
    val hasFolder = remember(backupDirUri) { BackupManager.hasBackupDir(context) }

    var loadingApps by remember { mutableStateOf(false) }
    var selectedApp by remember { mutableStateOf<LSPPackageManager.AppInfo?>(null) }

    LaunchedEffect(Unit) {
        if (LSPPackageManager.appList.isEmpty()) {
            loadingApps = true
            LSPPackageManager.fetchAppList()
            loadingApps = false
        }
    }

    val patchedApps = remember(LSPPackageManager.appList) {
        LSPPackageManager.appList.filter { it.isLSPatched }
    }

    LaunchedEffect(Unit) {
        val path = org.lsposed.lspatch.ui.navigation.FileSelection.consume("backup_dir")?.firstOrNull()
        if (path != null) {
            val uri = Uri.fromFile(java.io.File(path))
            LSPSettings.setBackupDirUri(uri.toString())
            scope.launch { snackbarHost.show("Backup folder saved", SnackbarTone.Success) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backup & Restore") },
                actions = {
                    IconButton(onClick = { navigator.go(org.lsposed.lspatch.ui.navigation.StorageDashboard) }) {
                        Icon(Icons.Rounded.Backup, contentDescription = "Storage Dashboard")
                    }
                    IconButton(onClick = {
                        navigator.go(
                            org.lsposed.lspatch.ui.navigation.BuiltInFilePicker(
                                requestedBy = "backup_dir",
                                title = "Select Backup Folder",
                                selectDirectory = true,
                            )
                        )
                    }) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = "Select backup folder")
                    }
                },
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding).fillMaxSize()
        ) {
            if (!hasFolder) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(20.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(20.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Select Default Backup Folder",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Choose a folder once as the default destination for all app backups. Multiple named backups per app are stored inside.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        )
                        Button(onClick = { navigator.go(org.lsposed.lspatch.ui.navigation.BuiltInFilePicker(requestedBy = "backup_dir", title = "Select Backup Folder", selectDirectory = true)) }) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Choose Folder")
                        }
                    }
                }
            }


            when {
                loadingApps -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                patchedApps.isEmpty() -> {
                    PanelEmptyState(
                        icon = Icons.Rounded.Backup,
                        text = "No patched apps installed yet",
                    )
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(patchedApps, key = { it.app.packageName }) { app ->
                            BackupAppRow(
                                app = app,
                                onClick = {
                                    if (!hasFolder) {
                                        navigator.go(org.lsposed.lspatch.ui.navigation.BuiltInFilePicker(requestedBy = "backup_dir", title = "Select Backup Folder", selectDirectory = true))
                                    } else {
                                        selectedApp = app
                                    }
                                },
                            )
                        }
                    }
                }
            }

        }
    }

    selectedApp?.let { app ->
        AppBackupsBottomSheet(
            app = app,
            onDismiss = { selectedApp = null },
        )
    }
}

@Composable
private fun BackupAppRow(
    app: LSPPackageManager.AppInfo,
    onClick: () -> Unit,
) {
    val icon = rememberAppIcon(app)
    val config = remember(app.app.packageName) { PatchInputs.configOf(app) }
    val modeLabel = if (config?.mode == PatchMode.Integrated) "Integrated" else "Dynamic (Local)"
    val redirectLabel = if (org.lsposed.lspatch.manager.BackupManager.isRedirectEnabled(app.app.packageName, config)) " • Redirected" else ""

    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
            )
        } else {
            Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(44.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = app.app.packageName,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$modeLabel$redirectLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Icon(Icons.Rounded.Restore, contentDescription = "Manage backups", tint = MaterialTheme.colorScheme.primary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppBackupsBottomSheet(
    app: LSPPackageManager.AppInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current
    val pkg = app.app.packageName
    val config = remember(pkg) { PatchInputs.configOf(app) }
    val containerPath = remember(pkg) { BackupManager.getEffectiveContainerPath(pkg, config) }

    var backups by remember { mutableStateOf<List<BackupEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSmartScanDialog by remember { mutableStateOf(false) }
    var overwriteBackup by remember { mutableStateOf(org.lsposed.lspatch.manager.GitHubBackupManager.isOverwriteEnabled()) }
    var renameTarget by remember { mutableStateOf<BackupEntry?>(null) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            backups = BackupManager.listBackups(pkg)
        }
    }

    LaunchedEffect(pkg) { refresh() }

    val nav = org.matrix.vector.ui.navigation.LocalNavigator.current
    LaunchedEffect(pkg) {
        val importPath = org.lsposed.lspatch.ui.navigation.FileSelection.consume("backup_import")?.firstOrNull()
        if (importPath != null) {
            busy = true
            statusMsg = null
            BackupManager.importBackupZip(pkg, Uri.fromFile(java.io.File(importPath)), BackupManager.defaultBackupName())
                .onSuccess {
                    refresh()
                    statusError = false
                    statusMsg = "Backup imported"
                }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Import failed"
                }
            busy = false
        }
        val restorePath = org.lsposed.lspatch.ui.navigation.FileSelection.consume("backup_restore_direct")?.firstOrNull()
        if (restorePath != null) {
            busy = true
            statusMsg = null
            BackupManager.restoreApp(pkg, Uri.fromFile(java.io.File(restorePath)))
                .onSuccess { count ->
                    statusError = false
                    statusMsg = "Restored $count items directly from .zip"
                }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Restore failed"
                }
            busy = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "${app.label} Backups",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = pkg,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (config?.mode == PatchMode.Integrated) "Integrated" else "Dynamic",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Text(
                text =
                    if (config?.mode == PatchMode.Integrated) {
                        "Create/export backups or embed a .zip during patching."
                    } else {
                        "Create, rename, and restore internal + redirected data anytime."
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (BackupManager.hasSavedScopes(pkg)) {
                            scope.launch {
                                busy = true
                                statusMsg = null
                                val bkpName = if (overwriteBackup) "backup" else BackupManager.defaultBackupName()
                                BackupManager.backupApp(
                                    packageName = pkg,
                                    backupName = bkpName,
                                    containerPath = containerPath,
                                    selectedInternalDirs = BackupManager.getSavedInternalDirs(pkg),
                                    selectedExternalPaths = BackupManager.getSavedExternalPaths(pkg),
                                ).onSuccess { count ->
                                    statusError = false
                                    statusMsg = "Backed up $count files ($bkpName.zip)"
                                    refresh()
                                }.onFailure {
                                    statusError = true
                                    statusMsg = it.message ?: "Backup failed"
                                }
                                busy = false
                            }
                        } else {
                            showCreateDialog = true
                        }
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Backup Now")
                }
                OutlinedButton(
                    onClick = { nav.go(org.lsposed.lspatch.ui.navigation.BuiltInFilePicker(requestedBy = "backup_import", title = "Import Backup (.zip)", extensions = listOf("zip"))) },
                    enabled = !busy,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Rounded.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import .zip")
                }
                IconButton(
                    onClick = { showCreateDialog = true },
                    enabled = !busy,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Change backup folders")
                }
            }

            OutlinedButton(
                onClick = { showSmartScanDialog = true },
                enabled = !busy,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Scan Important Files Only")
            }

            OutlinedButton(
                onClick = { nav.go(org.lsposed.lspatch.ui.navigation.BuiltInFilePicker(requestedBy = "backup_restore_direct", title = "Restore Backup (.zip)", extensions = listOf("zip"))) },
                enabled = !busy,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Restore .zip Directly")
            }

            // Save Mode Segmented Control
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Save Mode",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (overwriteBackup) "backup.zip" else "backup_timestamp.zip",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for ((isOv, lbl) in listOf(false to "Create New", true to "Overwrite")) {
                        val sel = overwriteBackup == isOv
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (sel) MaterialTheme.colorScheme.secondaryContainer
                                    else androidx.compose.ui.graphics.Color.Transparent
                                )
                                .clickable {
                                    overwriteBackup = isOv
                                    org.lsposed.lspatch.manager.GitHubBackupManager.setOverwriteEnabled(isOv)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = lbl,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (sel) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            var autoHours by remember(pkg) {
                mutableStateOf(org.lsposed.lspatch.manager.AutoBackupScheduler.getIntervalHours(context, pkg))
            }
            var showCustomScheduleDialog by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Auto Backup: ${org.lsposed.lspatch.manager.AutoBackupScheduler.formatInterval(autoHours)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.foundation.lazy.LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val options = listOf(0 to "Off", 1 to "1h", 6 to "6h", 12 to "12h", 24 to "Daily", 168 to "Weekly")
                    items(options) { (hours, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = autoHours == hours,
                            onClick = {
                                autoHours = hours
                                org.lsposed.lspatch.manager.AutoBackupScheduler.schedule(context, pkg, hours)
                                statusError = false
                                statusMsg = if (hours == 0) "Auto backup disabled" else "Auto backup set to ${org.lsposed.lspatch.manager.AutoBackupScheduler.formatInterval(hours)}"
                            },
                            label = { Text(label) },
                        )
                    }
                    item {
                        val isCustom = autoHours > 0 && autoHours !in setOf(1, 6, 12, 24, 168)
                        androidx.compose.material3.FilterChip(
                            selected = isCustom,
                            onClick = { showCustomScheduleDialog = true },
                            label = { Text(if (isCustom) "${autoHours}h" else "Custom") },
                        )
                    }
                }
            }

            if (showCustomScheduleDialog) {
                var hoursText by remember { mutableStateOf(if (autoHours > 0) autoHours.toString() else "6") }
                AlertDialog(
                    onDismissRequest = { showCustomScheduleDialog = false },
                    title = { Text("Custom Auto Backup") },
                    text = {
                        OutlinedTextField(
                            value = hoursText,
                            onValueChange = { hoursText = it.filter { c -> c.isDigit() } },
                            label = { Text("Interval in hours (1–168)") },
                            singleLine = true,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val h = (hoursText.toIntOrNull() ?: 0).coerceIn(1, 168)
                            autoHours = h
                            org.lsposed.lspatch.manager.AutoBackupScheduler.schedule(context, pkg, h)
                            statusError = false
                            statusMsg = "Auto backup set to Every ${h}h"
                            showCustomScheduleDialog = false
                        }) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showCustomScheduleDialog = false }) { Text("Cancel") }
                    },
                )
            }

            statusMsg?.let { msg ->
                Box(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (statusError) MaterialTheme.colorScheme.errorContainer
                                else MaterialTheme.colorScheme.primaryContainer
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            if (statusError) MaterialTheme.colorScheme.onErrorContainer
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }


            if (busy) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Working...", style = MaterialTheme.typography.bodyMedium)
                }
            }


            HorizontalDivider()

            if (backups.isEmpty()) {
                Text(
                    text = "No backups found for this app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    backups.forEach { entry ->
                        Column(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name.removeSuffix(".zip"),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = Formatter.formatShortFileSize(context, entry.sizeBytes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    enabled = !busy,
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            statusMsg = null
                                            BackupManager.restoreApp(pkg, entry.documentUri, containerPath)
                                                .onSuccess { count ->
                                                    statusError = false
                                                    statusMsg = "Restored $count files"
                                                }
                                                .onFailure {
                                                    statusError = true
                                                    statusMsg = it.message ?: "Restore failed"
                                                }
                                            busy = false
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Restore, contentDescription = "Restore")
                                }

                                IconButton(
                                    enabled = !busy,
                                    onClick = { renameTarget = entry },
                                ) {
                                    Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = "Rename")
                                }
                                IconButton(
                                    enabled = !busy,
                                    onClick = {
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/zip"
                                            putExtra(Intent.EXTRA_STREAM, entry.documentUri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        runCatching {
                                            context.startActivity(Intent.createChooser(send, "Export Backup"))
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = "Export")
                                }
                                IconButton(
                                    enabled = !busy,
                                    onClick = {
                                        scope.launch {
                                            BackupManager.deleteBackup(entry)
                                            refresh()
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Delete",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (entry.lastModified > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    BackupTimestampPill(timestampMs = entry.lastModified)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }



    if (showCreateDialog) {
        var name by remember { mutableStateOf(if (overwriteBackup) "backup" else BackupManager.defaultBackupName()) }
        var scopes by remember { mutableStateOf<org.lsposed.lspatch.manager.BackupScopes?>(null) }
        var selectedInternal by remember { mutableStateOf(setOf<String>()) }
        var selectedExternal by remember { mutableStateOf(setOf<String>()) }
        var excludedSubpaths by remember(pkg) {
            mutableStateOf(org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg))
        }

        LaunchedEffect(pkg) {
            val rules: List<String> = config?.customRules?.mapNotNull { it?.toString() } ?: emptyList()
            val loaded = BackupManager.listBackupScopes(pkg, containerPath, rules)
            val smartExcluded = org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg)
            excludedSubpaths = smartExcluded
            scopes = loaded
            val savedInternal = BackupManager.getSavedInternalDirs(pkg)
            val savedExternal = BackupManager.getSavedExternalPaths(pkg)
            if (savedInternal != null || savedExternal != null) {
                val loadedInt = loaded.internalDirs.toSet()
                val loadedExt = loaded.externalTargets.map { it.path }.toSet()
                selectedInternal = (savedInternal ?: emptyList()).filter { it in loadedInt }.toSet()
                selectedExternal = (savedExternal ?: emptyList()).filter { it in loadedExt }.toSet()
            } else {
                selectedInternal = loaded.internalDirs.filterNot {
                    org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(smartExcluded, "internal/$it")
                }.toSet()
                selectedExternal = loaded.externalTargets.filterNot {
                    org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(smartExcluded, "external/${it.path}")
                }.map { it.path }.toSet()
            }
        }

        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create Backup") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Backup name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val s = scopes
                    if (s == null) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                            Text("Scanning folders...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        if (s.internalDirs.isNotEmpty()) {
                            Text(
                                text = "Internal Storage",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            s.internalDirs.forEach { dir ->
                                val smartHit = org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(
                                    excludedSubpaths, "internal/$dir"
                                )
                                Row(
                                    modifier =
                                        Modifier.fillMaxWidth().clickable {
                                            selectedInternal =
                                                if (dir in selectedInternal) selectedInternal - dir
                                                else selectedInternal + dir
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = dir in selectedInternal,
                                        onCheckedChange = { checked ->
                                            selectedInternal =
                                                if (checked) selectedInternal + dir
                                                else selectedInternal - dir
                                        },
                                    )
                                    Column {
                                        Text(dir, style = MaterialTheme.typography.bodyMedium)
                                        if (smartHit) {
                                            Text(
                                                "Excluded by Smart Scan",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (s.externalTargets.isNotEmpty()) {
                            Text(
                                text = "External / Redirected / Custom Rules",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            s.externalTargets.forEach { target ->
                                val smartHit = org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(
                                    excludedSubpaths, "external/${target.path}"
                                )
                                Row(
                                    modifier =
                                        Modifier.fillMaxWidth().clickable {
                                            selectedExternal =
                                                if (target.path in selectedExternal) selectedExternal - target.path
                                                else selectedExternal + target.path
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = target.path in selectedExternal,
                                        onCheckedChange = { checked ->
                                            selectedExternal =
                                                if (checked) selectedExternal + target.path
                                                else selectedExternal - target.path
                                        },
                                    )
                                    Column {
                                        Text(target.label, style = MaterialTheme.typography.bodySmall)
                                        if (smartHit) {
                                            Text(
                                                "Excluded by Smart Scan",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val allSmart = remember(pkg) {
                            org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg).toList().sorted()
                        }
                        if (allSmart.isNotEmpty()) {
                            Text(
                                text = "Smart Scan Exclusions (${excludedSubpaths.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            allSmart.forEach { sub ->
                                val included = sub !in excludedSubpaths
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        excludedSubpaths =
                                            if (included) excludedSubpaths + sub
                                            else excludedSubpaths - sub
                                    },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = included,
                                        onCheckedChange = { checked ->
                                            excludedSubpaths =
                                                if (checked) excludedSubpaths - sub
                                                else excludedSubpaths + sub
                                        },
                                    )
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (included) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
,
            confirmButton = {
                TextButton(
                    enabled = scopes != null && (selectedInternal.isNotEmpty() || selectedExternal.isNotEmpty()),
                    onClick = {
                        showCreateDialog = false
                        BackupManager.saveScopes(pkg, selectedInternal.toList(), selectedExternal.toList())
                        org.lsposed.lspatch.manager.GeminiBackupScanner.setExcludedSubpaths(pkg, excludedSubpaths)
                        scope.launch {
                            busy = true
                            statusMsg = null
                            val effectiveName = if (overwriteBackup) "backup" else name
                            BackupManager.backupApp(
                                packageName = pkg,
                                backupName = effectiveName,
                                containerPath = containerPath,
                                selectedInternalDirs = selectedInternal.toList(),
                                selectedExternalPaths = selectedExternal.toList(),
                            )
                                .onSuccess { count ->
                                    refresh()
                                    statusError = false
                                    statusMsg = "Backed up $count files"
                                }
                                .onFailure {
                                    statusError = true
                                    statusMsg = it.message ?: "Backup failed"
                                }
                            busy = false
                        }
                    },
                ) { Text("Backup") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showSmartScanDialog) {
        org.lsposed.lspatch.ui.component.SmartBackupScanDialog(
            pkg = pkg,
            containerPath = containerPath,
            onDismiss = { showSmartScanDialog = false },
            onSaved = { summary ->
                showSmartScanDialog = false
                statusError = false
                statusMsg = summary
            },
        )
    }

    renameTarget?.let { target ->
        var newName by remember { mutableStateOf(target.name.removeSuffix(".zip")) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Backup") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val entry = target
                        renameTarget = null
                        scope.launch {
                            BackupManager.renameBackup(entry, newName)
                                .onSuccess { refresh() }
                                .onFailure { snackbarHost.show(it.message ?: "Rename failed", SnackbarTone.Failure) }
                        }
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun BackupTimestampPill(
    timestampMs: Long,
    modifier: Modifier = Modifier,
) {
    val formatted = remember(timestampMs) {
        SimpleDateFormat("yy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))
    }
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                modifier = Modifier.size(11.dp),
            )
            Text(
                text = formatted,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

internal fun parseIsoTimestampMs(iso: String): Long? {
    if (iso.isBlank()) return null
    val patterns = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSX",
        "yyyy-MM-dd'T'HH:mm:ssX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
    )
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(iso)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

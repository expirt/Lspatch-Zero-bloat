package org.lsposed.lspatch.ui.page

import android.net.Uri
import android.text.format.Formatter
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.manager.AutoBackupScheduler
import org.lsposed.lspatch.manager.BackupManager
import org.lsposed.lspatch.manager.DriveBackupEntry
import org.lsposed.lspatch.manager.GoogleDriveManager
import org.lsposed.lspatch.ui.component.rememberAppIcon
import org.lsposed.lspatch.ui.util.LocalSnackbarHost
import org.lsposed.lspatch.util.LSPPackageManager
import org.matrix.vector.ui.PanelEmptyState
import org.matrix.vector.ui.SnackbarTone
import org.matrix.vector.ui.navigation.Navigator
import org.matrix.vector.ui.show
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudScreen(navigator: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current

    var loadingApps by remember { mutableStateOf(false) }
    var selectedApp by remember { mutableStateOf<LSPPackageManager.AppInfo?>(null) }

    var driveExpanded by remember { mutableStateOf(!GoogleDriveManager.isConnected()) }
    var driveConnected by remember { mutableStateOf(GoogleDriveManager.isConnected()) }
    var driveClientId by remember { mutableStateOf(GoogleDriveManager.getClientId()) }
    var driveClientSecret by remember { mutableStateOf(GoogleDriveManager.getClientSecret()) }
    var driveBusy by remember { mutableStateOf(false) }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cloud Backup") },
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding).fillMaxSize()
        ) {
            // Google Drive Connection Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { driveExpanded = !driveExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Google Drive",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (driveConnected) "Connected (Drive API v3)" else "Not connected • Tap to configure",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (driveConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { driveExpanded = !driveExpanded }) {
                        Icon(
                            imageVector = if (driveExpanded) Icons.Rounded.Backup else Icons.Rounded.FolderOpen,
                            contentDescription = null,
                        )
                    }
                }
                if (driveExpanded) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = driveClientId,
                        onValueChange = {
                            driveClientId = it
                            GoogleDriveManager.setClientId(it)
                        },
                        label = { Text("Google Cloud OAuth Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = driveClientSecret,
                        onValueChange = {
                            driveClientSecret = it
                            GoogleDriveManager.setClientSecret(it)
                        },
                        label = { Text("Google Cloud OAuth Client Secret") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!driveConnected) {
                            Button(
                                enabled = !driveBusy && driveClientId.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        driveBusy = true
                                        GoogleDriveManager.signIn(context)
                                            .onSuccess {
                                                driveConnected = true
                                                driveExpanded = false
                                                snackbarHost.show("Google Drive connected", SnackbarTone.Success)
                                            }
                                            .onFailure {
                                                snackbarHost.show(it.message ?: "Drive sign-in failed")
                                            }
                                        driveBusy = false
                                    }
                                },
                            ) {
                                Text(if (driveBusy) "Waiting for browser..." else "Connect Google Drive")
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    GoogleDriveManager.disconnect()
                                    driveConnected = false
                                    scope.launch { snackbarHost.show("Google Drive disconnected") }
                                },
                            ) {
                                Text("Disconnect")
                            }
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
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(patchedApps, key = { it.app.packageName }) { app ->
                            val pkg = app.app.packageName
                            val config = remember(pkg) { PatchInputs.configOf(app) }
                            val cloudInterval = remember(pkg) { AutoBackupScheduler.getCloudIntervalHours(context, pkg) }
                            val redirectLabel = if (BackupManager.isRedirectEnabled(pkg, config)) " • Redirected" else ""
                            val autoLabel = if (cloudInterval > 0) " • Auto: ${AutoBackupScheduler.formatInterval(cloudInterval)}" else ""
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .clickable { selectedApp = app }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val icon = rememberAppIcon(app)
                                if (icon != null) {
                                    Image(
                                        bitmap = icon,
                                        contentDescription = app.label,
                                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = pkg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "Cloud$redirectLabel$autoLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Backup,
                                    contentDescription = "Manage cloud backups",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedApp?.let { app ->
        AppCloudBackupsSheet(
            app = app,
            onDismiss = { selectedApp = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppCloudBackupsSheet(
    app: LSPPackageManager.AppInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkg = app.app.packageName
    val config = remember(pkg) { PatchInputs.configOf(app) }
    val containerPath = remember(pkg) { BackupManager.getEffectiveContainerPath(pkg, config) }

    var cloudBackups by remember { mutableStateOf<List<DriveBackupEntry>>(emptyList()) }
    var renameTarget by remember { mutableStateOf<DriveBackupEntry?>(null) }
    var showScopeDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun refresh() {
        if (!GoogleDriveManager.isConnected()) {
            cloudBackups = emptyList()
            return
        }
        scope.launch {
            busy = true
            GoogleDriveManager.listBackups(pkg)
                .onSuccess { cloudBackups = it }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Failed to scan Google Drive"
                }
            busy = false
        }
    }

    LaunchedEffect(pkg) { refresh() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "${app.label} Cloud Backups",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && GoogleDriveManager.isConnected(),
                    onClick = {
                        if (!BackupManager.hasSavedScopes(pkg)) {
                            showScopeDialog = true
                            return@Button
                        }
                        scope.launch {
                            busy = true
                            statusMsg = null
                            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            val tmp = File(context.cacheDir, "cloud_$ts.zip")
                            BackupManager.backupAppToFile(pkg, tmp, containerPath)
                                .onSuccess { count ->
                                    GoogleDriveManager.uploadBackup(pkg, tmp)
                                        .onSuccess {
                                            statusError = false
                                            statusMsg = "Backed up $count files to Google Drive"
                                            refresh()
                                        }
                                        .onFailure {
                                            statusError = true
                                            statusMsg = it.message ?: "Upload failed"
                                        }
                                }
                                .onFailure {
                                    statusError = true
                                    statusMsg = it.message ?: "Backup failed"
                                }
                            tmp.delete()
                            busy = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Backup to Cloud")
                }

                IconButton(
                    enabled = !busy && GoogleDriveManager.isConnected(),
                    onClick = { showScopeDialog = true },
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Change backup folders")
                }

                OutlinedButton(
                    enabled = !busy && GoogleDriveManager.isConnected(),
                    onClick = { refresh() },
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync")
                }
            }

            var overwriteBackup by remember { mutableStateOf(GoogleDriveManager.isOverwriteEnabled()) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !overwriteBackup,
                    onClick = {
                        overwriteBackup = false
                        GoogleDriveManager.setOverwriteEnabled(false)
                    },
                    label = { Text("Create New") },
                )
                FilterChip(
                    selected = overwriteBackup,
                    onClick = {
                        overwriteBackup = true
                        GoogleDriveManager.setOverwriteEnabled(true)
                    },
                    label = { Text("Overwrite (backup.zip)") },
                )
            }

            var cloudInterval by remember(pkg) { mutableStateOf(AutoBackupScheduler.getCloudIntervalHours(context, pkg)) }
            Text(
                text = "Cloud Auto Backup: ${AutoBackupScheduler.formatInterval(cloudInterval)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for ((hrs, lbl) in listOf(0 to "Off", 1 to "1h", 6 to "6h", 12 to "12h", 24 to "Daily", 168 to "Weekly")) {
                    FilterChip(
                        selected = cloudInterval == hrs,
                        onClick = {
                            cloudInterval = hrs
                            AutoBackupScheduler.scheduleCloud(context, pkg, hrs)
                        },
                        label = { Text(lbl) },
                    )
                }
            }

            statusMsg?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (!GoogleDriveManager.isConnected()) {
                Text(
                    text = "Connect Google Drive above to sync and restore cloud backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (cloudBackups.isEmpty()) {
                Text(
                    text = if (busy) "Scanning Google Drive..." else "No cloud backups found on Google Drive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    cloudBackups.forEach { cEntry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = cEntry.name.removeSuffix(".zip"),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${Formatter.formatShortFileSize(context, cEntry.sizeBytes)} • Cloud",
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
                                        val tmp = File(context.cacheDir, "dl_${cEntry.name}")
                                        GoogleDriveManager.downloadBackup(cEntry.fileId, tmp)
                                            .onSuccess { file ->
                                                BackupManager.restoreApp(pkg, Uri.fromFile(file), containerPath)
                                                    .onSuccess { count ->
                                                        statusError = false
                                                        statusMsg = "Restored $count files from Drive"
                                                    }
                                                    .onFailure {
                                                        statusError = true
                                                        statusMsg = it.message ?: "Restore failed"
                                                    }
                                            }
                                            .onFailure {
                                                statusError = true
                                                statusMsg = it.message ?: "Download failed"
                                            }
                                        tmp.delete()
                                        busy = false
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.Restore, contentDescription = "Download & Restore")
                            }
                            IconButton(
                                enabled = !busy,
                                onClick = { renameTarget = cEntry },
                            ) {
                                Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = "Rename")
                            }
                            IconButton(
                                enabled = !busy,
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        GoogleDriveManager.deleteBackup(cEntry.fileId)
                                            .onSuccess { refresh() }
                                            .onFailure {
                                                statusError = true
                                                statusMsg = it.message ?: "Delete failed"
                                            }
                                        busy = false
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete from Drive")
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        var newName by remember(target.fileId) { mutableStateOf(target.name.removeSuffix(".zip")) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Cloud Backup") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Backup Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val t = target
                        renameTarget = null
                        scope.launch {
                            busy = true
                            GoogleDriveManager.renameBackup(t.fileId, newName)
                                .onSuccess { refresh() }
                                .onFailure {
                                    statusError = true
                                    statusMsg = it.message ?: "Rename failed"
                                }
                            busy = false
                        }
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    if (showScopeDialog) {
        var scopes by remember(pkg) { mutableStateOf<org.lsposed.lspatch.manager.BackupScopes?>(null) }
        val selectedInt = remember(pkg) {
            mutableSetOf<String>().apply {
                BackupManager.getSavedInternalDirs(pkg)?.let { addAll(it) }
            }
        }
        val selectedExt = remember(pkg) {
            mutableSetOf<String>().apply {
                BackupManager.getSavedExternalPaths(pkg)?.let { addAll(it) }
            }
        }
        var selTick by remember { mutableStateOf(0) }
        LaunchedEffect(pkg) {
            val loaded = BackupManager.listBackupScopes(pkg, containerPath, emptyList())
            scopes = loaded
            if (!BackupManager.hasSavedScopes(pkg)) {
                selectedInt.addAll(loaded.internalDirs)
                selectedExt.addAll(loaded.externalTargets.map { it.path })
            }
            selTick++
        }
        AlertDialog(
            onDismissRequest = { showScopeDialog = false },
            title = { Text("Select Backup Folders") },
            text = {
                val sc = scopes
                if (sc == null) {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    @Suppress("UNUSED_VARIABLE") val tick = selTick
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Internal Data", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        sc.internalDirs.forEach { dir ->
                            val checked = dir in selectedInt
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    if (checked) selectedInt.remove(dir) else selectedInt.add(dir)
                                    selTick++
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = {
                                    if (it) selectedInt.add(dir) else selectedInt.remove(dir)
                                    selTick++
                                })
                                Text(dir, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (sc.externalTargets.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text("External / Container", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            sc.externalTargets.forEach { ext ->
                                val checked = ext.path in selectedExt
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (checked) selectedExt.remove(ext.path) else selectedExt.add(ext.path)
                                        selTick++
                                    },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = {
                                        if (it) selectedExt.add(ext.path) else selectedExt.remove(ext.path)
                                        selTick++
                                    })
                                    Text(ext.label, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = scopes != null,
                    onClick = {
                        BackupManager.saveScopes(pkg, selectedInt.toList(), selectedExt.toList())
                        showScopeDialog = false
                        statusError = false
                        statusMsg = "Saved backup folder selection"
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showScopeDialog = false }) { Text("Cancel") }
            },
        )
    }
}

package org.lsposed.lspatch.ui.page

import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.lsposed.lspatch.data.repository.PatchInputs
import org.lsposed.lspatch.manager.AutoBackupScheduler
import org.lsposed.lspatch.manager.BackupManager
import org.lsposed.lspatch.manager.GitHubBackupEntry
import org.lsposed.lspatch.manager.GitHubBackupManager
import org.lsposed.lspatch.manager.HuggingFaceBackupEntry
import org.lsposed.lspatch.manager.HuggingFaceBackupManager
import org.lsposed.lspatch.manager.RcloneAccount
import org.lsposed.lspatch.manager.RcloneBackupEntry
import org.lsposed.lspatch.manager.RcloneManager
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloudScreen(navigator: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current

    var loadingApps by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = GitHub, 1 = Hugging Face
    var selectedGitHubApp by remember { mutableStateOf<LSPPackageManager.AppInfo?>(null) }
    var selectedHfApp by remember { mutableStateOf<LSPPackageManager.AppInfo?>(null) }

    var ghExpanded by remember { mutableStateOf(!GitHubBackupManager.isConnected()) }
    var ghConnected by remember { mutableStateOf(GitHubBackupManager.isConnected()) }
    var ghRepo by remember { mutableStateOf(GitHubBackupManager.getRepo()) }
    var ghToken by remember { mutableStateOf(GitHubBackupManager.getToken()) }
    var ghBusy by remember { mutableStateOf(false) }

    var hfExpanded by remember { mutableStateOf(!HuggingFaceBackupManager.isConnected()) }
    var hfConnected by remember { mutableStateOf(HuggingFaceBackupManager.isConnected()) }
    var hfRepo by remember { mutableStateOf(HuggingFaceBackupManager.getRepo()) }
    var hfToken by remember { mutableStateOf(HuggingFaceBackupManager.getToken()) }
    var hfBusy by remember { mutableStateOf(false) }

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
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("GitHub", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Hugging Face", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }

            if (selectedTab == 0) {
                // GitHub Private Repo Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { ghExpanded = !ghExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "GitHub Private Repo",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (ghConnected) {
                                "Connected • ${GitHubBackupManager.getRepo()}"
                            } else {
                                "Not connected • Tap to configure"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ghConnected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { ghExpanded = !ghExpanded }) {
                        Icon(
                            imageVector = if (ghExpanded) Icons.Rounded.Backup else Icons.Rounded.FolderOpen,
                            contentDescription = null,
                        )
                    }
                }
                if (ghExpanded) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Stores all backups in 1 private repo, separated by package name via GitHub Releases (up to 2 GB/backup, never expires).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ghRepo,
                        onValueChange = {
                            ghRepo = it
                            GitHubBackupManager.setRepo(it)
                        },
                        label = { Text("Repository (owner/repo)") },
                        placeholder = { Text("username/lspatch-backups") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ghToken,
                        onValueChange = {
                            ghToken = it
                            GitHubBackupManager.setToken(it)
                        },
                        label = { Text("GitHub Personal Access Token (PAT)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!ghConnected) {
                            Button(
                                enabled = !ghBusy && ghRepo.isNotBlank() && ghToken.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        ghBusy = true
                                        GitHubBackupManager.connectAndVerify()
                                            .onSuccess { slug ->
                                                ghRepo = slug
                                                ghConnected = true
                                                ghExpanded = false
                                                snackbarHost.show("GitHub repo connected: $slug", SnackbarTone.Success)
                                            }
                                            .onFailure {
                                                snackbarHost.show(it.message ?: "GitHub connection failed")
                                            }
                                        ghBusy = false
                                    }
                                },
                            ) {
                                Text(if (ghBusy) "Verifying..." else "Connect GitHub")
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    GitHubBackupManager.disconnect()
                                    ghConnected = false
                                    scope.launch { snackbarHost.show("GitHub disconnected") }
                                },
                            ) {
                                Text("Disconnect")
                            }
                        }
                    }
                }
            }
            } else {
                // Hugging Face Private Dataset Repo Card (100 GB Free)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { hfExpanded = !hfExpanded },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Hugging Face (100 GB Free)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (hfConnected) {
                                    "Connected • ${HuggingFaceBackupManager.getRepo()}"
                                } else {
                                    "Not connected • Tap to configure"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hfConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { hfExpanded = !hfExpanded }) {
                            Icon(
                                imageVector = if (hfExpanded) Icons.Rounded.Backup else Icons.Rounded.FolderOpen,
                                contentDescription = null,
                            )
                        }
                    }
                    if (hfExpanded) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "100 GB free private Dataset repo with real package-name folders. Auto-creates the private repo if it doesn't exist yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = hfRepo,
                            onValueChange = {
                                hfRepo = it
                                HuggingFaceBackupManager.setRepo(it)
                            },
                            label = { Text("Dataset Repo (username/repo)") },
                            placeholder = { Text("username/lspatch-backups") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = hfToken,
                            onValueChange = {
                                hfToken = it
                                HuggingFaceBackupManager.setToken(it)
                            },
                            label = { Text("Hugging Face Write Token (hf_...)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!hfConnected) {
                                Button(
                                    enabled = !hfBusy && hfRepo.isNotBlank() && hfToken.isNotBlank(),
                                    onClick = {
                                        scope.launch {
                                            hfBusy = true
                                            HuggingFaceBackupManager.connectAndVerify()
                                                .onSuccess { slug ->
                                                    hfRepo = slug
                                                    hfConnected = true
                                                    hfExpanded = false
                                                    snackbarHost.show("Hugging Face connected: $slug", SnackbarTone.Success)
                                                }
                                                .onFailure {
                                                    snackbarHost.show(it.message ?: "Hugging Face connection failed")
                                                }
                                            hfBusy = false
                                        }
                                    },
                                ) { Text(if (hfBusy) "Verifying..." else "Connect Hugging Face") }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        HuggingFaceBackupManager.disconnect()
                                        hfConnected = false
                                        scope.launch { snackbarHost.show("Hugging Face disconnected") }
                                    },
                                ) { Text("Disconnect") }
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
                            val cloudInterval = remember(pkg, selectedTab) {
                                if (selectedTab == 0) {
                                    AutoBackupScheduler.getCloudIntervalHours(context, pkg)
                                } else {
                                    AutoBackupScheduler.getHfIntervalHours(context, pkg)
                                }
                            }
                            val redirectLabel = if (BackupManager.isRedirectEnabled(pkg, config)) " • Redirected" else ""
                            val autoLabel = if (cloudInterval > 0) " • Auto: ${AutoBackupScheduler.formatInterval(cloudInterval)}" else ""
                            val prefixLabel = if (selectedTab == 0) "GitHub" else "Hugging Face"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .clickable {
                                        if (selectedTab == 0) {
                                            selectedGitHubApp = app
                                        } else {
                                            selectedHfApp = app
                                        }
                                    }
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
                                        text = "$prefixLabel$redirectLabel$autoLabel",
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

    selectedGitHubApp?.let { app ->
        AppCloudBackupsSheet(
            app = app,
            onDismiss = { selectedGitHubApp = null },
        )
    }

    selectedHfApp?.let { app ->
        AppHfBackupsSheet(
            app = app,
            onDismiss = { selectedHfApp = null },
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

    var cloudBackups by remember { mutableStateOf<List<GitHubBackupEntry>>(emptyList()) }
    var renameTarget by remember { mutableStateOf<GitHubBackupEntry?>(null) }
    var showScopeDialog by remember { mutableStateOf(false) }
    var showSmartScanDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun refresh() {
        if (!GitHubBackupManager.isConnected()) {
            cloudBackups = emptyList()
            return
        }
        scope.launch {
            busy = true
            GitHubBackupManager.listBackups(pkg)
                .onSuccess { cloudBackups = it }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Failed to scan GitHub repository"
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
                    enabled = !busy && GitHubBackupManager.isConnected(),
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
                                    GitHubBackupManager.uploadBackup(pkg, tmp)
                                        .onSuccess {
                                            statusError = false
                                            statusMsg = "Backed up $count files to GitHub"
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
                    Text("Backup to GitHub")
                }

                IconButton(
                    enabled = !busy && GitHubBackupManager.isConnected(),
                    onClick = { showScopeDialog = true },
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Change backup folders")
                }

                OutlinedButton(
                    enabled = !busy && GitHubBackupManager.isConnected(),
                    onClick = { refresh() },
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync")
                }
            }

            OutlinedButton(
                enabled = !busy,
                onClick = { showSmartScanDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Scan Important Files Only")
            }

            var overwriteBackup by remember { mutableStateOf(GitHubBackupManager.isOverwriteEnabled()) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !overwriteBackup,
                    onClick = {
                        overwriteBackup = false
                        GitHubBackupManager.setOverwriteEnabled(false)
                    },
                    label = { Text("Create New") },
                )
                FilterChip(
                    selected = overwriteBackup,
                    onClick = {
                        overwriteBackup = true
                        GitHubBackupManager.setOverwriteEnabled(true)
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

            if (!GitHubBackupManager.isConnected()) {
                Text(
                    text = "Connect your GitHub repository above to sync and restore cloud backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (cloudBackups.isEmpty()) {
                Text(
                    text = if (busy) "Scanning GitHub releases..." else "No cloud backups found for $pkg.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    cloudBackups.forEach { cEntry ->
                        val modifiedMs = remember(cEntry.updatedAt) {
                            parseIsoTimestampMs(cEntry.updatedAt)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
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
                                        text = cEntry.name.removeSuffix(".zip"),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${Formatter.formatShortFileSize(context, cEntry.sizeBytes)} • GitHub",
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
                                            GitHubBackupManager.downloadBackup(cEntry.assetId, tmp)
                                                .onSuccess { file ->
                                                    BackupManager.restoreApp(pkg, Uri.fromFile(file), containerPath)
                                                        .onSuccess { count ->
                                                            statusError = false
                                                            statusMsg = "Restored $count files from GitHub"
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
                                            GitHubBackupManager.deleteBackup(cEntry.assetId)
                                                .onSuccess { refresh() }
                                                .onFailure {
                                                    statusError = true
                                                    statusMsg = it.message ?: "Delete failed"
                                                }
                                            busy = false
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete from GitHub")
                                }
                            }
                            if (modifiedMs != null && modifiedMs > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    BackupTimestampPill(timestampMs = modifiedMs)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        var newName by remember(target.assetId) { mutableStateOf(target.name.removeSuffix(".zip")) }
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
                            GitHubBackupManager.renameBackup(t.assetId, newName)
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

    if (showScopeDialog) {
        CloudBackupScopesDialog(
            pkg = pkg,
            containerPath = containerPath,
            onDismiss = { showScopeDialog = false },
            onSaved = {
                showScopeDialog = false
                statusError = false
                statusMsg = "Saved backup folder selection"
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRcloneBackupsSheet(
    app: LSPPackageManager.AppInfo,
    remoteName: String,
    providerLabel: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkg = app.app.packageName
    val config = remember(pkg) { PatchInputs.configOf(app) }
    val containerPath = remember(pkg) { BackupManager.getEffectiveContainerPath(pkg, config) }

    var cloudBackups by remember { mutableStateOf<List<RcloneBackupEntry>>(emptyList()) }
    var renameTarget by remember { mutableStateOf<RcloneBackupEntry?>(null) }
    var showScopeDialog by remember { mutableStateOf(false) }
    var showSmartScanDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun refresh() {
        if (!RcloneManager.isRemoteConnected(remoteName, context)) {
            cloudBackups = emptyList()
            return
        }
        scope.launch {
            busy = true
            RcloneManager.listBackups(remoteName, pkg, context)
                .onSuccess { cloudBackups = it }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Failed to scan $providerLabel"
                }
            busy = false
        }
    }

    LaunchedEffect(pkg, remoteName) { refresh() }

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
                text = "${app.label} $providerLabel Backups",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && RcloneManager.isRemoteConnected(remoteName, context),
                    onClick = {
                        if (!BackupManager.hasSavedScopes(pkg)) {
                            showScopeDialog = true
                            return@Button
                        }
                        scope.launch {
                            busy = true
                            statusMsg = null
                            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            val tmp = File(context.cacheDir, "rclone_$ts.zip")
                            BackupManager.backupAppToFile(pkg, tmp, containerPath)
                                .onSuccess { count ->
                                    RcloneManager.uploadBackup(remoteName, pkg, tmp, context)
                                        .onSuccess {
                                            statusError = false
                                            statusMsg = "Backed up $count files to $providerLabel"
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
                    Text("Backup to $providerLabel")
                }

                IconButton(
                    enabled = !busy && RcloneManager.isRemoteConnected(remoteName, context),
                    onClick = { showScopeDialog = true },
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Change backup folders")
                }

                OutlinedButton(
                    enabled = !busy && RcloneManager.isRemoteConnected(remoteName, context),
                    onClick = { refresh() },
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync")
                }
            }

            OutlinedButton(
                enabled = !busy,
                onClick = { showSmartScanDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Scan Important Files Only")
            }

            var overwriteBackup by remember { mutableStateOf(RcloneManager.isOverwriteEnabled()) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !overwriteBackup,
                    onClick = {
                        overwriteBackup = false
                        RcloneManager.setOverwriteEnabled(false)
                    },
                    label = { Text("Create New") },
                )
                FilterChip(
                    selected = overwriteBackup,
                    onClick = {
                        overwriteBackup = true
                        RcloneManager.setOverwriteEnabled(true)
                    },
                    label = { Text("Overwrite (backup.zip)") },
                )
            }

            var rcloneInterval by remember(pkg, remoteName) {
                mutableStateOf(AutoBackupScheduler.getRcloneIntervalHours(context, pkg, remoteName))
            }
            Text(
                text = "$providerLabel Auto Backup: ${AutoBackupScheduler.formatInterval(rcloneInterval)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for ((hrs, lbl) in listOf(0 to "Off", 1 to "1h", 6 to "6h", 12 to "12h", 24 to "Daily", 168 to "Weekly")) {
                    FilterChip(
                        selected = rcloneInterval == hrs,
                        onClick = {
                            rcloneInterval = hrs
                            AutoBackupScheduler.scheduleRclone(context, pkg, remoteName, hrs)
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

            if (!RcloneManager.isRemoteConnected(remoteName, context)) {
                Text(
                    text = "Connect $providerLabel above to sync and restore backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (cloudBackups.isEmpty()) {
                Text(
                    text = if (busy) "Scanning $providerLabel..." else "No backups found on $providerLabel for $pkg.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    cloudBackups.forEach { rEntry ->
                        val modifiedMs = remember(rEntry.modTime) {
                            parseIsoTimestampMs(rEntry.modTime)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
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
                                        text = rEntry.name.removeSuffix(".zip"),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${Formatter.formatShortFileSize(context, rEntry.sizeBytes)} • Rclone",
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
                                            val tmp = File(context.cacheDir, "dl_rc_${rEntry.name}")
                                            RcloneManager.downloadBackup(remoteName, pkg, rEntry.name, tmp, context)
                                                .onSuccess { file ->
                                                    BackupManager.restoreApp(pkg, Uri.fromFile(file), containerPath)
                                                        .onSuccess { count ->
                                                            statusError = false
                                                            statusMsg = "Restored $count files via Rclone"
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
                                    onClick = { renameTarget = rEntry },
                                ) {
                                    Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = "Rename")
                                }
                                IconButton(
                                    enabled = !busy,
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            RcloneManager.deleteBackup(remoteName, pkg, rEntry.name, context)
                                                .onSuccess { refresh() }
                                                .onFailure {
                                                    statusError = true
                                                    statusMsg = it.message ?: "Delete failed"
                                                }
                                            busy = false
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete from remote")
                                }
                            }
                            if (modifiedMs != null && modifiedMs > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    BackupTimestampPill(timestampMs = modifiedMs)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        var newName by remember(target.name) { mutableStateOf(target.name.removeSuffix(".zip")) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Rclone Backup") },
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
                            RcloneManager.renameBackup(remoteName, pkg, t.name, newName, context)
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

    if (showScopeDialog) {
        CloudBackupScopesDialog(
            pkg = pkg,
            containerPath = containerPath,
            onDismiss = { showScopeDialog = false },
            onSaved = {
                showScopeDialog = false
                statusError = false
                statusMsg = "Saved backup folder selection"
            },
        )
    }
}

@Composable
private fun CloudBackupScopesDialog(
    pkg: String,
    containerPath: String?,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
        var scopes by remember(pkg) { mutableStateOf<org.lsposed.lspatch.manager.BackupScopes?>(null) }
        var excludedSubpaths by remember(pkg) {
            mutableStateOf(org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg))
        }
        val initialSmartList = remember(pkg) {
            org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg).toList().sorted()
        }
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
            val smartExcluded = org.lsposed.lspatch.manager.GeminiBackupScanner.getExcludedSubpaths(pkg)
            excludedSubpaths = smartExcluded
            scopes = loaded
            if (!BackupManager.hasSavedScopes(pkg)) {
                selectedInt.addAll(loaded.internalDirs.filterNot {
                    org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(smartExcluded, "internal/$it")
                })
                selectedExt.addAll(loaded.externalTargets.filterNot {
                    org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(smartExcluded, "external/${it.path}")
                }.map { it.path })
            }
            selTick++
        }
        AlertDialog(
            onDismissRequest = onDismiss,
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
                            val smartHit = org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(
                                excludedSubpaths, "internal/$dir"
                            )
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
                                Column {
                                    Text(dir, style = MaterialTheme.typography.bodySmall)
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
                        if (sc.externalTargets.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text("External / Container", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            sc.externalTargets.forEach { ext ->
                                val checked = ext.path in selectedExt
                                val smartHit = org.lsposed.lspatch.manager.GeminiBackupScanner.isExcluded(
                                    excludedSubpaths, "external/${ext.path}"
                                )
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
                                    Column {
                                        Text(ext.label, style = MaterialTheme.typography.bodySmall)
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
                        if (initialSmartList.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Smart Scan Exclusions (${excludedSubpaths.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            initialSmartList.forEach { sub ->
                                val included = sub !in excludedSubpaths
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        excludedSubpaths =
                                            if (included) excludedSubpaths + sub
                                            else excludedSubpaths - sub
                                    },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    androidx.compose.material3.Checkbox(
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
            },
            confirmButton = {
                Button(
                    enabled = scopes != null,
                    onClick = {
                        BackupManager.saveScopes(pkg, selectedInt.toList(), selectedExt.toList())
                        org.lsposed.lspatch.manager.GeminiBackupScanner.setExcludedSubpaths(pkg, excludedSubpaths)
                        onSaved()
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            },
        )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppHfBackupsSheet(
    app: LSPPackageManager.AppInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkg = app.app.packageName
    val config = remember(pkg) { PatchInputs.configOf(app) }
    val containerPath = remember(pkg) { BackupManager.getEffectiveContainerPath(pkg, config) }

    var cloudBackups by remember { mutableStateOf<List<HuggingFaceBackupEntry>>(emptyList()) }
    var renameTarget by remember { mutableStateOf<HuggingFaceBackupEntry?>(null) }
    var showScopeDialog by remember { mutableStateOf(false) }
    var showSmartScanDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun refresh() {
        if (!HuggingFaceBackupManager.isConnected()) {
            cloudBackups = emptyList()
            return
        }
        scope.launch {
            busy = true
            HuggingFaceBackupManager.listBackups(pkg)
                .onSuccess { cloudBackups = it }
                .onFailure {
                    statusError = true
                    statusMsg = it.message ?: "Failed to scan Hugging Face repo"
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
                text = "${app.label} Hugging Face Backups",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && HuggingFaceBackupManager.isConnected(),
                    onClick = {
                        if (!BackupManager.hasSavedScopes(pkg)) {
                            showScopeDialog = true
                            return@Button
                        }
                        scope.launch {
                            busy = true
                            statusMsg = null
                            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            val tmp = File(context.cacheDir, "hf_$ts.zip")
                            BackupManager.backupAppToFile(pkg, tmp, containerPath)
                                .onSuccess { count ->
                                    HuggingFaceBackupManager.uploadBackup(pkg, tmp)
                                        .onSuccess {
                                            statusError = false
                                            statusMsg = "Backed up $count files to Hugging Face"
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
                    Text("Backup to HF")
                }

                IconButton(
                    enabled = !busy && HuggingFaceBackupManager.isConnected(),
                    onClick = { showScopeDialog = true },
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Change backup folders")
                }

                OutlinedButton(
                    enabled = !busy && HuggingFaceBackupManager.isConnected(),
                    onClick = { refresh() },
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync")
                }
            }

            OutlinedButton(
                enabled = !busy,
                onClick = { showSmartScanDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Scan Important Files Only")
            }

            var overwriteBackup by remember { mutableStateOf(HuggingFaceBackupManager.isOverwriteEnabled()) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !overwriteBackup,
                    onClick = {
                        overwriteBackup = false
                        HuggingFaceBackupManager.setOverwriteEnabled(false)
                    },
                    label = { Text("Create New") },
                )
                FilterChip(
                    selected = overwriteBackup,
                    onClick = {
                        overwriteBackup = true
                        HuggingFaceBackupManager.setOverwriteEnabled(true)
                    },
                    label = { Text("Overwrite (backup.zip)") },
                )
            }

            var hfInterval by remember(pkg) { mutableStateOf(AutoBackupScheduler.getHfIntervalHours(context, pkg)) }
            Text(
                text = "HF Auto Backup: ${AutoBackupScheduler.formatInterval(hfInterval)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for ((hrs, lbl) in listOf(0 to "Off", 1 to "1h", 6 to "6h", 12 to "12h", 24 to "Daily", 168 to "Weekly")) {
                    FilterChip(
                        selected = hfInterval == hrs,
                        onClick = {
                            hfInterval = hrs
                            AutoBackupScheduler.scheduleHf(context, pkg, hrs)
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

            if (!HuggingFaceBackupManager.isConnected()) {
                Text(
                    text = "Connect Hugging Face above to sync and restore backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (cloudBackups.isEmpty()) {
                Text(
                    text = if (busy) "Scanning Hugging Face..." else "No backups found in $pkg/.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    cloudBackups.forEach { hfEntry ->
                        val modifiedMs = remember(hfEntry.updatedAt) {
                            parseIsoTimestampMs(hfEntry.updatedAt)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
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
                                        text = hfEntry.name.removeSuffix(".zip"),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${Formatter.formatShortFileSize(context, hfEntry.sizeBytes)} • Hugging Face",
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
                                            val tmp = File(context.cacheDir, "dl_hf_${hfEntry.name}")
                                            HuggingFaceBackupManager.downloadBackup(hfEntry.path, tmp)
                                                .onSuccess { file ->
                                                    BackupManager.restoreApp(pkg, Uri.fromFile(file), containerPath)
                                                        .onSuccess { count ->
                                                            statusError = false
                                                            statusMsg = "Restored $count files from Hugging Face"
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
                                    onClick = { renameTarget = hfEntry },
                                ) {
                                    Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = "Rename")
                                }
                                IconButton(
                                    enabled = !busy,
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            HuggingFaceBackupManager.deleteBackup(hfEntry.path)
                                                .onSuccess { refresh() }
                                                .onFailure {
                                                    statusError = true
                                                    statusMsg = it.message ?: "Delete failed"
                                                }
                                            busy = false
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete")
                                }
                            }
                            if (modifiedMs != null && modifiedMs > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    BackupTimestampPill(timestampMs = modifiedMs)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        var newName by remember(target.path) { mutableStateOf(target.name.removeSuffix(".zip")) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Backup") },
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
                            HuggingFaceBackupManager.renameBackup(t, newName)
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

    if (showScopeDialog) {
        CloudBackupScopesDialog(
            pkg = pkg,
            containerPath = containerPath,
            onDismiss = { showScopeDialog = false },
            onSaved = {
                showScopeDialog = false
                statusError = false
                statusMsg = "Saved backup folder selection"
            },
        )
    }
}

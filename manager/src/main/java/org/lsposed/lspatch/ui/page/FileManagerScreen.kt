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

package org.lsposed.lspatch.ui.page

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.lsposed.lspatch.manager.AppStorageShortcut
import org.lsposed.lspatch.manager.BackupManager
import org.lsposed.lspatch.manager.ConflictAction
import org.lsposed.lspatch.manager.ConflictDecision
import org.lsposed.lspatch.manager.FileBackend
import org.lsposed.lspatch.manager.FileEntry
import org.lsposed.lspatch.manager.FileManagerEngine
import org.lsposed.lspatch.manager.FileSortBy
import org.lsposed.lspatch.manager.OpenWithResult
import org.lsposed.lspatch.manager.TransferProgress
import org.lsposed.lspatch.ui.util.LocalSnackbarHost
import org.matrix.vector.ui.SnackbarTone
import org.matrix.vector.ui.navigation.Navigator
import org.matrix.vector.ui.show
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ClipboardState(
    val entries: List<FileEntry>,
    val isMove: Boolean,
)

private data class PendingConflict(
    val source: FileEntry,
    val dest: File,
    val deferred: CompletableDeferred<ConflictDecision>,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FileManagerScreen(navigator: Navigator) {
    val context = LocalContext.current
    val snackbar = LocalSnackbarHost.current
    val scope = rememberCoroutineScope()

    var currentPath by remember { mutableStateOf(FileManagerEngine.defaultRootPath()) }
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var sortBy by remember { mutableStateOf(FileSortBy.NAME) }
    var sortAsc by remember { mutableStateOf(true) }
    var showHidden by remember { mutableStateOf(false) }
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var clipboard by remember { mutableStateOf<ClipboardState?>(null) }
    var transferProgress by remember { mutableStateOf<TransferProgress?>(null) }
    var pendingConflict by remember { mutableStateOf<PendingConflict?>(null) }

    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showShortcutsSheet by remember { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf<List<AppStorageShortcut>>(emptyList()) }

    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameText by remember { mutableStateOf("") }

    var deleteTargets by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var createFolderDialog by remember { mutableStateOf(false) }
    var createFileDialog by remember { mutableStateOf(false) }
    var newNameText by remember { mutableStateOf("") }

    var compressTargets by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var compressZipName by remember { mutableStateOf("") }

    var textEditorEntry by remember { mutableStateOf<FileEntry?>(null) }
    var textEditorContent by remember { mutableStateOf("") }
    var textEditorLoading by remember { mutableStateOf(false) }

    var itemActionEntry by remember { mutableStateOf<FileEntry?>(null) }
    var backupAppPickerForFolder by remember { mutableStateOf<FileEntry?>(null) }
    var restoreZipEntry by remember { mutableStateOf<FileEntry?>(null) }

    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val listState = rememberLazyListState()
    var lastLoadedPath by remember { mutableStateOf(currentPath) }

    fun reload() {
        scope.launch {
            val cached = FileManagerEngine.getCachedDirectory(currentPath)
            if (cached != null && lastLoadedPath != currentPath) {
                entries = cached
                lastLoadedPath = currentPath
                listState.scrollToItem(0)
            }
            isLoading = true
            loadError = null
            val pathChanged = lastLoadedPath != currentPath
            FileManagerEngine.listDirectory(currentPath, sortBy, sortAsc, showHidden)
                .onSuccess {
                    entries = it
                    lastLoadedPath = currentPath
                    if (pathChanged) {
                        listState.scrollToItem(0)
                    }
                }
                .onFailure {
                    if (entries.isEmpty()) loadError = it.message ?: "Unable to read directory"
                }
            isLoading = false
        }
    }

    LaunchedEffect(currentPath, sortBy, sortAsc, showHidden) {
        selectedPaths = emptySet()
        reload()
    }

    LaunchedEffect(Unit) {
        shortcuts = FileManagerEngine.loadAppStorageShortcuts()
    }

    BackHandler(enabled = selectedPaths.isNotEmpty() || searchVisible || currentPath != "/") {
        when {
            selectedPaths.isNotEmpty() -> selectedPaths = emptySet()
            searchVisible -> {
                searchVisible = false
                searchQuery = ""
            }
            else -> {
                val parent = File(currentPath).parent
                if (!parent.isNullOrBlank() && parent != currentPath) {
                    currentPath = parent
                }
            }
        }
    }

    val filteredEntries = remember(entries, searchQuery) {
        if (searchQuery.isBlank()) entries
        else entries.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
    }

    val selectedEntries = remember(entries, selectedPaths) {
        entries.filter { it.path in selectedPaths }
    }

    val matchedAppShortcut = remember(currentPath, shortcuts) {
        shortcuts.firstOrNull { sc ->
            currentPath.startsWith(sc.internalDataPath) ||
                (sc.containerPath != null && currentPath.startsWith(sc.containerPath)) ||
                sc.customRulePaths.any { (_, real) -> currentPath.startsWith(real) }
        }
    }

    Scaffold(
        topBar = {
            if (selectedPaths.isNotEmpty()) {
                TopAppBar(
                    title = { Text("${selectedPaths.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = { selectedPaths = emptySet() }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear selection")
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            clipboard = ClipboardState(selectedEntries, isMove = false)
                            selectedPaths = emptySet()
                            scope.launch { snackbar.show("Copied ${clipboard?.entries?.size ?: 0} item(s) to clipboard") }
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy")
                        }
                        IconButton(onClick = {
                            clipboard = ClipboardState(selectedEntries, isMove = true)
                            selectedPaths = emptySet()
                            scope.launch { snackbar.show("Cut ${clipboard?.entries?.size ?: 0} item(s) to clipboard") }
                        }) {
                            Icon(Icons.Rounded.ContentCut, contentDescription = "Move")
                        }
                        IconButton(onClick = {
                            compressTargets = selectedEntries
                            compressZipName = if (selectedEntries.size == 1) {
                                "${selectedEntries.first().name}.zip"
                            } else {
                                "archive_${System.currentTimeMillis()}.zip"
                            }
                        }) {
                            Icon(Icons.Rounded.FolderZip, contentDescription = "Compress to ZIP")
                        }
                        IconButton(onClick = { deleteTargets = selectedEntries }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete")
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Text(
                            text = File(currentPath).name.ifEmpty { "/" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        IconButton(onClick = { searchVisible = !searchVisible }) {
                            Icon(Icons.Rounded.Search, contentDescription = "Search")
                        }
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort")
                            }
                            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                FileSortBy.entries.forEach { mode ->
                                    val label = when (mode) {
                                        FileSortBy.NAME -> "Name"
                                        FileSortBy.DATE -> "Date"
                                        FileSortBy.SIZE -> "Size"
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (sortBy == mode) "$label (${if (sortAsc) "↑" else "↓"})" else label
                                            )
                                        },
                                        onClick = {
                                            if (sortBy == mode) sortAsc = !sortAsc else {
                                                sortBy = mode
                                                sortAsc = true
                                            }
                                            showSortMenu = false
                                        },
                                    )
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                                    text = { Text("New folder") },
                                    onClick = {
                                        showMoreMenu = false
                                        newNameText = ""
                                        createFolderDialog = true
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.NoteAdd, contentDescription = null) },
                                    text = { Text("New file") },
                                    onClick = {
                                        showMoreMenu = false
                                        newNameText = ""
                                        createFileDialog = true
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            if (showHidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = null,
                                        )
                                    },
                                    text = { Text(if (showHidden) "Hide dotfiles" else "Show hidden files") },
                                    onClick = {
                                        showMoreMenu = false
                                        showHidden = !showHidden
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Backup, contentDescription = null) },
                                    text = { Text("Back up app here") },
                                    onClick = {
                                        showMoreMenu = false
                                        backupAppPickerForFolder = FileEntry(
                                            name = File(currentPath).name,
                                            path = currentPath,
                                            isDirectory = true,
                                            size = 0L,
                                            lastModified = 0L,
                                            backend = FileBackend.LOCAL,
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                    text = { Text("Refresh") },
                                    onClick = {
                                        showMoreMenu = false
                                        FileManagerEngine.invalidateProviderCache()
                                        reload()
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "All Files Access not granted",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                )
                            }
                        }) {
                            Text("Grant")
                        }
                    }
                }
            }

            if (searchVisible) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Filter files in this folder…") },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            // Quick shortcut chips + Breadcrumb bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = false,
                    onClick = {
                        scope.launch {
                            shortcuts = FileManagerEngine.loadAppStorageShortcuts()
                            showShortcutsSheet = true
                        }
                    },
                    label = { Text("App Containers") },
                    leadingIcon = { Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                FilterChip(
                    selected = currentPath == FileManagerEngine.defaultRootPath(),
                    onClick = { currentPath = FileManagerEngine.defaultRootPath() },
                    label = { Text("Internal") },
                )
                FilterChip(
                    selected = currentPath == Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath,
                    onClick = {
                        currentPath = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
                    },
                    label = { Text("Downloads") },
                )
                if (matchedAppShortcut != null) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            val app = matchedAppShortcut
                            scope.launch {
                                val targetDir = File(currentPath).takeIf { it.canWrite() }
                                    ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                                val outZip = File(
                                    targetDir,
                                    "${app.packageName}_backup_${System.currentTimeMillis()}.zip",
                                )
                                snackbar.show("Backing up ${app.label} via LSPatchBackupProvider…")
                                BackupManager.backupAppToFile(app.packageName, outZip, app.containerPath)
                                    .onSuccess { count ->
                                        snackbar.show("Backed up $count file(s) to ${outZip.absolutePath}", SnackbarTone.Success)
                                        reload()
                                    }
                                    .onFailure {
                                        snackbar.show("Backup failed: ${it.message}")
                                    }
                            }
                        },
                        label = { Text("Backup ${matchedAppShortcut.label}") },
                        leadingIcon = { Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
            }

            // Breadcrumb navigation
            val segments = remember(currentPath) {
                val parts = currentPath.split('/').filter { it.isNotEmpty() }
                buildList {
                    add("/" to "/")
                    var acc = ""
                    for (p in parts) {
                        acc += "/$p"
                        add(p to acc)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                segments.forEachIndexed { idx, (name, targetPath) ->
                    if (idx > 0) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { currentPath = targetPath },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (idx == segments.lastIndex) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }

            clipboard?.let { cb ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${if (cb.isMove) "Move" else "Copy"} ${cb.entries.size} item(s) ready",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            scope.launch {
                                val res = FileManagerEngine.copyOrMove(
                                    sources = cb.entries,
                                    destDirPath = currentPath,
                                    isMove = cb.isMove,
                                    resolveConflict = { src, dst ->
                                        val def = CompletableDeferred<ConflictDecision>()
                                        pendingConflict = PendingConflict(src, dst, def)
                                        val ans = def.await()
                                        pendingConflict = null
                                        ans
                                    },
                                    onProgress = { transferProgress = it },
                                )
                                transferProgress = null
                                res.onSuccess { n ->
                                    clipboard = null
                                    snackbar.show("${if (cb.isMove) "Moved" else "Copied"} $n item(s)", SnackbarTone.Success)
                                    reload()
                                }.onFailure {
                                    snackbar.show("Operation failed: ${it.message}")
                                }
                            }
                        }) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Paste here")
                        }
                        IconButton(onClick = { clipboard = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancel", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            transferProgress?.let { prog ->
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        "${prog.processedItems}/${prog.totalItems}: ${prog.currentName}",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    LinearProgressIndicator(
                        progress = { prog.processedItems.toFloat() / prog.totalItems.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            HorizontalDivider()

            if (isLoading && entries.isNotEmpty()) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when {
                isLoading && entries.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                loadError != null -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(loadError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { reload() }) { Text("Retry") }
                        }
                    }
                }
                filteredEntries.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Empty folder", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filteredEntries, key = { it.path }) { entry ->
                            val selected = entry.path in selectedPaths
                            ElevatedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {
                                            if (selectedPaths.isNotEmpty()) {
                                                selectedPaths = if (selected) selectedPaths - entry.path else selectedPaths + entry.path
                                            } else if (entry.isDirectory) {
                                                currentPath = entry.path
                                            } else if (FileManagerEngine.isTextFile(entry.name)) {
                                                textEditorEntry = entry
                                                textEditorLoading = true
                                                scope.launch {
                                                    FileManagerEngine.readTextFile(entry)
                                                        .onSuccess { textEditorContent = it }
                                                        .onFailure {
                                                            textEditorEntry = null
                                                            snackbar.show("Cannot open text: ${it.message}")
                                                        }
                                                    textEditorLoading = false
                                                }
                                            } else {
                                                itemActionEntry = entry
                                            }
                                        },
                                        onLongClick = {
                                            selectedPaths = if (selected) selectedPaths - entry.path else selectedPaths + entry.path
                                        },
                                    ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = when {
                                            selected -> Icons.Rounded.CheckCircle
                                            entry.isDirectory -> Icons.Rounded.Folder
                                            entry.name.endsWith(".zip", ignoreCase = true) -> Icons.Rounded.Archive
                                            else -> Icons.Rounded.Description
                                        },
                                        contentDescription = null,
                                        tint = if (selected || entry.isDirectory) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val meta = entry.formattedMeta.ifEmpty {
                                            buildString {
                                                if (!entry.isDirectory) {
                                                    append(Formatter.formatFileSize(context, entry.size))
                                                    append(" • ")
                                                }
                                                append(dateFmt.format(Date(entry.lastModified)))
                                                if (entry.backend == FileBackend.SHIZUKU_ROOT) {
                                                    append(" • Shizuku")
                                                } else if (entry.backend == FileBackend.BACKUP_PROVIDER) {
                                                    append(" • Provider")
                                                }
                                            }
                                        }
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = { itemActionEntry = entry }) {
                                        Icon(Icons.Rounded.MoreVert, contentDescription = "Actions")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Single-item action sheet
    itemActionEntry?.let { entry ->
        ModalBottomSheet(onDismissRequest = { itemActionEntry = null }) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                if (!entry.isDirectory) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) },
                        text = { Text("Open with…") },
                        onClick = {
                            itemActionEntry = null
                            scope.launch {
                                when (val res = FileManagerEngine.openWith(context, entry)) {
                                    OpenWithResult.Opened -> Unit
                                    is OpenWithResult.Error -> snackbar.show(res.message)
                                }
                            }
                        },
                    )
                    if (FileManagerEngine.isTextFile(entry.name) || entry.size < 256 * 1024) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.Description, contentDescription = null) },
                            text = { Text("View / Edit as text") },
                            onClick = {
                                itemActionEntry = null
                                textEditorEntry = entry
                                textEditorLoading = true
                                scope.launch {
                                    FileManagerEngine.readTextFile(entry)
                                        .onSuccess { textEditorContent = it }
                                        .onFailure {
                                            textEditorEntry = null
                                            snackbar.show("Cannot open text: ${it.message}")
                                        }
                                    textEditorLoading = false
                                }
                            },
                        )
                    }
                    if (entry.name.endsWith(".zip", ignoreCase = true)) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.Archive, contentDescription = null) },
                            text = { Text("Extract here") },
                            onClick = {
                                itemActionEntry = null
                                scope.launch {
                                    val dest = File(currentPath, entry.name.removeSuffix(".zip")).absolutePath
                                    FileManagerEngine.extractZip(entry.path, dest) { transferProgress = it }
                                        .onSuccess { n ->
                                            transferProgress = null
                                            snackbar.show("Extracted $n entries", SnackbarTone.Success)
                                            reload()
                                        }
                                        .onFailure {
                                            transferProgress = null
                                            snackbar.show("Extract failed: ${it.message}")
                                        }
                                }
                            },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.Restore, contentDescription = null) },
                            text = { Text("Restore as app backup…") },
                            onClick = {
                                itemActionEntry = null
                                restoreZipEntry = entry
                            },
                        )
                    }
                }
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                    text = { Text("Rename") },
                    onClick = {
                        itemActionEntry = null
                        renameTarget = entry
                        renameText = entry.name
                    },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                    text = { Text("Copy") },
                    onClick = {
                        itemActionEntry = null
                        clipboard = ClipboardState(listOf(entry), isMove = false)
                    },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.ContentCut, contentDescription = null) },
                    text = { Text("Move") },
                    onClick = {
                        itemActionEntry = null
                        clipboard = ClipboardState(listOf(entry), isMove = true)
                    },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.FolderZip, contentDescription = null) },
                    text = { Text("Compress to ZIP") },
                    onClick = {
                        itemActionEntry = null
                        compressTargets = listOf(entry)
                        compressZipName = "${entry.name}.zip"
                    },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        itemActionEntry = null
                        deleteTargets = listOf(entry)
                    },
                )
            }
        }
    }

    // Container-aware shortcuts sheet
    if (showShortcutsSheet) {
        ModalBottomSheet(onDismissRequest = { showShortcutsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Patched App Storage Shortcuts", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (shortcuts.isEmpty()) {
                    Text("No LSPatched apps found.", style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(
                        modifier = Modifier.height(360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(shortcuts, key = { it.packageName }) { sc ->
                            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(sc.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        if (sc.isRedirected) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    "Redirected",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(sc.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        OutlinedButton(onClick = {
                                            showShortcutsSheet = false
                                            currentPath = sc.internalDataPath
                                        }) {
                                            Text("/data/data")
                                        }
                                        sc.containerPath?.let { cPath ->
                                            Button(onClick = {
                                                showShortcutsSheet = false
                                                currentPath = cPath
                                            }) {
                                                Text("Container")
                                            }
                                        }
                                        sc.customRulePaths.forEach { (virt, real) ->
                                            OutlinedButton(onClick = {
                                                showShortcutsSheet = false
                                                currentPath = real
                                            }) {
                                                Text("Rule: ${File(virt).name}")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Rename dialog
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("New name") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val newName = renameText.trim()
                    renameTarget = null
                    scope.launch {
                        FileManagerEngine.rename(target, newName)
                            .onSuccess {
                                snackbar.show("Renamed to $newName", SnackbarTone.Success)
                                reload()
                            }
                            .onFailure { snackbar.show("Rename failed: ${it.message}") }
                    }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }

    // Delete confirmation dialog
    if (deleteTargets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { deleteTargets = emptyList() },
            title = { Text("Delete ${deleteTargets.size} item(s)?") },
            text = {
                Text(
                    if (deleteTargets.size == 1) "Permanently delete \"${deleteTargets.first().name}\"?"
                    else "Permanently delete ${deleteTargets.size} selected items?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val toDelete = deleteTargets
                    deleteTargets = emptyList()
                    selectedPaths = emptySet()
                    scope.launch {
                        FileManagerEngine.delete(toDelete)
                            .onSuccess { n ->
                                snackbar.show("Deleted $n item(s)", SnackbarTone.Success)
                                reload()
                            }
                            .onFailure { snackbar.show("Delete failed: ${it.message}") }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTargets = emptyList() }) { Text("Cancel") } },
        )
    }

    // New folder / New file dialogs
    if (createFolderDialog || createFileDialog) {
        val isFolder = createFolderDialog
        AlertDialog(
            onDismissRequest = {
                createFolderDialog = false
                createFileDialog = false
            },
            title = { Text(if (isFolder) "New folder" else "New file") },
            text = {
                OutlinedTextField(
                    value = newNameText,
                    onValueChange = { newNameText = it },
                    singleLine = true,
                    label = { Text("Name") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = newNameText.trim()
                    createFolderDialog = false
                    createFileDialog = false
                    scope.launch {
                        val res = if (isFolder) {
                            FileManagerEngine.createDirectory(currentPath, name)
                        } else {
                            FileManagerEngine.createFile(currentPath, name)
                        }
                        res.onSuccess { reload() }
                            .onFailure { snackbar.show("Failed: ${it.message}") }
                    }
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = {
                    createFolderDialog = false
                    createFileDialog = false
                }) { Text("Cancel") }
            },
        )
    }

    // Compress dialog
    if (compressTargets.isNotEmpty()) {
        var compressDestDir by remember(compressTargets) {
            mutableStateOf(
                if (File(currentPath).canWrite()) currentPath
                else Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath,
            )
        }
        AlertDialog(
            onDismissRequest = { compressTargets = emptyList() },
            title = { Text("Compress to ZIP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = compressZipName,
                        onValueChange = { compressZipName = it },
                        singleLine = true,
                        label = { Text("Archive name") },
                    )
                    OutlinedTextField(
                        value = compressDestDir,
                        onValueChange = { compressDestDir = it },
                        singleLine = true,
                        label = { Text("Destination folder") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            compressDestDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
                        }) {
                            Text("Downloads")
                        }
                        if (File(currentPath).canWrite()) {
                            OutlinedButton(onClick = { compressDestDir = currentPath }) {
                                Text("Current")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val list = compressTargets
                    val zipName = compressZipName.trim().let { if (it.endsWith(".zip", true)) it else "$it.zip" }
                    val targetDir = compressDestDir.trim().ifEmpty { currentPath }
                    compressTargets = emptyList()
                    selectedPaths = emptySet()
                    scope.launch {
                        val dest = File(targetDir, zipName).absolutePath
                        FileManagerEngine.compressToZip(list, dest) { transferProgress = it }
                            .onSuccess {
                                transferProgress = null
                                snackbar.show("Created ${it.absolutePath}", SnackbarTone.Success)
                                reload()
                            }
                            .onFailure {
                                transferProgress = null
                                snackbar.show("Compression failed: ${it.message}")
                            }
                    }
                }) { Text("Compress") }
            },
            dismissButton = { TextButton(onClick = { compressTargets = emptyList() }) { Text("Cancel") } },
        )
    }

    // Conflict resolution dialog
    pendingConflict?.let { conflict ->
        var applyAll by remember(conflict) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { conflict.deferred.complete(ConflictDecision(ConflictAction.SKIP, applyAll)) },
            title = { Text("Destination already exists") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("\"${conflict.dest.name}\" already exists in ${conflict.dest.parent}.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = applyAll, onCheckedChange = { applyAll = it })
                        Text("Apply to all conflicts")
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { conflict.deferred.complete(ConflictDecision(ConflictAction.SKIP, applyAll)) }) {
                        Text("Skip")
                    }
                    TextButton(onClick = { conflict.deferred.complete(ConflictDecision(ConflictAction.RENAME, applyAll)) }) {
                        Text("Rename")
                    }
                    if (conflict.source.isDirectory && conflict.dest.isDirectory) {
                        TextButton(onClick = { conflict.deferred.complete(ConflictDecision(ConflictAction.MERGE_FOLDER, applyAll)) }) {
                            Text("Merge")
                        }
                    }
                    TextButton(onClick = { conflict.deferred.complete(ConflictDecision(ConflictAction.OVERWRITE, applyAll)) }) {
                        Text("Overwrite")
                    }
                }
            },
        )
    }

    // Text Viewer / Editor dialog
    textEditorEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { textEditorEntry = null },
            title = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                if (textEditorLoading) {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    OutlinedTextField(
                        value = textEditorContent,
                        onValueChange = { textEditorContent = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !textEditorLoading,
                    onClick = {
                        val content = textEditorContent
                        val target = entry
                        textEditorEntry = null
                        scope.launch {
                            FileManagerEngine.writeTextFile(target, content)
                                .onSuccess {
                                    snackbar.show("Saved ${target.name}", SnackbarTone.Success)
                                    reload()
                                }
                                .onFailure { snackbar.show("Save failed: ${it.message}") }
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { textEditorEntry = null }) { Text("Close") } },
        )
    }

    // App picker for "Back up app here"
    backupAppPickerForFolder?.let {
        AlertDialog(
            onDismissRequest = { backupAppPickerForFolder = null },
            title = { Text("Back up patched app here") },
            text = {
                LazyColumn(modifier = Modifier.height(280.dp)) {
                    items(shortcuts, key = { it.packageName }) { app ->
                        DropdownMenuItem(
                            text = { Text("${app.label} (${app.packageName})") },
                            onClick = {
                                backupAppPickerForFolder = null
                                scope.launch {
                                    val targetDir = File(currentPath).takeIf { it.canWrite() }
                                        ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                                    val outZip = File(targetDir, "${app.packageName}_${System.currentTimeMillis()}.zip")
                                    BackupManager.backupAppToFile(app.packageName, outZip, app.containerPath)
                                        .onSuccess { n ->
                                            snackbar.show("Backed up $n file(s) to ${outZip.absolutePath}", SnackbarTone.Success)
                                            reload()
                                        }
                                        .onFailure { snackbar.show("Backup failed: ${it.message}") }
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { backupAppPickerForFolder = null }) { Text("Cancel") } },
        )
    }

    // App picker for "Restore as app backup..."
    restoreZipEntry?.let { zipEntry ->
        AlertDialog(
            onDismissRequest = { restoreZipEntry = null },
            title = { Text("Restore ${zipEntry.name} to app") },
            text = {
                LazyColumn(modifier = Modifier.height(280.dp)) {
                    items(shortcuts, key = { it.packageName }) { app ->
                        DropdownMenuItem(
                            text = { Text("${app.label} (${app.packageName})") },
                            onClick = {
                                restoreZipEntry = null
                                scope.launch {
                                    BackupManager.restoreApp(app.packageName, Uri.fromFile(File(zipEntry.path)), app.containerPath)
                                        .onSuccess { n ->
                                            snackbar.show("Restored $n file(s) to ${app.label}", SnackbarTone.Success)
                                        }
                                        .onFailure { snackbar.show("Restore failed: ${it.message}") }
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { restoreZipEntry = null }) { Text("Cancel") } },
        )
    }
}

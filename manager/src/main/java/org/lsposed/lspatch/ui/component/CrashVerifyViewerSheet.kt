package org.lsposed.lspatch.ui.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lsposed.lspatch.config.Configs
import org.lsposed.lspatch.ui.theme.modlab.ModLabIconBadge
import org.lsposed.lspatch.ui.theme.modlab.ModLabIconTone
import org.lsposed.lspatch.ui.theme.modlab.ModLabSegmentedListItem
import org.lsposed.lspatch.ui.theme.modlab.ModLabSpacing
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class LogEntryItem(
    val file: File,
    val pkg: String,
    val kind: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

private fun scanLogs(rootPath: String): List<LogEntryItem> {
    val root = File(rootPath.ifBlank { "/storage/emulated/0/.lspatch_logs" })
    if (!root.exists() || !root.isDirectory) return emptyList()
    val results = mutableListOf<LogEntryItem>()

    fun inspectFile(f: File, pkg: String) {
        val n = f.name.lowercase(Locale.ROOT)
        val kind = when {
            n == "verify.log" -> "VERIFY"
            n.endsWith("-java.xcr") -> "JAVA"
            n.endsWith("-anr.xcr") -> "ANR"
            n.endsWith("-exit.xcr") -> "EXIT"
            n.endsWith("-startup.xcr") -> "STARTUP"
            n.endsWith(".xcr") || n.startsWith("crash_") -> "CRASH"
            n.endsWith(".log") -> "LOG"
            else -> return
        }
        results.add(LogEntryItem(f, pkg, kind, f.length(), f.lastModified()))
    }

    root.listFiles()?.forEach { child ->
        if (child.isFile) {
            inspectFile(child, "root")
        } else if (child.isDirectory) {
            child.listFiles()?.forEach { nested ->
                if (nested.isFile) inspectFile(nested, child.name)
            }
        }
    }
    return results.sortedByDescending { it.lastModified }
}

/**
 * ModLab-styled in-app viewer for per-app runtime `verify.log` reports and `XCR1` crash snapshots
 * stored under [Configs.logsRootDir].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CrashVerifyViewerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var refreshTick by remember { mutableStateOf(0) }
    var search by remember { mutableStateOf("") }
    var selectedKind by remember { mutableStateOf("ALL") }
    var activeEntry by remember { mutableStateOf<LogEntryItem?>(null) }

    val allEntries = remember(Configs.logsRootDir, refreshTick) {
        scanLogs(Configs.logsRootDir)
    }
    val filtered = remember(allEntries, search, selectedKind) {
        allEntries.filter { item ->
            val kindOk = selectedKind == "ALL" || item.kind == selectedKind
            val q = search.trim().lowercase(Locale.ROOT)
            val qOk = q.isEmpty() ||
                item.pkg.lowercase(Locale.ROOT).contains(q) ||
                item.file.name.lowercase(Locale.ROOT).contains(q) ||
                item.kind.lowercase(Locale.ROOT).contains(q)
            kindOk && qOk
        }
    }
    val dateFmt = remember { SimpleDateFormat("MMM dd HH:mm", Locale.US) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        val current = activeEntry
        if (current != null) {
            val content = remember(current.file.absolutePath, refreshTick) {
                runCatching { current.file.readText() }.getOrElse { "Failed to read file: ${it.message}" }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.Small),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { activeEntry = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = current.pkg,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${current.kind} · ${current.file.name} · ${current.sizeBytes} B",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(current.file.name, content))
                    }) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy") }
                    IconButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "${current.pkg} (${current.kind})")
                            putExtra(Intent.EXTRA_TEXT, content)
                        }
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(send, "Share log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Icon(Icons.Rounded.Share, contentDescription = "Share") }
                    IconButton(onClick = {
                        current.file.delete()
                        activeEntry = null
                        refreshTick++
                    }) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete") }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = ModLabSpacing.Small),
                ) {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(ModLabSpacing.Medium))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.Small),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Logs & Crash Viewer",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = Configs.logsRootDir,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { refreshTick++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                }

                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    label = { Text("Search package or file") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                ) {
                    listOf("ALL", "VERIFY", "JAVA", "ANR", "EXIT", "STARTUP").forEach { kind ->
                        FilterChip(
                            selected = selectedKind == kind,
                            onClick = { selectedKind = kind },
                            label = { Text(kind) },
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "No verify.log or XCR1 crash files found yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { refreshTick++ }) { Text("Scan again") }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        filtered.forEachIndexed { idx, item ->
                            val (icon, tone) = when (item.kind) {
                                "VERIFY" -> Icons.Rounded.VerifiedUser to ModLabIconTone.SECONDARY
                                "JAVA", "ANR", "CRASH", "EXIT", "STARTUP" ->
                                    Icons.Rounded.BugReport to ModLabIconTone.ERROR
                                else -> Icons.Rounded.Description to ModLabIconTone.PRIMARY
                            }
                            ModLabSegmentedListItem(
                                index = idx,
                                count = filtered.size,
                                onClick = { activeEntry = item },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                leadingContent = { ModLabIconBadge(icon = icon, tone = tone) },
                                supportingContent = {
                                    Text(
                                        text = "${item.kind} · ${item.file.name} · ${dateFmt.format(Date(item.lastModified))}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            ) {
                                Text(
                                    text = item.pkg,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(ModLabSpacing.Medium))
            }
        }
    }
}

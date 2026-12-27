package org.lsposed.lspatch.ui.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.lsposed.lspatch.config.AppSelfTestStore
import org.lsposed.lspatch.util.ShizukuApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class SelfTestEntry(
    val group: String,
    val name: String,
    val status: String,
    val detail: String,
    val expected: String?,
    val actual: String?,
)

private data class SelfTestReport(
    val packageName: String,
    val pid: Int,
    val timestamp: Long,
    val featuresSource: String,
    val sdkInt: Int,
    val entries: List<SelfTestEntry>,
    val rawJson: String,
)

private fun parseSelfTestReport(raw: String?): SelfTestReport? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val obj = JSONObject(raw)
        val arr = obj.optJSONArray("checks")
        val list = ArrayList<SelfTestEntry>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                list.add(
                    SelfTestEntry(
                        group = c.optString("group", "General"),
                        name = c.optString("name", "Check"),
                        status = c.optString("status", "OFF"),
                        detail = c.optString("detail", ""),
                        expected = c.optString("expected").takeIf { c.has("expected") && it.isNotEmpty() },
                        actual = c.optString("actual").takeIf { c.has("actual") && it.isNotEmpty() },
                    ),
                )
            }
        }
        SelfTestReport(
            packageName = obj.optString("packageName"),
            pid = obj.optInt("pid"),
            timestamp = obj.optLong("timestamp"),
            featuresSource = obj.optString("featuresSource", "none"),
            sdkInt = obj.optInt("sdkInt"),
            entries = list,
            rawJson = raw,
        )
    }.getOrNull()
}

private fun formatReportText(report: SelfTestReport): String = buildString {
    appendLine("LSPatch Self-Test Report")
    appendLine("Package: ${report.packageName}")
    appendLine("PID: ${report.pid} | API: ${report.sdkInt} | Source: ${report.featuresSource}")
    val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(report.timestamp))
    appendLine("Time: $timeStr")
    appendLine()
    report.entries.groupBy { it.group }.forEach { (group, items) ->
        appendLine("[$group]")
        items.forEach { e ->
            appendLine("- [${e.status}] ${e.name}: ${e.detail}")
            if (e.expected != null || e.actual != null) {
                appendLine("    expected=${e.expected ?: "-"} | actual=${e.actual ?: "-"}")
            }
        }
        appendLine()
    }
}

@Composable
fun SelfTestDialog(
    packageName: String,
    appLabel: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf(parseSelfTestReport(AppSelfTestStore.getJson(packageName))) }
    var running by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        report = parseSelfTestReport(AppSelfTestStore.getJson(packageName))
    }

    fun launchAndVerify() {
        if (running) return
        running = true
        statusText = "Launching $appLabel and waiting for live in-process report..."
        val prevTs = AppSelfTestStore.lastUpdatedMillis(packageName)
        scope.launch {
            try {
                // Force stop via Shizuku if available so hooks run completely fresh.
                runCatching { ShizukuApi.runShellCommand("am force-stop $packageName") }
                delay(250)
                val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                if (launchIntent != null) {
                    launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                } else {
                    statusText = "Could not find launcher activity for $packageName"
                    running = false
                    return@launch
                }
                var updated = false
                for (attempt in 1..20) {
                    delay(400)
                    val curTs = AppSelfTestStore.lastUpdatedMillis(packageName)
                    if (curTs > prevTs) {
                        updated = true
                        break
                    }
                }
                refresh()
                statusText = if (updated) {
                    "Live report received from $packageName."
                } else {
                    "Timed out waiting for a fresh report. Make sure the app is patched in Manager mode with this LSPatch build."
                }
            } catch (t: Throwable) {
                statusText = "Error: ${t.message}"
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(packageName) { refresh() }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Verify All Functions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                statusText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                val r = report
                if (r == null) {
                    Text(
                        "No live verification report received from $appLabel yet.\n\nTap \"Launch & Verify\" to start the app and test every enabled LSPatch function from inside its real process.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val pass = r.entries.count { it.status == "PASS" }
                    val fail = r.entries.count { it.status == "FAIL" }
                    val warn = r.entries.count { it.status == "WARN" }
                    val off = r.entries.count { it.status == "OFF" }
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(r.timestamp))

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusChip("$pass PASS", Color(0xFF2E7D32))
                                if (fail > 0) StatusChip("$fail FAIL", Color(0xFFC62828))
                                if (warn > 0) StatusChip("$warn WARN", Color(0xFFEF6C00))
                                StatusChip("$off OFF", Color(0xFF616161))
                            }
                            Text(
                                "PID ${r.pid} • API ${r.sdkInt} • Source: ${r.featuresSource} • $timeStr",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    r.entries.groupBy { it.group }.forEach { (group, items) ->
                        Spacer(Modifier.height(2.dp))
                        Text(
                            group,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        items.forEach { entry ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val color = when (entry.status) {
                                            "PASS" -> Color(0xFF2E7D32)
                                            "FAIL" -> Color(0xFFC62828)
                                            "WARN" -> Color(0xFFEF6C00)
                                            else -> Color(0xFF757575)
                                        }
                                        StatusChip(entry.status, color)
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            entry.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                    if (entry.detail.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            entry.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (entry.expected != null || entry.actual != null) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            "exp: ${entry.expected ?: "-"}  |  got: ${entry.actual ?: "-"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = !running, onClick = { launchAndVerify() }) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (running) "Testing..." else "Launch & Verify")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (report != null) {
                    OutlinedButton(
                        onClick = {
                            val r = report ?: return@OutlinedButton
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("LSPatch Self-Test", formatReportText(r)))
                            Toast.makeText(context, "Self-test report copied", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy")
                    }
                }
                TextButton(enabled = !running, onClick = { refresh() }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                TextButton(enabled = !running, onClick = onDismiss) {
                    Text("Close")
                }
            }
        },
    )
}

@Composable
private fun StatusChip(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

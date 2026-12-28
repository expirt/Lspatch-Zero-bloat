package org.lsposed.lspatch.ui.page

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.hypot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import java.util.UUID
import kotlinx.coroutines.launch
import org.lsposed.lspatch.config.AppFeaturesStore
import org.lsposed.lspatch.config.Configs
import org.lsposed.lspatch.data.repository.PatchRequestStore
import org.lsposed.lspatch.manager.MemEditBridgeRegistry
import org.lsposed.lspatch.ui.component.SelfTestDialog
import org.lsposed.lspatch.share.FeatureConfig
import org.lsposed.lspatch.ui.component.DetailTopBar
import org.lsposed.lspatch.ui.util.LocalSnackbarHost
import org.matrix.vector.ui.SnackbarTone
import org.matrix.vector.ui.ToggleRow
import org.matrix.vector.ui.navigation.Navigator
import org.matrix.vector.ui.show

/**
 * Configures per-app Anti-Detection & Identity Randomizer ([FeatureConfig]).
 *
 * Works in two modes:
 * - Pre-patch ([token] != null): reads & writes [PatchRequestStore] for the pending patch.
 * - Dynamic/Installed ([packageName] != null): reads & writes [AppFeaturesStore] so Local-mode
 *   apps pick up the new identity on next launch without re-patching.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FeaturesScreen(
    navigator: Navigator,
    token: String? = null,
    packageName: String? = null,
    label: String = "",
) {
    val scope = rememberCoroutineScope()
    val snackbarHost = LocalSnackbarHost.current
    val context = LocalContext.current

    var loading by remember { mutableStateOf(true) }
    var config by remember { mutableStateOf(FeatureConfig()) }
    var revision by remember { mutableIntStateOf(0) }
    var resolvedLabel by remember { mutableStateOf(label.ifBlank { "Features" }) }
    var resolvedPkg by remember { mutableStateOf(packageName.orEmpty()) }
    var requestedPerms by remember { mutableStateOf<List<String>>(emptyList()) }
    var showSelfTestDialog by remember { mutableStateOf(false) }

    LaunchedEffect(token, packageName) {
        val perms = LinkedHashSet<String>()
        val pm = context.packageManager
        val flags = android.content.pm.PackageManager.GET_PERMISSIONS
        if (token != null) {
            val req = PatchRequestStore.get(token)
            if (req != null) {
                resolvedLabel = req.label
                resolvedPkg = req.newPackageName ?: req.packageName
                config = AppFeaturesStore.fromJson(req.featuresJson)
                req.addedPermissions.forEach { p -> if (p.isNotBlank()) perms.add(p) }
                // Load permissions from the target APKs (works for uninstalled APKs from storage & re-patches)
                for (apkPath in req.target.apkPaths) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        pm.getPackageArchiveInfo(apkPath, flags)
                            ?.requestedPermissions
                            ?.filterNotNull()
                            ?.forEach { if (it.isNotBlank()) perms.add(it) }
                    }
                }
                // Also try installed package as fallback (covers split/base installed apps)
                runCatching {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(req.target.packageName, flags)
                        ?.requestedPermissions
                        ?.filterNotNull()
                        ?.forEach { if (it.isNotBlank()) perms.add(it) }
                }
            }
        } else if (packageName != null) {
            resolvedPkg = packageName
            config = AppFeaturesStore.fromJson(AppFeaturesStore.getJson(packageName))
            runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, flags)
                    ?.requestedPermissions
                    ?.filterNotNull()
                    ?.forEach { if (it.isNotBlank()) perms.add(it) }
            }
        }
        requestedPerms = perms.sorted()
        revision++
        loading = false
    }

    fun updateConfig(mutate: (FeatureConfig) -> Unit) {
        val copy = config.copy()
        mutate(copy)
        config = copy
        revision++
    }

    fun saveAndExit() {
        scope.launch {
            val json = AppFeaturesStore.toJson(config)
            if (token != null) {
                val req = PatchRequestStore.get(token)
                if (req != null) {
                    PatchRequestStore.update(req.copy(featuresJson = json))
                }
            } else if (packageName != null) {
                AppFeaturesStore.putJson(packageName, json)
            }
            snackbarHost.show("Features saved", SnackbarTone.Success)
            navigator.back()
        }
    }

    Scaffold(
        topBar = {
            DetailTopBar(
                label = resolvedLabel,
                packageName = resolvedPkg.ifBlank { "Identity & Anti-Detection" },
                onBack = { navigator.back() },
                actions = {
                    IconButton(
                        onClick = {
                            config = FeatureConfig()
                            revision++
                        }
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear all")
                    }
                    IconButton(onClick = { saveAndExit() }) {
                        Icon(Icons.Rounded.Check, contentDescription = "Save")
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { updateConfig { it.regenerateAll(true) } },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Casino, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("New Identity")
                    }
                    Button(
                        onClick = { saveAndExit() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Save")
                    }
                }
            }
        },
    ) { innerPadding ->
        if (loading) {
            Box(Modifier.padding(innerPadding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        // Keyed on revision for text fields so 1-click "New Identity" / Preset / Randomize
        // immediately refreshes every OutlinedTextField value.
        val current = config

        Column(
            modifier =
                Modifier.padding(innerPadding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (token == null && resolvedPkg.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        // Persist latest edits before launching the app so the live probe tests current settings.
                        AppFeaturesStore.putJson(resolvedPkg, AppFeaturesStore.toJson(config))
                        showSelfTestDialog = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Verify All Functions (Live In-App Test)")
                }
            }

            if (showSelfTestDialog && resolvedPkg.isNotBlank()) {
                SelfTestDialog(
                    packageName = resolvedPkg,
                    appLabel = resolvedLabel,
                    onDismiss = { showSelfTestDialog = false },
                )
            }

            // --- Anti-Detection ---
            CollapsibleFeatureSection(title = "Anti-Detection", icon = Icons.Rounded.Shield) {
                ToggleRow(
                    title = "Enable Anti-Detection",
                    subtitle = "Master switch for LSPatch, root, and debugger cloaking",
                    icon = Icons.Rounded.Shield,
                    checked = current.antiDetectionEnabled,
                    onCheckedChange = { checked ->
                        updateConfig {
                            if (checked && !it.hasAnyAntiDetection()) {
                                it.enableAllAntiDetection()
                            } else {
                                it.antiDetectionEnabled = checked
                            }
                        }
                    },
                )
                AnimatedVisibility(visible = current.antiDetectionEnabled) {
                    Column {
                        FeatureDivider()
                        ToggleRow(
                            title = "Hide LSPatch & Xposed Traces",
                            subtitle = "Filter framework classes from stack traces and class loaders",
                            icon = Icons.Rounded.VisibilityOff,
                            checked = current.hideLspatchTraces,
                            onCheckedChange = { v -> updateConfig { it.hideLspatchTraces = v } },
                        )
                        ToggleRow(
                            title = "Hide Manager & Module Packages",
                            subtitle = "Hide LSPatch Manager & Xposed modules from PackageManager queries",
                            icon = Icons.Rounded.Android,
                            checked = current.hidePackages,
                            onCheckedChange = { v -> updateConfig { it.hidePackages = v } },
                        )
                        ToggleRow(
                            title = "Hide Developer & ADB Options",
                            subtitle = "Return 0 for adb_enabled and development_settings_enabled",
                            icon = Icons.Rounded.BugReport,
                            checked = current.hideDevOptions,
                            onCheckedChange = { v -> updateConfig { it.hideDevOptions = v } },
                        )
                        ToggleRow(
                            title = "Bypass FLAG_SECURE",
                            subtitle = "Allow screenshots and screen recording in protected windows",
                            icon = Icons.Rounded.Screenshot,
                            checked = current.disableFlagSecure,
                            onCheckedChange = { v -> updateConfig { it.disableFlagSecure = v } },
                        )
                        ToggleRow(
                            title = "Hide Root & Magisk Files",
                            subtitle = "Return ENOENT for su, Magisk, KernelSU, APatch, and Frida paths",
                            icon = Icons.Rounded.Security,
                            checked = current.hideRootFiles,
                            onCheckedChange = { v -> updateConfig { it.hideRootFiles = v } },
                        )
                        ToggleRow(
                            title = "Mask /proc/self/maps",
                            subtitle = "Strip lspatch, libxposed, lsplant, and module entries in native hooks",
                            icon = Icons.Rounded.Memory,
                            checked = current.maskProcMaps,
                            onCheckedChange = { v -> updateConfig { it.maskProcMaps = v } },
                        )
                        ToggleRow(
                            title = "Anti-Debug & TracerPid",
                            subtitle = "Hide Debug.isDebuggerConnected() and mask TracerPid in /proc/self/status",
                            icon = Icons.Rounded.Security,
                            checked = current.antiDebug,
                            onCheckedChange = { v -> updateConfig { it.antiDebug = v } },
                        )
                        ToggleRow(
                            title = "Hide VPN & Tunnel",
                            subtitle = "Mask TRANSPORT_VPN and tun0/ppp0 network interfaces",
                            icon = Icons.Rounded.Wifi,
                            checked = current.hideVpn,
                            onCheckedChange = { v -> updateConfig { it.hideVpn = v } },
                        )
                        ToggleRow(
                            title = "Hide Nearby Wi-Fi Scans",
                            subtitle = "Return empty Wi-Fi scan results to prevent BSSID location fingerprinting",
                            icon = Icons.Rounded.Wifi,
                            checked = current.hideWifiScan,
                            onCheckedChange = { v -> updateConfig { it.hideWifiScan = v } },
                        )
                        ToggleRow(
                            title = "Spoof Play Store Installer",
                            subtitle = "Report com.android.vending as installer package",
                            icon = Icons.Rounded.Security,
                            checked = current.spoofInstaller,
                            onCheckedChange = { v -> updateConfig { it.spoofInstaller = v } },
                        )
                        ToggleRow(
                            title = "Hide Accounts",
                            subtitle = "Return empty list for AccountManager.getAccounts()",
                            icon = Icons.Rounded.VisibilityOff,
                            checked = current.hideAccounts,
                            onCheckedChange = { v -> updateConfig { it.hideAccounts = v } },
                        )
                        ToggleRow(
                            title = "Isolate Clipboard",
                            subtitle = "Block background clipboard reads (ClipboardManager)",
                            icon = Icons.Rounded.Security,
                            checked = current.isolateClipboard,
                            onCheckedChange = { v -> updateConfig { it.isolateClipboard = v } },
                        )
                        ToggleRow(
                            title = "Sensor Noise",
                            subtitle = "Add subtle jitter to accelerometer/gyroscope events",
                            icon = Icons.Rounded.Memory,
                            checked = current.sensorNoise,
                            onCheckedChange = { v -> updateConfig { it.sensorNoise = v } },
                        )
                    }
                }
            }

            // --- Dynamic Live Memory Editor (GG Bridge) ---
            CollapsibleFeatureSection(title = "Live Memory Editor (GG Bridge)", icon = Icons.Rounded.Memory) {
                var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner, context) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            canDrawOverlays = Settings.canDrawOverlays(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val liveTargets by MemEditBridgeRegistry.targetsFlow.collectAsState()
                val overlayRunning by MemEditBridgeRegistry.overlayRunningFlow.collectAsState()

                ToggleRow(
                    title = "Enable Live Memory Editor",
                    subtitle = if (current.liveMemoryEditor == null) "Currently inheriting APK default" else if (current.liveMemoryEditor == true) "Dynamically forced ON (relaunch app to attach)" else "Dynamically forced OFF",
                    icon = Icons.Rounded.Memory,
                    checked = current.liveMemoryEditor == true,
                    onCheckedChange = { v -> updateConfig { it.liveMemoryEditor = v } },
                )
                ToggleRow(
                    title = "Auto-Launch GG Overlay",
                    subtitle = "Automatically show floating GG icon when a bridged app starts",
                    icon = Icons.Rounded.Screenshot,
                    checked = Configs.ggAutoStart,
                    onCheckedChange = { Configs.ggAutoStart = it },
                )
                val targetSummary = if (liveTargets.isEmpty()) {
                    "No active bridged apps connected"
                } else {
                    "Connected: " + liveTargets.joinToString(", ") { "${it.label} (${it.pid})" }
                }
                Text(
                    text = targetSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!canDrawOverlays) {
                        Button(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Grant Overlay")
                        }
                    } else {
                        Button(
                            onClick = {
                                if (overlayRunning) {
                                    MemEditBridgeRegistry.stopOverlayService()
                                } else {
                                    MemEditBridgeRegistry.startOverlayService()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (overlayRunning) "Stop GG Overlay" else "Start GG Overlay")
                        }
                    }
                    if (current.liveMemoryEditor != null) {
                        OutlinedButton(
                            onClick = { updateConfig { it.liveMemoryEditor = null } },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Reset Default")
                        }
                    }
                }
            }

            // --- Dynamic Storage Redirection ---
            CollapsibleFeatureSection(title = "Dynamic Storage Redirection", icon = Icons.Rounded.Memory) {
                    ToggleRow(
                        title = "Enable Storage Redirection",
                        subtitle = if (current.storageRedirectEnabled == null) "Currently inheriting APK default" else if (current.storageRedirectEnabled == true) "Dynamically forced ON" else "Dynamically forced OFF",
                        icon = Icons.Rounded.Shield,
                        checked = current.storageRedirectEnabled == true,
                        onCheckedChange = { v -> updateConfig { it.storageRedirectEnabled = v } },
                    )
                    ToggleRow(
                        title = "Transparent Path Spoofing",
                        subtitle = "App sees clean virtual paths while physical I/O routes to container",
                        icon = Icons.Rounded.VisibilityOff,
                        checked = current.storageSpoofing ?: (current.storageRedirectEnabled == true),
                        onCheckedChange = { v -> updateConfig { it.storageSpoofing = v } },
                    )
                    IdentityField(
                        label = "Container Path (e.g. Containers/{pkg} or /storage/emulated/0/...)",
                        value = current.containerPath.orEmpty(),
                        revision = revision,
                        onValueChange = { v ->
                            updateConfig {
                                val cleaned = v.ifBlank { null }
                                it.containerPath = cleaned
                                if (cleaned != null && it.storageRedirectEnabled == null) {
                                    it.storageRedirectEnabled = true
                                }
                            }
                        },
                    )
                    if (current.hasAnyStorageOverride()) {
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = {
                                updateConfig {
                                    it.storageRedirectEnabled = null
                                    it.storageSpoofing = null
                                    it.containerPath = null
                                    it.redirectInternal = null
                                    it.redirectExternal = null
                                    it.redirectDatabases = null
                                    it.redirectPreferences = null
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Rounded.ClearAll, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reset to APK Default")
                        }
                    }
                }

                // --- Section 1.5: Permission Spoofing ---
                var permExpanded by remember { mutableStateOf(false) }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { permExpanded = !permExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text("Permission Spoofing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    val activeCount = current.permissionSpoofModes?.count { it.value > 0 } ?: 0
                                    Text(
                                        text = when {
                                            current.requestAllPermissionsOnLaunch -> "Preset: Request all permissions + battery opt"
                                            activeCount == 0 -> "${requestedPerms.size} permissions (Default)"
                                            else -> "$activeCount spoofed"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (permExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                            )
                        }
                        AnimatedVisibility(visible = permExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (current.requestAllPermissionsOnLaunch) {
                                    Button(
                                        onClick = {
                                            updateConfig { cfg ->
                                                cfg.requestAllPermissionsOnLaunch = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Request All Permissions (Active)")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            updateConfig { cfg ->
                                                cfg.permissionSpoofModes = java.util.HashMap()
                                                cfg.requestAllPermissionsOnLaunch = true
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Request All Permissions")
                                    }
                                }
                                Text(
                                    text = "Reads all AndroidManifest permissions, prompts for every ungranted runtime permission on first launch, and requests disabling battery optimizations.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (requestedPerms.isEmpty()) {
                                    Text("No requested permissions found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        for ((m, lbl) in listOf(0 to "All Default", 1 to "All Grant", 2 to "All Blank")) {
                                            OutlinedButton(
                                                onClick = {
                                                    updateConfig { cfg ->
                                                        val map = java.util.HashMap<String, Int>()
                                                        if (m > 0) requestedPerms.forEach { map[it] = m }
                                                        cfg.permissionSpoofModes = map
                                                        cfg.requestAllPermissionsOnLaunch = false
                                                    }
                                                },
                                                modifier = Modifier.weight(1f),
                                            ) { Text(lbl, maxLines = 1) }
                                        }
                                    }
                                    for (perm in requestedPerms) {
                                        val mode = current.permissionSpoofModes?.get(perm) ?: 0
                                        val shortName = perm.substringAfterLast('.')
                                        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                            Text(shortName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                            Text(perm, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                for ((m, lbl) in listOf(0 to "Default", 1 to "Grant", 2 to "Blank")) {
                                                    FilterChip(
                                                        selected = mode == m,
                                                        onClick = {
                                                            updateConfig { cfg ->
                                                                val map = java.util.HashMap(cfg.permissionSpoofModes ?: emptyMap())
                                                                if (m == 0) map.remove(perm) else map[perm] = m
                                                                cfg.permissionSpoofModes = map
                                                            }
                                                        },
                                                        label = { Text(lbl) },
                                                    )
                                                }
                                            }
                                        }
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                                    }
                                }
                            }
                        }
                    }
                }

            // --- Identity Randomizer ---
            CollapsibleFeatureSection(title = "Identity Randomizer", icon = Icons.Rounded.Fingerprint) {
                ToggleRow(
                    title = "Enable Identity Spoofer",
                    subtitle = "Spoof hardware IDs, device fingerprint, network, and telephony",
                    icon = Icons.Rounded.Fingerprint,
                    checked = current.identitySpoofEnabled,
                    onCheckedChange = { checked ->
                        updateConfig {
                            if (checked && !it.hasAnyIdentitySpoof()) {
                                it.regenerateAll(true)
                            } else {
                                it.identitySpoofEnabled = checked
                            }
                        }
                    },
                )
            }

            AnimatedVisibility(visible = current.identitySpoofEnabled) {
                var showSeedMixer by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Identity Seed & Index (Deterministic Mixer)
                    FeatureGroup {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showSeedMixer = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Identity seed & index",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (current.identitySeedEnabled && FeatureConfig.nonEmpty(current.identitySeed)) {
                                        "Seed: ${current.identitySeed} • Index ${current.identityIndex}"
                                    } else {
                                        "Tap to open interactive identity mixer"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FilterChip(
                                selected = current.identitySeedEnabled,
                                onClick = { showSeedMixer = true },
                                label = { Text(if (current.identitySeedEnabled) "On" else "Off") },
                            )
                        }
                    }

                    if (showSeedMixer) {
                        IdentitySeedMixerDialog(
                            initialEnabled = current.identitySeedEnabled,
                            initialSeed = current.identitySeed.orEmpty(),
                            initialIndex = current.identityIndex,
                            onDismiss = { showSeedMixer = false },
                            onConfirm = { enabled, seed, index ->
                                showSeedMixer = false
                                updateConfig { cfg ->
                                    cfg.identitySeedEnabled = enabled
                                    cfg.identitySeed = seed.ifBlank { null }
                                    cfg.identityIndex = index
                                    if (enabled && seed.isNotBlank()) {
                                        cfg.regenerateFromSeed(seed, index, true)
                                    }
                                }
                                if (enabled && seed.isNotBlank()) revision++
                            },
                        )
                    }

                    // Device Preset Chips
                    FeatureGroup {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                text = "Device Profile Preset",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FeatureConfig.DEVICE_PRESETS.forEach { preset ->
                                    FilterChip(
                                        selected = current.devicePreset == preset.name,
                                        onClick = { updateConfig { it.applyDevicePreset(preset) } },
                                        label = { Text(preset.name) },
                                    )
                                }
                            }
                        }
                    }

                    // Core Identifiers
                    CollapsibleFeatureSection(title = "Device & Advertising IDs", icon = Icons.Rounded.Fingerprint) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "Android ID (SSAID)",
                                value = current.androidId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.androidId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.androidId = FeatureConfig.randomHex(16) } },
                            )
                            IdentityField(
                                label = "Widevine DRM ID",
                                value = current.widevineId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.widevineId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.widevineId = FeatureConfig.randomHex(32) } },
                            )
                            IdentityField(
                                label = "Advertising ID (GAID)",
                                value = current.advertisingId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.advertisingId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.advertisingId = UUID.randomUUID().toString() } },
                            )
                            IdentityField(
                                label = "GSF ID (Google Services)",
                                value = current.gsfId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.gsfId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.gsfId = FeatureConfig.randomDecDigits(19) } },
                            )
                            IdentityField(
                                label = "App Set ID",
                                value = current.appSetId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.appSetId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.appSetId = UUID.randomUUID().toString() } },
                            )
                            IdentityField(
                                label = "OpenID (OAID)",
                                value = current.oaid.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.oaid = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.oaid = UUID.randomUUID().toString() } },
                            )
                            IdentityField(
                                label = "Battery Serial",
                                value = current.batterySerial.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.batterySerial = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.batterySerial = "BAT" + FeatureConfig.randomAlphaNumUpper(11) } },
                            )
                            IdentityField(
                                label = "User ID (blank = unchanged)",
                                value = if (current.spoofedUserId < 0) "" else current.spoofedUserId.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.spoofedUserId = v.toIntOrNull()?.coerceAtLeast(0) ?: -1 } },
                                onRandomize = { updateConfig { it.spoofedUserId = (10..99).random() } },
                            )
                            IdentityField(
                                label = "MediaStore Version",
                                value = current.mediaStoreVersion.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.mediaStoreVersion = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.mediaStoreVersion = "v${(100..999).random()}.${(0..9).random()}" } },
                            )
                            IdentityField(
                                label = "Kernel Boot ID",
                                value = current.bootId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.bootId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.bootId = UUID.randomUUID().toString() } },
                            )
                            IdentityField(
                                label = "Hardware Serial",
                                value = current.serial.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.serial = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.serial = FeatureConfig.randomAlphaNumUpper(10) } },
                            )
                        }
                    }

                    // Build / Hardware Fingerprint (Collapsible)
                    var buildExpanded by remember { mutableStateOf(false) }
                    FeatureGroup {
                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .clickable { buildExpanded = !buildExpanded }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Build & Hardware Fingerprint",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = current.model ?: "Not overridden",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                if (buildExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                            )
                        }
                        AnimatedVisibility(visible = buildExpanded) {
                            Column(
                                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                IdentityField("Brand", current.brand.orEmpty(), revision, { v -> updateConfig { it.brand = v.ifBlank { null } } })
                                IdentityField("Manufacturer", current.manufacturer.orEmpty(), revision, { v -> updateConfig { it.manufacturer = v.ifBlank { null } } })
                                IdentityField("Model", current.model.orEmpty(), revision, { v -> updateConfig { it.model = v.ifBlank { null } } })
                                IdentityField("Device", current.device.orEmpty(), revision, { v -> updateConfig { it.device = v.ifBlank { null } } })
                                IdentityField("Product", current.product.orEmpty(), revision, { v -> updateConfig { it.product = v.ifBlank { null } } })
                                IdentityField("Hardware", current.hardware.orEmpty(), revision, { v -> updateConfig { it.hardware = v.ifBlank { null } } })
                                IdentityField("Board", current.board.orEmpty(), revision, { v -> updateConfig { it.board = v.ifBlank { null } } })
                                IdentityField("Bootloader", current.bootloader.orEmpty(), revision, { v -> updateConfig { it.bootloader = v.ifBlank { null } } })
                                IdentityField("Build Fingerprint", current.fingerprint.orEmpty(), revision, { v -> updateConfig { it.fingerprint = v.ifBlank { null } } })
                            }
                        }
                    }

                    // Network / Wi-Fi / Bluetooth
                    CollapsibleFeatureSection(title = "Wi-Fi & Bluetooth", icon = Icons.Rounded.Wifi) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "Wi-Fi MAC Address",
                                value = current.wifiMac.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.wifiMac = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.wifiMac = FeatureConfig.randomMac() } },
                            )
                            IdentityField(
                                label = "Wi-Fi BSSID",
                                value = current.wifiBssid.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.wifiBssid = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.wifiBssid = FeatureConfig.randomMac() } },
                            )
                            IdentityField(
                                label = "Wi-Fi SSID",
                                value = current.wifiSsid.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.wifiSsid = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Bluetooth MAC",
                                value = current.bluetoothMac.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.bluetoothMac = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.bluetoothMac = FeatureConfig.randomMac() } },
                            )
                            IdentityField(
                                label = "Bluetooth Device Name",
                                value = current.bluetoothName.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.bluetoothName = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Ethernet MAC Address",
                                value = current.ethernetMac.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.ethernetMac = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.ethernetMac = FeatureConfig.randomMac() } },
                            )
                            ToggleRow(
                                title = "Randomize Discovered BT MACs",
                                subtitle = "Mask MAC addresses of nearby Bluetooth devices",
                                icon = Icons.Rounded.Bluetooth,
                                checked = current.randomizeDiscoveredBtMac,
                                onCheckedChange = { v -> updateConfig { it.randomizeDiscoveredBtMac = v } },
                            )
                            ToggleRow(
                                title = "Hide Wi-Fi Info",
                                subtitle = "Return hidden/unknown SSID, BSSID, and Wi-Fi IP",
                                icon = Icons.Rounded.Wifi,
                                checked = current.hideWifiInfo,
                                onCheckedChange = { v -> updateConfig { it.hideWifiInfo = v } },
                            )
                            ToggleRow(
                                title = "Hide DNS Servers",
                                subtitle = "Strip DNS server addresses from LinkProperties",
                                icon = Icons.Rounded.VisibilityOff,
                                checked = current.hideDnsServers,
                                onCheckedChange = { v -> updateConfig { it.hideDnsServers = v } },
                            )
                        }
                    }

                    // Telephony / SIM / Carrier
                    CollapsibleFeatureSection(title = "Telephony & SIM", icon = Icons.Rounded.SimCard) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "IMEI",
                                value = current.imei.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.imei = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.imei = FeatureConfig.randomImei() } },
                            )
                            IdentityField(
                                label = "IMSI",
                                value = current.imsi.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.imsi = v.ifBlank { null } } },
                                onRandomize = {
                                    updateConfig {
                                        val prefix = it.carrierMccMnc?.takeIf { m -> m.length >= 5 } ?: "310260"
                                        it.imsi = prefix + FeatureConfig.randomDecDigits(15 - prefix.length)
                                    }
                                },
                            )
                            IdentityField(
                                label = "SIM ICCID",
                                value = current.iccid.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.iccid = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.iccid = "89310" + FeatureConfig.randomDecDigits(14) } },
                            )
                            IdentityField(
                                label = "Phone Number",
                                value = current.phoneNumber.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.phoneNumber = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.phoneNumber = "+1" + FeatureConfig.randomDecDigits(10) } },
                            )
                            IdentityField(
                                label = "Carrier Name",
                                value = current.carrierName.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.carrierName = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Carrier MCC/MNC",
                                value = current.carrierMccMnc.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.carrierMccMnc = v.ifBlank { null } } },
                            )
                            ToggleRow(
                                title = "Hide SIM & Operator Info",
                                subtitle = "Return empty carrier name, MCC/MNC, and country ISO",
                                icon = Icons.Rounded.SimCard,
                                checked = current.hideSimOperatorInfo,
                                onCheckedChange = { v -> updateConfig { it.hideSimOperatorInfo = v } },
                            )
                            IdentityField(
                                label = "Country ISO",
                                value = current.countryIso.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.countryIso = v.ifBlank { null } } },
                            )
                        }
                    }

                    // WebView / User-Agent
                    CollapsibleFeatureSection(title = "WebView & HTTP", icon = Icons.Rounded.Http) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "User-Agent",
                                value = current.userAgent.orEmpty(),
                                revision = revision,
                                singleLine = false,
                                onValueChange = { v -> updateConfig { it.userAgent = v.ifBlank { null } } },
                                onRandomize = {
                                    updateConfig {
                                        it.userAgent = FeatureConfig.buildDefaultUserAgent(it.model)
                                    }
                                },
                            )
                        }
                    }

                    // Location & GPS
                    CollapsibleFeatureSection(title = "Location & GPS", icon = Icons.Rounded.PhoneAndroid) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ToggleRow(
                                title = "Spoof GPS Location",
                                subtitle = "Override LocationManager.getLastKnownLocation()",
                                icon = Icons.Rounded.PhoneAndroid,
                                checked = current.spoofLocation,
                                onCheckedChange = { v -> updateConfig { it.spoofLocation = v } },
                            )
                            IdentityField(
                                label = "Latitude (e.g. 37.7749)",
                                value = if (current.fakeLatitude == 0.0) "" else current.fakeLatitude.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeLatitude = v.toDoubleOrNull() ?: 0.0 } },
                            )
                            IdentityField(
                                label = "Longitude (e.g. -122.4194)",
                                value = if (current.fakeLongitude == 0.0) "" else current.fakeLongitude.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeLongitude = v.toDoubleOrNull() ?: 0.0 } },
                            )
                        }
                    }

                    // Display & Environment
                    CollapsibleFeatureSection(title = "Display & Environment", icon = Icons.Rounded.Memory) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "Screen Width (px)",
                                value = if (current.screenWidth <= 0) "" else current.screenWidth.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.screenWidth = v.toIntOrNull() ?: 0 } },
                            )
                            IdentityField(
                                label = "Screen Height (px)",
                                value = if (current.screenHeight <= 0) "" else current.screenHeight.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.screenHeight = v.toIntOrNull() ?: 0 } },
                            )
                            IdentityField(
                                label = "Screen DPI",
                                value = if (current.screenDpi <= 0) "" else current.screenDpi.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.screenDpi = v.toIntOrNull() ?: 0 } },
                            )
                            IdentityField(
                                label = "GPU Renderer",
                                value = current.gpuRenderer.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.gpuRenderer = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "GPU Vendor",
                                value = current.gpuVendor.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.gpuVendor = v.ifBlank { null } } },
                            )
                            ToggleRow(
                                title = "Hide CPU / GPU Info",
                                subtitle = "Mask OpenGL renderer/vendor and /proc/cpuinfo",
                                icon = Icons.Rounded.Memory,
                                checked = current.hideCpuGpuInfo,
                                onCheckedChange = { v -> updateConfig { it.hideCpuGpuInfo = v } },
                            )
                            ToggleRow(
                                title = "Randomize Total & Free Memory / Storage",
                                subtitle = "Jitter MemoryInfo & StatFs byte counts per app",
                                icon = Icons.Rounded.Memory,
                                checked = current.randomizeMemoryStorage,
                                onCheckedChange = { v -> updateConfig { it.randomizeMemoryStorage = v } },
                            )
                            IdentityField(
                                label = "Total RAM (MB, blank = auto)",
                                value = if (current.fakeTotalRamMb <= 0) "" else current.fakeTotalRamMb.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeTotalRamMb = v.toIntOrNull()?.coerceAtLeast(0) ?: 0 } },
                                onRandomize = { updateConfig { it.fakeTotalRamMb = listOf(4096, 6144, 8192, 12288, 16384).random() } },
                            )
                            IdentityField(
                                label = "Available RAM (MB, blank = auto)",
                                value = if (current.fakeAvailRamMb <= 0) "" else current.fakeAvailRamMb.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeAvailRamMb = v.toIntOrNull()?.coerceAtLeast(0) ?: 0 } },
                                onRandomize = {
                                    updateConfig { cfg ->
                                        val total = if (cfg.fakeTotalRamMb > 0) cfg.fakeTotalRamMb else 8192
                                        cfg.fakeAvailRamMb = (total * (35..75).random()) / 100
                                    }
                                },
                            )
                            IdentityField(
                                label = "Total Storage (GB, blank = auto)",
                                value = if (current.fakeTotalStorageGb <= 0) "" else current.fakeTotalStorageGb.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeTotalStorageGb = v.toIntOrNull()?.coerceAtLeast(0) ?: 0 } },
                                onRandomize = { updateConfig { it.fakeTotalStorageGb = listOf(64, 128, 256, 512).random() } },
                            )
                            IdentityField(
                                label = "Available Storage (GB, blank = auto)",
                                value = if (current.fakeAvailStorageGb <= 0) "" else current.fakeAvailStorageGb.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.fakeAvailStorageGb = v.toIntOrNull()?.coerceAtLeast(0) ?: 0 } },
                                onRandomize = {
                                    updateConfig { cfg ->
                                        val total = if (cfg.fakeTotalStorageGb > 0) cfg.fakeTotalStorageGb else 128
                                        cfg.fakeAvailStorageGb = (total * (25..80).random()) / 100
                                    }
                                },
                            )
                            IdentityField(
                                label = "System User-Agent (http.agent)",
                                value = current.systemUserAgent.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.systemUserAgent = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Timezone (e.g. America/New_York)",
                                value = current.timezone.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.timezone = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Locale (e.g. en_US)",
                                value = current.locale.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.locale = v.ifBlank { null } } },
                            )
                            IdentityField(
                                label = "Battery Level (1-100)",
                                value = if (current.batteryLevel <= 0) "" else current.batteryLevel.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.batteryLevel = v.toIntOrNull()?.coerceIn(0, 100) ?: 0 } },
                            )
                            ToggleRow(
                                title = "Spoof System Uptime",
                                subtitle = "Offset SystemClock.elapsedRealtime() & uptimeMillis()",
                                icon = Icons.Rounded.Memory,
                                checked = current.spoofUptime,
                                onCheckedChange = { v -> updateConfig { it.spoofUptime = v } },
                            )
                        }
                    }

                    // Firebase & Analytics
                    CollapsibleFeatureSection(title = "Firebase & Analytics", icon = Icons.Rounded.Fingerprint) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ToggleRow(
                                title = "Spoof Firebase Installation ID",
                                subtitle = "Isolate FirebaseInstallations.getId() per app",
                                icon = Icons.Rounded.Fingerprint,
                                checked = current.spoofFirebaseId,
                                onCheckedChange = { v -> updateConfig { it.spoofFirebaseId = v } },
                            )
                            IdentityField(
                                label = "Firebase ID",
                                value = current.firebaseId.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.firebaseId = v.ifBlank { null } } },
                                onRandomize = { updateConfig { it.firebaseId = FeatureConfig.randomHex(22) } },
                            )
                            ToggleRow(
                                title = "Hide Meta Install Referrer",
                                subtitle = "Return empty referrer for Facebook/Meta attribution",
                                icon = Icons.Rounded.VisibilityOff,
                                checked = current.hideMetaInstallReferrer,
                                onCheckedChange = { v -> updateConfig { it.hideMetaInstallReferrer = v } },
                            )
                            ToggleRow(
                                title = "Disable AppsFlyer Tracking",
                                subtitle = "Block AppsFlyerLib initialization and event logging",
                                icon = Icons.Rounded.Shield,
                                checked = current.disableAppsFlyer,
                                onCheckedChange = { v -> updateConfig { it.disableAppsFlyer = v } },
                            )
                            ToggleRow(
                                title = "Disable Firebase Crashlytics",
                                subtitle = "Suppress Crashlytics collection and exception uploads",
                                icon = Icons.Rounded.BugReport,
                                checked = current.disableCrashlytics,
                                onCheckedChange = { v -> updateConfig { it.disableCrashlytics = v } },
                            )
                        }
                    }

                    // Time, Files & Install Traces
                    CollapsibleFeatureSection(title = "Time, Files & Install Traces", icon = Icons.Rounded.Schedule) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IdentityField(
                                label = "Install / Update Time (epoch ms)",
                                value = if (current.spoofInstallTimeMs <= 0L) "" else current.spoofInstallTimeMs.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.spoofInstallTimeMs = v.toLongOrNull() ?: 0L } },
                                onRandomize = {
                                    updateConfig {
                                        val daysAgo = (7..365).random() * 86_400_000L
                                        it.spoofInstallTimeMs = System.currentTimeMillis() - daysAgo
                                    }
                                },
                            )
                            IdentityField(
                                label = "User Creation Time (epoch ms)",
                                value = if (current.spoofUserCreationTimeMs <= 0L) "" else current.spoofUserCreationTimeMs.toString(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.spoofUserCreationTimeMs = v.toLongOrNull() ?: 0L } },
                                onRandomize = {
                                    updateConfig {
                                        val daysAgo = (30..730).random() * 86_400_000L
                                        it.spoofUserCreationTimeMs = System.currentTimeMillis() - daysAgo
                                    }
                                },
                            )
                            ToggleRow(
                                title = "Randomize File Timestamps",
                                subtitle = "Offset File.lastModified() per app",
                                icon = Icons.Rounded.Schedule,
                                checked = current.randomizeFileTimestamps,
                                onCheckedChange = { v -> updateConfig { it.randomizeFileTimestamps = v } },
                            )
                            ToggleRow(
                                title = "Randomize Input Method",
                                subtitle = "Spoof default IME ID and enabled input method list",
                                icon = Icons.Rounded.PhoneAndroid,
                                checked = current.randomizeInputMethod,
                                onCheckedChange = { v -> updateConfig { it.randomizeInputMethod = v } },
                            )
                        }
                    }

                    // Forced Custom Font
                    CollapsibleFeatureSection(title = "Forced Custom Font", icon = Icons.Rounded.Tune) {
                        val fontPicker = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.OpenDocument(),
                        ) { uri ->
                            if (uri != null) {
                                scope.launch {
                                    runCatching {
                                        val dir = java.io.File(context.noBackupFilesDir, "lspatch_fonts").apply { mkdirs() }
                                        val safePkg = resolvedPkg.ifBlank { "default" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
                                        val dest = java.io.File(dir, "${safePkg}_forced.ttf")
                                        context.contentResolver.openInputStream(uri)?.use { input ->
                                            dest.outputStream().use { output -> input.copyTo(output) }
                                        } ?: error("Cannot read selected font file")
                                        updateConfig {
                                            it.customFontEnabled = true
                                            it.customFontPath = dest.absolutePath
                                        }
                                        revision++
                                        snackbarHost.show("Font saved & enabled", SnackbarTone.Success)
                                    }.onFailure {
                                        snackbarHost.show("Font import failed: ${it.message}", SnackbarTone.Failure)
                                    }
                                }
                            }
                        }
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ToggleRow(
                                title = "Force Custom Font",
                                subtitle = "Override all app fonts even if the app bundles or forces its own .ttf/.otf",
                                icon = Icons.Rounded.Tune,
                                checked = current.customFontEnabled,
                                onCheckedChange = { v -> updateConfig { it.customFontEnabled = v } },
                            )
                            IdentityField(
                                label = "Font File Path (.ttf / .otf)",
                                value = current.customFontPath.orEmpty(),
                                revision = revision,
                                onValueChange = { v -> updateConfig { it.customFontPath = v.ifBlank { null } } },
                            )
                            OutlinedButton(
                                onClick = { fontPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Pick Font File (.ttf / .otf)")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun CollapsibleFeatureSection(
    title: String,
    icon: ImageVector,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(bottom = 8.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun FeatureSectionHeader(title: String, icon: ImageVector) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun FeatureGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(vertical = 4.dp),
        content = content,
    )
}

@Composable
private fun FeatureDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
    )
}

@Composable
private fun IdentityField(
    label: String,
    value: String,
    revision: Int,
    onValueChange: (String) -> Unit,
    onRandomize: (() -> Unit)? = null,
    singleLine: Boolean = true,
) {
    var text by remember(revision) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onValueChange(it)
        },
        label = { Text(label) },
        singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        trailingIcon =
            if (onRandomize != null) {
                {
                    IconButton(onClick = onRandomize) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Randomize $label")
                    }
                }
            } else null,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IdentitySeedMixerDialog(
    initialEnabled: Boolean,
    initialSeed: String,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onConfirm: (enabled: Boolean, seed: String, index: Int) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var enabled by remember { mutableStateOf(initialEnabled) }
    var seedText by remember { mutableStateOf(initialSeed) }
    var indexText by remember { mutableStateOf(initialIndex.coerceAtLeast(0).toString()) }
    var history by remember { mutableStateOf(loadSeedHistory(context)) }
    var deleteCandidate by remember { mutableStateOf<Pair<String, Int>?>(null) }

    val cols = 12
    val rows = 14
    var gridDigits by remember { mutableStateOf(List(rows * cols) { (0..9).random() }) }
    var mixerActive by remember { mutableStateOf(false) }
    var pointerPos by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var lastHapticCell by remember { mutableIntStateOf(-1) }
    val spotlightStrength by animateFloatAsState(
        targetValue = if (mixerActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (mixerActive) 80 else 420),
        label = "mixerSpotlight",
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(0.92f),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header bar matching the reference video
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFF0A6EC4), Color(0xFF0B84D8))
                            )
                        )
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Text(
                        text = "Identity seed & index",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }

                // Info banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0B84D8).copy(alpha = 0.08f))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "The identity seed controls the randomization of identity options. Custom seed and index values always take priority over random New identity values.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { enabled = !enabled },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = enabled, onCheckedChange = { enabled = it })
                        Text("Enabled", style = MaterialTheme.typography.bodyMedium)
                    }

                    OutlinedTextField(
                        value = seedText,
                        onValueChange = { seedText = it },
                        label = { Text("Identity seed") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        trailingIcon = if (seedText.isNotEmpty()) {
                            {
                                IconButton(onClick = { seedText = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear seed")
                                }
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (history.isNotEmpty()) {
                        Text(
                            text = "Recent seeds (tap to use, hold to delete)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(history, key = { "${it.first}|${it.second}" }) { entry ->
                                val selected = seedText.trim() == entry.first && (indexText.toIntOrNull() ?: 0) == entry.second
                                Surface(
                                    shape = CircleShape,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                    ),
                                    tonalElevation = 2.dp,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .combinedClickable(
                                            onClick = {
                                                seedText = entry.first
                                                indexText = entry.second.toString()
                                                enabled = true
                                            },
                                            onLongClick = { deleteCandidate = entry },
                                        ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Schedule,
                                            contentDescription = null,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "${entry.first} #${entry.second}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = if (mixerActive) "Mixing identity seed..." else "Identity mixer ready",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (mixerActive) Color(0xFF0A6EC4) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )

                    // Interactive deep-blue radial spotlight digit mixer
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        Color(0xFF042B53),
                                        Color(0xFF07497C),
                                        Color(0xFF032244),
                                    )
                                )
                            )
                            .onSizeChanged { boxSize = it }
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        val w = boxSize.width.coerceAtLeast(1).toFloat()
                                        val h = boxSize.height.coerceAtLeast(1).toFloat()
                                        mixerActive = true
                                        lastHapticCell = -1
                                        pointerPos = Offset(
                                            offset.x.coerceIn(0f, w),
                                            offset.y.coerceIn(0f, h),
                                        )
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    },
                                    onDragEnd = {
                                        mixerActive = false
                                        lastHapticCell = -1
                                    },
                                    onDragCancel = {
                                        mixerActive = false
                                        lastHapticCell = -1
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val w = boxSize.width.coerceAtLeast(1).toFloat()
                                        val h = boxSize.height.coerceAtLeast(1).toFloat()
                                        val clampedX = change.position.x.coerceIn(0f, w)
                                        val clampedY = change.position.y.coerceIn(0f, h)
                                        pointerPos = Offset(clampedX, clampedY)

                                        val cellCol = ((clampedX / w) * cols).toInt().coerceIn(0, cols - 1)
                                        val cellRow = ((clampedY / h) * rows).toInt().coerceIn(0, rows - 1)
                                        val cell = cellRow * cols + cellCol
                                        if (cell != lastHapticCell) {
                                            lastHapticCell = cell
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        }

                                        val updated = gridDigits.toMutableList()
                                        for (r in 0 until rows) {
                                            for (c in 0 until cols) {
                                                val idx = r * cols + c
                                                val cx = (c + 0.5f) / cols * w
                                                val cy = (r + 0.5f) / rows * h
                                                val dist = hypot(cx - clampedX, cy - clampedY)
                                                if (dist < w * 0.42f || (0..3).random() == 0) {
                                                    updated[idx] = (0..9).random()
                                                }
                                            }
                                        }
                                        gridDigits = updated
                                        val posMix = (clampedX.toInt() * 31 + clampedY.toInt()).and(0x7fffffff)
                                        val sb = StringBuilder(10)
                                        for (i in 0 until 10) {
                                            val gridIdx = Math.floorMod(i * 13 + posMix, updated.size)
                                            val digit = Math.floorMod(updated[gridIdx] + i * 3 + posMix, 10)
                                            sb.append(digit)
                                        }
                                        seedText = sb.toString()
                                        enabled = true
                                    },
                                )
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val w = boxSize.width.coerceAtLeast(1).toFloat()
                            val h = boxSize.height.coerceAtLeast(1).toFloat()
                            val maxRadius = (w * 0.38f).coerceAtLeast(95f)
                            for (row in 0 until rows) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    for (col in 0 until cols) {
                                        val cx = (col + 0.5f) / cols * w
                                        val cy = (row + 0.5f) / rows * h
                                        val proximity = if (spotlightStrength > 0.01f && boxSize.width > 0) {
                                            val d = hypot(cx - pointerPos.x, cy - pointerPos.y)
                                            ((1f - (d / maxRadius)).coerceIn(0f, 1f)) * spotlightStrength
                                        } else {
                                            0f
                                        }
                                        val digitAlpha = 0.38f + proximity * 0.62f
                                        val digitScale = 1f + proximity * 0.55f
                                        Text(
                                            text = gridDigits[row * cols + col].toString(),
                                            color = Color.White.copy(alpha = digitAlpha),
                                            fontSize = 13.sp,
                                            fontWeight = if (proximity > 0.25f) FontWeight.Bold else FontWeight.Normal,
                                            fontFamily = FontFamily.Monospace,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.graphicsLayer {
                                                scaleX = digitScale
                                                scaleY = digitScale
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = indexText,
                        onValueChange = { indexText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Identity index") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val cleanSeed = seedText.trim()
                                val idx = indexText.toIntOrNull() ?: 0
                                if (cleanSeed.isNotEmpty()) {
                                    saveSeedHistoryEntry(context, cleanSeed, idx)
                                }
                                onConfirm(enabled, cleanSeed, idx)
                            }
                        ) { Text("OK") }
                    }
                }
            }
        }
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete seed from history?") },
            text = { Text("Remove \"${target.first} #${target.second}\" from your saved seed history?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeSeedHistoryEntry(context, target.first, target.second)
                        history = loadSeedHistory(context)
                        deleteCandidate = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Keep") }
            },
        )
    }
}

private const val SEED_HISTORY_PREFS = "lspatch_seed_history"
private const val SEED_HISTORY_KEY = "entries"

private fun loadSeedHistory(context: android.content.Context): List<Pair<String, Int>> {
    val raw = context.getSharedPreferences(SEED_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        .getString(SEED_HISTORY_KEY, null) ?: return emptyList()
    return runCatching {
        val arr = org.json.JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "")
                val sep = item.lastIndexOf('|')
                if (sep > 0) {
                    val seed = item.substring(0, sep)
                    val idx = item.substring(sep + 1).toIntOrNull() ?: 0
                    add(seed to idx)
                }
            }
        }
    }.getOrDefault(emptyList())
}

private fun persistSeedHistory(context: android.content.Context, entries: List<Pair<String, Int>>) {
    val arr = org.json.JSONArray()
    entries.take(20).forEach { (s, idx) -> arr.put("$s|$idx") }
    context.getSharedPreferences(SEED_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        .edit()
        .putString(SEED_HISTORY_KEY, arr.toString())
        .apply()
}

private fun saveSeedHistoryEntry(context: android.content.Context, seed: String, index: Int) {
    val current = loadSeedHistory(context).filterNot { it.first == seed && it.second == index }
    persistSeedHistory(context, listOf(seed to index) + current)
}

private fun removeSeedHistoryEntry(context: android.content.Context, seed: String, index: Int) {
    val updated = loadSeedHistory(context).filterNot { it.first == seed && it.second == index }
    persistSeedHistory(context, updated)
}

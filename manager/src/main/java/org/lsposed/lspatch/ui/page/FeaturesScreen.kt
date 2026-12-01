package org.lsposed.lspatch.ui.page

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.launch
import org.lsposed.lspatch.config.AppFeaturesStore
import org.lsposed.lspatch.data.repository.PatchRequestStore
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

    LaunchedEffect(token, packageName) {
        if (token != null) {
            val req = PatchRequestStore.get(token)
            if (req != null) {
                resolvedLabel = req.label
                resolvedPkg = req.newPackageName ?: req.packageName
                config = AppFeaturesStore.fromJson(req.featuresJson)
            }
        } else if (packageName != null) {
            resolvedPkg = packageName
            config = AppFeaturesStore.fromJson(AppFeaturesStore.getJson(packageName))
        }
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
                        onValueChange = { v -> updateConfig { it.containerPath = v.ifBlank { null } } },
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
                val requestedPerms: List<String> = remember(packageName) {
                    if (packageName.isNullOrBlank()) {
                        emptyList()
                    } else {
                        runCatching {
                            context.packageManager.getPackageInfo(
                                packageName,
                                android.content.pm.PackageManager.GET_PERMISSIONS,
                            )?.requestedPermissions?.filterNotNull()?.distinct()?.sorted().orEmpty()
                        }.getOrDefault(emptyList())
                    }
                }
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
                                        text = if (activeCount == 0) "${requestedPerms.size} permissions (Default)" else "$activeCount spoofed",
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

            AnimatedVisibility(visible = current.identitySpoofEnabled || current.hasAnyIdentitySpoof()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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

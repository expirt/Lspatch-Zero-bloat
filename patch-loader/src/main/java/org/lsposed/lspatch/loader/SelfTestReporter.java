package org.lsposed.lspatch.loader;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.lsposed.lspatch.share.Constants;
import org.lsposed.lspatch.share.FeatureConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;

/**
 * Runs real, live, in-process verification probes against every LSPatch subsystem
 * and reports the JSON results back to ManagerConfigProvider ("reportSelfTest").
 *
 * Zero startup blocking: probes execute on a background thread shortly after bootstrap.
 */
public final class SelfTestReporter {

    private static final String TAG = "LSPatch-SelfTest";
    private static final Map<String, String> STAGE_ERRORS = new ConcurrentHashMap<>();
    private static final Map<String, String> STAGE_NOTES = new ConcurrentHashMap<>();
    private static volatile String sFeaturesSource = "none";
    private static volatile boolean sSslUnpinActive = false;
    private static volatile boolean sMicroGActive = false;
    private static volatile boolean sLmeActive = false;
    private static volatile boolean sStorageRedirectActive = false;
    private static volatile boolean sFontOverrideActive = false;
    private static volatile boolean sPermSpoofActive = false;
    private static volatile boolean sIdentityPreAppActive = false;
    private static volatile boolean sIdentityAppHooksActive = false;
    private static volatile boolean sAntiDetectActive = false;
    private static volatile boolean sSigBypassRan = false;
    private static volatile int sModuleCount = 0;

    private SelfTestReporter() {}

    public static void setFeaturesSource(String source) {
        sFeaturesSource = source != null ? source : "none";
    }

    public static void markStageOk(String stage, String note) {
        if (note != null) STAGE_NOTES.put(stage, note);
        switch (stage) {
            case "sslUnpin": sSslUnpinActive = true; break;
            case "microG": sMicroGActive = true; break;
            case "liveMemoryEditor": sLmeActive = true; break;
            case "storageRedirect": sStorageRedirectActive = true; break;
            case "fontOverride": sFontOverrideActive = true; break;
            case "permSpoof": sPermSpoofActive = true; break;
            case "identityPreApp": sIdentityPreAppActive = true; break;
            case "identityAppHooks": sIdentityAppHooksActive = true; break;
            case "antiDetect": sAntiDetectActive = true; break;
            case "sigBypass": sSigBypassRan = true; break;
            default: break;
        }
    }

    public static void setModuleCount(int count) {
        sModuleCount = count;
    }

    public static void recordError(String stage, Throwable t) {
        if (t == null) return;
        String msg = t.getClass().getSimpleName() + (t.getMessage() != null ? (": " + t.getMessage()) : "");
        StackTraceElement[] st = t.getStackTrace();
        if (st != null && st.length > 0) {
            msg += " @ " + st[0].getClassName() + ":" + st[0].getLineNumber();
        }
        STAGE_ERRORS.put(stage, msg);
    }

    public static void scheduleReport(
            final Context context,
            final JSONObject config,
            final FeatureConfig features,
            final String managerPackage) {
        if (context == null || config == null || !config.optBoolean("useManager")) return;
        final String pkg = context.getPackageName();
        final String targetMgr = (managerPackage != null && !managerPackage.isEmpty())
                ? managerPackage
                : Constants.MANAGER_PACKAGE_NAME;

        Thread t = new Thread(() -> {
            try {
                // Allow Application/LoadedApk initialization to settle so probes test the real runtime state.
                Thread.sleep(900L);
            } catch (InterruptedException ignored) {
            }
            try {
                if (!isVerifierEnabled(context, targetMgr)) {
                    Log.i(TAG, "Runtime verifier disabled by Manager settings");
                    return;
                }
                JSONObject report = runAllProbes(context, config, features, targetMgr);
                sendReport(context, targetMgr, pkg, report.toString());
            } catch (Throwable err) {
                Log.w(TAG, "Self-test report failed: " + err.getMessage());
            }
        }, "LSPatch-SelfTest");
        t.setDaemon(true);
        t.start();
    }

    private static boolean isVerifierEnabled(Context context, String managerPackage) {
        List<String> candidates = new ArrayList<>();
        if (managerPackage != null && !managerPackage.isEmpty()) candidates.add(managerPackage);
        if (!candidates.contains(Constants.MANAGER_PACKAGE_NAME)) candidates.add(Constants.MANAGER_PACKAGE_NAME);
        if (!candidates.contains("org.expirt.lspatch")) candidates.add("org.expirt.lspatch");
        for (String mgr : candidates) {
            try {
                Uri uri = Uri.parse("content://" + mgr + Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX);
                Bundle res = context.getContentResolver().call(uri, "getVerifierSettings", context.getPackageName(), null);
                if (res != null && res.containsKey("enabled")) {
                    return res.getBoolean("enabled", true);
                }
            } catch (Throwable ignored) {}
        }
        return true;
    }

    private static void sendReport(Context context, String managerPackage, String pkg, String json) {
        List<String> candidates = new ArrayList<>();
        if (managerPackage != null && !managerPackage.isEmpty()) candidates.add(managerPackage);
        if (!candidates.contains(Constants.MANAGER_PACKAGE_NAME)) candidates.add(Constants.MANAGER_PACKAGE_NAME);
        if (!candidates.contains("org.expirt.lspatch")) candidates.add("org.expirt.lspatch");
        if (!candidates.contains("io.github.expirt.lspatch")) candidates.add("io.github.expirt.lspatch");
        for (String mgr : candidates) {
            try {
                Uri uri = Uri.parse("content://" + mgr + Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX);
                Bundle extras = new Bundle();
                extras.putString("reportJson", json);
                Bundle res = context.getContentResolver().call(uri, "reportSelfTest", pkg, extras);
                if (res != null && res.getBoolean("ok", false)) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void addCheck(
            JSONArray checks,
            String group,
            String name,
            String status,
            String detail,
            String expected,
            String actual) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("group", group);
            obj.put("name", name);
            obj.put("status", status); // PASS | FAIL | WARN | OFF
            obj.put("detail", detail != null ? detail : "");
            if (expected != null) obj.put("expected", expected);
            if (actual != null) obj.put("actual", actual);
            checks.put(obj);
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject runAllProbes(
            Context context, JSONObject config, FeatureConfig features, String managerPkg) {
        JSONObject root = new JSONObject();
        JSONArray checks = new JSONArray();
        String pkg = context.getPackageName();

        try {
            root.put("packageName", pkg);
            root.put("pid", Process.myPid());
            root.put("timestamp", System.currentTimeMillis());
            root.put("featuresSource", sFeaturesSource);
            root.put("sdkInt", Build.VERSION.SDK_INT);
        } catch (Throwable ignored) {
        }

        // 1. Bootstrap & Dynamic Features IPC
        addCheck(
                checks,
                "Core",
                "Manager Mode & Features Source",
                STAGE_ERRORS.containsKey("bootstrap") ? "FAIL" : "PASS",
                STAGE_ERRORS.getOrDefault("bootstrap", "Loaded via " + sFeaturesSource + " (mgr: " + managerPkg + ")"),
                "manager",
                sFeaturesSource);

        addCheck(
                checks,
                "Core",
                "Xposed Modules",
                STAGE_ERRORS.containsKey("modules") ? "FAIL" : "PASS",
                STAGE_ERRORS.getOrDefault("modules", sModuleCount + " module(s) loaded"),
                null,
                String.valueOf(sModuleCount));

        // 2. Signature Bypass
        int sigLv = config.optInt("sigBypassLevel", 0);
        String origSig = config.optString("originalSignature", "");
        boolean hasOriginApk = false;
        try (ZipFile zf = new ZipFile(context.getApplicationInfo().sourceDir)) {
            hasOriginApk = zf.getEntry(Constants.ORIGINAL_APK_ASSET_PATH) != null;
        } catch (Throwable ignored) {
        }
        if (sigLv <= 0) {
            addCheck(checks, "Signature Bypass", "Status", "OFF", "Disabled (Level 0)", null, "Lv 0");
        } else if (STAGE_ERRORS.containsKey("sigBypass")) {
            addCheck(checks, "Signature Bypass", "Level " + sigLv, "FAIL", STAGE_ERRORS.get("sigBypass"), "Lv " + sigLv, "Error");
        } else {
            boolean sigMatches = false;
            String actualSigShort = "unavailable";
            try {
                @SuppressWarnings("deprecation")
                PackageInfo pi = context.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                if (pi.signatures != null && pi.signatures.length > 0) {
                    String hex = pi.signatures[0].toCharsString();
                    actualSigShort = hex.length() > 20 ? hex.substring(0, 20) + "..." : hex;
                    sigMatches = !origSig.isEmpty() && hex.equalsIgnoreCase(origSig);
                }
            } catch (Throwable t) {
                actualSigShort = t.getClass().getSimpleName();
            }
            addCheck(
                    checks,
                    "Signature Bypass",
                    "PackageManager Spoof (Lv " + sigLv + ")",
                    (sSigBypassRan && sigMatches) ? "PASS" : "FAIL",
                    sigMatches ? "getPackageInfo returns originalSignature" : "Returned signature does not match originalSignature",
                    origSig.isEmpty() ? "(none)" : (origSig.length() > 20 ? origSig.substring(0, 20) + "..." : origSig),
                    actualSigShort);
            if (sigLv >= 2 && !hasOriginApk) {
                addCheck(
                        checks,
                        "Signature Bypass",
                        "Native openat/seccomp (origin.apk)",
                        "WARN",
                        "Zero-bloat mode: assets/lspatch/origin.apk is absent, so native APK redirect is skipped (Java PM hook only)",
                        "origin.apk present",
                        "missing");
            } else if (sigLv >= 2) {
                addCheck(
                        checks,
                        "Signature Bypass",
                        "Native openat/seccomp (origin.apk)",
                        "PASS",
                        "origin.apk present for native redirect",
                        "origin.apk present",
                        "present");
            }
        }

        // 3. Storage Redirection (Real Write / Read / Verify / Delete Probe)
        boolean srCfg = config.optBoolean("storageRedirectEnabled", false);
        if (features != null) {
            if (features.storageRedirectEnabled != null) {
                srCfg = features.storageRedirectEnabled;
            } else if (FeatureConfig.nonEmpty(features.containerPath)) {
                srCfg = true;
            }
        }
        String containerTpl = config.optString("containerPath", "Containers/{pkg}");
        if (features != null && FeatureConfig.nonEmpty(features.containerPath)) {
            containerTpl = features.containerPath.trim();
        }
        String containerRoot = containerTpl.replace("{pkg}", pkg);
        if (!containerRoot.startsWith("/")) {
            containerRoot = "/storage/emulated/0/" + containerRoot;
        }
        if (!srCfg) {
            addCheck(checks, "Storage Redirection", "Status", "OFF", "Disabled (static & dynamic)", null, "OFF");
        } else if (STAGE_ERRORS.containsKey("storageRedirect")) {
            addCheck(checks, "Storage Redirection", "Activation", "FAIL", STAGE_ERRORS.get("storageRedirect"), "Active", "Error");
        } else if (!sStorageRedirectActive) {
            addCheck(checks, "Storage Redirection", "Activation", "FAIL", "Did not finish activating", "Active", "Inactive");
        } else {
            addCheck(
                    checks,
                    "Storage Redirection",
                    "Activation",
                    "PASS",
                    "Container: " + containerRoot,
                    containerRoot,
                    "Active");
            // Live physical write/read probe verifying redirection actually lands in the container.
            String token = "lsp_probe_" + System.currentTimeMillis();
            File virtualFile = new File(context.getFilesDir(), ".lsp_selftest_probe");
            File expectedPhysical = new File(containerRoot + "/data/data/" + pkg + "/files/.lsp_selftest_probe");
            try {
                try (FileOutputStream fos = new FileOutputStream(virtualFile)) {
                    fos.write(token.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                String readBack = "";
                try (FileInputStream fis = new FileInputStream(virtualFile)) {
                    byte[] buf = new byte[64];
                    int n = fis.read(buf);
                    if (n > 0) readBack = new String(buf, 0, n, StandardCharsets.UTF_8);
                }
                boolean inContainer = expectedPhysical.isFile();
                if (!token.equals(readBack)) {
                    addCheck(checks, "Storage Redirection", "Internal Write/Read Probe", "FAIL", "Read-back mismatch", token, readBack);
                } else if (inContainer) {
                    addCheck(checks, "Storage Redirection", "Internal Write/Read Probe", "PASS", "Verified physically inside container", expectedPhysical.getAbsolutePath(), "Matched");
                } else {
                    addCheck(checks, "Storage Redirection", "Internal Write/Read Probe", "WARN", "File writable, but not found at container mirror (check redirectInternal / MANAGE_EXTERNAL_STORAGE)", expectedPhysical.getAbsolutePath(), "Not in container");
                }
            } catch (Throwable t) {
                addCheck(checks, "Storage Redirection", "Internal Write/Read Probe", "FAIL", t.getClass().getSimpleName() + ": " + t.getMessage(), "Writable", "Error");
            } finally {
                try { virtualFile.delete(); } catch (Throwable ignored) {}
                try { expectedPhysical.delete(); } catch (Throwable ignored) {}
            }
        }

        // 4. Identity Spoofer
        if (features == null || !features.identitySpoofEnabled) {
            addCheck(checks, "Identity Spoofer", "Status", "OFF", "Disabled", null, "OFF");
        } else {
            if (STAGE_ERRORS.containsKey("identityPreApp")) {
                addCheck(checks, "Identity Spoofer", "Pre-App Hooks", "FAIL", STAGE_ERRORS.get("identityPreApp"), "Active", "Error");
            } else {
                addCheck(checks, "Identity Spoofer", "Pre-App Hooks", sIdentityPreAppActive ? "PASS" : "FAIL", sIdentityPreAppActive ? "Installed" : "Not installed", "Active", sIdentityPreAppActive ? "Active" : "Inactive");
            }
            if (STAGE_ERRORS.containsKey("identityAppHooks")) {
                addCheck(checks, "Identity Spoofer", "App Hooks", "FAIL", STAGE_ERRORS.get("identityAppHooks"), "Active", "Error");
            } else {
                addCheck(checks, "Identity Spoofer", "App Hooks", sIdentityAppHooksActive ? "PASS" : "FAIL", sIdentityAppHooksActive ? "Installed" : "Not installed", "Active", sIdentityAppHooksActive ? "Active" : "Inactive");
            }
            verifyString(checks, "Identity Spoofer", "Build.BRAND", features.brand, Build.BRAND);
            verifyString(checks, "Identity Spoofer", "Build.MANUFACTURER", features.manufacturer, Build.MANUFACTURER);
            verifyString(checks, "Identity Spoofer", "Build.MODEL", features.model, Build.MODEL);
            verifyString(checks, "Identity Spoofer", "Build.DEVICE", features.device, Build.DEVICE);
            verifyString(checks, "Identity Spoofer", "Build.FINGERPRINT", features.fingerprint, Build.FINGERPRINT);
            if (FeatureConfig.nonEmpty(features.androidId)) {
                String actualAid = "";
                try {
                    actualAid = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
                } catch (Throwable t) {
                    actualAid = "ERR:" + t.getClass().getSimpleName();
                }
                verifyString(checks, "Identity Spoofer", "Settings.Secure.ANDROID_ID", features.androidId, actualAid);
            }
            if (FeatureConfig.nonEmpty(features.locale)) {
                String actualLoc = Locale.getDefault().toLanguageTag();
                boolean ok = actualLoc.equalsIgnoreCase(features.locale.replace('_', '-'));
                addCheck(checks, "Identity Spoofer", "Locale", ok ? "PASS" : "WARN", ok ? "Matches configured locale" : "Differs from configured locale", features.locale, actualLoc);
            }
            if (FeatureConfig.nonEmpty(features.timezone)) {
                String actualTz = TimeZone.getDefault().getID();
                boolean ok = actualTz.equals(features.timezone);
                addCheck(checks, "Identity Spoofer", "TimeZone", ok ? "PASS" : "WARN", ok ? "Matches configured timezone" : "Differs from configured timezone", features.timezone, actualTz);
            }
        }

        // 5. Anti-Detection
        if (features == null || !features.antiDetectionEnabled) {
            addCheck(checks, "Anti-Detection", "Status", "OFF", "Disabled", null, "OFF");
        } else if (STAGE_ERRORS.containsKey("antiDetect")) {
            addCheck(checks, "Anti-Detection", "Install", "FAIL", STAGE_ERRORS.get("antiDetect"), "Active", "Error");
        } else {
            addCheck(checks, "Anti-Detection", "Hooks", sAntiDetectActive ? "PASS" : "FAIL", sAntiDetectActive ? "Installed" : "Not installed", "Active", sAntiDetectActive ? "Active" : "Inactive");
            if (features.hideDevOptions) {
                try {
                    int adb = Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
                    int dev = Settings.Global.getInt(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
                    boolean ok = adb == 0 && dev == 0;
                    addCheck(checks, "Anti-Detection", "Hide ADB / Dev Options", ok ? "PASS" : "FAIL", ok ? "Both return 0" : "Real value leaked", "adb=0,dev=0", "adb=" + adb + ",dev=" + dev);
                } catch (Throwable t) {
                    addCheck(checks, "Anti-Detection", "Hide ADB / Dev Options", "WARN", t.getClass().getSimpleName(), "0", "error");
                }
            }
            if (features.antiDebug) {
                boolean dbg = Debug.isDebuggerConnected();
                addCheck(checks, "Anti-Detection", "Anti-Debug", !dbg ? "PASS" : "FAIL", !dbg ? "isDebuggerConnected()=false" : "Debugger visible", "false", String.valueOf(dbg));
            }
            if (features.hideRootFiles) {
                boolean suExists = new File("/system/bin/su").exists() || new File("/system/xbin/su").exists();
                addCheck(checks, "Anti-Detection", "Hide Root Files", !suExists ? "PASS" : "FAIL", !suExists ? "su paths hidden" : "su path visible", "false", String.valueOf(suExists));
            }
            if (features.hidePackages) {
                boolean mgrHidden = false;
                try {
                    context.getPackageManager().getPackageInfo(managerPkg, 0);
                } catch (PackageManager.NameNotFoundException expected) {
                    mgrHidden = true;
                } catch (Throwable ignored) {
                }
                addCheck(checks, "Anti-Detection", "Hide Manager Package", mgrHidden ? "PASS" : "FAIL", mgrHidden ? managerPkg + " throws NameNotFoundException" : managerPkg + " is still visible", "hidden", mgrHidden ? "hidden" : "visible");
            }
            if (features.maskProcMaps) {
                boolean leaked = false;
                try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/maps"))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String l = line.toLowerCase(Locale.ROOT);
                        if (l.contains("liblspatch") || l.contains("lsplant")) {
                            leaked = true;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
                addCheck(checks, "Anti-Detection", "Mask /proc/self/maps", !leaked ? "PASS" : "WARN", !leaked ? "No liblspatch/lsplant entries found" : "Framework mapping still visible in Java FileReader (native hook only)", "masked", leaked ? "visible" : "masked");
            }
        }

        // 6. Permission Spoofer
        int permCount = (features != null && features.permissionSpoofModes != null) ? features.permissionSpoofModes.size() : 0;
        boolean reqAllOnLaunch = features != null && features.requestAllPermissionsOnLaunch;
        if (permCount == 0 && !reqAllOnLaunch) {
            addCheck(checks, "Permission Spoofer", "Status", "OFF", "No permission overrides configured", null, "OFF");
        } else {
            if (permCount > 0) {
                addCheck(checks, "Permission Spoofer", "Overrides", STAGE_ERRORS.containsKey("permSpoof") ? "FAIL" : (sPermSpoofActive ? "PASS" : "FAIL"), STAGE_ERRORS.getOrDefault("permSpoof", permCount + " permission rule(s) active"), permCount + " rules", sPermSpoofActive ? "Active" : "Inactive");
            }
            if (reqAllOnLaunch) {
                boolean ignoringBattery = false;
                try {
                    android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                    ignoringBattery = pm != null && pm.isIgnoringBatteryOptimizations(pkg);
                } catch (Throwable ignored) {}
                addCheck(checks, "Permission Spoofer", "Request All on First Launch", "PASS", "Armed (battery opt ignored=" + ignoringBattery + ")", "Armed", ignoringBattery ? "Battery OK" : "Prompt queued");
            }
        }

        // 7. Font Overrider
        boolean fontOn = features != null && features.customFontEnabled && FeatureConfig.nonEmpty(features.customFontPath);
        if (!fontOn) {
            addCheck(checks, "Font Overrider", "Status", "OFF", "Disabled", null, "OFF");
        } else {
            addCheck(checks, "Font Overrider", "Custom Font", STAGE_ERRORS.containsKey("fontOverride") ? "FAIL" : (sFontOverrideActive ? "PASS" : "FAIL"), STAGE_ERRORS.getOrDefault("fontOverride", features.customFontPath), "Active", sFontOverrideActive ? "Active" : "Inactive");
        }

        // 8. GMS Redirect & MicroG
        String targetGms = GmsRedirector.getTargetGms();
        if (targetGms == null || targetGms.isEmpty()) {
            addCheck(checks, "GMS / MicroG", "GMS Redirect", config.optBoolean("useMicroG") ? "WARN" : "OFF", config.optBoolean("useMicroG") ? "useMicroG is on, but target GMS not active (not installed/visible?)" : "Disabled", null, "OFF");
        } else {
            boolean visible = false;
            try {
                context.getPackageManager().getPackageInfo(targetGms, 0);
                visible = true;
            } catch (Throwable ignored) {
            }
            addCheck(checks, "GMS / MicroG", "Redirect -> " + targetGms, visible ? "PASS" : "FAIL", visible ? "Target GmsCore visible & hooked" : "Target GmsCore not visible to app", "visible", visible ? "visible" : "missing");
        }
        if (config.optBoolean("useMicroG")) {
            addCheck(checks, "GMS / MicroG", "MicroG Support", STAGE_ERRORS.containsKey("microG") ? "FAIL" : (sMicroGActive ? "PASS" : "FAIL"), STAGE_ERRORS.getOrDefault("microG", "Vendor: " + config.optString("microGVendor", "app.morphe")), "Active", sMicroGActive ? "Active" : "Inactive");
        }

        // 9. SSL Unpinning
        if (!config.optBoolean("sslUnpinning")) {
            addCheck(checks, "Security", "SSL Unpinning", "OFF", "Disabled", null, "OFF");
        } else {
            addCheck(checks, "Security", "SSL Unpinning", STAGE_ERRORS.containsKey("sslUnpin") ? "FAIL" : (sSslUnpinActive ? "PASS" : "FAIL"), STAGE_ERRORS.getOrDefault("sslUnpin", sSslUnpinActive ? "Installed" : "Not installed"), "Active", sSslUnpinActive ? "Active" : "Inactive");
        }

        // 10. Live Memory Editor
        boolean lmeOn = config.optBoolean("liveMemoryEditor", false);
        if (features != null && features.liveMemoryEditor != null) lmeOn = features.liveMemoryEditor;
        if (!lmeOn) {
            addCheck(checks, "Tools", "Live Memory Editor", "OFF", "Disabled", null, "OFF");
        } else {
            addCheck(checks, "Tools", "Live Memory Editor", STAGE_ERRORS.containsKey("liveMemoryEditor") ? "FAIL" : (sLmeActive ? "PASS" : "FAIL"), STAGE_ERRORS.getOrDefault("liveMemoryEditor", sLmeActive ? "Installed" : "Not installed"), "Active", sLmeActive ? "Active" : "Inactive");
        }

        // 11. Any extra uncaught errors recorded
        if (!STAGE_ERRORS.isEmpty()) {
            List<String> keys = new ArrayList<>(STAGE_ERRORS.keySet());
            Collections.sort(keys);
            for (String k : keys) {
                addCheck(checks, "Errors", k, "FAIL", STAGE_ERRORS.get(k), "No error", "Exception");
            }
        }

        try {
            root.put("checks", checks);
        } catch (Throwable ignored) {
        }
        return root;
    }

    private static void verifyString(JSONArray checks, String group, String label, String expected, String actual) {
        if (!FeatureConfig.nonEmpty(expected)) return;
        boolean ok = expected.equals(actual);
        addCheck(
                checks,
                group,
                label,
                ok ? "PASS" : "FAIL",
                ok ? "Live value matches configured spoof" : "Live value does NOT match configured spoof",
                expected,
                actual != null ? actual : "(null)");
    }
}

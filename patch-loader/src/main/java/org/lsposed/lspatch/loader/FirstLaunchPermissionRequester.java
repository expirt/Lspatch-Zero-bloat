package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

import org.lsposed.lspatch.share.FeatureConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Reads all runtime permissions declared in the app's AndroidManifest.xml and persistently
 * prompts for every ungranted permission (plus disabling battery optimizations) every time
 * the app is opened until all are granted. Rejection is not allowed.
 */
public final class FirstLaunchPermissionRequester {

    private static final String TAG = "LSPatch-FirstLaunchPerms";
    private static final String BATTERY_PERM = "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS";
    private static final int REQUEST_CODE = 0x51A7;

    private static final AtomicBoolean sHooked = new AtomicBoolean(false);
    private static final AtomicBoolean sPromptInFlight = new AtomicBoolean(false);
    private static volatile long sLastPromptAtMs = 0L;
    private static volatile long sLastBatteryPromptAtMs = 0L;
    private static final long PROMPT_STALE_MS = 4000L;
    private static final long BATTERY_REPROMPT_MS = 4000L;
    private static AlertDialog sActiveDialog;

    private FirstLaunchPermissionRequester() {}

    public static void init(FeatureConfig cfg) {
        if (cfg == null || !cfg.requestAllPermissionsOnLaunch) {
            return;
        }
        if (!sHooked.compareAndSet(false, true)) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) return;
                    final Activity activity = (Activity) param.thisObject;
                    if (isExcludedActivity(activity)) return;
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (activity.getWindow() != null && activity.getWindow().getDecorView() != null) {
                        activity.getWindow().getDecorView().post(() -> checkAndEnforce(activity));
                    } else {
                        checkAndEnforce(activity);
                    }
                }
            });

            XposedBridge.hookAllMethods(Activity.class, "onRequestPermissionsResult", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) return;
                    if (param.args == null || param.args.length < 3) return;
                    if (!(param.args[0] instanceof Integer) || ((Integer) param.args[0]) != REQUEST_CODE) return;
                    final Activity activity = (Activity) param.thisObject;
                    sPromptInFlight.set(false);
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    handlePermissionResult(activity);
                }
            });

            XposedBridge.hookAllMethods(Activity.class, "onDestroy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sActiveDialog != null) {
                        try {
                            if (sActiveDialog.getContext() == param.thisObject && sActiveDialog.isShowing()) {
                                sActiveDialog.dismiss();
                            }
                        } catch (Throwable ignored) {}
                        sActiveDialog = null;
                    }
                }
            });

            Log.i(TAG, "Persistent Request-All-Permissions enforcer armed");
        } catch (Throwable t) {
            sHooked.set(false);
            Log.w(TAG, "Failed to hook Activity lifecycle for permission enforcement", t);
        }
    }

    private static boolean isExcludedActivity(Activity activity) {
        return activity == null
                || "org.lsposed.lspatch.loader.SelfSlimActivity".equals(activity.getClass().getName());
    }

    private static List<String> getUngrantedDangerousPermissions(Activity activity, boolean[] outDeclaresBattery) {
        List<String> ungranted = new ArrayList<>();
        try {
            Context ctx = activity.getApplicationContext() != null ? activity.getApplicationContext() : activity;
            String pkg = ctx.getPackageName();
            PackageManager pm = ctx.getPackageManager();
            PackageInfo info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            String[] declared = info.requestedPermissions;
            if (declared != null) {
                for (String perm : declared) {
                    if (perm == null || perm.isEmpty()) continue;
                    if (BATTERY_PERM.equals(perm) && outDeclaresBattery != null && outDeclaresBattery.length > 0) {
                        outDeclaresBattery[0] = true;
                    }
                    if (!isDangerousPermission(pm, perm)) continue;
                    if (activity.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                        if (!ungranted.contains(perm)) {
                            ungranted.add(perm);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to inspect manifest permissions", t);
        }
        return ungranted;
    }

    private static void checkAndEnforce(Activity activity) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (sActiveDialog != null && sActiveDialog.isShowing()) return;

            boolean[] declaresBattery = new boolean[]{false};
            List<String> ungranted = getUngrantedDangerousPermissions(activity, declaresBattery);
            String pkg = activity.getPackageName();

            if (!ungranted.isEmpty()) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (sPromptInFlight.get() && (now - sLastPromptAtMs) > PROMPT_STALE_MS) {
                    sPromptInFlight.set(false);
                }
                if (sPromptInFlight.compareAndSet(false, true)) {
                    sLastPromptAtMs = now;
                    Log.i(TAG, "Persistently requesting " + ungranted.size() + " missing permission(s) for " + pkg);
                    try {
                        activity.requestPermissions(ungranted.toArray(new String[0]), REQUEST_CODE);
                    } catch (Throwable t) {
                        sPromptInFlight.set(false);
                        Log.w(TAG, "requestPermissions failed for " + pkg, t);
                    }
                }
                return;
            }

            // All dangerous permissions are granted — enforce battery optimization exemption
            sPromptInFlight.set(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBatteryOptimizations(activity, pkg)) {
                long now = android.os.SystemClock.elapsedRealtime();
                if ((now - sLastBatteryPromptAtMs) > BATTERY_REPROMPT_MS) {
                    sLastBatteryPromptAtMs = now;
                    requestIgnoreBatteryOptimization(activity, pkg, declaresBattery[0]);
                }
            } else {
                Log.i(TAG, "All manifest permissions and battery exemption satisfied for " + pkg);
            }
        } catch (Throwable t) {
            sPromptInFlight.set(false);
            Log.w(TAG, "checkAndEnforce failed", t);
        }
    }

    private static void handlePermissionResult(Activity activity) {
        try {
            boolean[] declaresBattery = new boolean[]{false};
            List<String> stillMissing = getUngrantedDangerousPermissions(activity, declaresBattery);
            String pkg = activity.getPackageName();

            if (stillMissing.isEmpty()) {
                dismissActiveDialog();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBatteryOptimizations(activity, pkg)) {
                    requestIgnoreBatteryOptimization(activity, pkg, declaresBattery[0]);
                }
                return;
            }

            boolean canRequestAny = false;
            for (String perm : stillMissing) {
                if (activity.shouldShowRequestPermissionRationale(perm)) {
                    canRequestAny = true;
                    break;
                }
            }

            final boolean requestDirectly = canRequestAny;
            final String[] missingArr = stillMissing.toArray(new String[0]);
            dismissActiveDialog();

            String msg = requestDirectly
                    ? "All " + stillMissing.size() + " remaining permission(s) must be granted to continue using this app."
                    : "Some required permission(s) (" + stillMissing.size() + ") were permanently denied. Open App Settings and grant all permissions to continue.";

            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle("Permissions Required")
                    .setMessage(msg)
                    .setCancelable(false)
                    .setPositiveButton(requestDirectly ? "Grant Permissions" : "Open Settings", (d, w) -> {
                        sActiveDialog = null;
                        if (requestDirectly) {
                            if (sPromptInFlight.compareAndSet(false, true)) {
                                sLastPromptAtMs = android.os.SystemClock.elapsedRealtime();
                                try {
                                    activity.requestPermissions(missingArr, REQUEST_CODE);
                                } catch (Throwable t) {
                                    sPromptInFlight.set(false);
                                    openAppSettings(activity, pkg);
                                }
                            }
                        } else {
                            openAppSettings(activity, pkg);
                        }
                    })
                    .create();
            sActiveDialog = dialog;
            dialog.show();
        } catch (Throwable t) {
            Log.w(TAG, "handlePermissionResult failed", t);
        }
    }

    private static void dismissActiveDialog() {
        if (sActiveDialog != null) {
            try {
                if (sActiveDialog.isShowing()) sActiveDialog.dismiss();
            } catch (Throwable ignored) {}
            sActiveDialog = null;
        }
    }

    private static void openAppSettings(Activity activity, String pkg) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.fromParts("package", pkg, null));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to open app settings for " + pkg, t);
        }
    }

    private static boolean isDangerousPermission(PackageManager pm, String perm) {
        try {
            PermissionInfo pi = pm.getPermissionInfo(perm, 0);
            int baseProtection = pi.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
            return baseProtection == PermissionInfo.PROTECTION_DANGEROUS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isIgnoringBatteryOptimizations(Context ctx, String pkg) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(pkg);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void requestIgnoreBatteryOptimization(Activity activity, String pkg, boolean hasBatteryPerm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (isIgnoringBatteryOptimizations(activity, pkg)) {
                Log.i(TAG, pkg + " is already ignoring battery optimizations");
                return;
            }
            Intent intent;
            if (hasBatteryPerm) {
                intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                intent.setData(Uri.fromParts("package", pkg, null));
            } else {
                intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            Log.i(TAG, "Launched battery optimization request for " + pkg + " (direct=" + hasBatteryPerm + ")");
        } catch (Throwable t) {
            Log.w(TAG, "Failed to request ignore battery optimizations for " + pkg, t);
        }
    }
}

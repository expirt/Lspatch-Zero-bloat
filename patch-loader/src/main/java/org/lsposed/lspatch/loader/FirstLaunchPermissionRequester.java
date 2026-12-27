package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
 * Reads all permissions declared in the app's AndroidManifest.xml and prompts the user
 * for every ungranted runtime permission on first launch (per app versionCode),
 * plus requests disabling battery optimization.
 */
public final class FirstLaunchPermissionRequester {

    private static final String TAG = "LSPatch-FirstLaunchPerms";
    private static final String PREFS_NAME = "lspatch_first_launch_perms";
    private static final String BATTERY_PERM = "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS";
    private static final int REQUEST_CODE = 0x51A7;

    private static final AtomicBoolean sHooked = new AtomicBoolean(false);
    private static final AtomicBoolean sRequestedThisProcess = new AtomicBoolean(false);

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
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (!sRequestedThisProcess.compareAndSet(false, true)) return;
                    if (activity.getWindow() != null && activity.getWindow().getDecorView() != null) {
                        activity.getWindow().getDecorView().post(() -> runOnce(activity));
                    } else {
                        runOnce(activity);
                    }
                }
            });
            Log.i(TAG, "FirstLaunchPermissionRequester armed");
        } catch (Throwable t) {
            sHooked.set(false);
            Log.w(TAG, "Failed to hook Activity.onResume", t);
        }
    }

    private static void runOnce(Activity activity) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            Context ctx = activity.getApplicationContext() != null ? activity.getApplicationContext() : activity;
            String pkg = ctx.getPackageName();
            PackageManager pm = ctx.getPackageManager();
            PackageInfo info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);

            long versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? info.getLongVersionCode()
                    : info.versionCode;
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String key = "requested_v" + versionCode;
            if (prefs.getBoolean(key, false)) {
                return;
            }
            prefs.edit().putBoolean(key, true).apply();

            String[] declared = info.requestedPermissions;
            List<String> toRequest = new ArrayList<>();
            boolean declaresBatteryPerm = false;

            if (declared != null) {
                for (String perm : declared) {
                    if (perm == null || perm.isEmpty()) continue;
                    if (BATTERY_PERM.equals(perm)) {
                        declaresBatteryPerm = true;
                    }
                    if (!isDangerousPermission(pm, perm)) continue;
                    if (activity.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                        if (!toRequest.contains(perm)) {
                            toRequest.add(perm);
                        }
                    }
                }
            }

            if (!toRequest.isEmpty()) {
                Log.i(TAG, "Requesting " + toRequest.size() + " runtime permission(s) for " + pkg);
                try {
                    activity.requestPermissions(toRequest.toArray(new String[0]), REQUEST_CODE);
                } catch (Throwable t) {
                    Log.w(TAG, "requestPermissions failed for " + pkg, t);
                }
            } else {
                Log.i(TAG, "All dangerous manifest permissions already granted for " + pkg);
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                final boolean hasBatteryPerm = declaresBatteryPerm;
                long delayMs = toRequest.isEmpty() ? 300L : 1500L;
                if (activity.getWindow() != null && activity.getWindow().getDecorView() != null) {
                    activity.getWindow().getDecorView().postDelayed(
                            () -> requestIgnoreBatteryOptimization(activity, pkg, hasBatteryPerm),
                            delayMs);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "runOnce failed", t);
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

    private static void requestIgnoreBatteryOptimization(Activity activity, String pkg, boolean hasBatteryPerm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(pkg)) {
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

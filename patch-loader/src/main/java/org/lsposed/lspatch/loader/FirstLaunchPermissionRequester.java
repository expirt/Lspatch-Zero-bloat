package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.lsposed.lspatch.share.FeatureConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Live permission checker that reads all requestable runtime permissions declared in the
 * app's AndroidManifest.xml and invokes Android's native {@link Activity#requestPermissions}
 * prompt whenever the app is opened and any permission is still ungranted (plus requests
 * disabling battery optimization if not yet ignored).
 *
 * <p>No extra custom dialogs are ever shown. If all requestable permissions (and battery
 * optimization exemption) are already granted, nothing is shown at all.
 */
public final class FirstLaunchPermissionRequester {

    private static final String TAG = "LSPatch-FirstLaunchPerms";
    private static final String BATTERY_PERM = "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS";
    private static final String PERM_READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE";
    private static final String PERM_WRITE_EXTERNAL_STORAGE = "android.permission.WRITE_EXTERNAL_STORAGE";
    private static final int REQUEST_CODE = 0x51A7;
    private static final long BATTERY_REPROMPT_MS = 10_000L;

    private static final AtomicBoolean sHooked = new AtomicBoolean(false);
    private static final AtomicBoolean sCheckPending = new AtomicBoolean(true);
    private static final AtomicInteger sStartedCount = new AtomicInteger(0);
    private static volatile long sLastBatteryPromptAtMs = 0L;

    private FirstLaunchPermissionRequester() {}

    public static void init(FeatureConfig cfg) {
        if (cfg == null || !cfg.requestAllPermissionsOnLaunch) {
            return;
        }
        if (!sHooked.compareAndSet(false, true)) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(Activity.class, "onStart", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) return;
                    Activity activity = (Activity) param.thisObject;
                    if (isExcludedActivity(activity)) return;
                    if (sStartedCount.getAndIncrement() == 0) {
                        // Returning from background / fresh open: re-check live permissions
                        sCheckPending.set(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(Activity.class, "onStop", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) return;
                    Activity activity = (Activity) param.thisObject;
                    if (isExcludedActivity(activity)) return;
                    int count = sStartedCount.decrementAndGet();
                    if (count <= 0) {
                        sStartedCount.set(0);
                        sCheckPending.set(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) return;
                    final Activity activity = (Activity) param.thisObject;
                    if (isExcludedActivity(activity)) return;
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (!sCheckPending.compareAndSet(true, false)) return;

                    if (activity.getWindow() != null && activity.getWindow().getDecorView() != null) {
                        activity.getWindow().getDecorView().post(() -> checkAndRequest(activity));
                    } else {
                        checkAndRequest(activity);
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
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    // After the native permission prompt completes, check battery optimization silently if needed
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        String pkg = activity.getPackageName();
                        if (!isIgnoringBatteryOptimizations(activity, pkg)) {
                            boolean hasBatteryPerm = declaresBatteryPermission(activity);
                            long now = SystemClock.elapsedRealtime();
                            if ((now - sLastBatteryPromptAtMs) > BATTERY_REPROMPT_MS) {
                                sLastBatteryPromptAtMs = now;
                                requestIgnoreBatteryOptimization(activity, pkg, hasBatteryPerm);
                            }
                        }
                    }
                }
            });

            Log.i(TAG, "Live native-only Request-All-Permissions checker armed");
        } catch (Throwable t) {
            sHooked.set(false);
            Log.w(TAG, "Failed to hook Activity lifecycle for permission requests", t);
        }
    }

    private static boolean isExcludedActivity(Activity activity) {
        return activity == null
                || "org.lsposed.lspatch.loader.SelfSlimActivity".equals(activity.getClass().getName());
    }

    private static boolean declaresBatteryPermission(Activity activity) {
        try {
            PackageManager pm = activity.getPackageManager();
            PackageInfo info = pm.getPackageInfo(activity.getPackageName(), PackageManager.GET_PERMISSIONS);
            if (info.requestedPermissions != null) {
                for (String perm : info.requestedPermissions) {
                    if (BATTERY_PERM.equals(perm)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static List<String> getRequestableUngrantedPermissions(Activity activity, boolean[] outDeclaresBattery) {
        List<String> ungranted = new ArrayList<>();
        try {
            Context ctx = activity.getApplicationContext() != null ? activity.getApplicationContext() : activity;
            String pkg = ctx.getPackageName();
            PackageManager pm = ctx.getPackageManager();
            PackageInfo info = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            int targetSdk = info.applicationInfo != null ? info.applicationInfo.targetSdkVersion : 0;
            String[] declared = info.requestedPermissions;
            if (declared != null) {
                for (String perm : declared) {
                    if (perm == null || perm.isEmpty()) continue;
                    if (BATTERY_PERM.equals(perm) && outDeclaresBattery != null && outDeclaresBattery.length > 0) {
                        outDeclaresBattery[0] = true;
                    }
                    if (!isRequestableOnThisDevice(perm, targetSdk)) continue;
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

    /**
     * Skips legacy storage permissions that Android automatically denies on modern SDKs
     * so we don't pointlessly request ungrantable permissions.
     */
    private static boolean isRequestableOnThisDevice(String perm, int targetSdk) {
        if (PERM_WRITE_EXTERNAL_STORAGE.equals(perm)
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && targetSdk >= Build.VERSION_CODES.R) {
            return false;
        }
        if (PERM_READ_EXTERNAL_STORAGE.equals(perm)
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && targetSdk >= Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        return true;
    }

    private static void checkAndRequest(Activity activity) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;

            boolean[] declaresBattery = new boolean[]{false};
            List<String> ungranted = getRequestableUngrantedPermissions(activity, declaresBattery);
            String pkg = activity.getPackageName();

            if (!ungranted.isEmpty()) {
                Log.i(TAG, "Requesting " + ungranted.size() + " available runtime permission(s) for " + pkg);
                try {
                    activity.requestPermissions(ungranted.toArray(new String[0]), REQUEST_CODE);
                } catch (Throwable t) {
                    Log.w(TAG, "requestPermissions failed for " + pkg, t);
                }
                return;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBatteryOptimizations(activity, pkg)) {
                long now = SystemClock.elapsedRealtime();
                if ((now - sLastBatteryPromptAtMs) > BATTERY_REPROMPT_MS) {
                    sLastBatteryPromptAtMs = now;
                    requestIgnoreBatteryOptimization(activity, pkg, declaresBattery[0]);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "checkAndRequest failed", t);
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
            if (isIgnoringBatteryOptimizations(activity, pkg)) return;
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

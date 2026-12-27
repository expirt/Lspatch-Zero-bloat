package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.database.MatrixCursor;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.net.Uri;
import android.util.Log;

import org.lsposed.lspatch.share.FeatureConfig;

import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Per-app permission spoofing:
 * mode 1 = Grant (return PERMISSION_GRANTED / true)
 * mode 2 = Blank (return PERMISSION_GRANTED + empty/blank data for sensitive APIs)
 */
public final class PermissionSpoofer {

    private static final String TAG = "LSPatch-PermSpoof";

    private PermissionSpoofer() {}

    public static void init(FeatureConfig cfg) {
        if (cfg == null || cfg.permissionSpoofModes == null || cfg.permissionSpoofModes.isEmpty()) {
            return;
        }
        final Map<String, Integer> modes = cfg.permissionSpoofModes;
        boolean hasAny = false;
        boolean hasBlank = false;
        for (Integer v : modes.values()) {
            if (v != null && v >= 1) hasAny = true;
            if (v != null && v == 2) hasBlank = true;
        }
        if (!hasAny) return;

        try {
            hookPermissionChecks(modes);
            if (!cfg.requestAllPermissionsOnLaunch) {
                hookRequestPermissions(modes);
            }
            if (hasBlank) {
                hookBlankProviders(modes);
            }
            Log.i(TAG, "PermissionSpoofer initialized (" + modes.size() + " rules)");
        } catch (Throwable t) {
            Log.w(TAG, "PermissionSpoofer init failed", t);
        }
    }

    private static int modeFor(Map<String, Integer> modes, String perm) {
        if (perm == null) return 0;
        Integer v = modes.get(perm);
        return v != null ? v : 0;
    }

    private static void hookPermissionChecks(Map<String, Integer> modes) {
        XposedBridge.hookAllMethods(ContextWrapper.class, "checkSelfPermission", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && param.args[0] instanceof String) {
                    if (modeFor(modes, (String) param.args[0]) >= 1) {
                        param.setResult(PackageManager.PERMISSION_GRANTED);
                    }
                }
            }
        });

        XposedBridge.hookAllMethods(ContextWrapper.class, "checkPermission", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && param.args[0] instanceof String) {
                    if (modeFor(modes, (String) param.args[0]) >= 1) {
                        param.setResult(PackageManager.PERMISSION_GRANTED);
                    }
                }
            }
        });

        try {
            Class<?> pmImpl = Class.forName("android.app.ApplicationPackageManager");
            XposedBridge.hookAllMethods(pmImpl, "checkPermission", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof String) {
                        if (modeFor(modes, (String) param.args[0]) >= 1) {
                            param.setResult(PackageManager.PERMISSION_GRANTED);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookRequestPermissions(Map<String, Integer> modes) {
        XposedBridge.hookAllMethods(Activity.class, "requestPermissions", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length < 2 || !(param.args[0] instanceof String[])) return;
                String[] perms = (String[]) param.args[0];
                int reqCode = (Integer) param.args[1];
                boolean allSpoofed = perms.length > 0;
                for (String p : perms) {
                    if (modeFor(modes, p) < 1) {
                        allSpoofed = false;
                        break;
                    }
                }
                if (allSpoofed) {
                    int[] results = new int[perms.length];
                    for (int i = 0; i < perms.length; i++) {
                        results[i] = PackageManager.PERMISSION_GRANTED;
                    }
                    Activity act = (Activity) param.thisObject;
                    act.onRequestPermissionsResult(reqCode, perms, results);
                    param.setResult(null);
                }
            }
        });
    }

    private static void hookBlankProviders(Map<String, Integer> modes) {
        XposedBridge.hookAllMethods(ContentResolver.class, "query", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length == 0 || !(param.args[0] instanceof Uri)) return;
                String auth = ((Uri) param.args[0]).getAuthority();
                if (auth == null) return;
                boolean blank = false;
                if (auth.contains("contacts") && modeFor(modes, "android.permission.READ_CONTACTS") == 2) {
                    blank = true;
                } else if (auth.equals("call_log") && modeFor(modes, "android.permission.READ_CALL_LOG") == 2) {
                    blank = true;
                } else if ((auth.equals("sms") || auth.equals("mms") || auth.equals("mms-sms"))
                        && modeFor(modes, "android.permission.READ_SMS") == 2) {
                    blank = true;
                } else if (auth.contains("calendar") && modeFor(modes, "android.permission.READ_CALENDAR") == 2) {
                    blank = true;
                } else if (auth.equals("media") && (modeFor(modes, "android.permission.READ_EXTERNAL_STORAGE") == 2
                        || modeFor(modes, "android.permission.READ_MEDIA_IMAGES") == 2
                        || modeFor(modes, "android.permission.READ_MEDIA_VIDEO") == 2
                        || modeFor(modes, "android.permission.READ_MEDIA_AUDIO") == 2)) {
                    blank = true;
                }
                if (blank) {
                    String[] proj = (param.args.length > 1 && param.args[1] instanceof String[])
                            ? (String[]) param.args[1]
                            : new String[]{"_id"};
                    param.setResult(new MatrixCursor(proj));
                }
            }
        });

        boolean blankLoc = modeFor(modes, "android.permission.ACCESS_FINE_LOCATION") == 2
                || modeFor(modes, "android.permission.ACCESS_COARSE_LOCATION") == 2;
        if (blankLoc) {
            XposedBridge.hookAllMethods(LocationManager.class, "getLastKnownLocation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
            XposedBridge.hookAllMethods(LocationManager.class, "requestLocationUpdates", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
        }

        if (modeFor(modes, "android.permission.CAMERA") == 2) {
            XposedBridge.hookAllMethods(CameraManager.class, "getCameraIdList", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(new String[0]);
                }
            });
        }
    }
}

package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import org.json.JSONObject;
import org.lsposed.lspatch.share.Constants;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Coordinates first-launch embedded-data extraction and integrity verification via
 * {@link SelfSlimActivity}, then automatically restarts the app in a fresh process.
 *
 * <p>No slimmed APK is built and no reinstall prompt is shown.
 */
public final class SelfSlimmer {

    private static final String TAG = "LSPatch-DataSetup";

    private SelfSlimmer() {}

    public static void initIfNeeded(Context context) {
        initIfNeeded(context, new JSONObject());
    }

    public static void initIfNeeded(Context context, JSONObject config) {
        try {
            String sourceDir = context.getApplicationInfo() != null ? context.getApplicationInfo().sourceDir : null;
            if (sourceDir == null) return;

            File noBackupMarker = BackupRestorer.noBackupMarkerFile(context, sourceDir);
            if (noBackupMarker.exists()) return;

            long crc = -1L;
            try (ZipFile zf = new ZipFile(sourceDir)) {
                ZipEntry entry = zf.getEntry(Constants.BACKUP_ASSET_PATH);
                if (entry == null) {
                    cleanupLegacySlimApks(context);
                    File parent = noBackupMarker.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try { noBackupMarker.createNewFile(); } catch (Throwable ignored) {}
                    return;
                }
                crc = entry.getCrc();
            }

            if (BackupRestorer.isBackupRestored(context, crc)) {
                cleanupLegacySlimApks(context);
                return;
            }

            final long backupCrc = crc;
            final JSONObject effectiveConfig = config != null ? config : new JSONObject();

            Class<?> actCls = Class.forName("org.lsposed.lspatch.loader.SelfSlimActivity", false,
                    context.getClassLoader());
            Class<?> runnerCls = Class.forName("org.lsposed.lspatch.loader.SelfSlimActivity$Runner", false,
                    context.getClassLoader());
            Object proxy = Proxy.newProxyInstance(
                    context.getClassLoader(),
                    new Class<?>[]{runnerCls},
                    (p, method, args) -> {
                        if ("start".equals(method.getName()) && args != null && args.length == 2) {
                            final Activity activity = (Activity) args[0];
                            final Object cb = args[1];
                            new Thread(() -> runExtractionFlow(activity, effectiveConfig, backupCrc, cb),
                                    "LSPatch-DataSetup").start();
                        }
                        return null;
                    });
            actCls.getField("sRunner").set(null, proxy);

            final AtomicBoolean redirected = new AtomicBoolean(false);
            de.robv.android.xposed.XposedBridge.hookAllMethods(
                    Activity.class,
                    "onCreate",
                    new de.robv.android.xposed.XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Activity act = (Activity) param.thisObject;
                            if (act == null || actCls.isInstance(act)) return;
                            if (!redirected.compareAndSet(false, true)) return;
                            try {
                                actCls.getField("sTargetLauncherClass").set(null, act.getClass().getName());
                                Intent i = new Intent(act, actCls);
                                act.startActivity(i);
                                act.finish();
                            } catch (Throwable t) {
                                Log.w(TAG, "Failed to launch SelfSlimActivity", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "initIfNeeded failed", t);
        }
    }

    private static void runExtractionFlow(
            Activity activity,
            JSONObject config,
            long backupCrc,
            Object cb) {
        cleanupLegacySlimApks(activity);
        boolean ok = BackupRestorer.restoreAndVerify(
                activity,
                config,
                backupCrc,
                new BackupRestorer.ProgressListener() {
                    @Override
                    public void onProgress(int percent, String status) {
                        notifyProgress(cb, percent, status);
                    }

                    @Override
                    public void onStatus(String status) {
                        notifyStatus(cb, status);
                    }
                });

        if (ok) {
            notifyVerificationComplete(cb);
        } else {
            Runnable retry = () -> new Thread(
                    () -> runExtractionFlow(activity, config, backupCrc, cb),
                    "LSPatch-DataSetup-Retry").start();
            notifyExtractionFailed(cb, retry);
        }
    }

    private static void cleanupLegacySlimApks(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences("lspatch_self_slim", Context.MODE_PRIVATE);
            Map<String, ?> all = prefs.getAll();
            if (all.isEmpty()) return;
            SharedPreferences.Editor editor = prefs.edit();
            boolean changed = false;
            for (Map.Entry<String, ?> en : all.entrySet()) {
                if (en.getKey().startsWith("slim_uri_") && en.getValue() instanceof String) {
                    try {
                        Uri uri = Uri.parse((String) en.getValue());
                        if ("content".equals(uri.getScheme())) {
                            context.getContentResolver().delete(uri, null, null);
                        } else if (uri.getPath() != null) {
                            new File(uri.getPath()).delete();
                        }
                    } catch (Throwable ignored) {}
                    editor.remove(en.getKey());
                    changed = true;
                }
            }
            if (changed) editor.apply();
        } catch (Throwable ignored) {}
    }

    private static void notifyProgress(Object cb, int percent, String status) {
        try {
            cb.getClass().getMethod("onProgress", int.class, String.class).invoke(cb, percent, status);
        } catch (Throwable ignored) {}
    }

    private static void notifyStatus(Object cb, String status) {
        try {
            cb.getClass().getMethod("onStatus", String.class).invoke(cb, status);
        } catch (Throwable ignored) {}
    }

    private static void notifyVerificationComplete(Object cb) {
        try {
            cb.getClass().getMethod("onVerificationComplete").invoke(cb);
        } catch (Throwable ignored) {
            notifyFinished(cb);
        }
    }

    private static void notifyExtractionFailed(Object cb, Runnable onRetry) {
        try {
            cb.getClass().getMethod("onExtractionFailed", Runnable.class).invoke(cb, onRetry);
        } catch (Throwable ignored) {
            notifyFinished(cb);
        }
    }

    private static void notifyFinished(Object cb) {
        try {
            cb.getClass().getMethod("onFinished").invoke(cb);
        } catch (Throwable ignored) {}
    }
}

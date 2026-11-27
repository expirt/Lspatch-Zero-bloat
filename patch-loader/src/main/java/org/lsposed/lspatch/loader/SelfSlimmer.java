package org.lsposed.lspatch.loader;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.StatFs;
import android.util.Log;

import com.android.tools.build.apkzlib.sign.SigningExtension;
import com.android.tools.build.apkzlib.sign.SigningOptions;
import com.android.tools.build.apkzlib.zip.StoredEntry;
import com.android.tools.build.apkzlib.zip.ZFile;
import com.android.tools.build.apkzlib.zip.ZFileOptions;

import org.lsposed.lspatch.share.Constants;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Rebuilds and re-signs an embedded-data patched APK without assets/lspatch/backup.zip
 * after first-launch extraction, then triggers a visible PackageInstaller.Session self-update.
 */
public final class SelfSlimmer {

    private static final String TAG = "LSPatch-SelfSlim";
    private static final String STAGING_FILE = "lspatch_slim_staging.apk.tmp";
    private static final long MIN_EXTRA_FREE_BYTES = 50L * 1024L * 1024L;

    private SelfSlimmer() {}

    public static void initIfNeeded(Context context) {
        try {
            String sourceDir = context.getApplicationInfo().sourceDir;
            if (sourceDir == null) return;

            long crc = -1L;
            try (ZipFile zf = new ZipFile(sourceDir)) {
                ZipEntry entry = zf.getEntry(Constants.BACKUP_ASSET_PATH);
                if (entry == null) return;
                crc = entry.getCrc();
            }

            File lspatchDir = new File(context.getNoBackupFilesDir(), "lspatch");
            lspatchDir.mkdirs();
            File doneMarker = new File(lspatchDir, "self_slim_done_" + crc);
            File failedMarker = new File(lspatchDir, "self_slim_failed_" + crc);
            if (doneMarker.exists() || failedMarker.exists()) {
                return;
            }

            final long backupCrc = crc;
            Class<?> actCls = Class.forName("org.lsposed.lspatch.loader.SelfSlimActivity", false,
                    context.getClassLoader());
            Class<?> runnerCls = Class.forName("org.lsposed.lspatch.loader.SelfSlimActivity$Runner", false,
                    context.getClassLoader());
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    context.getClassLoader(),
                    new Class<?>[]{runnerCls},
                    (p, method, args) -> {
                        if ("start".equals(method.getName()) && args != null && args.length == 2) {
                            final android.app.Activity activity = (android.app.Activity) args[0];
                            final Object cb = args[1];
                            new Thread(() -> runSelfSlim(activity, backupCrc, lspatchDir, doneMarker, failedMarker, cb),
                                    "LSPatch-SelfSlim").start();
                        }
                        return null;
                    });
            actCls.getField("sRunner").set(null, proxy);
        } catch (Throwable t) {
            Log.w(TAG, "initIfNeeded failed", t);
        }
    }

    private static void notifyStatus(Object cb, String msg) {
        try {
            cb.getClass().getMethod("onStatus", String.class).invoke(cb, msg);
        } catch (Throwable ignored) {}
    }

    private static void notifyFinished(Object cb) {
        try {
            cb.getClass().getMethod("onFinished").invoke(cb);
        } catch (Throwable ignored) {}
    }

    private static void runSelfSlim(
            android.app.Activity activity,
            long backupCrc,
            File lspatchDir,
            File doneMarker,
            File failedMarker,
            Object callback) {
        File staging = new File(activity.getCacheDir(), STAGING_FILE);
        if (staging.exists()) {
            staging.delete();
        }

        try {
            // 1. Split-APK check
            String[] splits = activity.getApplicationInfo().splitSourceDirs;
            if (splits != null && splits.length > 0) {
                Log.w(TAG, "Self-slim skipped: split APK installs are not supported");
                failedMarker.createNewFile();
                notifyFinished(callback);
                return;
            }

            File sourceApk = new File(activity.getApplicationInfo().sourceDir);
            long bloatedSize = sourceApk.length();
            Log.i(TAG, "Installed bloated APK size: " + bloatedSize + " bytes (crc=" + backupCrc + ")");

            // 2. Free space check
            StatFs statFs = new StatFs(activity.getCacheDir().getAbsolutePath());
            long avail = statFs.getAvailableBytes();
            if (avail < bloatedSize + MIN_EXTRA_FREE_BYTES) {
                Log.w(TAG, "Insufficient free space for self-slim: avail=" + avail + ", need=" + (bloatedSize + MIN_EXTRA_FREE_BYTES));
                failedMarker.createNewFile();
                notifyFinished(callback);
                return;
            }

            notifyStatus(callback, "Slimming APK (removing embedded data)…");

            // 3. Rebuild & re-sign using apkzlib (same mechanism as ApkPatcher)
            ZFileOptions opts = new ZFileOptions();
            opts.setNoTimestamps(true);
            opts.setAutoSortFiles(true);

            try (ZFile dst = ZFile.openReadWrite(staging, opts);
                 ZFile src = ZFile.openReadOnly(sourceApk)) {
                registerSigner(activity, dst);

                for (StoredEntry entry : src.entries()) {
                    String name = entry.getCentralDirectoryHeader().getName();
                    if (Constants.BACKUP_ASSET_PATH.equals(name)) continue;
                    if (name.startsWith("META-INF/")) continue;
                    try (InputStream is = entry.open()) {
                        dst.add(name, is, entry.getCentralDirectoryHeader().getCompressionInfoWithWait().getMethod()
                                == com.android.tools.build.apkzlib.zip.CompressionMethod.DEFLATE);
                    }
                }
                dst.realign();
            }

            long slimmedSize = staging.length();
            Log.i(TAG, "Slimmed APK size: " + slimmedSize + " bytes (saved " + (bloatedSize - slimmedSize) + " bytes)");
            notifyStatus(callback, "Requesting update install (" + (slimmedSize / (1024 * 1024)) + " MB)…");

            // 4. Trigger visible PackageInstaller.Session self-update
            activity.runOnUiThread(() -> {
                try {
                    Runnable action = () -> commitInstallSession(activity, staging, doneMarker, failedMarker, callback);
                    activity.getClass().getMethod("requestInstallPermissionAndRun", Runnable.class).invoke(activity, action);
                } catch (Throwable t) {
                    commitInstallSession(activity, staging, doneMarker, failedMarker, callback);
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Self-slim failed; keeping app intact", t);
            staging.delete();
            try { failedMarker.createNewFile(); } catch (Throwable ignored) {}
            notifyFinished(callback);
        }
    }

    private static void registerSigner(Context context, ZFile dst) throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        char[] pass = "123456".toCharArray();
        try (InputStream is = context.getAssets().open("lspatch/keystore.bks")) {
            ks.load(is, pass);
        }
        String alias = ks.aliases().nextElement();
        PrivateKey key = (PrivateKey) ks.getKey(alias, pass);
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        SigningOptions signingOptions = SigningOptions.builder()
                .setMinSdkVersion(24)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setCertificates(cert)
                .setKey(key)
                .build();
        new SigningExtension(signingOptions).register(dst);
    }

    private static void commitInstallSession(
            android.app.Activity activity,
            File staging,
            File doneMarker,
            File failedMarker,
            Object callback) {
        new Thread(() -> {
            try {
                PackageInstaller pi = activity.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(activity.getPackageName());

                int sessionId = pi.createSession(params);
                String action = activity.getPackageName() + ".LSPATCH_SELF_SLIM_STATUS";

                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context ctx, Intent intent) {
                        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                            Intent confirmIntent = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                            if (confirmIntent != null) {
                                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                activity.startActivity(confirmIntent);
                            }
                            return;
                        }
                        try { activity.unregisterReceiver(this); } catch (Throwable ignored) {}
                        staging.delete();
                        if (status == PackageInstaller.STATUS_SUCCESS) {
                            try { doneMarker.createNewFile(); } catch (Throwable ignored) {}
                            Log.i(TAG, "Self-slim update succeeded");
                        } else {
                            try { failedMarker.createNewFile(); } catch (Throwable ignored) {}
                            Log.w(TAG, "Self-slim install failed/cancelled: status=" + status);
                        }
                        notifyFinished(callback);
                    }
                };

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    activity.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
                } else {
                    activity.registerReceiver(receiver, new IntentFilter(action));
                }

                try (PackageInstaller.Session session = pi.openSession(sessionId);
                     OutputStream out = session.openWrite("base.apk", 0, staging.length());
                     InputStream in = new FileInputStream(staging)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    session.fsync(out);
                }

                int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        ? PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                PendingIntent piIntent = PendingIntent.getBroadcast(
                        activity, sessionId, new Intent(action), flags);
                pi.openSession(sessionId).commit(piIntent.getIntentSender());
            } catch (Throwable t) {
                Log.e(TAG, "PackageInstaller commit failed", t);
                staging.delete();
                try { failedMarker.createNewFile(); } catch (Throwable ignored) {}
                notifyFinished(callback);
            }
        }, "LSPatch-SelfSlim-Install").start();
    }
}

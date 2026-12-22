package org.lsposed.lspatch.loader;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

import org.lsposed.lspatch.share.Constants;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Coordinates first-launch embedded-data extraction UI (SelfSlimActivity),
 * shows "Extraction succeeded" with an OK button, and prompts to install the slimmed APK.
 */
public final class SelfSlimmer {

    private static final String TAG = "LSPatch-SelfSlim";
    private static final String STAGING_FILE = "lspatch_slim_staging.apk";

    private SelfSlimmer() {}

    public static void initIfNeeded(Context context) {
        try {
            String sourceDir = context.getApplicationInfo().sourceDir;
            if (sourceDir == null) return;

            File noBackupMarker = BackupRestorer.noBackupMarkerFile(context, sourceDir);
            if (noBackupMarker.exists()) return;

            long crc = -1L;
            try (ZipFile zf = new ZipFile(sourceDir)) {
                ZipEntry entry = zf.getEntry(Constants.BACKUP_ASSET_PATH);
                if (entry == null) {
                    cleanupDownloadedSlimApks(context);
                    File parent = noBackupMarker.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try { noBackupMarker.createNewFile(); } catch (Throwable ignored) {}
                    return;
                }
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
            Object proxy = Proxy.newProxyInstance(
                    context.getClassLoader(),
                    new Class<?>[]{runnerCls},
                    (p, method, args) -> {
                        if ("start".equals(method.getName()) && args != null && args.length == 2) {
                            final Activity activity = (Activity) args[0];
                            final Object cb = args[1];
                            new Thread(() -> runFlow(activity, backupCrc, doneMarker, failedMarker, cb),
                                    "LSPatch-SelfSlim").start();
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

    private static void cleanupDownloadedSlimApks(Context context) {
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences("lspatch_self_slim", Context.MODE_PRIVATE);
            Map<String, ?> all = prefs.getAll();
            if (all.isEmpty()) return;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            boolean changed = false;
            for (Map.Entry<String, ?> en : all.entrySet()) {
                if (en.getKey().startsWith("slim_uri_") && en.getValue() instanceof String) {
                    try {
                        android.net.Uri uri = android.net.Uri.parse((String) en.getValue());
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

    private static void runFlow(
            Activity activity,
            long backupCrc,
            File doneMarker,
            File failedMarker,
            Object cb) {
        android.content.SharedPreferences prefs = activity.getSharedPreferences("lspatch_self_slim", Context.MODE_PRIVATE);
        String savedUriStr = prefs.getString("slim_uri_" + backupCrc, null);
        String dlName = "lspatch_slim_" + activity.getPackageName() + ".apk";

        java.util.function.Consumer<android.net.Uri> openInstallerChooser = (apkUri) -> {
            try {
                if ("file".equals(apkUri.getScheme())) {
                    android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
                }
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(Intent.createChooser(intent, "Choose Package Installer"));
            } catch (Throwable t) {
                Log.e(TAG, "Failed to open package installer chooser", t);
                notifyFinished(cb);
            }
        };

        if (savedUriStr != null) {
            android.net.Uri existingUri = android.net.Uri.parse(savedUriStr);
            Runnable onInstall = () -> {
                Runnable launch = () -> openInstallerChooser.accept(existingUri);
                try {
                    activity.getClass().getMethod("requestInstallPermissionAndRun", Runnable.class)
                            .invoke(activity, launch);
                } catch (Throwable t) {
                    launch.run();
                }
            };
            Runnable onSkip = () -> {
                prefs.edit().remove("slim_uri_" + backupCrc).apply();
                try {
                    if ("content".equals(existingUri.getScheme())) {
                        activity.getContentResolver().delete(existingUri, null, null);
                    } else if (existingUri.getPath() != null) {
                        new File(existingUri.getPath()).delete();
                    }
                } catch (Throwable ignored) {}
                try { doneMarker.createNewFile(); } catch (Throwable ignored) {}
                notifyFinished(cb);
            };
            notifyPromptRetryInstall(cb, onInstall, onSkip);
            return;
        }

        File tempStaging = new File(activity.getCacheDir(), STAGING_FILE);
        try {
            File sourceApk = new File(activity.getApplicationInfo().sourceDir);
            notifyProgress(cb, 10, "Preparing slim APK…");

            try (ZipFile src = new ZipFile(sourceApk)) {
                writeSignedSlimApk(src, tempStaging, cb);
            }

            android.net.Uri downloadUri = saveToDownloads(activity, tempStaging, dlName);
            tempStaging.delete();
            prefs.edit().putString("slim_uri_" + backupCrc, downloadUri.toString()).apply();

            Runnable onInstall = () -> {
                Runnable launch = () -> openInstallerChooser.accept(downloadUri);
                try {
                    activity.getClass().getMethod("requestInstallPermissionAndRun", Runnable.class)
                            .invoke(activity, launch);
                } catch (Throwable t) {
                    launch.run();
                }
            };
            notifyExtractionComplete(cb, onInstall);
        } catch (Throwable t) {
            Log.e(TAG, "Self-slim preparation failed", t);
            tempStaging.delete();
            try { failedMarker.createNewFile(); } catch (Throwable ignored) {}
            notifyFinished(cb);
        }
    }

    private static void commitInstall(
            Activity activity,
            File staging,
            File doneMarker,
            File failedMarker,
            Object cb) {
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
                        } else {
                            try { failedMarker.createNewFile(); } catch (Throwable ignored) {}
                        }
                        notifyFinished(cb);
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
                notifyFinished(cb);
            }
        }, "LSPatch-SelfSlim-Install").start();
    }

    private static void notifyProgress(Object cb, int percent, String status) {
        try {
            cb.getClass().getMethod("onProgress", int.class, String.class).invoke(cb, percent, status);
        } catch (Throwable ignored) {}
    }

    private static void notifyExtractionComplete(Object cb, Runnable onOk) {
        try {
            cb.getClass().getMethod("onExtractionComplete", Runnable.class).invoke(cb, onOk);
        } catch (Throwable ignored) {
            notifyFinished(cb);
        }
    }

    private static void notifyPromptRetryInstall(Object cb, Runnable onInstall, Runnable onSkip) {
        try {
            cb.getClass().getMethod("onPromptRetryInstall", Runnable.class, Runnable.class)
                    .invoke(cb, onInstall, onSkip);
        } catch (Throwable ignored) {
            notifyFinished(cb);
        }
    }

    private static void notifyFinished(Object cb) {
        try {
            cb.getClass().getMethod("onFinished").invoke(cb);
        } catch (Throwable ignored) {}
    }

    private static android.net.Uri saveToDownloads(Activity activity, File srcFile, String fileName) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
            values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
            android.content.ContentResolver cr = activity.getContentResolver();
            android.net.Uri uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new java.io.IOException("Failed to create Download entry");
            try (OutputStream out = cr.openOutputStream(uri);
                 InputStream in = new BufferedInputStream(new FileInputStream(srcFile))) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            return uri;
        } else {
            File dlDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
            dlDir.mkdirs();
            File outFile = new File(dlDir, fileName);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile));
                 InputStream in = new BufferedInputStream(new FileInputStream(srcFile))) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            return android.net.Uri.fromFile(outFile);
        }
    }

    private static void writeSignedSlimApk(ZipFile src, File staging, Object cb) throws Exception {
        Map<String, String> entryDigests = new LinkedHashMap<>();
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        Base64.Encoder b64 = Base64.getEncoder();

        final long[] written = {0L};
        OutputStream countingOut = new OutputStream() {
            private final OutputStream out = new BufferedOutputStream(new FileOutputStream(staging));
            @Override public void write(int b) throws java.io.IOException { out.write(b); written[0]++; }
            @Override public void write(byte[] b, int off, int len) throws java.io.IOException { out.write(b, off, len); written[0] += len; }
            @Override public void flush() throws java.io.IOException { out.flush(); }
            @Override public void close() throws java.io.IOException { out.close(); }
        };

        try (ZipOutputStream zos = new ZipOutputStream(countingOut)) {
            int total = Math.max(1, src.size());
            int idx = 0;
            byte[] buf = new byte[64 * 1024];
            Enumeration<? extends ZipEntry> entries = src.entries();
            while (entries.hasMoreElements()) {
                idx++;
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (Constants.BACKUP_ASSET_PATH.equals(name)
                        || "assets/lspatch/slim_key.pk8".equals(name)
                        || "assets/lspatch/slim_cert.der".equals(name)) continue;
                if (name.startsWith("META-INF/") && (name.equals("META-INF/MANIFEST.MF")
                        || name.endsWith(".SF") || name.endsWith(".RSA")
                        || name.endsWith(".DSA") || name.endsWith(".EC"))) {
                    continue;
                }

                ZipEntry outEntry = new ZipEntry(name);
                if (e.getMethod() == ZipEntry.STORED) {
                    zos.flush();
                    int nameLen = name.getBytes(StandardCharsets.UTF_8).length;
                    int mod = (int) ((written[0] + 30 + nameLen) % 4096);
                    if (mod != 0) {
                        outEntry.setExtra(new byte[4096 - mod]);
                    }
                    outEntry.setMethod(ZipEntry.STORED);
                    outEntry.setSize(e.getSize());
                    outEntry.setCompressedSize(e.getCompressedSize());
                    outEntry.setCrc(e.getCrc());
                }
                zos.putNextEntry(outEntry);
                if (!e.isDirectory()) {
                    sha256.reset();
                    try (InputStream is = new BufferedInputStream(src.getInputStream(e))) {
                        int n;
                        while ((n = is.read(buf)) > 0) {
                            zos.write(buf, 0, n);
                            sha256.update(buf, 0, n);
                        }
                    }
                    entryDigests.put(name, b64.encodeToString(sha256.digest()));
                }
                zos.closeEntry();
                if (idx % 10 == 0 || idx == total) {
                    notifyProgress(cb, 10 + (idx * 80) / total, "Preparing slim APK…");
                }
            }

            notifyProgress(cb, 92, "Signing slim APK…");
            StringBuilder mf = new StringBuilder();
            mf.append("Manifest-Version: 1.0\r\nCreated-By: LSPatch SelfSlimmer\r\n\r\n");
            for (Map.Entry<String, String> en : entryDigests.entrySet()) {
                mf.append("Name: ").append(en.getKey()).append("\r\n");
                mf.append("SHA-256-Digest: ").append(en.getValue()).append("\r\n\r\n");
            }
            byte[] mfBytes = mf.toString().getBytes(StandardCharsets.UTF_8);

            sha256.reset();
            String mfDigest = b64.encodeToString(sha256.digest(mfBytes));
            StringBuilder sf = new StringBuilder();
            sf.append("Signature-Version: 1.0\r\n");
            sf.append("SHA-256-Digest-Manifest: ").append(mfDigest).append("\r\n");
            sf.append("Created-By: LSPatch SelfSlimmer\r\n\r\n");
            for (Map.Entry<String, String> en : entryDigests.entrySet()) {
                String section = "Name: " + en.getKey() + "\r\nSHA-256-Digest: " + en.getValue() + "\r\n\r\n";
                sha256.reset();
                String secDigest = b64.encodeToString(sha256.digest(section.getBytes(StandardCharsets.UTF_8)));
                sf.append("Name: ").append(en.getKey()).append("\r\n");
                sf.append("SHA-256-Digest: ").append(secDigest).append("\r\n\r\n");
            }
            byte[] sfBytes = sf.toString().getBytes(StandardCharsets.UTF_8);

            byte[] rsaBytes = createPkcs7Signature(src, sfBytes);

            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write(mfBytes);
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("META-INF/CERT.SF"));
            zos.write(sfBytes);
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("META-INF/CERT.RSA"));
            zos.write(rsaBytes);
            zos.closeEntry();
            notifyProgress(cb, 98, "Finalizing…");
        }
    }

    private static byte[] readZipBytes(ZipFile zf, String name) {
        try {
            ZipEntry e = zf.getEntry(name);
            if (e == null) return null;
            try (InputStream is = zf.getInputStream(e)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                return bos.toByteArray();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] createPkcs7Signature(ZipFile src, byte[] data) throws Exception {
        PrivateKey priv = null;
        byte[] certDer = null;
        byte[] issuerName = null;
        byte[] serial = null;

        byte[] keyBytes = readZipBytes(src, "assets/lspatch/slim_key.pk8");
        byte[] certBytes = readZipBytes(src, "assets/lspatch/slim_cert.der");
        if (keyBytes != null && certBytes != null) {
            try {
                java.security.spec.PKCS8EncodedKeySpec keySpec = new java.security.spec.PKCS8EncodedKeySpec(keyBytes);
                try {
                    priv = java.security.KeyFactory.getInstance("RSA").generatePrivate(keySpec);
                } catch (Exception e) {
                    priv = java.security.KeyFactory.getInstance("EC").generatePrivate(keySpec);
                }
                java.security.cert.X509Certificate cert = (java.security.cert.X509Certificate)
                        java.security.cert.CertificateFactory.getInstance("X.509")
                                .generateCertificate(new java.io.ByteArrayInputStream(certBytes));
                certDer = cert.getEncoded();
                issuerName = cert.getIssuerX500Principal().getEncoded();
                serial = derTag(0x02, cert.getSerialNumber().toByteArray());
            } catch (Throwable t) {
                Log.w(TAG, "Failed to load embedded slim key/cert, falling back", t);
                priv = null;
            }
        }

        if (priv == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            KeyPair kp = kpg.generateKeyPair();
            priv = kp.getPrivate();
            certDer = createSelfSignedCert(kp);
            issuerName = derSeq(derSet(derSeq(derOid(new int[]{2, 5, 4, 3}), derUtf8("LSPatch"))));
            serial = derInt(1);
        }

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(priv);
        sig.update(data);
        byte[] sigBytes = sig.sign();

        // OIDs
        byte[] oidData = derOid(new int[]{1, 2, 840, 113549, 1, 7, 1});
        byte[] oidSignedData = derOid(new int[]{1, 2, 840, 113549, 1, 7, 2});
        byte[] oidSha256 = derOid(new int[]{2, 16, 840, 1, 101, 3, 4, 2, 1});
        byte[] oidRsa = derOid(new int[]{1, 2, 840, 113549, 1, 1, 1});

        byte[] sha256AlgId = derSeq(oidSha256, new byte[]{0x05, 0x00});
        byte[] rsaAlgId = derSeq(oidRsa, new byte[]{0x05, 0x00});

        byte[] issuerAndSerial = derSeq(issuerName, serial);

        byte[] signerInfo = derSeq(
                derInt(1),
                issuerAndSerial,
                sha256AlgId,
                rsaAlgId,
                derOctet(sigBytes)
        );

        byte[] signedData = derSeq(
                derInt(1),
                derSet(sha256AlgId),
                derSeq(oidData),
                derExplicit(0, certDer),
                derSet(signerInfo)
        );

        return derSeq(oidSignedData, derExplicit(0, signedData));
    }

    private static byte[] createSelfSignedCert(KeyPair kp) throws Exception {
        byte[] oidSha256WithRsa = derOid(new int[]{1, 2, 840, 113549, 1, 1, 11});
        byte[] sigAlgId = derSeq(oidSha256WithRsa, new byte[]{0x05, 0x00});
        byte[] name = derSeq(derSet(derSeq(derOid(new int[]{2, 5, 4, 3}), derUtf8("LSPatch"))));
        byte[] validity = derSeq(derUtc("240101000000Z"), derUtc("490101000000Z"));
        byte[] tbs = derSeq(
                derExplicit(0, derInt(2)),
                derInt(1),
                sigAlgId,
                name,
                validity,
                name,
                kp.getPublic().getEncoded()
        );
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] certSig = sig.sign();
        return derSeq(tbs, sigAlgId, derBitString(certSig));
    }

    private static byte[] derSeq(byte[]... items) { return derTag(0x30, items); }
    private static byte[] derSet(byte[]... items) { return derTag(0x31, items); }
    private static byte[] derExplicit(int tag, byte[] content) { return derTag(0xA0 | tag, content); }
    private static byte[] derOctet(byte[] b) { return derTag(0x04, b); }
    private static byte[] derUtf8(String s) { return derTag(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtc(String s) { return derTag(0x17, s.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derInt(int v) { return derTag(0x02, new byte[]{(byte) v}); }
    private static byte[] derBitString(byte[] b) {
        byte[] out = new byte[b.length + 1];
        out[0] = 0;
        System.arraycopy(b, 0, out, 1, b.length);
        return derTag(0x03, out);
    }

    private static byte[] derOid(int[] oid) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(oid[0] * 40 + oid[1]);
        for (int i = 2; i < oid.length; i++) {
            int v = oid[i];
            if (v < 128) {
                bos.write(v);
            } else {
                byte[] tmp = new byte[5];
                int k = 4;
                tmp[k--] = (byte) (v & 0x7F);
                while ((v >>>= 7) > 0) {
                    tmp[k--] = (byte) ((v & 0x7F) | 0x80);
                }
                bos.write(tmp, k + 1, 4 - k);
            }
        }
        return derTag(0x06, bos.toByteArray());
    }

    private static byte[] derTag(int tag, byte[]... items) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] item : items) content.write(item, 0, item.length);
        byte[] body = content.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = body.length;
        if (len < 128) {
            out.write(len);
        } else {
            int n = len <= 0xFF ? 1 : (len <= 0xFFFF ? 2 : (len <= 0xFFFFFF ? 3 : 4));
            out.write(0x80 | n);
            for (int i = n - 1; i >= 0; i--) out.write((len >>> (i * 8)) & 0xFF);
        }
        out.write(body, 0, body.length);
        return out.toByteArray();
    }
}

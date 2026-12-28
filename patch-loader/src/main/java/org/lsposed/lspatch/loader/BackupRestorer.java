package org.lsposed.lspatch.loader;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import org.json.JSONObject;
import org.lsposed.lspatch.share.Constants;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Unpacks and verifies an embedded backup archive ({@code assets/lspatch/backup.zip})
 * once on first launch of an Integrated patched APK.
 *
 * <p>Uses per-file atomic temp writes, full post-extraction size + CRC32 verification,
 * and an atomic completion marker so any interrupted extraction safely retries next launch.
 */
public final class BackupRestorer {

    private static final String TAG = "LSPatch-Backup";
    private static final String TMP_SUFFIX = ".lsp_tmp";

    public interface ProgressListener {
        void onProgress(int percent, String status);
        void onStatus(String status);
    }

    private static final class ExpectedFile {
        final File file;
        final long size;
        final long crc;

        ExpectedFile(File file, long size, long crc) {
            this.file = file;
            this.size = size;
            this.crc = crc;
        }
    }

    private BackupRestorer() {}

    static File noBackupMarkerFile(Context context, String sourceDir) {
        File apk = new File(sourceDir);
        File lspatchDir = new File(context.getNoBackupFilesDir(), "lspatch");
        return new File(lspatchDir, "no_backup_" + apk.lastModified() + "_" + apk.length());
    }

    static File doneMarkerFile(Context context, long backupCrc) {
        File lspatchDir = new File(context.getNoBackupFilesDir(), "lspatch");
        return new File(lspatchDir, "backup_restored_" + backupCrc);
    }

    public static boolean isBackupRestored(Context context, long backupCrc) {
        if (context == null) return false;
        return doneMarkerFile(context, backupCrc).exists();
    }

    /**
     * Backwards-compatible synchronous entry point (no UI callback).
     */
    public static void restoreEmbeddedBackupIfNeeded(Context context, JSONObject config) {
        if (context == null || config == null) return;
        String sourceDir = context.getApplicationInfo() != null ? context.getApplicationInfo().sourceDir : null;
        if (sourceDir == null) return;
        File noBackupMarker = noBackupMarkerFile(context, sourceDir);
        if (noBackupMarker.exists()) return;

        long backupCrc = -1L;
        try (ZipFile apkZip = new ZipFile(sourceDir)) {
            ZipEntry entry = apkZip.getEntry(Constants.BACKUP_ASSET_PATH);
            if (entry == null) {
                markNoBackup(noBackupMarker);
                return;
            }
            backupCrc = entry.getCrc();
        } catch (Throwable t) {
            Log.e(TAG, "Failed to inspect backup entry", t);
            return;
        }
        if (isBackupRestored(context, backupCrc)) return;
        restoreAndVerify(context, config, backupCrc, null);
    }

    /**
     * Extracts {@code assets/lspatch/backup.zip}, verifies every extracted file's existence,
     * length, and CRC32 against what was extracted, and writes an atomic completion marker
     * only when verification fully passes.
     *
     * @return {@code true} if extraction and verification succeeded (or was already verified).
     */
    public static boolean restoreAndVerify(
            Context context,
            JSONObject config,
            long expectedBackupCrc,
            ProgressListener listener) {
        if (context == null) return false;
        String sourceDir = context.getApplicationInfo() != null ? context.getApplicationInfo().sourceDir : null;
        if (sourceDir == null) return false;

        File lspatchDir = new File(context.getNoBackupFilesDir(), "lspatch");
        if (!lspatchDir.exists()) lspatchDir.mkdirs();

        File doneMarker = doneMarkerFile(context, expectedBackupCrc);
        if (doneMarker.exists()) {
            notifyProgress(listener, 100, "Data already verified");
            return true;
        }

        File restoringMarker = new File(lspatchDir, "backup_restoring_" + expectedBackupCrc + ".tmp");
        try {
            restoringMarker.createNewFile();
        } catch (Throwable ignored) {}

        try (ZipFile apkZip = new ZipFile(sourceDir)) {
            ZipEntry backupEntry = apkZip.getEntry(Constants.BACKUP_ASSET_PATH);
            if (backupEntry == null) {
                markNoBackup(noBackupMarkerFile(context, sourceDir));
                restoringMarker.delete();
                return true;
            }

            long actualBackupCrc = backupEntry.getCrc();
            if (expectedBackupCrc != -1L && actualBackupCrc != expectedBackupCrc) {
                Log.w(TAG, "Backup entry CRC mismatch: expected=" + expectedBackupCrc + " actual=" + actualBackupCrc);
                return false;
            }

            notifyProgress(listener, 2, "Preparing app data…");
            Log.i(TAG, "Extracting embedded backup archive (crc=" + actualBackupCrc + ")...");

            File dataDir = new File(context.getApplicationInfo().dataDir);
            boolean srEnabled = config != null && config.optBoolean("storageRedirectEnabled", false);
            String containerTpl = config != null ? config.optString("containerPath", "Containers/{pkg}") : "Containers/{pkg}";
            if (containerTpl.isEmpty()) containerTpl = "Containers/{pkg}";
            String resolvedContainer = containerTpl.replace("{pkg}", context.getPackageName());
            File containerRoot = resolvedContainer.startsWith("/")
                    ? new File(resolvedContainer)
                    : new File(Environment.getExternalStorageDirectory(), resolvedContainer);

            File internalTarget = srEnabled ? new File(containerRoot, "internal") : dataDir;
            File externalTarget = srEnabled
                    ? new File(containerRoot, "external/Android/data/" + context.getPackageName())
                    : context.getExternalFilesDir(null) != null
                            ? context.getExternalFilesDir(null).getParentFile()
                            : null;

            String internalCanonical = internalTarget.getCanonicalPath() + File.separator;
            String externalCanonical = externalTarget != null ? externalTarget.getCanonicalPath() + File.separator : null;

            // Count entries first so progress bar moves accurately during extraction & verification
            int totalFiles = 0;
            try (InputStream countIn = new BufferedInputStream(apkZip.getInputStream(backupEntry));
                 ZipInputStream countZis = new ZipInputStream(countIn)) {
                ZipEntry ze;
                while ((ze = countZis.getNextEntry()) != null) {
                    if (!ze.isDirectory() && isRestorableEntry(ze.getName(), externalTarget != null)) {
                        totalFiles++;
                    }
                    countZis.closeEntry();
                }
            }

            List<ExpectedFile> expectedFiles = new ArrayList<>(Math.max(16, totalFiles));
            byte[] buf = new byte[32 * 1024];
            CRC32 crc = new CRC32();
            long totalBytes = 0L;
            int extracted = 0;

            try (InputStream is = new BufferedInputStream(apkZip.getInputStream(backupEntry));
                 ZipInputStream zis = new ZipInputStream(is)) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    String name = ze.getName();
                    if (!isRestorableEntry(name, externalTarget != null)) {
                        zis.closeEntry();
                        continue;
                    }
                    File outFile = resolveTargetFile(name, internalTarget, externalTarget);
                    String rootCanonical = name.startsWith("internal/") ? internalCanonical : externalCanonical;
                    if (outFile == null || rootCanonical == null) {
                        zis.closeEntry();
                        continue;
                    }
                    if (!outFile.getCanonicalPath().startsWith(rootCanonical)) {
                        zis.closeEntry();
                        continue;
                    }
                    if (ze.isDirectory()) {
                        outFile.mkdirs();
                    } else {
                        File parent = outFile.getParentFile();
                        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                            throw new IllegalStateException("Failed to create directory: " + parent);
                        }
                        File tmpFile = new File(parent, outFile.getName() + TMP_SUFFIX);
                        if (tmpFile.exists()) tmpFile.delete();

                        crc.reset();
                        long written = 0L;
                        try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                            int r;
                            while ((r = zis.read(buf)) != -1) {
                                fos.write(buf, 0, r);
                                crc.update(buf, 0, r);
                                written += r;
                            }
                            fos.flush();
                            try { fos.getFD().sync(); } catch (Throwable ignored) {}
                        } catch (Throwable writeErr) {
                            tmpFile.delete();
                            throw writeErr;
                        }

                        if (outFile.exists() && !outFile.delete()) {
                            Log.w(TAG, "Could not delete existing file before replace: " + outFile);
                        }
                        if (!tmpFile.renameTo(outFile)) {
                            tmpFile.delete();
                            throw new IllegalStateException("Failed to move temp file into place: " + outFile);
                        }

                        long expectedCrc = crc.getValue();
                        expectedFiles.add(new ExpectedFile(outFile, written, expectedCrc));
                        totalBytes += written;
                        extracted++;

                        int pct = totalFiles > 0 ? 5 + (int) ((extracted * 65L) / totalFiles) : 50;
                        if (extracted == 1 || extracted == totalFiles || extracted % 10 == 0) {
                            notifyProgress(listener, pct,
                                    "Extracting app data… (" + extracted + "/" + Math.max(extracted, totalFiles) + ")");
                        }
                    }
                    zis.closeEntry();
                }
            }

            if (totalFiles > 0 && extracted != totalFiles) {
                Log.e(TAG, "Extraction count mismatch: expected=" + totalFiles + " extracted=" + extracted);
                return false;
            }

            // Verification pass: confirm every extracted file exists, matches size, and matches CRC32 on disk
            int verifyTotal = expectedFiles.size();
            notifyProgress(listener, 72, "Verifying extracted data… (0/" + verifyTotal + ")");
            for (int i = 0; i < verifyTotal; i++) {
                ExpectedFile ef = expectedFiles.get(i);
                if (!ef.file.exists() || !ef.file.isFile()) {
                    Log.e(TAG, "Verification failed: missing file " + ef.file.getAbsolutePath());
                    return false;
                }
                long diskLen = ef.file.length();
                if (diskLen != ef.size) {
                    Log.e(TAG, "Verification failed: size mismatch for " + ef.file.getAbsolutePath()
                            + " expected=" + ef.size + " actual=" + diskLen);
                    return false;
                }
                crc.reset();
                try (InputStream fis = new BufferedInputStream(new FileInputStream(ef.file))) {
                    int r;
                    while ((r = fis.read(buf)) != -1) {
                        crc.update(buf, 0, r);
                    }
                }
                long diskCrc = crc.getValue();
                if (diskCrc != ef.crc) {
                    Log.e(TAG, "Verification failed: CRC mismatch for " + ef.file.getAbsolutePath()
                            + " expected=" + ef.crc + " actual=" + diskCrc);
                    return false;
                }
                if (i == 0 || i + 1 == verifyTotal || (i + 1) % 10 == 0) {
                    int pct = verifyTotal > 0 ? 72 + (int) (((i + 1) * 26L) / verifyTotal) : 98;
                    notifyProgress(listener, pct,
                            "Verifying extracted data… (" + (i + 1) + "/" + verifyTotal + ")");
                }
            }

            // Atomic completion marker written ONLY after full verification passes
            File doneTmp = new File(lspatchDir, doneMarker.getName() + TMP_SUFFIX);
            String summary = "crc=" + actualBackupCrc
                    + "\nfiles=" + verifyTotal
                    + "\nbytes=" + totalBytes
                    + "\nverifiedAt=" + System.currentTimeMillis() + "\n";
            try (FileOutputStream fos = new FileOutputStream(doneTmp)) {
                fos.write(summary.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try { fos.getFD().sync(); } catch (Throwable ignored) {}
            }
            if (!doneTmp.renameTo(doneMarker)) {
                doneTmp.delete();
                throw new IllegalStateException("Failed to commit completion marker: " + doneMarker);
            }
            restoringMarker.delete();

            notifyProgress(listener, 100, "Data verified! Restarting…");
            Log.i(TAG, "Restored & verified " + verifyTotal + " file(s) (" + totalBytes + " bytes) from embedded backup");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to extract or verify embedded backup", t);
            return false;
        }
    }

    private static boolean isRestorableEntry(String name, boolean hasExternalTarget) {
        if (name == null || name.equals("backup_meta.json")) return false;
        if (name.startsWith("internal/")) {
            String rel = name.substring("internal/".length());
            return !rel.isEmpty()
                    && !rel.startsWith("cache/")
                    && !rel.startsWith("code_cache/")
                    && !rel.startsWith("oat/");
        }
        if (name.startsWith("external/") && hasExternalTarget) {
            String rel = name.substring("external/".length());
            return !rel.isEmpty();
        }
        return false;
    }

    private static File resolveTargetFile(String name, File internalTarget, File externalTarget) {
        if (name.startsWith("internal/")) {
            String rel = name.substring("internal/".length());
            return rel.isEmpty() ? null : new File(internalTarget, rel);
        }
        if (name.startsWith("external/") && externalTarget != null) {
            String rel = name.substring("external/".length());
            return rel.isEmpty() ? null : new File(externalTarget, rel);
        }
        return null;
    }

    private static void markNoBackup(File marker) {
        try {
            File parent = marker.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            marker.createNewFile();
        } catch (Throwable ignored) {}
    }

    private static void notifyProgress(ProgressListener listener, int percent, String status) {
        if (listener == null) return;
        try {
            listener.onProgress(percent, status);
        } catch (Throwable ignored) {}
    }
}

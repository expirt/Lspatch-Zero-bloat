package org.lsposed.lspatch.loader;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.JsonReader;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.lsposed.lspatch.share.Constants;

/**
 * Authenticated ContentProvider bundled in meta-loader (base APK dex) so LSPatch Manager
 * can cleanly back up and restore internal app data (/data/data/<pkg>) without root,
 * even when Storage Redirection is disabled.
 */
public class LSPatchBackupProvider extends ContentProvider {

    private static final String TAG = "LSPatch-BackupProvider";

    private static final Set<String> SKIP_TOP_DIRS =
            new HashSet<>(Arrays.asList("cache", "code_cache", "lib"));

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) {
            throw new IllegalStateException("Context is null");
        }
        verifyCaller(ctx);

        Bundle result = new Bundle();
        if ("ping".equals(method)) {
            result.putBoolean("ok", true);
            result.putString("dataDir", ctx.getApplicationInfo().dataDir);
            return result;
        }
        if ("listInternalDirs".equals(method)) {
            java.util.ArrayList<String> dirs = new java.util.ArrayList<>();
            File dataDir = new File(ctx.getApplicationInfo().dataDir);
            File[] children = dataDir.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (SKIP_TOP_DIRS.contains(child.getName())) continue;
                    dirs.add(child.getName());
                }
            }
            java.util.Collections.sort(dirs);
            result.putBoolean("ok", true);
            result.putStringArrayList("dirs", dirs);
            return result;
        }

        if ("getStorageStats".equals(method)) {
            File dataDir = new File(ctx.getApplicationInfo().dataDir);
            result.putBoolean("ok", true);
            result.putLong("privateBytes", dirSizeBytes(dataDir));
            return result;
        }

        if ("scanMetadataTree".equals(method)) {
            try {
                File dataDir = new File(ctx.getApplicationInfo().dataDir);
                int maxDepth = (extras != null) ? Math.max(1, Math.min(extras.getInt("maxDepth", 4), 6)) : 4;
                java.util.LinkedHashMap<String, long[]> totals = new java.util.LinkedHashMap<>(); // [bytes, count, depth]
                java.util.LinkedHashMap<String, java.util.LinkedHashSet<String>> exts = new java.util.LinkedHashMap<>();
                long[] grandTotal = new long[] {0L};
                File[] top = dataDir.listFiles();
                if (top != null) {
                    for (File child : top) {
                        if (SKIP_TOP_DIRS.contains(child.getName())) continue;
                        if (child.isDirectory()) {
                            String topRel = "internal/" + child.getName();
                            totals.put(topRel, new long[] {0L, 0L, 1L});
                            exts.put(topRel, new java.util.LinkedHashSet<String>());
                            scanMetaRecursive(child, topRel, 1, maxDepth, totals, exts, grandTotal);
                        } else if (child.isFile()) {
                            grandTotal[0] += child.length();
                        }
                    }
                }
                int n = totals.size();
                java.util.ArrayList<String> pathsList = new java.util.ArrayList<>(n);
                long[] sizesArr = new long[n];
                int[] countsArr = new int[n];
                int[] depthsArr = new int[n];
                java.util.ArrayList<String> extsList = new java.util.ArrayList<>(n);
                int idx = 0;
                for (java.util.Map.Entry<String, long[]> e : totals.entrySet()) {
                    pathsList.add(e.getKey());
                    long[] v = e.getValue();
                    sizesArr[idx] = v[0];
                    countsArr[idx] = (int) v[1];
                    depthsArr[idx] = (int) v[2];
                    java.util.LinkedHashSet<String> es = exts.get(e.getKey());
                    extsList.add(es == null || es.isEmpty() ? "" : String.join(",", es));
                    idx++;
                }
                result.putBoolean("ok", true);
                result.putStringArrayList("paths", pathsList);
                result.putLongArray("sizes", sizesArr);
                result.putIntArray("counts", countsArr);
                result.putIntArray("depths", depthsArr);
                result.putStringArrayList("exts", extsList);
                result.putLong("totalBytes", grandTotal[0]);
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if ("listFiles".equals(method)) {
            try {
                File target = resolveContainedPath(ctx, arg);
                if (!target.exists() || !target.isDirectory()) {
                    result.putBoolean("ok", false);
                    result.putString("error", "Not a directory: " + target.getAbsolutePath());
                    return result;
                }
                File[] children = target.listFiles();
                java.util.ArrayList<String> names = new java.util.ArrayList<>();
                java.util.ArrayList<String> paths = new java.util.ArrayList<>();
                java.util.ArrayList<String> types = new java.util.ArrayList<>();
                long[] sizes = new long[children != null ? children.length : 0];
                long[] mtimes = new long[children != null ? children.length : 0];
                int idx = 0;
                if (children != null) {
                    for (File child : children) {
                        names.add(child.getName());
                        paths.add(child.getAbsolutePath());
                        types.add(child.isDirectory() ? "D" : "F");
                        sizes[idx] = child.isDirectory() ? 0L : child.length();
                        mtimes[idx] = child.lastModified();
                        idx++;
                    }
                }
                result.putBoolean("ok", true);
                result.putStringArrayList("names", names);
                result.putStringArrayList("paths", paths);
                result.putStringArrayList("types", types);
                result.putLongArray("sizes", sizes);
                result.putLongArray("mtimes", mtimes);
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if ("mkdir".equals(method)) {
            try {
                File target = resolveContainedPath(ctx, arg);
                boolean ok = target.exists() ? target.isDirectory() : target.mkdirs();
                result.putBoolean("ok", ok);
                if (!ok) result.putString("error", "Failed to create directory");
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if ("touch".equals(method)) {
            try {
                File target = resolveContainedPath(ctx, arg);
                if (target.getParentFile() != null && !target.getParentFile().exists()) {
                    target.getParentFile().mkdirs();
                }
                boolean ok = target.exists() || target.createNewFile();
                result.putBoolean("ok", ok);
                if (!ok) result.putString("error", "Failed to create file");
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if ("rename".equals(method)) {
            try {
                String srcArg = extras != null ? extras.getString("src") : arg;
                String dstArg = extras != null ? extras.getString("dst") : null;
                File src = resolveContainedPath(ctx, srcArg);
                File dst = resolveContainedPath(ctx, dstArg);
                boolean ok = src.exists() && src.renameTo(dst);
                result.putBoolean("ok", ok);
                if (!ok) result.putString("error", "Failed to rename");
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if ("delete".equals(method)) {
            try {
                File target = resolveContainedPath(ctx, arg);
                File dataDir = new File(ctx.getApplicationInfo().dataDir).getCanonicalFile();
                if (target.getCanonicalFile().equals(dataDir)) {
                    throw new SecurityException("Cannot delete root data directory");
                }
                deleteRecursive(target);
                result.putBoolean("ok", !target.exists());
            } catch (Throwable t) {
                result.putBoolean("ok", false);
                result.putString("error", t.getMessage());
            }
            return result;
        }

        if (extras == null) {
            throw new IllegalArgumentException("Missing extras");
        }
        ParcelFileDescriptor pfd = extras.getParcelable("pfd");
        if (pfd == null) {
            throw new IllegalArgumentException("Missing pfd");
        }

        try {
            if ("backup".equals(method)) {
                java.util.ArrayList<String> includeDirs = extras.getStringArrayList("includeDirs");
                java.util.ArrayList<String> excludeDirs = extras.getStringArrayList("excludeDirs");
                int count = performBackup(ctx, pfd, includeDirs, excludeDirs);
                result.putBoolean("ok", true);
                result.putInt("fileCount", count);
                return result;
            } else if ("restore".equals(method)) {
                int count = performRestore(ctx, pfd);
                result.putBoolean("ok", true);
                result.putInt("fileCount", count);
                return result;
            } else if ("readToPfd".equals(method)) {
                File target = resolveContainedPath(ctx, arg);
                if (!target.exists() || !target.isFile()) {
                    throw new IllegalArgumentException("File not found: " + target.getAbsolutePath());
                }
                try (ParcelFileDescriptor autoClose = pfd;
                        FileInputStream fis = new FileInputStream(target);
                        FileOutputStream fos = new FileOutputStream(autoClose.getFileDescriptor())) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = fis.read(buf)) != -1) {
                        fos.write(buf, 0, r);
                    }
                    fos.flush();
                }
                result.putBoolean("ok", true);
                return result;
            } else if ("writeFromPfd".equals(method)) {
                File target = resolveContainedPath(ctx, arg);
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                File tmp = new File(parent, ".lsp_tmp_" + System.currentTimeMillis() + "_" + target.getName());
                try (ParcelFileDescriptor autoClose = pfd;
                        FileInputStream fis = new FileInputStream(autoClose.getFileDescriptor());
                        FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = fis.read(buf)) != -1) {
                        fos.write(buf, 0, r);
                    }
                    fos.flush();
                }
                if (target.exists()) target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    throw new IllegalStateException("Failed to finalize write to " + target.getName());
                }
                result.putBoolean("ok", true);
                return result;
            }
            throw new IllegalArgumentException("Unknown method: " + method);
        } catch (Throwable t) {
            Log.e(TAG, "BackupProvider call failed: " + method, t);
            result.putBoolean("ok", false);
            result.putString("error", t.getMessage());
            return result;
        }
    }

    private void verifyCaller(Context ctx) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid() || uid == 0 || uid == 2000) {
            return;
        }
        String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
        if (pkgs == null || pkgs.length == 0) {
            throw new SecurityException("Unauthorized UID: " + uid);
        }
        String configuredManager = readConfiguredManagerPackage(ctx);
        for (String pkg : pkgs) {
            if (Constants.MANAGER_PACKAGE_NAME.equals(pkg)
                    || "org.expirt.lspatch".equals(pkg)
                    || "io.github.expirt.lspatch".equals(pkg)
                    || "org.lsposed.lspatch".equals(pkg)
                    || (configuredManager != null && configuredManager.equals(pkg))) {
                return;
            }
        }
        throw new SecurityException("Unauthorized caller package for UID " + uid);
    }

    private String readConfiguredManagerPackage(Context ctx) {
        try (var is = ctx.getAssets().open("lspatch/config.json");
                var reader = new JsonReader(new InputStreamReader(is))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("managerPackageName".equals(name)) {
                    return reader.nextString();
                }
                reader.skipValue();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private int performBackup(
            Context ctx,
            ParcelFileDescriptor pfd,
            java.util.List<String> includeDirs,
            java.util.List<String> excludeDirs)
            throws Exception {
        ApplicationInfo ai = ctx.getApplicationInfo();
        File dataDir = new File(ai.dataDir);
        Set<String> includeSet = (includeDirs != null && !includeDirs.isEmpty()) ? new HashSet<>(includeDirs) : null;
        java.util.List<String> normalizedExcludes = new java.util.ArrayList<>();
        if (excludeDirs != null) {
            for (String raw : excludeDirs) {
                if (raw == null) continue;
                String norm = raw.trim().replace('\\', '/');
                while (norm.startsWith("/")) norm = norm.substring(1);
                while (norm.endsWith("/")) norm = norm.substring(0, norm.length() - 1);
                if (!norm.isEmpty()) {
                    normalizedExcludes.add(norm.toLowerCase(java.util.Locale.US));
                }
            }
        }
        int[] count = new int[] {0};
        try (ParcelFileDescriptor autoClose = pfd;
                FileOutputStream fos = new FileOutputStream(autoClose.getFileDescriptor());
                ZipOutputStream zos = new ZipOutputStream(fos)) {
            File[] children = dataDir.listFiles();
            if (children != null) {
                byte[] buf = new byte[16384];
                for (File child : children) {
                    if (SKIP_TOP_DIRS.contains(child.getName())) continue;
                    if (includeSet != null && !includeSet.contains(child.getName())) continue;
                    zipRecursive(child, "internal/" + child.getName(), zos, buf, count, normalizedExcludes);
                }
            }
            zos.finish();
        }
        Log.i(TAG, "performBackup: wrote " + count[0] + " files for " + ctx.getPackageName());
        return count[0];
    }

    private void scanMetaRecursive(
            File dir,
            String relPrefix,
            int depth,
            int maxDepth,
            java.util.LinkedHashMap<String, long[]> totals,
            java.util.LinkedHashMap<String, java.util.LinkedHashSet<String>> exts,
            long[] grandTotal) {
        if (relPrefix.equals("internal/no_backup/lspatch") || relPrefix.startsWith("internal/no_backup/lspatch/")) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String childName = child.getName();
            if (child.isDirectory()) {
                String childRel = relPrefix + "/" + childName;
                if (childRel.equals("internal/no_backup/lspatch")) continue;
                int nextDepth = depth + 1;
                if (nextDepth <= maxDepth) {
                    totals.put(childRel, new long[] {0L, 0L, nextDepth});
                    exts.put(childRel, new java.util.LinkedHashSet<String>());
                }
                scanMetaRecursive(child, childRel, nextDepth, maxDepth, totals, exts, grandTotal);
            } else if (child.isFile()) {
                long sz = child.length();
                grandTotal[0] += sz;
                int dot = childName.lastIndexOf('.');
                String ext = (dot > 0 && dot < childName.length() - 1)
                        ? childName.substring(dot + 1).toLowerCase(java.util.Locale.US)
                        : "";
                String p = relPrefix;
                while (p != null && !p.isEmpty()) {
                    long[] arr = totals.get(p);
                    if (arr != null) {
                        arr[0] += sz;
                        arr[1] += 1L;
                        if (!ext.isEmpty() && ext.length() <= 12) {
                            java.util.LinkedHashSet<String> es = exts.get(p);
                            if (es != null && es.size() < 5) es.add(ext);
                        }
                    }
                    int slash = p.lastIndexOf('/');
                    p = slash > 0 ? p.substring(0, slash) : null;
                }
            }
        }
    }

    private static boolean isExcludedPath(String entryPath, java.util.List<String> normalizedExcludes) {
        if (normalizedExcludes.isEmpty()) return false;
        String lower = entryPath.toLowerCase(java.util.Locale.US);
        for (String excl : normalizedExcludes) {
            if (lower.equals(excl) || lower.startsWith(excl + "/")) {
                return true;
            }
        }
        return false;
    }

    private void zipRecursive(
            File file,
            String entryPath,
            ZipOutputStream zos,
            byte[] buf,
            int[] count,
            java.util.List<String> normalizedExcludes)
            throws Exception {
        if (entryPath.equals("internal/no_backup/lspatch") || entryPath.startsWith("internal/no_backup/lspatch/")) {
            return;
        }
        if (isExcludedPath(entryPath, normalizedExcludes)) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null || children.length == 0) {
                zos.putNextEntry(new ZipEntry(entryPath + "/"));
                zos.closeEntry();
                return;
            }
            for (File c : children) {
                zipRecursive(c, entryPath + "/" + c.getName(), zos, buf, count, normalizedExcludes);
            }
        } else if (file.isFile()) {
            zos.putNextEntry(new ZipEntry(entryPath));
            try (FileInputStream fis = new FileInputStream(file)) {
                int r;
                while ((r = fis.read(buf)) != -1) {
                    zos.write(buf, 0, r);
                }
            }
            zos.closeEntry();
            count[0]++;
        }
    }

    private int performRestore(Context ctx, ParcelFileDescriptor pfd) throws Exception {
        ApplicationInfo ai = ctx.getApplicationInfo();
        File dataDir = new File(ai.dataDir);
        String canonicalRoot = dataDir.getCanonicalPath() + File.separator;

        // Clean existing mutable internal data while preserving runtime/cache/lspatch state
        File[] existing = dataDir.listFiles();
        if (existing != null) {
            for (File child : existing) {
                if (SKIP_TOP_DIRS.contains(child.getName())) continue;
                if ("no_backup".equals(child.getName())) {
                    File[] nbChildren = child.listFiles();
                    if (nbChildren != null) {
                        for (File nb : nbChildren) {
                            if (!"lspatch".equals(nb.getName())) {
                                deleteRecursive(nb);
                            }
                        }
                    }
                    continue;
                }
                deleteRecursive(child);
            }
        }

        int count = 0;
        try (ParcelFileDescriptor autoClose = pfd;
                FileInputStream fis = new FileInputStream(autoClose.getFileDescriptor());
                ZipInputStream zis = new ZipInputStream(fis)) {
            ZipEntry ze;
            byte[] buf = new byte[16384];
            while ((ze = zis.getNextEntry()) != null) {
                String name = ze.getName();
                if (name == null || !name.startsWith("internal/")) {
                    zis.closeEntry();
                    continue;
                }
                String rel = name.substring("internal/".length());
                if (rel.isEmpty()
                        || rel.startsWith("cache/")
                        || rel.startsWith("code_cache/")
                        || rel.startsWith("lib/")
                        || rel.startsWith("no_backup/lspatch")) {
                    zis.closeEntry();
                    continue;
                }
                File out = new File(dataDir, rel);
                if (!out.getCanonicalPath().startsWith(canonicalRoot)) {
                    zis.closeEntry();
                    continue;
                }
                if (ze.isDirectory()) {
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        int r;
                        while ((r = zis.read(buf)) != -1) {
                            fos.write(buf, 0, r);
                        }
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        Log.i(TAG, "performRestore: restored " + count + " files for " + ctx.getPackageName());
        return count;
    }

    private static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    private static File resolveContainedPath(Context ctx, String rawPath) throws Exception {
        File dataDir = new File(ctx.getApplicationInfo().dataDir).getCanonicalFile();
        File target;
        if (rawPath == null || rawPath.isEmpty()) {
            target = dataDir;
        } else if (rawPath.startsWith("/")) {
            target = new File(rawPath);
        } else {
            target = new File(dataDir, rawPath);
        }
        String dataCanonical = dataDir.getPath();
        String targetCanonical = target.getCanonicalPath();
        if (!targetCanonical.equals(dataCanonical) && !targetCanonical.startsWith(dataCanonical + File.separator)) {
            throw new SecurityException("Path escapes app data directory: " + rawPath);
        }
        return target;
    }

    private static long dirSizeBytes(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long total = 0L;
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) {
                total += dirSizeBytes(child);
            }
        }
        return total;
    }
}

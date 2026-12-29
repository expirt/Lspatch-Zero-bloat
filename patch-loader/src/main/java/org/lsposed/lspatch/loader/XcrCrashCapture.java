package org.lsposed.lspatch.loader;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

/**
 * In-process crash capture using the structured {@code XCR1} record format
 * (adapted from XPatch's crash-capture architecture).
 *
 * <p>Captures without requiring any extra permissions:
 * <ul>
 *   <li>{@code java} — {@link Thread.UncaughtExceptionHandler} with exception chain + all-thread stacks</li>
 *   <li>{@code anr} — lightweight main-Looper watchdog thread dumping all threads on stall</li>
 *   <li>{@code exit} — {@link ActivityManager#getHistoricalProcessExitReasons} (API 30+) on next launch</li>
 *   <li>{@code startup} — stage tracker via {@code boot.state} so early-init crashes are reported next launch</li>
 * </ul>
 */
public final class XcrCrashCapture {

    private static final String TAG = "LSPatch-XCR1";
    private static final String PREFS_NAME = "lspatch_xcr_state";
    private static final String KEY_LAST_EXIT_TS = "last_exit_ts";
    private static final long ANR_TIMEOUT_MS = 5000L;
    private static final long ANR_COOLDOWN_MS = 30_000L;

    private static final AtomicBoolean sInstalled = new AtomicBoolean(false);
    private static volatile Context sAppContext;
    private static volatile File sStateDir;
    private static volatile File sBootStateFile;
    private static volatile boolean sCompleted = false;

    private XcrCrashCapture() {}

    public static void install(Context context) {
        if (context == null || !sInstalled.compareAndSet(false, true)) return;
        try {
            Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            sAppContext = appCtx;
            sStateDir = new File(appCtx.getFilesDir(), "lspatch-crash");
            if (!sStateDir.exists()) sStateDir.mkdirs();
            sBootStateFile = new File(sStateDir, "boot.state");

            // 1. Report any unfinished boot from the previous launch
            reportUnfinishedStartupIfAny(appCtx);

            // 2. Write initial boot stage
            stage("install");

            // 3. Collect historical exit reasons (API 30+) asynchronously
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Thread exitCollector = new Thread(() -> collectHistoricalExits(appCtx), "LSPatch-XCR-Exit");
                exitCollector.setDaemon(true);
                exitCollector.start();
            }

            // 4. Chain Java uncaught exception handler
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
                try {
                    StringBuilder body = new StringBuilder();
                    body.append("thread=").append(thread != null ? thread.getName() : "unknown").append('\n');
                    StringWriter sw = new StringWriter();
                    if (throwable != null) {
                        throwable.printStackTrace(new PrintWriter(sw));
                    }
                    body.append(sw).append("\n--- ALL THREADS ---\n");
                    appendAllThreads(body);
                    writeRecord(appCtx, "java",
                            throwable != null ? throwable.getClass().getName() : "Throwable",
                            body.toString());
                } catch (Throwable ignored) {
                } finally {
                    if (prev != null) {
                        prev.uncaughtException(thread, throwable);
                    } else {
                        Process.killProcess(Process.myPid());
                        System.exit(10);
                    }
                }
            });

            // 5. Start lightweight main-Looper ANR watchdog
            startAnrWatchdog(appCtx);

            Log.i(TAG, "XCR1 crash capture installed for " + appCtx.getPackageName());
        } catch (Throwable t) {
            sInstalled.set(false);
            Log.w(TAG, "XCR1 install failed", t);
        }
    }

    public static void stage(String name) {
        if (!sInstalled.get() || sCompleted || sBootStateFile == null) return;
        try {
            String data = "stage=" + name
                    + "\npid=" + Process.myPid()
                    + "\nts=" + System.currentTimeMillis() + "\n";
            try (FileOutputStream fos = new FileOutputStream(sBootStateFile)) {
                fos.write(data.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Throwable ignored) {}
    }

    public static void complete() {
        sCompleted = true;
        try {
            if (sBootStateFile != null && sBootStateFile.exists()) {
                sBootStateFile.delete();
            }
        } catch (Throwable ignored) {}
    }

    private static void reportUnfinishedStartupIfAny(Context context) {
        try {
            if (sBootStateFile == null || !sBootStateFile.exists()) return;
            byte[] raw = readSmallFile(sBootStateFile);
            if (raw == null || raw.length == 0) return;
            String stateText = new String(raw, StandardCharsets.UTF_8);
            sBootStateFile.delete();
            writeRecord(context, "startup", "incomplete_boot",
                    "Previous launch did not reach startup completion.\n\n" + stateText);
            Log.w(TAG, "Recorded unfinished previous startup stage");
        } catch (Throwable ignored) {}
    }

    private static void collectHistoricalExits(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long lastSeenTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L);
            long newestTs = lastSeenTs;

            List<ApplicationExitInfo> reasons = am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 5);
            if (reasons == null || reasons.isEmpty()) return;

            for (ApplicationExitInfo info : reasons) {
                if (info == null) continue;
                long ts = info.getTimestamp();
                if (ts <= lastSeenTs) continue;
                if (ts > newestTs) newestTs = ts;

                int reason = info.getReason();
                if (reason == ApplicationExitInfo.REASON_EXIT_SELF
                        || reason == ApplicationExitInfo.REASON_USER_REQUESTED
                        || reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED
                        || reason == ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE) {
                    continue;
                }

                StringBuilder body = new StringBuilder();
                body.append("reason=").append(reason)
                        .append("\nprocess=").append(info.getProcessName())
                        .append("\nstatus=").append(info.getStatus())
                        .append("\nimportance=").append(info.getImportance())
                        .append("\npss_kb=").append(info.getPss())
                        .append("\nrss_kb=").append(info.getRss())
                        .append("\ndescription=").append(info.getDescription())
                        .append('\n');
                writeRecord(context, "exit", "exit_reason_" + reason, body.toString());
            }
            if (newestTs > lastSeenTs) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply();
            }
        } catch (Throwable t) {
            Log.d(TAG, "Historical exit collection skipped: " + t.getMessage());
        }
    }

    private static void startAnrWatchdog(final Context context) {
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        Thread watchdog = new Thread(() -> {
            final AtomicBoolean responded = new AtomicBoolean(true);
            final Runnable probe = () -> responded.set(true);
            long lastReportMs = 0L;
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    responded.set(false);
                    mainHandler.post(probe);
                    Thread.sleep(ANR_TIMEOUT_MS);
                    if (!responded.get()) {
                        long now = System.currentTimeMillis();
                        if (now - lastReportMs >= ANR_COOLDOWN_MS) {
                            lastReportMs = now;
                            StringBuilder body = new StringBuilder();
                            body.append("timeout_ms=").append(ANR_TIMEOUT_MS).append("\n\n--- ALL THREADS ---\n");
                            appendAllThreads(body);
                            writeRecord(context, "anr", "main_looper_stall", body.toString());
                            Log.w(TAG, "Recorded XCR1 ANR snapshot");
                        }
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignored) {}
            }
        }, "LSPatch-XCR-Watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static void appendAllThreads(StringBuilder sb) {
        try {
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            for (Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread t = en.getKey();
                sb.append('"').append(t.getName()).append("\" tid=").append(t.getId())
                        .append(" state=").append(t.getState()).append('\n');
                StackTraceElement[] trace = en.getValue();
                if (trace != null) {
                    for (StackTraceElement ste : trace) {
                        sb.append("    at ").append(ste).append('\n');
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static File resolveCrashDir(Context context) {
        try {
            File ext = new File("/storage/emulated/0/Android/data/" + context.getPackageName() + "/.crash");
            if (ext.exists() || ext.mkdirs()) return ext;
        } catch (Throwable ignored) {}
        File fallback = sStateDir != null ? sStateDir : new File(context.getFilesDir(), "lspatch-crash");
        if (!fallback.exists()) fallback.mkdirs();
        return fallback;
    }

    private static void writeRecord(Context context, String kind, String summary, String body) {
        try {
            long now = System.currentTimeMillis();
            int pid = Process.myPid();
            int tid = Process.myTid();

            StringBuilder headerAndBody = new StringBuilder();
            headerAndBody.append("XCR1 ").append(kind).append('\n');
            headerAndBody.append("pkg=").append(context.getPackageName()).append('\n');
            headerAndBody.append("pid=").append(pid).append('\n');
            headerAndBody.append("tid=").append(tid).append('\n');
            headerAndBody.append("time=").append(now).append('\n');
            headerAndBody.append("sdk=").append(Build.VERSION.SDK_INT).append('\n');
            headerAndBody.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
            headerAndBody.append("summary=").append(summary != null ? summary.replace('\n', ' ') : "").append('\n');
            headerAndBody.append("---\n");
            headerAndBody.append(body != null ? body : "").append('\n');

            byte[] payload = headerAndBody.toString().getBytes(StandardCharsets.UTF_8);
            CRC32 crc = new CRC32();
            crc.update(payload);
            String footer = "crc32=" + Long.toHexString(crc.getValue())
                    + "\nbytes=" + payload.length
                    + "\nXCR1-END\n";

            File dir = resolveCrashDir(context);
            File out = new File(dir, now + "-" + pid + "-" + tid + "-" + kind + ".xcr");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(payload);
                fos.write(footer.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed writing XCR1 record: " + t.getMessage());
        }
    }

    private static byte[] readSmallFile(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            int len = (int) Math.min(f.length(), 8192);
            byte[] buf = new byte[len];
            int n = fis.read(buf);
            if (n <= 0) return null;
            if (n == len) return buf;
            byte[] trimmed = new byte[n];
            System.arraycopy(buf, 0, trimmed, 0, n);
            return trimmed;
        } catch (Throwable ignored) {
            return null;
        }
    }
}

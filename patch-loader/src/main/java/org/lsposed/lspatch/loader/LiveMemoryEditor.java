package org.lsposed.lspatch.loader;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.lsposed.lspatch.service.RemoteApplicationService;
import org.lsposed.lspatch.share.Constants;
import org.lsposed.lspatch.share.memedit.IMemEditAgent;
import org.lsposed.lspatch.share.memedit.IMemEditCallback;
import org.lsposed.lspatch.share.memedit.MemEditTargetInfo;
import org.matrix.vector.ipc.IFrameworkService;

/**
 * Headless in-process memory-edit worker & Manager IPC bridge inside a patched app.
 *
 * <p>Unlike the legacy in-process UI vessel, this class injects NO views, NO dialogs,
 * NO {@code DecorView} containers, and loads NO {@code gg.apk} inside the target app.
 * GameGuardian's genuine UI runs cleanly in {@code org.expirt.lspatch:gg} and talks to
 * {@link MemEditDaemon} over {@link IMemEditAgent} / {@link IMemEditCallback}.</p>
 */
public final class LiveMemoryEditor {

    private static final String TAG = "LSPatch-MemEdit";
    private static final int BINDER_CHUNK_BYTES = 192 * 1024;
    public static final int FLAG_FIRST = 1;
    public static final int FLAG_LAST = 2;

    private static final String[] MANAGER_PKGS = {
            Constants.MANAGER_PACKAGE_NAME, "org.expirt.lspatch", "org.lsposed.lspatch", "io.github.expirt.lspatch"
    };

    static native long[] nativeScanRegions(long[] starts, long[] ends, int type, byte[] target, int maxMatches);
    static native long[] nativeGroupScanRegions(long[] starts, long[] ends, int type, byte[][] targets, int groupRange, int maxMatches);
    static native byte[] nativeReadBlock(long addr, int len);
    static native int nativeSafeRead(long addr, byte[] outBuf, int len);
    static native boolean nativeSafeWrite(long addr, byte[] data, int len);

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final ScheduledExecutorService IPC_EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "LspMemEditBridge");
                t.setDaemon(true);
                return t;
            });

    private static volatile Context sAppContext;
    private static volatile boolean sNativeLoaded = false;
    private static volatile String sAppLabel;
    private static volatile IMemEditAgent.Stub sAgent;

    private LiveMemoryEditor() {}

    public static void install() {
        install(null, null);
    }

    public static void install(Context context) {
        install(context, null);
    }

    public static void install(Context context, IFrameworkService frameworkService) {
        if (context != null) {
            sAppContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        }
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }
        final Context ctx = sAppContext;
        if (!ensureNativeLoaded(ctx)) {
            Log.e(TAG, "liblspatch_memedit.so unavailable; memory bridge disabled");
            return;
        }

        sAppLabel = resolveAppLabel(ctx);
        sAgent = new MemEditAgentImpl();
        Log.i(TAG, "Installed headless LiveMemoryEditor agent for " + (ctx != null ? ctx.getPackageName() : "?"));

        IPC_EXEC.execute(() -> registerWithRetry(0));
        if (frameworkService instanceof RemoteApplicationService) {
            ((RemoteApplicationService) frameworkService).addReconnectListener(() ->
                    IPC_EXEC.execute(() -> registerWithRetry(0)));
        }
    }

    private static void registerWithRetry(int attempt) {
        if (tryRegisterAgent()) {
            return;
        }
        if (attempt < 4) {
            long delayMs = 750L * (1L << attempt);
            IPC_EXEC.schedule(() -> registerWithRetry(attempt + 1), delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private static boolean tryRegisterAgent() {
        Context ctx = sAppContext;
        IMemEditAgent.Stub agent = sAgent;
        if (ctx == null || agent == null) return false;

        LinkedHashSet<String> pkgs = new LinkedHashSet<>();
        for (String pkg : MANAGER_PKGS) {
            if (pkg != null && !pkg.isEmpty()) pkgs.add(pkg);
        }
        MemEditTargetInfo info = buildTargetInfo();
        for (String mgrPkg : pkgs) {
            try {
                Uri uri = Uri.parse("content://" + mgrPkg + Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX);
                Bundle extras = new Bundle();
                extras.putBinder("agent", agent.asBinder());
                extras.putParcelable("info", info);
                Bundle reply = ctx.getContentResolver().call(uri, "registerMemEditAgent", info.packageName, extras);
                if (reply != null && reply.getBoolean("ok", false)) {
                    Log.i(TAG, "Registered headless MemEdit agent with " + mgrPkg + " (pid=" + info.pid + ")");
                    return true;
                }
            } catch (Throwable t) {
                Log.d(TAG, "registerMemEditAgent via " + mgrPkg + " failed: " + t.getMessage());
            }
        }
        return false;
    }

    private static MemEditTargetInfo buildTargetInfo() {
        Context ctx = sAppContext;
        String pkg = ctx != null ? ctx.getPackageName() : "unknown";
        String label = sAppLabel != null ? sAppLabel : pkg;
        return new MemEditTargetInfo(
                Process.myPid(),
                Process.myUid(),
                pkg,
                label,
                MemEditDaemon.is64Bit(),
                MemEditDaemon.readSelfRssKb()
        );
    }

    private static String resolveAppLabel(Context ctx) {
        if (ctx == null) return "unknown";
        String pkg = ctx.getPackageName();
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            if (ai != null) {
                CharSequence cs = ctx.getPackageManager().getApplicationLabel(ai);
                if (cs != null && cs.length() > 0) {
                    return cs.toString();
                }
            }
        } catch (Throwable ignored) {}
        return pkg;
    }

    private static final class MemEditAgentImpl extends IMemEditAgent.Stub {
        private final Object sendLock = new Object();
        private final Object rxLock = new Object();
        private final ByteArrayOutputStream rxBuf = new ByteArrayOutputStream();
        private volatile IMemEditCallback activeCallback;
        private IBinder.DeathRecipient activeDeath;

        @Override
        public MemEditTargetInfo getTargetInfo() {
            return buildTargetInfo();
        }

        @Override
        public boolean openSession(IMemEditCallback callback) {
            if (callback == null) return false;
            detachCallback();
            IBinder binder = callback.asBinder();
            IBinder.DeathRecipient death = () -> {
                Log.w(TAG, "GG callback binder died; closing active session");
                if (activeCallback == callback) {
                    detachCallback();
                    MemEditDaemon.stopSession("callback died");
                }
            };
            try {
                binder.linkToDeath(death, 0);
            } catch (Throwable t) {
                Log.w(TAG, "linkToDeath failed on GG callback", t);
                return false;
            }
            activeCallback = callback;
            activeDeath = death;

            Context ctx = sAppContext;
            String pkg = ctx != null ? ctx.getPackageName() : "unknown";
            MemEditDaemon.start(pkg, new MemEditDaemon.PacketSink() {
                @Override
                public void onFrame(byte[] framedPacket) {
                    sendFrameChunked(callback, framedPacket);
                }

                @Override
                public void onClosed(String reason) {
                    try {
                        callback.onDaemonClosed(reason);
                    } catch (Throwable ignored) {}
                }
            }, false);
            return true;
        }

        @Override
        public void sendToDaemon(byte[] chunk, int flags) {
            if (chunk == null) return;
            byte[] fullPacket = null;
            synchronized (rxLock) {
                boolean isFirst = (flags & FLAG_FIRST) != 0;
                boolean isLast = (flags & FLAG_LAST) != 0;
                if (isFirst && isLast) {
                    fullPacket = chunk;
                } else {
                    if (isFirst) {
                        rxBuf.reset();
                    }
                    rxBuf.write(chunk, 0, chunk.length);
                    if (isLast) {
                        fullPacket = rxBuf.toByteArray();
                        rxBuf.reset();
                    }
                }
            }
            if (fullPacket != null && fullPacket.length >= 2) {
                MemEditDaemon.submitCommand(fullPacket);
            }
        }

        @Override
        public void closeSession() {
            detachCallback();
            MemEditDaemon.stopSession("closed by client");
        }

        private void detachCallback() {
            synchronized (rxLock) {
                rxBuf.reset();
            }
            IMemEditCallback cb = activeCallback;
            IBinder.DeathRecipient death = activeDeath;
            activeCallback = null;
            activeDeath = null;
            if (cb != null && death != null) {
                try {
                    cb.asBinder().unlinkToDeath(death, 0);
                } catch (Throwable ignored) {}
            }
        }

        private void sendFrameChunked(IMemEditCallback callback, byte[] frame) {
            if (frame == null || frame.length == 0) return;
            synchronized (sendLock) {
                if (activeCallback != callback) return;
                try {
                    int off = 0;
                    while (off < frame.length) {
                        int n = Math.min(BINDER_CHUNK_BYTES, frame.length - off);
                        byte[] slice = (off == 0 && n == frame.length)
                                ? frame
                                : Arrays.copyOfRange(frame, off, off + n);
                        int flags = (off == 0 ? FLAG_FIRST : 0)
                                | (off + n >= frame.length ? FLAG_LAST : 0);
                        callback.onDaemonBytes(slice, flags);
                        off += n;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Failed sending frame to GG callback; detaching", t);
                    if (activeCallback == callback) {
                        detachCallback();
                        MemEditDaemon.stopSession("callback write failed");
                    }
                }
            }
        }
    }

    private static synchronized boolean ensureNativeLoaded(Context ctx) {
        if (sNativeLoaded) return true;
        Context context = ctx != null ? ctx : sAppContext;
        try {
            String arch = "arm64-v8a";
            try {
                Class<?> vmRuntime = Class.forName("dalvik.system.VMRuntime");
                Object rt = vmRuntime.getDeclaredMethod("getRuntime").invoke(null);
                String isa = (String) vmRuntime.getDeclaredMethod("vmInstructionSet").invoke(rt);
                if ("arm64".equals(isa)) arch = "arm64-v8a";
                else if ("arm".equals(isa)) arch = "armeabi-v7a";
                else if ("x86_64".equals(isa)) arch = "x86_64";
                else if ("x86".equals(isa)) arch = "x86";
            } catch (Throwable ignored) {}

            String entryPath = "assets/lspatch/so/" + arch + "/liblspatch_memedit.so";

            if (context != null && context.getApplicationInfo() != null) {
                if (tryLoadSoFromApk(context, context.getApplicationInfo().sourceDir, entryPath)) {
                    sNativeLoaded = true;
                    return true;
                }
                if (context.getApplicationInfo().splitSourceDirs != null) {
                    for (String split : context.getApplicationInfo().splitSourceDirs) {
                        if (tryLoadSoFromApk(context, split, entryPath)) {
                            sNativeLoaded = true;
                            return true;
                        }
                    }
                }
            }

            if (context != null) {
                for (String pkg : MANAGER_PKGS) {
                    try {
                        String mgrApk = context.getPackageManager().getApplicationInfo(pkg, 0).sourceDir;
                        if (tryLoadSoFromApk(context, mgrApk, entryPath)) {
                            sNativeLoaded = true;
                            return true;
                        }
                    } catch (Throwable ignored) {}
                }
            }

            ClassLoader cl = LiveMemoryEditor.class.getClassLoader();
            if (cl != null && context != null) {
                try (InputStream is = cl.getResourceAsStream(entryPath)) {
                    if (is != null && extractAndLoadSo(context, is)) {
                        sNativeLoaded = true;
                        return true;
                    }
                } catch (Throwable ignored) {}
            }

            try {
                System.loadLibrary("lspatch_memedit");
                sNativeLoaded = true;
                return true;
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load liblspatch_memedit.so", t);
        }
        Log.e(TAG, "liblspatch_memedit.so unavailable");
        return false;
    }

    private static boolean tryLoadSoFromApk(Context context, String apkPath, String entryPath) {
        if (apkPath == null || apkPath.isEmpty()) return false;
        File f = new File(apkPath);
        if (!f.exists()) return false;
        try (ZipFile zip = new ZipFile(f)) {
            ZipEntry entry = zip.getEntry(entryPath);
            if (entry == null) return false;
            try (InputStream is = zip.getInputStream(entry)) {
                return extractAndLoadSo(context, is);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean extractAndLoadSo(Context context, InputStream is) {
        try {
            File dir = context.getCodeCacheDir();
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "liblspatch_memedit.so");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            out.setReadable(true, false);
            out.setExecutable(true, false);
            System.load(out.getAbsolutePath());
            Log.i(TAG, "Loaded liblspatch_memedit.so from " + out.getAbsolutePath());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "extractAndLoadSo failed", t);
            return false;
        }
    }
}

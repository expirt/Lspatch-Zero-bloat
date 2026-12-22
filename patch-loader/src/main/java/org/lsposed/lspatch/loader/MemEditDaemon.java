package org.lsposed.lspatch.loader;

import android.util.Log;

import android.os.Process;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * In-process GameGuardian daemon speaking GG's binary {@link InOut} wire protocol
 * directly over {@code liblspatch_memedit.so} via {@link LspBridge}.
 */
public final class MemEditDaemon {

    private static final String TAG = "LSPatch-MemEdit";

    public interface PacketSink {
        void onFrame(byte[] framedPacket);
        void onClosed(String reason);
    }

    private static volatile PacketSink sSink;
    private static volatile String sHostPkg = "unknown";
    private static volatile boolean sIs64 = Process.is64Bit();

    private static final int MAX_STORED = 262_144;
    private static volatile int sMaxShow = 200;
    private static volatile int sShowOffset = 0;
    private static final int CHUNK_SIZE = 16_384;
    private static final int FLAG_RANGE = 8388608;
    private static final int FLAG_FUZZY = Integer.MIN_VALUE;
    private static final int FLAG_EQ = 536870912;
    private static final int FLAG_NE = 268435456;
    private static final int FLAG_GE = 67108864;
    private static final int FLAG_LE = 134217728;
    private static final int FLAG_ORDERED = 4194304;

    private static final class Region {
        final long start;
        final long end;
        final int ggMask;
        final int perms; // 1=r, 2=w, 4=x, 8=s
        final String name;
        final boolean readableForScan;

        Region(long start, long end, int ggMask, int perms, String name, boolean readableForScan) {
            this.start = start;
            this.end = end;
            this.ggMask = ggMask;
            this.perms = perms;
            this.name = name;
            this.readableForScan = readableForScan;
        }
    }

    private static final class FreezeEntry {
        final long addr;
        final int type;
        final byte freezeType;
        long value;
        final long limitTo;
        final long step;

        FreezeEntry(long addr, int type, long value, byte freezeType, long limitTo, long step) {
            this.addr = addr;
            this.type = type;
            this.value = value;
            this.freezeType = freezeType;
            this.limitTo = limitTo;
            this.step = step;
        }
    }

    private static volatile boolean sRunning = false;
    private static volatile boolean sAbort = false;
    private static ExecutorService sWorker;
    private static ScheduledExecutorService sFreezeExec;
    private static ScheduledFuture<?> sFreezeTask;

    private static volatile int sRegionMask = 262207;
    private static volatile boolean sFakePaused = false;
    private static final List<Region> sRegions = new ArrayList<>();
    private static final Map<Long, FreezeEntry> sFreezes = new LinkedHashMap<>();

    private static long[] sResAddrs = new long[0];
    private static long[] sResVals = new long[0];
    private static int[] sResTypes = new int[0];
    private static int sResCount = 0;

    private MemEditDaemon() {}

    public static synchronized void stopSession(String reason) {
        sRunning = false;
        sAbort = true;
        stopFreeze();
        PacketSink sink = sSink;
        sSink = null;
        if (sink != null) {
            try {
                sink.onClosed(reason != null ? reason : "session closed");
            } catch (Throwable ignored) {}
        }
    }

    public static synchronized void start(String hostPkg, PacketSink sink) {
        start(hostPkg, sink, false);
    }

    public static synchronized void start(String hostPkg, PacketSink sink, boolean emitHandshake) {
        if (hostPkg != null && !hostPkg.isEmpty()) {
            sHostPkg = hostPkg;
        }
        sSink = sink;
        sIs64 = Process.is64Bit();
        sRunning = true;
        sAbort = false;
        sFakePaused = false;
        clearResultsLocked();
        synchronized (sFreezes) {
            sFreezes.clear();
        }
        if (sWorker == null || sWorker.isShutdown()) {
            sWorker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "LspGgDaemon");
                t.setDaemon(true);
                return t;
            });
        }
        if (sFreezeExec == null || sFreezeExec.isShutdown()) {
            sFreezeExec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "LspGgFreeze");
                t.setDaemon(true);
                return t;
            });
        }
        rescheduleFreeze(33);

        byte ptrSize = (byte) (is64Bit() ? 8 : 4);
        int pid = Process.myPid();

        if (emitHandshake) {
            PacketOut di = new PacketOut(7);
            di.writeByte(ptrSize);
            di.writeByte((byte) 4);
            di.writeInt(pid);
            di.finish();

            byte[] ver = "101.4".getBytes(StandardCharsets.US_ASCII);
            PacketOut verPkt = new PacketOut(ver.length + 3);
            verPkt.writeByte((byte) 0);
            verPkt.writeByte((byte) ver.length);
            verPkt.writeBytes(ver);
            verPkt.finish();
        }

        Log.i(TAG, "MemEditDaemon started pid=" + pid + " ptrSize=" + ptrSize + " handshake=" + emitHandshake);
    }

    public static void submitCommand(byte[] packet) {
        if (packet == null || packet.length < 2 || !sRunning) {
            return;
        }
        final int cmd = packet[0] & 0xFF;
        if (cmd == 49) {
            sAbort = true;
            return;
        }
        if (cmd == 45) {
            stopSession("daemon exited");
            return;
        }
        ExecutorService w = sWorker;
        if (w != null && !w.isShutdown()) {
            w.execute(() -> {
                try {
                    handleCommand(packet);
                } catch (Throwable t) {
                    Log.e(TAG, "MemEditDaemon cmd " + cmd + " failed", t);
                    if (cmd == 34 || cmd == 38 || cmd == 55 || cmd == 63 || cmd == 64) {
                        sendCase17(packet[1], sResCount, 0);
                    }
                }
            });
        }
    }

    private static void handleCommand(byte[] packet) {
        PacketIn in = new PacketIn(packet);
        int cmd = in.readByte() & 0xFF;
        byte seq = in.readByte();
        switch (cmd) {
            case 32: // f0$a: single write (type, addr, value)
                handleSingleWrite(in, seq);
                break;
            case 33: // f0$s: push working list
                handleSetResults(in);
                break;
            case 34: // f0$m: byte/text search
                handleByteSearch(in, seq);
                break;
            case 35: // speedhack params
                sendStatusCode(seq, 18);
                break;
            case 36: // f0$f0: batch read saved items -> case 22
                handleBatchRead(in, seq);
                break;
            case 37: // f0$h0: select process -> case 29 + case 28(1)
                handleSelectProcess(in, seq);
                break;
            case 38: // f0$n: number / range / fuzzy search
                handleNumberSearch(in, seq);
                break;
            case 39: // f0$e0: get/refresh search results (maxCount, offset, filters)
                handleGetResults(in, seq);
                break;
            case 40: // f0$p: freeze add/update
                handleFreezeAdd(in);
                break;
            case 41: // f0$r: freeze remove
                handleFreezeRemove(in);
                break;
            case 42: // reset search
            case 44: // clear search
                clearResultsLocked();
                sendCase17(seq, 0L, 0);
                break;
            case 43: // f0$o: batch write -> case 16 / 22
                handleBatchWrite(in, seq);
                break;
            case 46: // resend search results
            case 60: // refresh search results
                refreshVisibleAndSendCase16(seq);
                break;
            case 47: // init pids
                refreshMaps();
                sendMapsCase29((byte) 0);
                break;
            case 48: // temp path
                break;
            case 50: // f0$g0: sync single read -> case 20
                handleSingleRead(in);
                break;
            case 51: // unused
                sendProcessesCase24(seq);
                break;
            case 52: // f0$t: remove listed results
                handleRemoveResults(in, seq);
                break;
            case 53: // f0$u: toggle pause (in-process safe: acknowledge UI state without SIGSTOP)
                sFakePaused = in.readByte() != 0;
                sendStatusCode(seq, sFakePaused ? 8 : 9);
                break;
            case 54: // f0$w: config
                handleConfig(in);
                break;
            case 55: // f0$i: group / ordered search
                handleGroupSearch(in, seq);
                break;
            case 56: // process list -> case 24
                sendProcessesCase24(seq);
                break;
            case 57: // unrandomizer stop
                sendStatusCode(seq, 18);
                break;
            case 58: // refresh maps -> case 29
                refreshMaps();
                sendMapsCase29(seq);
                break;
            case 59: // f0$h: memory editor block -> case 27
                handleReadBlock(in, seq);
                break;
            case 61: // dump memory
                sendStatusCode(seq, 4);
                break;
            case 62: // copy memory
                handleCopyMemory(in, seq);
                break;
            case 63: // f0$j: address mask search
                handleMaskSearch(in, seq);
                break;
            case 64: // f0$l: pointer search
                handlePointerSearch(in, seq);
                break;
            default:
                break;
        }
    }

    private static void handleConfig(PacketIn in) {
        if (in.remaining() < 24) return;
        in.readInt(); // Config.h memAccess
        in.readInt(); // Config.A
        in.readLong(); // Config.j
        int freezeIntUs = in.readInt(); // Config.m? freeze interval
        sRegionMask = in.readInt();
        if (freezeIntUs >= 30000 && freezeIntUs <= 5000000) {
            rescheduleFreeze(Math.max(35, freezeIntUs / 1000));
        }
    }

    private static void handleSelectProcess(PacketIn in, byte seq) {
        if (in.remaining() >= 4) {
            in.readInt();
        }
        refreshMaps();
        sendMapsCase29(seq);
        sendStatusCode(seq, 1);
    }

    private static void sendProcessesCase24(byte seq) {
        int pid = Process.myPid();
        int uid = Process.myUid();
        int rssKb = readSelfRssKb();
        String pkg = sHostPkg;
        byte[] pkgBytes = pkg.getBytes(StandardCharsets.UTF_8);

        PacketOut out = new PacketOut(64 + pkgBytes.length);
        out.writeByte((byte) 24);
        out.writeByte(seq);
        out.writeInt(pid);
        out.writeInt(uid);
        out.writeByte((byte) (sIs64 ? 1 : 0));
        out.writeInt(0);
        out.writeInt(rssKb);
        out.writeInt(0); // tracerPid must be 0
        out.writeInt(pkgBytes.length);
        out.writeBytes(pkgBytes);
        out.writeInt(0);
        out.finish();
    }

    private static void sendMapsCase29(byte seq) {
        List<Region> copy;
        synchronized (sRegions) {
            copy = new ArrayList<>(sRegions);
        }
        PacketOut out = new PacketOut(Math.max(1024, copy.size() * 48));
        out.writeByte((byte) 29);
        out.writeByte(seq);
        for (Region r : copy) {
            byte[] nameBytes = r.name.getBytes(StandardCharsets.UTF_8);
            if (nameBytes.length > 1000) {
                nameBytes = Arrays.copyOf(nameBytes, 1000);
            }
            out.writeInt(r.ggMask);
            out.writeLong(r.start);
            out.writeLong(r.end);
            out.writeInt(r.perms);
            out.writeInt(nameBytes.length);
            out.writeBytes(nameBytes);
        }
        out.writeInt(0);
        out.finish();
    }

    private static void refreshMaps() {
        List<Region> parsed = new ArrayList<>(512);
        int prevFlags = 0;
        String prevName = "";
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line;
            while ((line = br.readLine()) != null) {
                int dash = line.indexOf('-');
                int space1 = line.indexOf(' ', dash + 1);
                if (dash <= 0 || space1 <= dash) continue;
                int space2 = line.indexOf(' ', space1 + 1);
                if (space2 <= space1) continue;

                long start = Long.parseUnsignedLong(line.substring(0, dash), 16);
                long end = Long.parseUnsignedLong(line.substring(dash + 1, space1), 16);
                if (end <= start) continue;

                String p = line.substring(space1 + 1, space2);
                if (p.length() < 4 || p.charAt(0) != 'r') continue;

                int permBits = 1;
                if (p.charAt(1) == 'w') permBits |= 2;
                if (p.charAt(2) == 'x') permBits |= 4;
                if (p.charAt(3) == 's') permBits |= 8;

                int pathIdx = skipFields(line, space2 + 1, 3);
                String name = pathIdx >= 0 ? line.substring(pathIdx).trim() : "";

                int ggMask = classifyRegion(name, permBits, prevName, prevFlags);
                boolean scanSafe = isSafeToRead(name, permBits);
                parsed.add(new Region(start, end, ggMask, permBits, name, scanSafe));
                prevName = name;
                prevFlags = ggMask;
            }
        } catch (Throwable t) {
            Log.e(TAG, "refreshMaps failed", t);
        }
        synchronized (sRegions) {
            sRegions.clear();
            sRegions.addAll(parsed);
        }
    }

    private static int skipFields(String s, int pos, int count) {
        int i = pos;
        int n = s.length();
        for (int f = 0; f < count; f++) {
            while (i < n && s.charAt(i) == ' ') i++;
            while (i < n && s.charAt(i) != ' ') i++;
        }
        while (i < n && s.charAt(i) == ' ') i++;
        return i < n ? i : -1;
    }

    private static int classifyRegion(String name, int permBits, String prevName, int prevMask) {
        if (name.contains("kgsl") || name.contains("mali") || name.contains("gralloc")
                || name.contains("dmabuf") || name.contains("/dev/dri") || name.contains("/dev/ion")
                || name.contains("dma_heap") || name.contains("MemoryHeapBase")) {
            return 1048576; // V
        }
        boolean writable = (permBits & 2) != 0;
        boolean executable = (permBits & 4) != 0;
        if (!writable) {
            if (executable) {
                if (name.startsWith("/system/") || name.startsWith("/apex/") || name.startsWith("/vendor/")
                        || name.startsWith("/product/") || name.startsWith("/system_ext/") || name.startsWith("/odm/")) {
                    return 32768; // Xs
                }
                return 16384; // Xa
            }
            return -2080896; // O: keep read-only (r--p) pages out of writable A/Jh/Ca/Ch/S regions
        }
        if (name.isEmpty() || name.startsWith("[anon:")) {
            if (name.startsWith("[anon:stack")) {
                return 64; // S: Bionic thread stack_and_tls
            }
            if (name.startsWith("[anon:dalvik-")) {
                if (name.contains("bitmap") || name.contains("card") || name.contains("mark")
                        || name.contains("live") || name.contains("allocation") || name.contains("LinearAlloc")
                        || name.contains("indirect") || name.contains("local") || name.contains("Compiler")
                        || name.contains("mod union") || name.contains("DEX") || name.contains("jit")) {
                    return 65536; // J: ART VM internal metadata/bitmaps (not Java object heap)
                }
                if (name.contains("dalvik-main") || name.contains("dalvik-large")
                        || name.contains("dalvik-free list") || name.contains("dalvik-non moving")
                        || name.contains("dalvik-region") || name.contains("dalvik-bump")
                        || name.contains("dalvik-alloc")) {
                    return 2; // Jh
                }
                return 65536; // J
            }
            if (name.contains("jit-cache")) {
                return 65536; // J
            }
            if (name.contains("libc_malloc") || name.contains("scudo") || name.contains("GWP-ASan") || name.contains("jemalloc")) {
                return 4; // Ca
            }
            if (name.startsWith("[anon:bionic") || name.startsWith("[anon:linker") || name.startsWith("[anon:cfi")
                    || name.startsWith("[anon:signal") || name.startsWith("[anon:atexit")
                    || name.startsWith("[anon:verifier") || name.startsWith("[anon:Thread")
                    || name.startsWith("[anon:System") || name.startsWith("[anon:arc4")) {
                return -2080896; // O: runtime internals
            }
            if (name.equals("[anon:.bss]") || (name.isEmpty() && (prevMask == 8 || prevMask == 16384)
                    && (prevName.endsWith(".so") || prevName.endsWith(".apk")))) {
                return 16; // Cb
            }
            return 32; // A: Anonymous (rw)
        }
        if (name.startsWith("[heap")) return 1; // Ch
        if (name.startsWith("[stack")) return 64; // S
        if (name.contains("ppsspp")) return 262144; // PS
        if (name.contains("ashmem")) {
            return name.contains("dalvik") ? 65536 : 524288; // J or As
        }
        if (name.endsWith(".vdex") || name.endsWith(".odex") || name.endsWith(".oat")
                || name.endsWith(".art") || name.endsWith(".dex") || name.endsWith(".jar")
                || name.endsWith(".prof") || name.endsWith(".dm")
                || name.contains("/oat/") || name.contains("/dalvik-cache/")) {
            return executable ? 16384 : 65536; // J: ART/Dalvik bytecode & metadata (never Cd!)
        }
        if (name.startsWith("/dev/") || name.startsWith("/memfd:") || name.contains("webview")
                || name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc")
                || name.endsWith(".db") || name.endsWith(".db-shm") || name.endsWith(".db-wal")
                || name.endsWith(".cache")) {
            return -2080896; // O: non-game mapped files
        }
        boolean sysPath = name.startsWith("/system/") || name.startsWith("/apex/") || name.startsWith("/vendor/")
                || name.startsWith("/product/") || name.startsWith("/system_ext/") || name.startsWith("/odm/")
                || name.startsWith("/data/misc/");
        if (sysPath) {
            return executable ? 32768 : -2080896; // Xs or O (keep libc/libart rw .data out of Cd)
        }
        if (executable) {
            return 16384; // Xa
        }
        if (name.endsWith(".so") || name.contains(".so.") || name.endsWith(".apk")) {
            return 8; // Cd: app native library .data
        }
        return -2080896; // O: other file-backed rw mappings
    }

    private static boolean isSafeToRead(String name, int permBits) {
        if ((permBits & 1) == 0) return false;
        if (name.equals("[vvar]") || name.equals("[vdso]") || name.equals("[vectors]") || name.equals("[sigpage]") || name.equals("[kuserhelpers]")) {
            return false;
        }
        if (name.startsWith("/dev/")) {
            return name.startsWith("/dev/ashmem") && !name.contains("MemoryHeap");
        }
        return !name.contains("kgsl") && !name.contains("mali") && !name.contains("dmabuf") && !name.contains("dma_heap") && !name.contains("/dev/ion");
    }

    private static List<Region> collectActiveRegions(long memFrom, long memTo) {
        refreshMaps();
        int mask = sRegionMask;
        List<Region> out = new ArrayList<>();
        synchronized (sRegions) {
            for (Region r : sRegions) {
                if (!r.readableForScan) continue;
                if ((r.ggMask & mask) == 0) continue;
                long s = r.start;
                long e = r.end;
                if (memFrom != 0 && Long.compareUnsigned(e, memFrom) <= 0) continue;
                if (memTo != -1L && Long.compareUnsigned(s, memTo) > 0) continue;
                if (memFrom != 0 && Long.compareUnsigned(s, memFrom) < 0) s = memFrom;
                if (memTo != -1L && Long.compareUnsigned(e, memTo) > 0 && memTo != -1L) e = memTo;
                if (Long.compareUnsigned(e, s) > 0) {
                    out.add(new Region(s, e, r.ggMask, r.perms, r.name, true));
                }
            }
        }
        return out;
    }

    private static void handleNumberSearch(PacketIn in, byte seq) {
        sAbort = false;
        long v1 = in.readLong();
        long v2 = in.readLong();
        int xorMask = in.readInt();
        int flags = in.readInt();
        long memFrom = in.readAddr();
        long memTo = in.readAddr();
        in.readAddr(); // limit / max

        int typeMask = flags & 127;
        boolean isRange = (flags & FLAG_RANGE) != 0;
        boolean isFuzzy = (flags & FLAG_FUZZY) != 0;
        int cmpOp = extractCmpOp(flags);

        if (sResCount > 0) {
            refineNumber(seq, v1, v2, typeMask, isRange, isFuzzy, cmpOp);
        } else {
            initialNumberScan(seq, v1, v2, typeMask, isRange, isFuzzy, cmpOp, memFrom, memTo);
        }
    }

    private static int extractCmpOp(int opFlags) {
        if ((opFlags & FLAG_NE) != 0) return FLAG_NE;
        if ((opFlags & FLAG_GE) != 0) return FLAG_GE;
        if ((opFlags & FLAG_LE) != 0) return FLAG_LE;
        return FLAG_EQ;
    }

    private static void initialNumberScan(byte seq, long v1, long v2, int typeMask, boolean isRange, boolean isFuzzy, int cmpOp, long memFrom, long memTo) {
        List<Region> regs = collectActiveRegions(memFrom, memTo);
        long totalBytes = 0;
        for (Region r : regs) totalBytes += (r.end - r.start);

        int cap = MAX_STORED;
        long[] addrs = new long[4096];
        long[] vals = new long[4096];
        int[] types = new int[4096];
        int count = 0;

        // Fast native pipe2 C-level path for common single exact equality searches
        int fastNativeType = (!isRange && !isFuzzy && cmpOp == FLAG_EQ && Integer.bitCount(typeMask) == 1)
                ? toNativeType(typeMask) : -1;
        if (fastNativeType >= 0 && !regs.isEmpty()) {
            long[] starts = new long[regs.size()];
            long[] ends = new long[regs.size()];
            for (int i = 0; i < regs.size(); i++) {
                starts[i] = regs.get(i).start;
                ends[i] = regs.get(i).end;
            }
            byte[] target = encodeValueBytes(v1, typeMask);
            long[] hits = LiveMemoryEditor.nativeScanRegions(starts, ends, fastNativeType, target, cap);
            for (long addr : hits) {
                if (count >= addrs.length) {
                    int nl = Math.min(cap, addrs.length * 2);
                    addrs = Arrays.copyOf(addrs, nl);
                    vals = Arrays.copyOf(vals, nl);
                    types = Arrays.copyOf(types, nl);
                }
                addrs[count] = addr;
                vals[count] = v1;
                types[count] = typeMask;
                count++;
                if (count >= cap) break;
            }
            setResults(seq, addrs, vals, types, count, totalBytes);
            return;
        }

        // Chunked C-pipe reader path supporting Auto (multiple types), Range, Inequality, XOR, and Unknown fuzzy
        boolean multiType = Integer.bitCount(typeMask) > 1;
        boolean wantByte = (typeMask & 1) != 0;
        boolean wantWord = (typeMask & 2) != 0;
        boolean wantDword = (typeMask & 4) != 0;
        boolean wantXor = (typeMask & 8) != 0;
        boolean wantFloat = (typeMask & 16) != 0;
        boolean wantQword = (typeMask & 32) != 0;
        boolean wantDouble = (typeMask & 64) != 0;

        // For Auto integer values, precompute float/double targets cleanly
        float f1 = multiType ? (float) v1 : Float.intBitsToFloat((int) v1);
        float f2 = multiType ? (float) v2 : Float.intBitsToFloat((int) v2);
        double d1 = multiType ? (double) v1 : Double.longBitsToDouble(v1);
        double d2 = multiType ? (double) v2 : Double.longBitsToDouble(v2);

        boolean initialUnknown = isFuzzy && v1 == 0 && cmpOp == FLAG_EQ && !isRange;
        if (initialUnknown && totalBytes > 128L * 1024 * 1024) {
            cap = Math.min(cap, 150_000);
        }

        byte[] buf = new byte[CHUNK_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        long scanned = 0;
        long lastProgress = 0;
        int minStep = wantByte ? 1 : (wantWord && !wantDword && !wantXor && !wantFloat && !wantQword && !wantDouble ? 2 : 4);

        outer:
        for (Region r : regs) {
            long cur = r.start;
            while (Long.compareUnsigned(cur, r.end) < 0) {
                if (sAbort || count >= cap) break outer;
                long rem = r.end - cur;
                int chunk = (int) Math.min(rem, CHUNK_SIZE);
                int read = LiveMemoryEditor.nativeSafeRead(cur, buf, chunk);
                if (read > 0) {
                    for (int off = 0; off < read; off += minStep) {
                        long addr = cur + off;
                        if (initialUnknown) {
                            if (wantDword && (addr & 3) == 0 && off + 4 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getInt(off) & 0xFFFFFFFFL;
                                types[count] = 4;
                                count++;
                            }
                            if (wantFloat && (addr & 3) == 0 && off + 4 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getInt(off) & 0xFFFFFFFFL;
                                types[count] = 16;
                                count++;
                            }
                            if (wantQword && (addr & 3) == 0 && off + 8 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getLong(off);
                                types[count] = 32;
                                count++;
                            }
                            if (wantDouble && (addr & 3) == 0 && off + 8 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getLong(off);
                                types[count] = 64;
                                count++;
                            }
                            if (wantXor && (addr & 3) == 0 && off + 4 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getInt(off) & 0xFFFFFFFFL;
                                types[count] = 8;
                                count++;
                            }
                            if (wantWord && (addr & 1) == 0 && off + 2 <= read) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bb.getShort(off) & 0xFFFFL;
                                types[count] = 2;
                                count++;
                            }
                            if (wantByte) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = buf[off] & 0xFFL;
                                types[count] = 1;
                                count++;
                            }
                            continue;
                        }

                        if (wantDword && (addr & 3) == 0 && off + 4 <= read) {
                            int iv = bb.getInt(off);
                            if (matchInt(iv, v1, v2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = iv & 0xFFFFFFFFL;
                                types[count] = 4;
                                count++;
                            }
                        }
                        if (wantXor && (addr & 3) == 0 && off + 4 <= read) {
                            int raw = bb.getInt(off);
                            int xored = raw ^ (int) addr;
                            if (matchInt(xored, v1, v2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = raw & 0xFFFFFFFFL;
                                types[count] = 8;
                                count++;
                            }
                        }
                        if (wantFloat && (addr & 3) == 0 && off + 4 <= read) {
                            int bits = bb.getInt(off);
                            float fv = Float.intBitsToFloat(bits);
                            if (matchFloat(fv, f1, f2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bits & 0xFFFFFFFFL;
                                types[count] = 16;
                                count++;
                            }
                        }
                        if (wantQword && (addr & 3) == 0 && off + 8 <= read) {
                            long lv = bb.getLong(off);
                            if (matchLong(lv, v1, v2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = lv;
                                types[count] = 32;
                                count++;
                            }
                        }
                        if (wantDouble && (addr & 3) == 0 && off + 8 <= read) {
                            long bits = bb.getLong(off);
                            double dv = Double.longBitsToDouble(bits);
                            if (matchDouble(dv, d1, d2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bits;
                                types[count] = 64;
                                count++;
                            }
                        }
                        if (wantWord && (addr & 1) == 0 && off + 2 <= read) {
                            short sv = bb.getShort(off);
                            if (matchInt(sv, v1, v2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = sv & 0xFFFFL;
                                types[count] = 2;
                                count++;
                            }
                        }
                        if (wantByte) {
                            byte bv = buf[off];
                            if (matchInt(bv, v1, v2, isRange, cmpOp)) {
                                if (count >= addrs.length) {
                                    int nl = Math.min(cap, addrs.length * 2);
                                    if (count >= nl) break outer;
                                    addrs = Arrays.copyOf(addrs, nl);
                                    vals = Arrays.copyOf(vals, nl);
                                    types = Arrays.copyOf(types, nl);
                                }
                                addrs[count] = addr;
                                vals[count] = bv & 0xFFL;
                                types[count] = 1;
                                count++;
                            }
                        }
                    }
                }
                cur += chunk;
                scanned += chunk;
                if (scanned - lastProgress >= 8 * 1024 * 1024) {
                    lastProgress = scanned;
                    sendProgressCase21(seq, scanned, totalBytes, count);
                }
            }
        }
        setResults(seq, addrs, vals, types, count, totalBytes);
    }

    private static int appendRes(long[] addrs, long[] vals, int[] types, int count, int cap, long addr, long val, int type) {
        int nl = Math.min(cap, addrs.length * 2);
        if (count >= nl) return -1;
        addrs[count] = addr;
        vals[count] = val;
        types[count] = type;
        return count + 1;
    }

    private static boolean growCapacityCheck(int count, int cap) {
        return count < cap;
    }

    private static void refineNumber(byte seq, long v1, long v2, int typeMask, boolean isRange, boolean isFuzzy, int cmpOp) {
        int total = sResCount;
        long[] addrs = sResAddrs;
        long[] oldVals = sResVals;
        int[] types = sResTypes;

        int outCount = 0;
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        boolean multiType = Integer.bitCount(typeMask) > 1;
        float f1 = multiType ? (float) v1 : Float.intBitsToFloat((int) v1);
        float f2 = multiType ? (float) v2 : Float.intBitsToFloat((int) v2);
        double d1 = multiType ? (double) v1 : Double.longBitsToDouble(v1);
        double d2 = multiType ? (double) v2 : Double.longBitsToDouble(v2);

        for (int i = 0; i < total; i++) {
            if (sAbort) break;
            int t = types[i];
            if (typeMask != 0 && (t & typeMask) == 0) continue;
            long addr = addrs[i];
            int sz = byteSize(t);
            if (LiveMemoryEditor.nativeSafeRead(addr, buf, sz) != sz) continue;
            long rawNew = readRawFromBuf(bb, 0, t);
            boolean keep;
            if (isFuzzy) {
                keep = matchFuzzy(rawNew, oldVals[i], addr, t, v1, v2, isRange, cmpOp);
            } else {
                if (t == 16) {
                    keep = matchFloat(Float.intBitsToFloat((int) rawNew), f1, f2, isRange, cmpOp);
                } else if (t == 64) {
                    keep = matchDouble(Double.longBitsToDouble(rawNew), d1, d2, isRange, cmpOp);
                } else if (t == 8) {
                    int xored = ((int) rawNew) ^ (int) addr;
                    keep = matchInt(xored, v1, v2, isRange, cmpOp);
                } else if (t == 32) {
                    keep = matchLong(rawNew, v1, v2, isRange, cmpOp);
                } else if (t == 4) {
                    keep = matchInt((int) rawNew, v1, v2, isRange, cmpOp);
                } else if (t == 2) {
                    keep = matchInt((short) rawNew, v1, v2, isRange, cmpOp);
                } else {
                    keep = matchInt((byte) rawNew, v1, v2, isRange, cmpOp);
                }
            }
            if (keep) {
                addrs[outCount] = addr;
                oldVals[outCount] = rawNew;
                types[outCount] = t;
                outCount++;
            }
        }
        setResults(seq, addrs, oldVals, types, outCount, 0L);
    }

    private static void handleGroupSearch(PacketIn in, byte seq) {
        sAbort = false;
        int groupFlags = in.readInt();
        int groupRange = in.readInt();
        long memFrom = in.readAddr();
        long memTo = in.readAddr();
        in.readAddr(); // limit
        int itemCount = in.readInt();
        if (itemCount <= 0 || itemCount > 32) {
            sendCase17(seq, sResCount, 0);
            return;
        }
        int[] iTypes = new int[itemCount];
        boolean[] iRanges = new boolean[itemCount];
        boolean[] iNeg = new boolean[itemCount];
        long[] iv1 = new long[itemCount];
        long[] iv2 = new long[itemCount];
        for (int i = 0; i < itemCount; i++) {
            int f = in.readInt();
            iTypes[i] = f & 127;
            iRanges[i] = (f & FLAG_RANGE) != 0;
            iNeg[i] = (f & FLAG_NE) != 0;
            iv1[i] = in.readLong();
            iv2[i] = in.readLong();
        }
        boolean ordered = (groupFlags & FLAG_ORDERED) != 0;
        if (groupRange < 1) groupRange = 512;
        if (groupRange > 65536) groupRange = 65536;

        List<Region> regs = collectActiveRegions(memFrom, memTo);
        long totalBytes = 0;
        for (Region r : regs) totalBytes += (r.end - r.start);

        long[] outAddrs = new long[4096];
        long[] outVals = new long[4096];
        int[] outTypes = new int[4096];
        int count = 0;

        // Fast path: when item 0 is an exact single-type equality match, use native C pipe2 scan
        // to locate anchor candidates across 1.6+ GB in milliseconds, then verify sibling items locally.
        int anchorNativeType = (!iRanges[0] && !iNeg[0]) ? toNativeType(iTypes[0]) : -1;
        if (anchorNativeType >= 0 && !regs.isEmpty()) {
            long[] starts = new long[regs.size()];
            long[] ends = new long[regs.size()];
            for (int i = 0; i < regs.size(); i++) {
                starts[i] = regs.get(i).start;
                ends[i] = regs.get(i).end;
            }
            byte[] anchorPat = encodeValueBytes(iv1[0], iTypes[0]);
            long[] hits = LiveMemoryEditor.nativeScanRegions(starts, ends, anchorNativeType, anchorPat, MAX_STORED);
            if (hits != null && hits.length > 0) {
                int winPad = ordered ? 0 : (groupRange - 1);
                byte[] winBuf = new byte[winPad + groupRange + 8];
                ByteBuffer wbb = ByteBuffer.wrap(winBuf).order(ByteOrder.LITTLE_ENDIAN);
                java.util.HashSet<Long> emittedKeys = new java.util.HashSet<>();
                for (int hi = 0; hi < hits.length; hi++) {
                    if (sAbort || count >= MAX_STORED) break;
                    long a0 = hits[hi];
                    long winStart = ordered ? a0 : Math.max(0L, a0 - winPad);
                    int anchorOff = (int) (a0 - winStart);
                    int toRead = winPad + groupRange + 8;
                    int read = LiveMemoryEditor.nativeSafeRead(winStart, winBuf, toRead);
                    if (read <= anchorOff) continue;

                    long[] matchedAddrs = new long[itemCount];
                    int[] matchedTypes = new int[itemCount];
                    long[] matchedVals = new long[itemCount];
                    matchedAddrs[0] = a0;
                    matchedTypes[0] = iTypes[0];
                    matchedVals[0] = readRawFromBuf(wbb, anchorOff, iTypes[0]);

                    if (matchRemainingItems(
                            wbb, read, winStart, anchorOff, groupRange, ordered,
                            iTypes, iv1, iv2, iRanges, iNeg, itemCount,
                            matchedAddrs, matchedTypes, matchedVals)) {
                        long groupKey = matchedAddrs[0];
                        if (!ordered) {
                            long minA = matchedAddrs[0];
                            for (int k = 1; k < itemCount; k++) {
                                if (Long.compareUnsigned(matchedAddrs[k], minA) < 0) minA = matchedAddrs[k];
                            }
                            groupKey = minA;
                        }
                        if (emittedKeys.add(groupKey)) {
                            for (int k = 0; k < itemCount; k++) {
                                if (count >= outAddrs.length) {
                                    int nl = Math.min(MAX_STORED, outAddrs.length * 2);
                                    if (count >= nl) break;
                                    outAddrs = Arrays.copyOf(outAddrs, nl);
                                    outVals = Arrays.copyOf(outVals, nl);
                                    outTypes = Arrays.copyOf(outTypes, nl);
                                }
                                outAddrs[count] = matchedAddrs[k];
                                outTypes[count] = matchedTypes[k];
                                outVals[count] = matchedVals[k];
                                count++;
                            }
                        }
                    }
                    if ((hi & 0x3FF) == 0 && hi > 0) {
                        sendProgressCase21(seq, hi, hits.length, count);
                    }
                }
            }
            setResults(seq, outAddrs, outVals, outTypes, count, totalBytes);
            return;
        }

        // General fallback (range, negated, or AUTO multi-type anchor)
        int anchorStep = minAlignForType(iTypes[0]);
        int winPad = ordered ? 0 : (groupRange - 1);
        byte[] buf = new byte[CHUNK_SIZE + groupRange + 8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        java.util.HashSet<Long> emittedKeys = new java.util.HashSet<>();
        long scanned = 0;
        long lastProgress = 0;

        outer:
        for (Region r : regs) {
            long cur = r.start;
            while (Long.compareUnsigned(cur, r.end) < 0) {
                if (sAbort || count >= MAX_STORED) break outer;
                int toRead = (int) Math.min(r.end - cur, buf.length);
                int read = LiveMemoryEditor.nativeSafeRead(cur, buf, toRead);
                if (read >= 1) {
                    int scanLimit = (read == buf.length && Long.compareUnsigned(cur + buf.length, r.end) < 0)
                            ? CHUNK_SIZE : read;
                    for (int off = 0; off < scanLimit; off += anchorStep) {
                        int t0 = matchGroupItemType(bb, off, read, cur + off, iTypes[0], iv1[0], iv2[0], iRanges[0], iNeg[0]);
                        if (t0 == 0) continue;

                        long[] matchedAddrs = new long[itemCount];
                        int[] matchedTypes = new int[itemCount];
                        long[] matchedVals = new long[itemCount];
                        matchedAddrs[0] = cur + off;
                        matchedTypes[0] = t0;
                        matchedVals[0] = readRawFromBuf(bb, off, t0);

                        if (matchRemainingItems(
                                bb, read, cur, off, groupRange, ordered,
                                iTypes, iv1, iv2, iRanges, iNeg, itemCount,
                                matchedAddrs, matchedTypes, matchedVals)) {
                            long groupKey = matchedAddrs[0];
                            if (!ordered) {
                                long minA = matchedAddrs[0];
                                for (int k = 1; k < itemCount; k++) {
                                    if (Long.compareUnsigned(matchedAddrs[k], minA) < 0) minA = matchedAddrs[k];
                                }
                                groupKey = minA;
                            }
                            if (emittedKeys.add(groupKey)) {
                                for (int k = 0; k < itemCount; k++) {
                                    if (count >= outAddrs.length) {
                                        int nl = Math.min(MAX_STORED, outAddrs.length * 2);
                                        if (count >= nl) break outer;
                                        outAddrs = Arrays.copyOf(outAddrs, nl);
                                        outVals = Arrays.copyOf(outVals, nl);
                                        outTypes = Arrays.copyOf(outTypes, nl);
                                    }
                                    outAddrs[count] = matchedAddrs[k];
                                    outTypes[count] = matchedTypes[k];
                                    outVals[count] = matchedVals[k];
                                    count++;
                                }
                            }
                        }
                    }
                }
                int adv = Math.min(CHUNK_SIZE, toRead);
                cur += adv;
                scanned += adv;
                if (scanned - lastProgress >= 8 * 1024 * 1024) {
                    lastProgress = scanned;
                    sendProgressCase21(seq, scanned, totalBytes, count);
                }
                if (toRead < buf.length) break;
            }
        }
        setResults(seq, outAddrs, outVals, outTypes, count, totalBytes);
    }

    private static int minAlignForType(int typeMask) {
        if ((typeMask & 1) != 0) return 1;
        if ((typeMask & 2) != 0) return 2;
        return 4;
    }

    private static boolean matchRemainingItems(
            ByteBuffer bb, int limit, long baseAddr, int anchorOff, int groupRange, boolean ordered,
            int[] iTypes, long[] iv1, long[] iv2, boolean[] iRanges, boolean[] iNeg, int itemCount,
            long[] matchedAddrs, int[] matchedTypes, long[] matchedVals) {
        int[] usedOffs = new int[itemCount];
        usedOffs[0] = anchorOff;
        int minOff = anchorOff;
        int maxOff = anchorOff;
        int searchStart = anchorOff + Math.max(1, byteSize(matchedTypes[0]));

        for (int k = 1; k < itemCount; k++) {
            int step = minAlignForType(iTypes[k]);
            int startK = ordered ? searchStart : Math.max(0, maxOff - groupRange + 1);
            if (step > 1) {
                long addrStart = baseAddr + startK;
                int rem = (int) (addrStart & (step - 1));
                if (rem != 0) startK += (step - rem);
            }
            int endK = ordered
                    ? Math.min(limit, anchorOff + groupRange)
                    : Math.min(limit, minOff + groupRange);
            int foundAt = -1;
            int foundType = 0;
            for (int pos = startK; pos < endK; pos += step) {
                boolean alreadyUsed = false;
                for (int u = 0; u < k; u++) {
                    if (usedOffs[u] == pos) {
                        alreadyUsed = true;
                        break;
                    }
                }
                if (alreadyUsed) continue;
                int t = matchGroupItemType(bb, pos, limit, baseAddr + pos, iTypes[k], iv1[k], iv2[k], iRanges[k], iNeg[k]);
                if (t != 0) {
                    foundAt = pos;
                    foundType = t;
                    break;
                }
            }
            if (foundAt < 0) return false;
            usedOffs[k] = foundAt;
            matchedAddrs[k] = baseAddr + foundAt;
            matchedTypes[k] = foundType;
            matchedVals[k] = readRawFromBuf(bb, foundAt, foundType);
            if (foundAt < minOff) minOff = foundAt;
            if (foundAt > maxOff) maxOff = foundAt;
            if (maxOff - minOff >= groupRange) return false;
            if (ordered) {
                searchStart = foundAt + Math.max(1, byteSize(foundType));
            }
        }
        return true;
    }

    private static void handleByteSearch(PacketIn in, byte seq) {
        sAbort = false;
        int flags = in.readInt();
        long memFrom = in.readAddr();
        long memTo = in.readAddr();
        in.readAddr();
        int len = in.readInt();
        if (len <= 0 || len > 4096 || in.remaining() < len) {
            sendCase17(seq, sResCount, 0);
            return;
        }
        byte[] pat = new byte[len];
        in.readBytes(pat);
        List<Region> regs = collectActiveRegions(memFrom, memTo);
        long[] starts = new long[regs.size()];
        long[] ends = new long[regs.size()];
        for (int i = 0; i < regs.size(); i++) {
            starts[i] = regs.get(i).start;
            ends[i] = regs.get(i).end;
        }
        long[] hits = LiveMemoryEditor.nativeScanRegions(starts, ends, 4 /* TYPE_STR */, pat, MAX_STORED);
        int count = hits.length;
        long[] vals = new long[count];
        int[] types = new int[count];
        byte[] tmp = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(tmp).order(ByteOrder.LITTLE_ENDIAN);
        int resType = (flags & 127) != 0 ? (flags & 127) : 1;
        for (int i = 0; i < count; i++) {
            Arrays.fill(tmp, (byte) 0);
            LiveMemoryEditor.nativeSafeRead(hits[i], tmp, Math.min(8, len));
            vals[i] = bb.getLong(0);
            types[i] = resType;
        }
        setResults(seq, hits, vals, types, count, 0L);
    }

    private static void handleMaskSearch(PacketIn in, byte seq) {
        sAbort = false;
        long addrVal = in.readAddr();
        long maskVal = in.readAddr();
        int typeFlags = in.readInt();
        long memFrom = in.readAddr();
        long memTo = in.readAddr();
        in.readAddr();
        int type = singleConcreteType(typeFlags & 127);
        int sz = byteSize(type);
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);

        if (sResCount > 0) {
            int out = 0;
            for (int i = 0; i < sResCount; i++) {
                if ((sResAddrs[i] & maskVal) == (addrVal & maskVal)) {
                    sResAddrs[out] = sResAddrs[i];
                    sResTypes[out] = sResTypes[i];
                    if (LiveMemoryEditor.nativeSafeRead(sResAddrs[out], buf, sz) == sz) {
                        sResVals[out] = readRawFromBuf(bb, 0, sResTypes[out]);
                    }
                    out++;
                }
            }
            sResCount = out;
            sendResultsPackets(seq);
            return;
        }
        List<Region> regs = collectActiveRegions(memFrom, memTo);
        long[] outAddrs = new long[4096];
        long[] outVals = new long[4096];
        int[] outTypes = new int[4096];
        int count = 0;
        long target = addrVal & maskVal;
        for (Region r : regs) {
            for (long a = r.start; Long.compareUnsigned(a, r.end) < 0 && count < MAX_STORED; a += sz) {
                if ((a & maskVal) == target) {
                    if (LiveMemoryEditor.nativeSafeRead(a, buf, sz) == sz) {
                        if (count >= outAddrs.length) {
                            int nl = Math.min(MAX_STORED, outAddrs.length * 2);
                            outAddrs = Arrays.copyOf(outAddrs, nl);
                            outVals = Arrays.copyOf(outVals, nl);
                            outTypes = Arrays.copyOf(outTypes, nl);
                        }
                        outAddrs[count] = a;
                        outVals[count] = readRawFromBuf(bb, 0, type);
                        outTypes[count] = type;
                        count++;
                    }
                }
            }
        }
        setResults(seq, outAddrs, outVals, outTypes, count, 0L);
    }

    private static void handlePointerSearch(PacketIn in, byte seq) {
        sAbort = false;
        int maxOff = in.readInt();
        int typeFlags = in.readInt();
        long target = in.readAddr();
        long memFrom = in.readAddr();
        long memTo = in.readAddr();
        long rangeLow = target;
        long rangeHigh = target + (maxOff & 0xFFFFL);
        boolean is64 = sIs64;
        int ptrType = is64 ? 32 : 4;
        int ptrSz = is64 ? 8 : 4;
        List<Region> regs = collectActiveRegions(memFrom, memTo);
        byte[] buf = new byte[CHUNK_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        long[] outAddrs = new long[4096];
        long[] outVals = new long[4096];
        int[] outTypes = new int[4096];
        int count = 0;

        outer:
        for (Region r : regs) {
            long cur = r.start;
            while (Long.compareUnsigned(cur, r.end) < 0) {
                if (sAbort || count >= MAX_STORED) break outer;
                int toRead = (int) Math.min(r.end - cur, CHUNK_SIZE);
                int read = LiveMemoryEditor.nativeSafeRead(cur, buf, toRead);
                for (int off = 0; off + ptrSz <= read; off += ptrSz) {
                    long pv = is64 ? bb.getLong(off) : (bb.getInt(off) & 0xFFFFFFFFL);
                    if (Long.compareUnsigned(pv, rangeLow) >= 0 && Long.compareUnsigned(pv, rangeHigh) <= 0) {
                        if (count >= outAddrs.length) {
                            int nl = Math.min(MAX_STORED, outAddrs.length * 2);
                            if (count >= nl) break outer;
                            outAddrs = Arrays.copyOf(outAddrs, nl);
                            outVals = Arrays.copyOf(outVals, nl);
                            outTypes = Arrays.copyOf(outTypes, nl);
                        }
                        outAddrs[count] = cur + off;
                        outVals[count] = pv;
                        outTypes[count] = ptrType;
                        count++;
                    }
                }
                cur += toRead;
            }
        }
        setResults(seq, outAddrs, outVals, outTypes, count, 0L);
    }

    private static void handleSetResults(PacketIn in) {
        if (in.remaining() < 4) return;
        int n = in.readInt();
        if (n <= 0) return;
        int cap = Math.min(n, MAX_STORED);
        long[] addrs = new long[cap];
        long[] vals = new long[cap];
        int[] types = new int[cap];
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int i = 0;
        while (i < cap && in.remaining() >= 4 + (sIs64 ? 8 : 4)) {
            int t = in.readInt();
            long a = in.readAddr();
            int sz = byteSize(t);
            addrs[i] = a;
            types[i] = t;
            vals[i] = LiveMemoryEditor.nativeSafeRead(a, buf, sz) == sz ? readRawFromBuf(bb, 0, t) : 0L;
            i++;
        }
        sResAddrs = addrs;
        sResVals = vals;
        sResTypes = types;
        sResCount = i;
    }

    private static void handleRemoveResults(PacketIn in, byte seq) {
        if (in.remaining() < 4 || sResCount == 0) {
            sendResultsPackets(seq);
            return;
        }
        int n = in.readInt();
        java.util.HashSet<Long> rem = new java.util.HashSet<>(n);
        for (int i = 0; i < n && in.remaining() >= 4 + (sIs64 ? 8 : 4); i++) {
            in.readInt();
            rem.add(in.readAddr());
        }
        int out = 0;
        for (int i = 0; i < sResCount; i++) {
            if (!rem.contains(sResAddrs[i])) {
                sResAddrs[out] = sResAddrs[i];
                sResVals[out] = sResVals[i];
                sResTypes[out] = sResTypes[i];
                out++;
            }
        }
        sResCount = out;
        sendResultsPackets(seq);
    }

    private static void handleBatchRead(PacketIn in, byte seq) {
        if (in.remaining() < 4) return;
        int count = in.readInt();
        PacketOut out = new PacketOut(Math.max(128, count * 20));
        out.writeByte((byte) 22);
        out.writeByte(seq);
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        while (in.remaining() >= 4) {
            int type = in.readInt();
            if (type == 0) break;
            long addr = in.readAddr();
            int sz = byteSize(type);
            long val = LiveMemoryEditor.nativeSafeRead(addr, buf, sz) == sz ? readRawFromBuf(bb, 0, type) : 0L;
            out.writeInt(type);
            out.writeAddr(addr);
            out.writeLong(val);
        }
        out.writeInt(0);
        out.finish();
    }

    private static void handleSingleRead(PacketIn in) {
        long addr = in.readAddr();
        int typeFlags = in.readInt();
        int sz = byteSize(typeFlags & 127);
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        long val = LiveMemoryEditor.nativeSafeRead(addr, buf, sz) == sz ? readRawFromBuf(bb, 0, typeFlags & 127) : 0L;
        PacketOut out = new PacketOut(32);
        out.writeByte((byte) 20);
        out.writeByte((byte) 0);
        out.writeByte((byte) 0);
        out.writeAddr(addr);
        out.writeInt(typeFlags);
        out.writeLong(val);
        out.finish();
    }

    private static void handleReadBlock(PacketIn in, byte seq) {
        long baseAddr = in.readAddr();
        int len = in.readInt();
        if (len <= 0 || len > 65536) len = 8192;
        byte[] data = new byte[len];
        int page = 4096;
        byte[] tmp = new byte[page];
        for (int off = 0; off < len; off += page) {
            int chunk = Math.min(page, len - off);
            if (LiveMemoryEditor.nativeSafeRead(baseAddr + off, tmp, chunk) > 0) {
                System.arraycopy(tmp, 0, data, off, chunk);
            }
        }
        PacketOut out = new PacketOut(len + 32);
        out.writeByte((byte) 27);
        out.writeByte(seq);
        out.writeAddr(baseAddr);
        out.writeInt(len);
        out.writeBytes(data);
        out.finish();
    }

    private static void handleSingleWrite(PacketIn in, byte seq) {
        int type = in.readInt();
        long addr = in.readAddr();
        long val = in.readLong();
        writeTypedValue(addr, type, val);
        sendResultsPackets(seq);
    }

    private static void handleBatchWrite(PacketIn in, byte seq) {
        if (in.remaining() < 4) return;
        int cnt = in.readInt(); // count
        android.util.Log.i("LSPatch-MemEdit", "handleBatchWrite start cnt=" + cnt + " rem=" + in.remaining());
        List<long[]> written = new ArrayList<>();
        int idx = 0;
        int okCount = 0;
        StringBuilder sb = new StringBuilder();
        while (in.remaining() >= 4) {
            int type = in.readInt();
            if (type == 0) break;
            long addr = in.readAddr();
            long val = in.readLong();
            int extra = in.remaining() >= 4 ? in.readInt() : 0;
            String regDesc = describeAddrRegion(addr);
            boolean ok = writeTypedValue(addr, type, val);
            if (ok) okCount++;
            if (idx < 8 || !ok || idx >= cnt - 4) {
                sb.append('[').append(idx).append(":0x").append(Long.toHexString(addr))
                  .append('=').append(val).append('(').append(ok).append(',').append(regDesc).append(")] ");
            }
            idx++;
            written.add(new long[]{type, addr, val});
        }
        android.util.Log.i("LSPatch-MemEdit", "handleBatchWrite writes=" + idx + " ok=" + okCount + " sample=" + sb);
        // Keep case 22 & 23 & 16 in sync with newly written values
        PacketOut p22 = new PacketOut(64 + written.size() * 20);
        p22.writeByte((byte) 22);
        p22.writeByte(seq);
        for (long[] w : written) {
            p22.writeInt((int) w[0]);
            p22.writeAddr(w[1]);
            p22.writeLong(w[2]);
            synchronized (sFreezes) {
                FreezeEntry fe = sFreezes.get(w[1]);
                if (fe != null) fe.value = w[2];
            }
        }
        p22.writeInt(0);
        p22.finish();

        PacketOut p23 = new PacketOut(64 + written.size() * 20);
        p23.writeByte((byte) 23);
        p23.writeByte((byte) 0);
        for (long[] w : written) {
            p23.writeInt((int) w[0]);
            p23.writeAddr(w[1]);
            p23.writeLong(w[2]);
        }
        p23.writeInt(0);
        p23.finish();

        android.util.Log.i("LSPatch-MemEdit", "handleBatchWrite finished written=" + written.size());
        refreshVisibleAndSendCase16((byte) 0);
    }

    private static String describeAddrRegion(long addr) {
        synchronized (sRegions) {
            for (Region r : sRegions) {
                if (Long.compareUnsigned(r.start, addr) <= 0 && Long.compareUnsigned(addr, r.end) < 0) {
                    return r.ggMask + "/p" + r.perms + ":" + r.name;
                }
            }
        }
        return "unmapped";
    }

    private static void handleCopyMemory(PacketIn in, byte seq) {
        long from = in.readAddr();
        long to = in.readAddr();
        int len = in.readInt();
        if (len <= 0 || len > 16 * 1024 * 1024) {
            sendStatusCode(seq, 6);
            return;
        }
        byte[] buf = new byte[4096];
        int off = 0;
        while (off < len) {
            int c = Math.min(buf.length, len - off);
            if (LiveMemoryEditor.nativeSafeRead(from + off, buf, c) != c || !LiveMemoryEditor.nativeSafeWrite(to + off, buf, c)) {
                sendStatusCode(seq, 6);
                return;
            }
            off += c;
        }
        sendStatusCode(seq, 5);
    }

    private static void handleFreezeAdd(PacketIn in) {
        int added = 0;
        synchronized (sFreezes) {
            while (in.remaining() >= 4) {
                int type = in.readInt();
                if (type == 0) break;
                long addr = in.readAddr();
                long val = in.readLong();
                byte ftype = in.readByte();
                long fto = in.readLong();
                long fstep = in.readLong();
                sFreezes.put(addr, new FreezeEntry(addr, type & 127, val, ftype, fto, fstep));
                boolean ok = writeTypedValue(addr, type, val);
                added++;
                if (added <= 4) {
                    Log.i(TAG, "handleFreezeAdd addr=0x" + Long.toHexString(addr) + " type=" + (type & 127) + " ftype=" + ftype + " val=" + val + " ok=" + ok);
                }
            }
        }
    }

    private static void handleFreezeRemove(PacketIn in) {
        synchronized (sFreezes) {
            while (in.remaining() >= 4) {
                int type = in.readInt();
                if (type == 0) break;
                long addr = in.readAddr();
                sFreezes.remove(addr);
            }
        }
    }

    private static void tickFreeze() {
        List<FreezeEntry> snap;
        synchronized (sFreezes) {
            if (sFreezes.isEmpty()) return;
            snap = new ArrayList<>(sFreezes.values());
        }
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        for (FreezeEntry fe : snap) {
            int sz = byteSize(fe.type);
            if (fe.freezeType == 1 || fe.freezeType == 2) {
                if (LiveMemoryEditor.nativeSafeRead(fe.addr, buf, sz) == sz) {
                    long cur = readRawFromBuf(bb, 0, fe.type);
                    if (fe.type == 16) {
                        float cf = Float.intBitsToFloat((int) cur);
                        float sf = Float.intBitsToFloat((int) fe.value);
                        if ((fe.freezeType == 1 && cf < sf) || (fe.freezeType == 2 && cf > sf)) {
                            writeTypedValue(fe.addr, fe.type, fe.value);
                        } else {
                            fe.value = cur;
                        }
                    } else if (fe.type == 64) {
                        double cd = Double.longBitsToDouble(cur);
                        double sd = Double.longBitsToDouble(fe.value);
                        if ((fe.freezeType == 1 && cd < sd) || (fe.freezeType == 2 && cd > sd)) {
                            writeTypedValue(fe.addr, fe.type, fe.value);
                        } else {
                            fe.value = cur;
                        }
                    } else {
                        if ((fe.freezeType == 1 && cur < fe.value) || (fe.freezeType == 2 && cur > fe.value)) {
                            writeTypedValue(fe.addr, fe.type, fe.value);
                        } else {
                            fe.value = cur;
                        }
                    }
                }
            } else {
                writeTypedValue(fe.addr, fe.type, fe.value);
            }
        }
    }

    private static synchronized void rescheduleFreeze(int intervalMs) {
        if (sFreezeTask != null) {
            sFreezeTask.cancel(false);
        }
        if (sFreezeExec != null && !sFreezeExec.isShutdown()) {
            sFreezeTask = sFreezeExec.scheduleWithFixedDelay(() -> {
                if (sRunning) {
                    try {
                        tickFreeze();
                    } catch (Throwable ignored) {}
                }
            }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized void stopFreeze() {
        if (sFreezeTask != null) {
            sFreezeTask.cancel(false);
            sFreezeTask = null;
        }
    }

    private static void clearResultsLocked() {
        sResAddrs = new long[0];
        sResVals = new long[0];
        sResTypes = new int[0];
        sResCount = 0;
    }

    private static void setResults(byte seq, long[] addrs, long[] vals, int[] types, int count, long scannedBytes) {
        sResAddrs = addrs;
        sResVals = vals;
        sResTypes = types;
        sResCount = count;
        sendCase17(seq, count, 0);
        sendCase16(seq);
    }

    private static void handleGetResults(PacketIn in, byte seq) {
        if (in.remaining() >= 4) {
            int maxShow = in.readInt();
            if (maxShow > 0 && maxShow <= MAX_STORED) {
                sMaxShow = maxShow;
            }
        }
        if (in.remaining() >= 4) {
            int offset = in.readInt();
            sShowOffset = Math.max(0, offset);
        }
        refreshVisibleAndSendCase16(seq);
    }

    /**
     * Re-reads live memory for the currently displayed slice and replies ONLY with case 16.
     * Note: Must NOT emit case 17 here because MainService.o0() handles case 17 by calling D0(true) -> cmd 39,
     * which would otherwise create an infinite refresh loop.
     */
    private static void refreshVisibleAndSendCase16(byte seq) {
        byte[] buf = new byte[8];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int start = Math.min(sShowOffset, sResCount);
        int end = Math.min(sResCount, start + sMaxShow);
        int showCount = Math.max(0, end - start);
        PacketOut out = new PacketOut(16 + showCount * 24);
        out.writeByte((byte) 16);
        out.writeByte(seq);
        out.writeInt(0);
        for (int i = start; i < end; i++) {
            int sz = byteSize(sResTypes[i]);
            long liveVal = (LiveMemoryEditor.nativeSafeRead(sResAddrs[i], buf, sz) == sz)
                    ? readRawFromBuf(bb, 0, sResTypes[i])
                    : sResVals[i];
            out.writeAddr(sResAddrs[i]);
            out.writeLong(liveVal);
            out.writeInt(sResTypes[i]);
        }
        out.finish();
    }

    private static void sendResultsPackets(byte seq) {
        sendCase17(seq, sResCount, 0);
        sendCase16(seq);
    }

    private static void sendCase16(byte seq) {
        int start = Math.min(sShowOffset, sResCount);
        int end = Math.min(sResCount, start + sMaxShow);
        int showCount = Math.max(0, end - start);
        PacketOut out = new PacketOut(16 + showCount * 24);
        out.writeByte((byte) 16);
        out.writeByte(seq);
        out.writeInt(0);
        for (int i = start; i < end; i++) {
            out.writeAddr(sResAddrs[i]);
            out.writeLong(sResVals[i]);
            out.writeInt(sResTypes[i]);
        }
        out.finish();
    }

    private static void sendCase17(byte seq, long foundCount, int status) {
        PacketOut out = new PacketOut(32);
        out.writeByte((byte) 17);
        out.writeByte(seq);
        out.writeAddr(foundCount);
        out.writeAddr(0L);
        out.writeInt(status);
        out.finish();
    }

    private static void sendProgressCase21(byte seq, long done, long total, long found) {
        PacketOut out = new PacketOut(32);
        out.writeByte((byte) 21);
        out.writeByte(seq);
        out.writeAddr(done);
        out.writeAddr(total);
        out.writeAddr(found);
        out.finish();
    }

    private static void sendStatusCode(byte seq, int code) {
        PacketOut out = new PacketOut(16);
        out.writeByte((byte) 28);
        out.writeByte(seq);
        out.writeInt(code);
        out.writeByte((byte) 0);
        out.finish();
    }

    private static boolean writeTypedValue(long addr, int type, long val) {
        int sz = byteSize(type & 127);
        byte[] data = new byte[sz];
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (sz == 1) {
            data[0] = (byte) val;
        } else if (sz == 2) {
            bb.putShort(0, (short) val);
        } else if (sz == 4) {
            bb.putInt(0, (int) val);
        } else {
            bb.putLong(0, val);
        }
        return LiveMemoryEditor.nativeSafeWrite(addr, data, sz);
    }

    private static long readRawFromBuf(ByteBuffer bb, int off, int type) {
        int t = type & 127;
        if (t == 1) return bb.get(off) & 0xFFL;
        if (t == 2) return bb.getShort(off) & 0xFFFFL;
        if (t == 4 || t == 8 || t == 16) return bb.getInt(off) & 0xFFFFFFFFL;
        return bb.getLong(off);
    }

    private static int singleConcreteType(int t) {
        if ((t & 4) != 0) return 4;
        if ((t & 32) != 0) return 32;
        if ((t & 16) != 0) return 16;
        if ((t & 64) != 0) return 64;
        if ((t & 2) != 0) return 2;
        if ((t & 8) != 0) return 8;
        return 1;
    }

    private static int matchGroupItemType(ByteBuffer bb, int off, int limit, long addr, int typeMask, long v1, long v2, boolean isRange, boolean neg) {
        int matchedType = 0;
        boolean multi = Integer.bitCount(typeMask) > 1;
        if ((typeMask & 4) != 0 && (addr & 3) == 0 && off + 4 <= limit) {
            if (matchInt(bb.getInt(off), v1, v2, isRange, FLAG_EQ)) matchedType = 4;
        }
        if (matchedType == 0 && (typeMask & 8) != 0 && (addr & 3) == 0 && off + 4 <= limit) {
            if (matchInt(bb.getInt(off) ^ (int) addr, v1, v2, isRange, FLAG_EQ)) matchedType = 8;
        }
        if (matchedType == 0 && (typeMask & 16) != 0 && (addr & 3) == 0 && off + 4 <= limit) {
            float f1 = multi ? (float) v1 : Float.intBitsToFloat((int) v1);
            float f2 = multi ? (float) v2 : Float.intBitsToFloat((int) v2);
            if (matchFloat(Float.intBitsToFloat(bb.getInt(off)), f1, f2, isRange, FLAG_EQ)) matchedType = 16;
        }
        if (matchedType == 0 && (typeMask & 32) != 0 && (addr & 3) == 0 && off + 8 <= limit) {
            if (matchLong(bb.getLong(off), v1, v2, isRange, FLAG_EQ)) matchedType = 32;
        }
        if (matchedType == 0 && (typeMask & 64) != 0 && (addr & 3) == 0 && off + 8 <= limit) {
            double d1 = multi ? (double) v1 : Double.longBitsToDouble(v1);
            double d2 = multi ? (double) v2 : Double.longBitsToDouble(v2);
            if (matchDouble(Double.longBitsToDouble(bb.getLong(off)), d1, d2, isRange, FLAG_EQ)) matchedType = 64;
        }
        if (matchedType == 0 && (typeMask & 2) != 0 && (addr & 1) == 0 && off + 2 <= limit) {
            if (matchInt(bb.getShort(off), v1, v2, isRange, FLAG_EQ)) matchedType = 2;
        }
        if (matchedType == 0 && (typeMask & 1) != 0 && off + 1 <= limit) {
            if (matchInt(bb.get(off), v1, v2, isRange, FLAG_EQ)) matchedType = 1;
        }
        if (neg) {
            return matchedType == 0 ? singleConcreteType(typeMask) : 0;
        }
        return matchedType;
    }

    private static boolean matchFuzzy(long rawNew, long rawOld, long addr, int t, long d1, long d2, boolean isRange, int cmpOp) {
        if (t == 16) {
            float nv = Float.intBitsToFloat((int) rawNew);
            float ov = Float.intBitsToFloat((int) rawOld);
            float diff = nv - ov;
            float f1 = Float.intBitsToFloat((int) d1);
            float f2 = Float.intBitsToFloat((int) d2);
            if (Float.isNaN(nv) || Float.isNaN(ov)) return false;
            if (isRange) {
                boolean in = diff >= Math.min(f1, f2) && diff <= Math.max(f1, f2);
                return cmpOp == FLAG_NE ? !in : in;
            }
            if (d1 == 0) {
                if (cmpOp == FLAG_EQ) return nv == ov;
                if (cmpOp == FLAG_NE) return nv != ov;
                if (cmpOp == FLAG_GE) return nv > ov;
                return nv < ov;
            }
            if (cmpOp == FLAG_NE) return Math.abs(diff - f1) > 1e-4f;
            if (cmpOp == FLAG_GE) return diff > f1;
            if (cmpOp == FLAG_LE) return diff < f1;
            return Math.abs(diff - f1) < 1e-3f;
        }
        if (t == 64) {
            double nv = Double.longBitsToDouble(rawNew);
            double ov = Double.longBitsToDouble(rawOld);
            double diff = nv - ov;
            double dv1 = Double.longBitsToDouble(d1);
            double dv2 = Double.longBitsToDouble(d2);
            if (Double.isNaN(nv) || Double.isNaN(ov)) return false;
            if (isRange) {
                boolean in = diff >= Math.min(dv1, dv2) && diff <= Math.max(dv1, dv2);
                return cmpOp == FLAG_NE ? !in : in;
            }
            if (d1 == 0) {
                if (cmpOp == FLAG_EQ) return nv == ov;
                if (cmpOp == FLAG_NE) return nv != ov;
                if (cmpOp == FLAG_GE) return nv > ov;
                return nv < ov;
            }
            if (cmpOp == FLAG_NE) return Math.abs(diff - dv1) > 1e-6;
            if (cmpOp == FLAG_GE) return diff > dv1;
            if (cmpOp == FLAG_LE) return diff < dv1;
            return Math.abs(diff - dv1) < 1e-5;
        }
        long nv = signExtend(rawNew, t, addr);
        long ov = signExtend(rawOld, t, addr);
        if (isRange) {
            long lo = Math.min(d1, d2);
            long hi = Math.max(d1, d2);
            long diff = nv - ov;
            boolean in = diff >= lo && diff <= hi;
            return cmpOp == FLAG_NE ? !in : in;
        }
        if (cmpOp == FLAG_EQ) return nv == ov + d1;
        if (cmpOp == FLAG_NE) return nv != ov + d1;
        if (cmpOp == FLAG_GE) return d1 == 0 ? nv > ov : nv > ov + d1;
        return d1 == 0 ? nv < ov : nv < ov + d1;
    }

    private static long signExtend(long raw, int t, long addr) {
        if (t == 1) return (byte) raw;
        if (t == 2) return (short) raw;
        if (t == 4) return (int) raw;
        if (t == 8) return ((int) raw) ^ (int) addr;
        return raw;
    }

    private static boolean matchInt(int val, long v1, long v2, boolean isRange, int cmpOp) {
        long lv = val;
        if (isRange) {
            long lo = Math.min(v1, v2);
            long hi = Math.max(v1, v2);
            boolean in = lv >= lo && lv <= hi;
            return cmpOp == FLAG_NE ? !in : in;
        }
        if (cmpOp == FLAG_NE) return lv != v1;
        if (cmpOp == FLAG_GE) return lv >= v1;
        if (cmpOp == FLAG_LE) return lv <= v1;
        return lv == v1;
    }

    private static boolean matchLong(long lv, long v1, long v2, boolean isRange, int cmpOp) {
        if (isRange) {
            long lo = Math.min(v1, v2);
            long hi = Math.max(v1, v2);
            boolean in = lv >= lo && lv <= hi;
            return cmpOp == FLAG_NE ? !in : in;
        }
        if (cmpOp == FLAG_NE) return lv != v1;
        if (cmpOp == FLAG_GE) return lv >= v1;
        if (cmpOp == FLAG_LE) return lv <= v1;
        return lv == v1;
    }

    private static boolean matchFloat(float fv, float f1, float f2, boolean isRange, int cmpOp) {
        if (Float.isNaN(fv) || Float.isNaN(f1)) return false;
        if (isRange) {
            float lo = Math.min(f1, f2);
            float hi = Math.max(f1, f2);
            boolean in = fv >= lo && fv <= hi;
            return cmpOp == FLAG_NE ? !in : in;
        }
        if (cmpOp == FLAG_EQ) return Math.abs(fv - f1) < 1e-3f;
        if (cmpOp == FLAG_NE) return Math.abs(fv - f1) >= 1e-3f;
        if (cmpOp == FLAG_GE) return fv >= f1;
        return fv <= f1;
    }

    private static boolean matchDouble(double dv, double d1, double d2, boolean isRange, int cmpOp) {
        if (Double.isNaN(dv) || Double.isNaN(d1)) return false;
        if (isRange) {
            double lo = Math.min(d1, d2);
            double hi = Math.max(d1, d2);
            boolean in = dv >= lo && dv <= hi;
            return cmpOp == FLAG_NE ? !in : in;
        }
        if (cmpOp == FLAG_EQ) return Math.abs(dv - d1) < 1e-5;
        if (cmpOp == FLAG_NE) return Math.abs(dv - d1) >= 1e-5;
        if (cmpOp == FLAG_GE) return dv >= d1;
        return dv <= d1;
    }

    private static byte[] encodeValueBytes(long val, int type) {
        int sz = byteSize(type);
        byte[] out = new byte[sz];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        if (sz == 1) out[0] = (byte) val;
        else if (sz == 2) bb.putShort(0, (short) val);
        else if (sz == 4) bb.putInt(0, (int) val);
        else bb.putLong(0, val);
        return out;
    }

    private static int toNativeType(int ggType) {
        switch (ggType) {
            case 4: return 0;  // TYPE_I32
            case 32: return 1; // TYPE_I64
            case 16: return 2; // TYPE_F32
            case 64: return 3; // TYPE_F64
            case 2: return 5;  // TYPE_I16
            case 1: return 6;  // TYPE_I8
            default: return -1;
        }
    }

    private static int byteSize(int ggType) {
        if ((ggType & 96) != 0) return 8;
        if ((ggType & 28) != 0) return 4;
        if ((ggType & 2) != 0) return 2;
        return 1;
    }

    public static boolean is64Bit() {
        return Process.is64Bit();
    }

    public static int readSelfRssKb() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/statm"))) {
            String line = br.readLine();
            if (line != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) {
                    return (int) (Long.parseLong(parts[1]) * 4L);
                }
            }
        } catch (Throwable ignored) {}
        return 65536;
    }

    private static final class PacketIn {
        private final ByteBuffer bb;

        PacketIn(byte[] data) {
            this.bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        }

        int remaining() {
            return bb.remaining();
        }

        byte readByte() {
            return bb.remaining() >= 1 ? bb.get() : 0;
        }

        int readInt() {
            return bb.remaining() >= 4 ? bb.getInt() : 0;
        }

        long readLong() {
            return bb.remaining() >= 8 ? bb.getLong() : 0L;
        }

        long readAddr() {
            return sIs64 ? readLong() : (readInt() & 0xFFFFFFFFL);
        }

        void readBytes(byte[] dst) {
            int n = Math.min(dst.length, bb.remaining());
            if (n > 0) bb.get(dst, 0, n);
        }
    }

    private static final class PacketOut {
        private final ByteArrayOutputStream bos;
        private final byte[] tmp = new byte[8];
        private final ByteBuffer bb = ByteBuffer.wrap(tmp).order(ByteOrder.LITTLE_ENDIAN);

        PacketOut(int cap) {
            this.bos = new ByteArrayOutputStream(cap);
        }

        void writeByte(byte b) {
            bos.write(b);
        }

        void writeBytes(byte[] b) {
            if (b != null && b.length > 0) {
                bos.write(b, 0, b.length);
            }
        }

        void writeInt(int v) {
            bb.putInt(0, v);
            bos.write(tmp, 0, 4);
        }

        void writeLong(long v) {
            bb.putLong(0, v);
            bos.write(tmp, 0, 8);
        }

        void writeAddr(long addr) {
            if (sIs64) {
                writeLong(addr);
            } else {
                writeInt((int) addr);
            }
        }

        void finish() {
            bos.write(3); // ETX sentinel expected by InOut.k()
            byte[] bodyWithEtx = bos.toByteArray();
            int len = bodyWithEtx.length;
            byte[] framed = new byte[5 + len];
            framed[0] = 2; // STX sentinel expected by InOut.k()
            framed[1] = (byte) (len & 0xFF);
            framed[2] = (byte) ((len >>> 8) & 0xFF);
            framed[3] = (byte) ((len >>> 16) & 0xFF);
            framed[4] = (byte) ((len >>> 24) & 0xFF);
            System.arraycopy(bodyWithEtx, 0, framed, 5, len);
            PacketSink sink = sSink;
            if (sink != null) {
                sink.onFrame(framed);
            }
        }
    }
}

package org.lsposed.patch;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.lsposed.lspatch.share.Constants;
import org.lsposed.patch.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import pxb.android.axml.Axml;
import pxb.android.axml.AxmlReader;

/**
 * Evidence-based post-patch/repatch verifier that records real step timings during patching,
 * then re-opens the written output APK fresh from disk to verify every verdict against actual
 * output bytes (never trusting in-memory flags set during patching).
 */
public final class RepatchVerifier {

    public static final String PATCH_LEDGER_ASSET_PATH = "assets/lspatch/patch_ledger.json";

    private static final SimpleDateFormat TS_FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);

    private RepatchVerifier() {}

    public static final class DexSnapshot {
        public final String name;
        public final long size;
        public final String sha256;
        public final boolean isMetaloader;

        public DexSnapshot(String name, long size, String sha256, boolean isMetaloader) {
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
            this.isMetaloader = isMetaloader;
        }
    }

    public static final class RunAudit {
        public final long startMs = System.currentTimeMillis();

        // Config used
        public int sigBypassLevel;
        public boolean useMicroG;
        public String microGVendor;
        public boolean storageRedirectEnabled;
        public String containerPath;

        // Repatch state
        public boolean isRepatch;
        public long inputApkBytes;

        // Signature source
        public String originalSignatureSource;
        public String expectedOriginalSignature;

        // Manifest meta-data tracking
        public final List<String> inputMetaDataNodes = new ArrayList<>();
        public final List<String> removedMetaDataNodes = new ArrayList<>();
        public final List<String> addedMetaDataNodes = new ArrayList<>();

        // Dex tracking
        public final List<DexSnapshot> inputDexEntries = new ArrayList<>();
        public final Map<String, String> skippedDexReasons = new LinkedHashMap<>();

        // Ledger before
        public String inputLedgerJson;

        public void logStep(Logger logger, String stepName, long stepStartMs) {
            long dur = System.currentTimeMillis() - stepStartMs;
            logger.i("[" + nowTs() + "] [step] " + stepName + " (" + dur + "ms)");
        }
    }

    private static String nowTs() {
        synchronized (TS_FMT) {
            return TS_FMT.format(new Date());
        }
    }

    public static String sha256Hex(byte[] bytes) {
        if (bytes == null) return "null";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "sha256_error:" + t.getMessage();
        }
    }

    public static String sha256Hex(String text) {
        if (text == null || text.isEmpty()) return "null";
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] readAllBytes(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static boolean isMetaloaderBytes(byte[] dexBytes) {
        if (dexBytes == null || dexBytes.length == 0 || dexBytes.length > 65536) return false;
        String ascii = new String(dexBytes, StandardCharsets.ISO_8859_1);
        return ascii.contains("LSPAppComponentFactoryStub");
    }

    public static List<String> listLspatchMetaDataNodes(byte[] axmlBytes) throws Exception {
        List<String> nodes = new ArrayList<>();
        Axml axml = new Axml();
        new AxmlReader(axmlBytes).accept(axml);
        for (Axml.Node root : axml.firsts) {
            if (!"manifest".equals(root.name)) continue;
            for (Axml.Node app : root.children) {
                if (!"application".equals(app.name)) continue;
                for (Axml.Node child : app.children) {
                    if (!"meta-data".equals(child.name)) continue;
                    String name = null;
                    String val = null;
                    for (Axml.Node.Attr attr : child.attrs) {
                        if ("name".equals(attr.name) && attr.value instanceof String) {
                            name = (String) attr.value;
                        } else if ("value".equals(attr.name) && attr.value != null) {
                            val = String.valueOf(attr.value);
                        }
                    }
                    if ("lspatch".equals(name) || "fake-signature".equals(name)) {
                        String valDesc = val != null
                                ? "len=" + val.length() + ",sha256=" + sha256Hex(val).substring(0, 12) + "..."
                                : "none";
                        nodes.add("meta-data[name=" + name + ", " + valDesc + "]");
                    }
                }
            }
        }
        return nodes;
    }

    /**
     * Re-opens {@code outputApk} fresh from disk and prints the complete process log, diffs,
     * and read-back PASS/WARN summary into {@code logger}.
     */
    public static void verifyAndLog(File inputApk, File outputApk, RunAudit audit, Logger logger) {
        long verifyStart = System.currentTimeMillis();
        List<String> verdicts = new ArrayList<>();
        boolean hasWarn = false;
        boolean hasFail = false;

        logger.i("");
        logger.i("=== Repatch Process Log & Read-Back Verification ===");
        logger.i("[" + nowTs() + "] Mode: " + (audit.isRepatch ? "REPATCH (already-patched input)" : "FRESH PATCH"));

        // 1. Config used
        StringBuilder cfgLine = new StringBuilder();
        cfgLine.append("sigBypass=lv").append(audit.sigBypassLevel);
        cfgLine.append(", microG=").append(audit.useMicroG ? "ON" : "OFF");
        if (audit.useMicroG && audit.microGVendor != null && !audit.microGVendor.isEmpty()) {
            cfgLine.append("(").append(audit.microGVendor).append(")");
        }
        cfgLine.append(", storageRedirect=").append(audit.storageRedirectEnabled ? "ON" : "OFF");
        if (audit.storageRedirectEnabled && audit.containerPath != null && !audit.containerPath.isEmpty()) {
            cfgLine.append("(").append(audit.containerPath).append(")");
        }
        logger.i("Config: " + cfgLine);

        // Open output APK fresh from disk
        List<DexSnapshot> outputDexEntries = new ArrayList<>();
        List<String> outputMetaNodes = new ArrayList<>();
        String outputLedgerRaw = null;
        String outputConfigRaw = null;
        long outputApkBytes = outputApk != null && outputApk.exists() ? outputApk.length() : -1L;

        try (ZipFile outZip = new ZipFile(outputApk)) {
            // Read output manifest meta-data
            ZipEntry manEntry = outZip.getEntry("AndroidManifest.xml");
            if (manEntry != null) {
                try (InputStream is = outZip.getInputStream(manEntry)) {
                    outputMetaNodes = listLspatchMetaDataNodes(readAllBytes(is));
                }
            } else {
                hasFail = true;
                verdicts.add("[FAIL] output_manifest: expected=AndroidManifest.xml present, actual=missing");
            }

            // Read all output .dex entries with size + SHA-256
            Enumeration<? extends ZipEntry> en = outZip.entries();
            List<String> dexNames = new ArrayList<>();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String n = ze.getName();
                if (n.endsWith(".dex") && !n.contains("/")) {
                    dexNames.add(n);
                }
            }
            Collections.sort(dexNames);
            for (String dn : dexNames) {
                ZipEntry ze = outZip.getEntry(dn);
                try (InputStream is = outZip.getInputStream(ze)) {
                    byte[] bytes = readAllBytes(is);
                    outputDexEntries.add(new DexSnapshot(
                            dn, bytes.length, sha256Hex(bytes), isMetaloaderBytes(bytes)));
                }
            }

            // Read output patch_ledger.json
            ZipEntry ledgerEntry = outZip.getEntry(PATCH_LEDGER_ASSET_PATH);
            if (ledgerEntry != null) {
                try (InputStream is = outZip.getInputStream(ledgerEntry)) {
                    outputLedgerRaw = new String(readAllBytes(is), StandardCharsets.UTF_8);
                }
            }

            // Read output config.json
            ZipEntry cfgEntry = outZip.getEntry(Constants.CONFIG_ASSET_PATH);
            if (cfgEntry != null) {
                try (InputStream is = outZip.getInputStream(cfgEntry)) {
                    outputConfigRaw = new String(readAllBytes(is), StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable t) {
            hasFail = true;
            verdicts.add("[FAIL] output_apk_readback: expected=readable zip, actual=" + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
            logger.e("Stack trace:\n" + stackTraceOf(t));
        }

        // 2. APK size & dex count diff
        long sizeDiff = outputApkBytes - audit.inputApkBytes;
        int dexDiff = outputDexEntries.size() - audit.inputDexEntries.size();
        logger.i(String.format(Locale.ROOT,
                "APK size: input=%d B, output=%d B, diff=%+d B",
                audit.inputApkBytes, outputApkBytes, sizeDiff));
        logger.i(String.format(Locale.ROOT,
                "Dex count: input=%d, output=%d, diff=%+d",
                audit.inputDexEntries.size(), outputDexEntries.size(), dexDiff));

        // 3. Manifest meta-data audit
        logger.i("Manifest meta-data:");
        if (!audit.inputMetaDataNodes.isEmpty()) {
            logger.i("  Found in input (" + audit.inputMetaDataNodes.size() + "):");
            for (String s : audit.inputMetaDataNodes) logger.i("    - " + s);
        }
        if (!audit.removedMetaDataNodes.isEmpty()) {
            logger.i("  Removed (" + audit.removedMetaDataNodes.size() + "):");
            for (String s : audit.removedMetaDataNodes) logger.i("    - " + s);
        }
        if (!audit.addedMetaDataNodes.isEmpty()) {
            logger.i("  Added (" + audit.addedMetaDataNodes.size() + "):");
            for (String s : audit.addedMetaDataNodes) logger.i("    + " + s);
        }
        int outputLspatchMetaCount = 0;
        logger.i("  Final in output (" + outputMetaNodes.size() + " read back):");
        for (String s : outputMetaNodes) {
            logger.i("    = " + s);
            if (s.startsWith("meta-data[name=lspatch,")) outputLspatchMetaCount++;
        }
        if (outputLspatchMetaCount == 1) {
            verdicts.add("[PASS] manifest_lspatch_metadata: expected=1, actual=1");
        } else {
            hasWarn = true;
            verdicts.add("[WARN] manifest_lspatch_metadata: expected=1, actual=" + outputLspatchMetaCount);
        }

        // 4. Dex audit
        logger.i("Dex entries BEFORE (" + audit.inputDexEntries.size() + "):");
        for (DexSnapshot d : audit.inputDexEntries) {
            logger.i("  " + d.name + "  size=" + d.size + " B  sha256=" + d.sha256
                    + (d.isMetaloader ? "  [metaloader]" : ""));
        }
        if (!audit.skippedDexReasons.isEmpty()) {
            logger.i("Dex entries SKIPPED (" + audit.skippedDexReasons.size() + "):");
            for (Map.Entry<String, String> en : audit.skippedDexReasons.entrySet()) {
                logger.i("  " + en.getKey() + "  reason=" + en.getValue());
            }
        }
        int outputMetaloaderCount = 0;
        logger.i("Dex entries AFTER (" + outputDexEntries.size() + " read back):");
        for (DexSnapshot d : outputDexEntries) {
            logger.i("  " + d.name + "  size=" + d.size + " B  sha256=" + d.sha256
                    + (d.isMetaloader ? "  [metaloader]" : ""));
            if (d.isMetaloader) outputMetaloaderCount++;
        }
        if (outputMetaloaderCount == 1) {
            verdicts.add("[PASS] output_metaloader_dex: expected=1, actual=1");
        } else {
            hasWarn = true;
            verdicts.add("[WARN] output_metaloader_dex: expected=1, actual=" + outputMetaloaderCount);
        }

        // 5. Signature audit (read back from output config.json and patch_ledger.json)
        if (audit.expectedOriginalSignature != null && !audit.expectedOriginalSignature.isEmpty()) {
            String expHash = sha256Hex(audit.expectedOriginalSignature);
            String outCfgSig = extractJsonString(outputConfigRaw, "originalSignature");
            String outLedgerSig = extractJsonString(outputLedgerRaw, "originalSignature");
            String outCfgHash = sha256Hex(outCfgSig);
            String outLedgerHash = sha256Hex(outLedgerSig);
            boolean cfgOk = expHash.equals(outCfgHash);
            boolean ledgerOk = expHash.equals(outLedgerHash);
            logger.i("Signature: source=" + audit.originalSignatureSource
                    + "  expected_sha256=" + expHash
                    + "  output_config_sha256=" + outCfgHash
                    + "  output_ledger_sha256=" + outLedgerHash
                    + "  preserved=" + (cfgOk && ledgerOk));
            if (cfgOk && ledgerOk) {
                verdicts.add("[PASS] original_signature_preserved: expected=" + expHash.substring(0, 16)
                        + "... actual=" + outCfgHash.substring(0, 16) + "...");
            } else {
                hasWarn = true;
                verdicts.add("[WARN] original_signature_preserved: expected=" + expHash
                        + " actual_config=" + outCfgHash + " actual_ledger=" + outLedgerHash);
            }
        }

        // 6. patch_ledger.json before and after
        if (audit.inputLedgerJson != null) {
            logger.i("patch_ledger.json BEFORE: " + audit.inputLedgerJson);
        }
        if (outputLedgerRaw != null) {
            logger.i("patch_ledger.json AFTER (read back): " + outputLedgerRaw);
            try {
                JsonElement el = JsonParser.parseString(outputLedgerRaw);
                if (el != null && el.isJsonObject()) {
                    verdicts.add("[PASS] patch_ledger_json: expected=valid JSON object, actual=valid ("
                            + outputLedgerRaw.length() + " chars)");
                } else {
                    hasWarn = true;
                    verdicts.add("[WARN] patch_ledger_json: expected=JSON object, actual=" + el);
                }
            } catch (Throwable t) {
                hasFail = true;
                verdicts.add("[FAIL] patch_ledger_json: expected=valid JSON, actual=parse error: " + t.getMessage());
                logger.e("Stack trace:\n" + stackTraceOf(t));
            }
        } else {
            hasFail = true;
            verdicts.add("[FAIL] patch_ledger_json: expected=present in output APK, actual=missing");
        }

        // 7. Summary
        audit.logStep(logger, "verifyRepatch (read-back)", verifyStart);
        long totalMs = System.currentTimeMillis() - audit.startMs;
        String overall = hasFail ? "FAIL" : (hasWarn ? "WARN" : "PASS");
        logger.i("Verification summary (" + overall + ", total=" + totalMs + "ms):");
        for (String v : verdicts) {
            if (v.startsWith("[FAIL]")) logger.e("  " + v);
            else if (v.startsWith("[WARN]")) logger.e("  " + v);
            else logger.i("  " + v);
        }
        logger.i("====================================================");
    }

    private static String extractJsonString(String json, String field) {
        if (json == null || json.isEmpty()) return null;
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            if (obj != null && obj.has(field) && !obj.get(field).isJsonNull()) {
                return obj.get(field).getAsString();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String stackTraceOf(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }
}

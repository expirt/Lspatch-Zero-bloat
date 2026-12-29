package org.lsposed.patch;

import static org.lsposed.lspatch.share.Constants.CONFIG_ASSET_PATH;
import static org.lsposed.lspatch.share.Constants.EMBEDDED_MODULES_ASSET_PATH;
import static org.lsposed.lspatch.share.Constants.LOADER_DEX_ASSET_PATH;
import static org.lsposed.lspatch.share.Constants.ORIGINAL_APK_ASSET_PATH;
import static org.lsposed.lspatch.share.Constants.PROXY_APP_COMPONENT_FACTORY;

import com.android.tools.build.apkzlib.sign.SigningExtension;
import com.android.tools.build.apkzlib.sign.SigningOptions;
import com.android.tools.build.apkzlib.zip.AlignmentRules;
import com.android.tools.build.apkzlib.zip.StoredEntry;
import com.android.tools.build.apkzlib.zip.ZFile;
import com.android.tools.build.apkzlib.zip.ZFileOptions;
import com.google.gson.Gson;
import com.wind.meditor.core.ManifestEditor;
import com.wind.meditor.property.AttributeItem;
import com.wind.meditor.property.ModificationProperty;
import com.wind.meditor.utils.NodeValue;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.io.FilenameUtils;
import org.lsposed.lspatch.share.Constants;
import org.lsposed.lspatch.share.LSPConfig;
import org.lsposed.lspatch.share.PatchConfig;
import org.lsposed.patch.microg.MicroGConstants;
import org.lsposed.patch.microg.MicroGPatcher;
import org.lsposed.patch.util.ApkSignatureHelper;
import org.lsposed.patch.util.DexShimBuilder;
import org.lsposed.patch.util.Logger;
import org.lsposed.patch.util.ManifestParser;
import pxb.android.axml.Axml;
import pxb.android.axml.AxmlParser;
import pxb.android.axml.AxmlReader;
import pxb.android.axml.AxmlVisitor;
import pxb.android.axml.AxmlWriter;
import pxb.android.axml.NodeVisitor;

/**
 * Turns an apk into one that loads Xposed modules, without root.
 *
 * The principle is unchanged and is the whole of why LSPatch works: the original apk is kept intact
 * *inside* the patched one, as a nested zip at {@link Constants#ORIGINAL_APK_ASSET_PATH}, and the
 * manifest is rewritten so Android instantiates LSPatch's own {@code AppComponentFactory} first. At
 * runtime that factory brings the framework up and then hands control to the original application,
 * which loads from the nested copy and so sees itself byte-for-byte as its author shipped it. Every
 * entry that does not need changing is a *link* into the nested copy rather than a second copy of
 * the bytes, which is what keeps a patched apk close to the size of the original.
 *
 * What has changed is the shape. This used to be a single 150-line method on the command-line entry
 * point, which meant the engine could only be driven by parsing argv and every failure mode was a
 * {@code throw} from somewhere in the middle of it. The steps below are the same steps in the same
 * order, named, and reported through {@link Logger#stage} so a caller can show progress without
 * pattern-matching the log text.
 */
public final class ApkPatcher {

    private static final String ANDROID_MANIFEST_XML = "AndroidManifest.xml";

    /**
     * The native library is carried per-architecture under assets, never under {@code lib/}.
     *
     * An x86 device running an arm build through the native bridge would try to load the wrong one
     * out of {@code lib/} and crash; keeping them in assets means the loader picks by itself.
     */
    private static final Set<String> ARCHES =
            new LinkedHashSet<>(Arrays.asList("armeabi-v7a", "arm64-v8a", "x86", "x86_64"));

    /**
     * Page-aligned entries.
     *
     * The native library and the nested original both have to be mappable straight out of the apk,
     * which requires them to start on a 4 KiB boundary.
     */
    private static final ZFileOptions Z_FILE_OPTIONS = new ZFileOptions()
            .setAlignmentRule(AlignmentRules.compose(
                    AlignmentRules.constantForSuffix(".so", 16384),
                    AlignmentRules.constantForSuffix(".arsc", 4),
                    AlignmentRules.constantForSuffix(".dex", 4),
                    AlignmentRules.constantForSuffix(".apk", 4)));

    private final Logger logger;
    private final PatchSpec spec;

    public ApkPatcher(Logger logger, PatchSpec spec) {
        this.logger = logger;
        this.spec = spec;
        logger.verbose = spec.verbose();
    }

    /**
     * Patches every apk in the spec and returns what was written, in the order given.
     *
     * A multi-apk app is patched as a set because its splits have to agree: only the apk carrying
     * the application element is rewritten, and the rest are repacked so that they stay installable
     * alongside it.
     */
    public List<File> patch() throws IOException {
        List<File> outputs = new ArrayList<>();
        File outputDir = spec.outputDir();
        if (!outputDir.isDirectory() && !outputDir.mkdirs()) {
            throw new PatchException("Cannot create output directory " + outputDir);
        }
        int index = 0;
        int total = spec.apks().size();
        for (File apk : spec.apks()) {
            index++;
            File src = apk.getAbsoluteFile();
            File output = outputFileFor(src);
            if (output.exists() && !spec.forceOverwrite()) {
                throw new PatchException(output + " exists. Use --force to overwrite");
            }
            logger.i("Processing " + src + " -> " + output);
            patchOne(src, output, index, total);
            outputs.add(output);
        }
        return outputs;
    }

    /**
     * Where a given input apk's result is written.
     *
     * {@link Locale#ROOT}, not the default locale: the version code is formatted into the file name,
     * and a locale with its own digits (Arabic-Indic, say) would produce a name the manager's own
     * suffix matching no longer recognises.
     */
    private File outputFileFor(File src) {
        String name = String.format(
                Locale.ROOT,
                "%s-%d-lspatched.apk",
                FilenameUtils.getBaseName(src.getName()),
                LSPConfig.instance.VERSION_CODE);
        return new File(spec.outputDir(), name).getAbsoluteFile();
    }

    private void patchOne(File srcApkFile, File outputFile, int index, int total) throws IOException {
        if (!srcApkFile.exists()) {
            throw new PatchException("The source apk file does not exist: " + srcApkFile);
        }

        if (outputFile.exists() && !outputFile.delete()) {
            throw new PatchException("Cannot overwrite " + outputFile);
        }

        logger.d("apk path: " + srcApkFile);
        logger.stage(Logger.Stage.READING, index, total);
        logger.i("Parsing original apk...");

        RepatchVerifier.RunAudit audit = new RepatchVerifier.RunAudit();
        audit.inputApkBytes = srcApkFile.length();
        audit.sigBypassLevel = spec.sigBypassLevel();
        audit.useMicroG = spec.manifestOverrides().useMicroG;
        audit.microGVendor = spec.manifestOverrides().microGVendor;
        audit.storageRedirectEnabled = spec.manifestOverrides().storageRedirectEnabled;
        audit.containerPath = spec.manifestOverrides().containerPath;
        boolean runVerify = false;

        try (ZFile dstZFile = ZFile.openReadWrite(outputFile, Z_FILE_OPTIONS);
                ZFile srcZFile = ZFile.openReadOnly(srcApkFile)) {

            long tStep = System.currentTimeMillis();
            registerSigner(dstZFile, index, total);
            audit.logStep(logger, "registerSigner", tStep);

            // Capture input ledger, dex snapshots, and manifest meta-data nodes before patching
            tStep = System.currentTimeMillis();
            StoredEntry inputLedgerEntry = srcZFile.get(PATCH_LEDGER_ASSET_PATH);
            if (inputLedgerEntry != null) {
                try (InputStream is = inputLedgerEntry.open()) {
                    audit.inputLedgerJson = new String(RepatchVerifier.readAllBytes(is), StandardCharsets.UTF_8);
                } catch (Throwable ignored) {}
            }
            audit.isRepatch = inputLedgerEntry != null || srcZFile.get(CONFIG_ASSET_PATH) != null;

            List<String> inputDexNames = new ArrayList<>();
            for (StoredEntry e : srcZFile.entries()) {
                String n = e.getCentralDirectoryHeader().getName();
                if (isDexEntry(n)) inputDexNames.add(n);
            }
            Collections.sort(inputDexNames);
            for (String dn : inputDexNames) {
                StoredEntry e = srcZFile.get(dn);
                try (InputStream is = e.open()) {
                    byte[] bytes = RepatchVerifier.readAllBytes(is);
                    audit.inputDexEntries.add(new RepatchVerifier.DexSnapshot(
                            dn, bytes.length, RepatchVerifier.sha256Hex(bytes), RepatchVerifier.isMetaloaderBytes(bytes)));
                } catch (Throwable ignored) {}
            }
            StoredEntry inputManEntry = srcZFile.get(ANDROID_MANIFEST_XML);
            if (inputManEntry != null) {
                try (InputStream is = inputManEntry.open()) {
                    audit.inputMetaDataNodes.addAll(
                            RepatchVerifier.listLspatchMetaDataNodes(RepatchVerifier.readAllBytes(is)));
                } catch (Throwable ignored) {}
            }
            audit.logStep(logger, "snapshotInput", tStep);

            tStep = System.currentTimeMillis();
            String originalSignature = readOriginalSignature(srcApkFile, srcZFile, audit);
            ManifestParser.Pair manifest = readManifest(srcZFile);
            audit.logStep(logger, "readSignatureAndManifest", tStep);

            // Only the apk carrying the application element gets the loader; a split that declares
            // no appComponentFactory has nothing to hook, so it is repacked and left otherwise
            // untouched. A lone apk is never treated this way, whatever it is called.
            boolean isSplit = spec.apks().size() > 1
                    && srcApkFile.getName().startsWith("split_")
                    && manifest.appComponentFactory == null;
            if (isSplit) {
                packSplit(srcZFile, dstZFile, index, total);
                return;
            }
            runVerify = true;

            PatchConfig config = new PatchConfig(
                    spec.useManager(),
                    spec.debuggable(),
                    spec.manifestOverrides().versionCode,
                    spec.sigBypassLevel(),
                    originalSignature,
                    manifest.appComponentFactory,
                    true,
                    spec.manifestOverrides().addedPermissions.toArray(new String[0]),
                    spec.manifestOverrides().injectDocumentsProvider,
                    spec.manifestOverrides().gmsReplacementPackage,
                    spec.manifestOverrides().declareFakeSignature,
                    spec.useManager() ? spec.managerPackageName() : null,
                    spec.manifestOverrides().storageRedirectEnabled,
                    spec.manifestOverrides().containerPath,
                    spec.manifestOverrides().storageSpoofing,
                    spec.manifestOverrides().redirectInternal,
                    spec.manifestOverrides().redirectExternal,
                    spec.manifestOverrides().redirectDatabases,
                    spec.manifestOverrides().redirectPreferences,
                    spec.manifestOverrides().redirectConstructors,
                    spec.manifestOverrides().redirectLogging,
                    spec.manifestOverrides().useMicroG,
                    spec.manifestOverrides().microGVendor,
                    spec.manifestOverrides().keepAbis.isEmpty()
                            ? null
                            : spec.manifestOverrides().keepAbis.toArray(new String[0]),
                    spec.manifestOverrides().sslUnpinning,
                    spec.manifestOverrides().crashDebugger,
                    spec.manifestOverrides().customRules.isEmpty()
                            ? null
                            : spec.manifestOverrides().customRules.toArray(new String[0]),
                    spec.manifestOverrides().newPackageName,
                    spec.manifestOverrides().accessibilityDummy,
                    spec.manifestOverrides().notificationListenerDummy,
                    spec.manifestOverrides().liveMemoryEditor,
                    spec.manifestOverrides().features);
            byte[] configBytes = new Gson().toJson(config).getBytes(StandardCharsets.UTF_8);

            long tRewrite = System.currentTimeMillis();
            rewriteManifest(
                    srcZFile,
                    dstZFile,
                    configBytes,
                    manifest.packageName,
                    manifest.minSdkVersion,
                    originalSignature,
                    index,
                    total,
                    audit);
            audit.logStep(logger, "rewriteManifest", tRewrite);

            long tLoader = System.currentTimeMillis();
            String injectedDexName = injectLoader(srcZFile, dstZFile, index, total, audit);
            audit.logStep(logger, "injectLoader", tLoader);

            if (!spec.useManager()) {
                addLoaderPayload(dstZFile);
                embedModules(dstZFile, index, total);
            }
            if (spec.manifestOverrides().storageRedirectEnabled
                    || (spec.manifestOverrides().features != null
                            && spec.manifestOverrides().features.needsNativeHooks())) {
                addStoragePayload(dstZFile);
            }
            boolean needsMemEdit = spec.manifestOverrides().liveMemoryEditor
                    || (spec.manifestOverrides().features != null
                            && Boolean.TRUE.equals(spec.manifestOverrides().features.liveMemoryEditor));
            if (!spec.useManager() && needsMemEdit) {
                addMemEditPayload(dstZFile, false);
            }
            if (spec.manifestOverrides().embeddedBackupPath != null) {
                addEmbeddedBackup(dstZFile, spec.manifestOverrides().embeddedBackupPath);
            }

            long tCopy = System.currentTimeMillis();
            copyRemainingEntries(srcZFile, dstZFile, audit);
            audit.logStep(logger, "copyRemainingEntries", tCopy);

            if (spec.manifestOverrides().useMicroG) {
                long tMg = System.currentTimeMillis();
                MicroGPatcher.process(dstZFile, spec.manifestOverrides().microGVendor, logger);
                audit.logStep(logger, "microGPatcher", tMg);
            }

            if (spec.manifestOverrides().appIconPath != null) {
                replaceAppIcon(srcZFile, dstZFile, spec.manifestOverrides().appIconPath);
            }

            long tLedger = System.currentTimeMillis();
            writePatchLedger(srcZFile, dstZFile, manifest.packageName, manifest.appComponentFactory,
                    originalSignature, injectedDexName);
            audit.logStep(logger, "writePatchLedger", tLedger);

            dstZFile.realign();

            logger.stage(Logger.Stage.WRITING, index, total);
            logger.i("Writing apk...");
        }
        if (runVerify) {
            RepatchVerifier.verifyAndLog(srcApkFile, outputFile, audit, logger);
        }
        logger.stage(Logger.Stage.DONE, index, total);
        logger.i("Done. Output APK: " + outputFile.getAbsolutePath());
    }

    /** Registers the v2 signer, so the finished zip is signed as it is closed. */
    private void registerSigner(ZFile dstZFile, int index, int total) throws IOException {
        logger.stage(Logger.Stage.SIGNING, index, total);
        registerSigner(dstZFile, spec.keystore(), logger, getClass().getClassLoader());
    }

    private static void registerSigner(ZFile dstZFile, KeystoreSpec keystore, Logger logger, ClassLoader cl)
            throws IOException {
        logger.i(
                keystore.isBuiltIn()
                        ? "Register apk signer with default keystore..."
                        : "Register apk signer with custom keystore...");
        try {
            KeyStore keyStore = keystore.load(cl);
            String resolvedAlias = keystore.resolveAlias(keyStore);
            KeyStore.PrivateKeyEntry entry = (KeyStore.PrivateKeyEntry) keyStore.getEntry(
                    resolvedAlias,
                    new KeyStore.PasswordProtection(keystore.aliasPassword().toCharArray()));
            if (entry == null) {
                throw new PatchException("No key named '" + resolvedAlias + "' in the keystore");
            }
            new SigningExtension(SigningOptions.builder()
                            .setMinSdkVersion(28)
                            .setV2SigningEnabled(true)
                            .setCertificates((X509Certificate[]) entry.getCertificateChain())
                            .setKey(entry.getPrivateKey())
                            .build())
                    .register(dstZFile);
        } catch (PatchException e) {
            throw e;
        } catch (Exception e) {
            throw new PatchException("Failed to register signer", e);
        }
    }

    /**
     * Strips LSPatch loader dex, assets, and manifest hooks from patched APK(s) when no embedded
     * original APK is available, producing clean unpatched APK(s) signed with [keystore].
     */
    public static List<File> unpatch(
            List<File> srcApks, File outputDir, KeystoreSpec keystore, Logger logger) throws IOException {
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            throw new IOException("Failed to create output directory: " + outputDir);
        }
        KeystoreSpec effectiveKeystore = keystore == null ? KeystoreSpec.builtIn() : keystore;
        List<File> outputs = new ArrayList<>(srcApks.size());
        int total = srcApks.size();
        for (int i = 0; i < total; i++) {
            File srcApk = srcApks.get(i);
            File outApk = new File(outputDir, srcApk.getName());
            if (outApk.exists() && !outApk.delete()) {
                throw new IOException("Failed to replace existing output APK: " + outApk);
            }
            try (ZFile srcZFile = ZFile.openReadOnly(srcApk);
                    ZFile dstZFile = ZFile.openReadWrite(outApk, Z_FILE_OPTIONS)) {
                logger.stage(Logger.Stage.SIGNING, i + 1, total);
                registerSigner(dstZFile, effectiveKeystore, logger, ApkPatcher.class.getClassLoader());

                boolean isBase = srcZFile.get(CONFIG_ASSET_PATH) != null
                        || srcZFile.get(LOADER_DEX_ASSET_PATH) != null;
                if (isBase && srcZFile.get(ANDROID_MANIFEST_XML) != null) {
                    logger.stage(Logger.Stage.REWRITING, i + 1, total);
                    logger.i("Unpatching manifest in " + srcApk.getName() + "...");
                    ManifestParser.Pair manifest = ManifestParser.parseManifestFile(
                            srcZFile.get(ANDROID_MANIFEST_XML).open());
                    if (manifest == null) {
                        throw new PatchException("Failed to parse AndroidManifest.xml");
                    }
                    String origFactory = manifest.appComponentFactory;
                    StoredEntry cfgEntry = srcZFile.get(CONFIG_ASSET_PATH);
                    if (cfgEntry != null) {
                        try (InputStream cfgIn = cfgEntry.open();
                                InputStreamReader reader = new InputStreamReader(cfgIn, StandardCharsets.UTF_8)) {
                            PatchConfig prevCfg = new Gson().fromJson(reader, PatchConfig.class);
                            if (prevCfg != null) {
                                origFactory = prevCfg.appComponentFactory;
                            }
                        } catch (Throwable t) {
                            logger.d("Failed to read config.json during unpatch: " + t.getMessage());
                        }
                    }
                    PatchLedger prevLedger = readPatchLedger(srcZFile);
                    try (InputStream manIn = srcZFile.get(ANDROID_MANIFEST_XML).open();
                            InputStream manOut = new ByteArrayInputStream(
                                    unpatchManifestFile(manIn, manifest.packageName,
                                            prevLedger != null && prevLedger.originalAppComponentFactory != null
                                                    ? prevLedger.originalAppComponentFactory
                                                    : origFactory,
                                            prevLedger))) {
                        dstZFile.add(ANDROID_MANIFEST_XML, manOut);
                    }
                }

                final PatchLedger prevLedgerForCopy = readPatchLedger(srcZFile);
                logger.i("Copying clean entries from " + srcApk.getName() + "...");
                dstZFile.mergeFrom(srcZFile, name -> {
                    if (dstZFile.get(name) != null) return true;
                    if (isSignatureEntry(name)) return true;
                    if (name.startsWith("assets/lspatch/") || name.equals(ORIGINAL_APK_ASSET_PATH)) return true;
                    if (prevLedgerForCopy != null && prevLedgerForCopy.addedDexEntries != null
                            && prevLedgerForCopy.addedDexEntries.contains(name)) {
                        return true;
                    }
                    if (isDexEntry(name)) {
                        StoredEntry entry = srcZFile.get(name);
                        return entry != null && isMetaloaderDex(entry);
                    }
                    return false;
                });
                dstZFile.realign();
                logger.stage(Logger.Stage.WRITING, i + 1, total);
            }
            outputs.add(outApk);
        }
        logger.stage(Logger.Stage.DONE, total, total);
        return outputs;
    }

    private static final String PATCH_LEDGER_ASSET_PATH = "assets/lspatch/patch_ledger.json";

    private static final class PatchLedger {
        String originalSignature;
        String originalAppComponentFactory;
        List<String> addedPermissions = new ArrayList<>();
        List<String> addedMetaData = new ArrayList<>();
        List<String> addedComponents = new ArrayList<>();
        List<String> addedDexEntries = new ArrayList<>();
        boolean microGApplied;
    }

    private static PatchLedger readPatchLedger(ZFile zFile) {
        StoredEntry entry = zFile.get(PATCH_LEDGER_ASSET_PATH);
        if (entry == null) return null;
        try (InputStream is = entry.open();
             InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            return new Gson().fromJson(reader, PatchLedger.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writePatchLedger(
            ZFile srcZFile,
            ZFile dstZFile,
            String packageName,
            String manifestAppComponentFactory,
            String originalSignature,
            String injectedDexName) {
        try {
            PatchLedger prev = readPatchLedger(srcZFile);
            PatchLedger ledger = new PatchLedger();
            ledger.originalSignature = (originalSignature != null && !originalSignature.isEmpty())
                    ? originalSignature
                    : (prev != null ? prev.originalSignature : null);
            String origFactory = manifestAppComponentFactory;
            if (prev != null && prev.originalAppComponentFactory != null
                    && !PROXY_APP_COMPONENT_FACTORY.equals(prev.originalAppComponentFactory)) {
                origFactory = prev.originalAppComponentFactory;
            } else if (PROXY_APP_COMPONENT_FACTORY.equals(origFactory)) {
                origFactory = null;
            }
            ledger.originalAppComponentFactory = origFactory;
            ledger.addedPermissions.addAll(spec.manifestOverrides().addedPermissions);
            ledger.addedMetaData.add("lspatch");
            if (spec.manifestOverrides().declareFakeSignature) {
                ledger.addedMetaData.add("fake-signature");
            }
            if (spec.manifestOverrides().injectDocumentsProvider) {
                ledger.addedComponents.add("org.lsposed.lspatch.loader.LSPatchDocumentsProvider");
            }
            if (spec.manifestOverrides().embeddedBackupPath != null
                    && !spec.manifestOverrides().embeddedBackupPath.isEmpty()) {
                ledger.addedComponents.add("org.lsposed.lspatch.loader.LSPatchBackupProvider");
                ledger.addedComponents.add("org.lsposed.lspatch.loader.SelfSlimActivity");
            }
            if (spec.manifestOverrides().accessibilityDummy) {
                ledger.addedComponents.add(Constants.DUMMY_ACCESSIBILITY_SERVICE_CLASS);
            }
            if (spec.manifestOverrides().notificationListenerDummy) {
                ledger.addedComponents.add(Constants.DUMMY_NOTIFICATION_LISTENER_SERVICE_CLASS);
            }
            if (injectedDexName != null && !injectedDexName.isEmpty()) {
                ledger.addedDexEntries.add(injectedDexName);
            }
            ledger.microGApplied = spec.manifestOverrides().useMicroG;
            byte[] bytes = new Gson().toJson(ledger).getBytes(StandardCharsets.UTF_8);
            try (InputStream is = new ByteArrayInputStream(bytes)) {
                dstZFile.add(PATCH_LEDGER_ASSET_PATH, is);
            }
        } catch (Throwable t) {
            logger.d("Failed to write patch_ledger.json: " + t.getMessage());
        }
    }

    private static byte[] unpatchManifestFile(
            InputStream is,
            String packageName,
            String originalAppComponentFactory,
            PatchLedger ledger) throws IOException {
        ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            rawOut.write(buf, 0, n);
        }
        Axml axml = new Axml();
        new AxmlReader(rawOut.toByteArray()).accept(axml);

        boolean hasOrigFactory = originalAppComponentFactory != null
                && !originalAppComponentFactory.isEmpty()
                && !PROXY_APP_COMPONENT_FACTORY.equals(originalAppComponentFactory);
        String backupAuthority = (packageName != null && !packageName.isEmpty())
                ? packageName + ".lspatch.backup"
                : null;

        for (Axml.Node root : axml.firsts) {
            if (!"manifest".equals(root.name)) continue;
            // Disarm previously injected <uses-permission> recorded in patch_ledger.json
            if (ledger != null && ledger.addedPermissions != null && !ledger.addedPermissions.isEmpty()) {
                root.children.removeIf(node ->
                        "uses-permission".equals(node.name)
                                && ledger.addedPermissions.contains(findAttrString(node, "name")));
            }
            for (Axml.Node child : root.children) {
                if (!"application".equals(child.name)) continue;
                if (hasOrigFactory) {
                    boolean updated = false;
                    for (Axml.Node.Attr attr : child.attrs) {
                        if ("appComponentFactory".equals(attr.name)) {
                            attr.value = originalAppComponentFactory;
                            updated = true;
                        }
                    }
                    if (!updated) {
                        child.attrs.removeIf(attr -> "appComponentFactory".equals(attr.name));
                    }
                } else {
                    child.attrs.removeIf(attr -> "appComponentFactory".equals(attr.name));
                }
                child.children.removeIf(node -> isLspatchInjectedNode(node, backupAuthority, ledger));
            }
        }

        AxmlWriter writer = new AxmlWriter();
        axml.accept(writer);
        return writer.toByteArray();
    }

    private static boolean isLspatchInjectedNode(Axml.Node node, String backupAuthority, PatchLedger ledger) {
        String name = findAttrString(node, "name");
        if (ledger != null && name != null) {
            if ("meta-data".equals(node.name)
                    && ledger.addedMetaData != null && ledger.addedMetaData.contains(name)) {
                return true;
            }
            if (ledger.addedComponents != null && ledger.addedComponents.contains(name)
                    && ("provider".equals(node.name)
                        || "service".equals(node.name)
                        || "activity".equals(node.name)
                        || "receiver".equals(node.name))) {
                return true;
            }
        }
        if ("meta-data".equals(node.name)) {
            return "lspatch".equals(name) || "fake-signature".equals(name);
        }
        if ("provider".equals(node.name)) {
            String auth = findAttrString(node, "authorities");
            return "org.lsposed.lspatch.loader.LSPatchBackupProvider".equals(name)
                    || "org.lsposed.lspatch.loader.LSPatchDocumentsProvider".equals(name)
                    || (backupAuthority != null && backupAuthority.equals(auth));
        }
        if ("service".equals(node.name)) {
            return Constants.DUMMY_ACCESSIBILITY_SERVICE_CLASS.equals(name)
                    || Constants.DUMMY_NOTIFICATION_LISTENER_SERVICE_CLASS.equals(name);
        }
        if ("activity".equals(node.name)) {
            return "org.lsposed.lspatch.loader.SelfSlimActivity".equals(name);
        }
        return false;
    }

    private static String findAttrString(Axml.Node node, String attrName) {
        for (Axml.Node.Attr attr : node.attrs) {
            if (attrName.equals(attr.name) && attr.value instanceof String) {
                return (String) attr.value;
            }
        }
        return null;
    }

    /**
     * The original app's signature, recorded so the loader can report it back to the app.
     *
     * Only read when signature bypass, a Google Play services redirect or the fake signature is on: a
     * patched apk is signed with LSPatch's key, and an app that checks its own signature -- or a
     * replacement reporting the app to Google -- would otherwise notice. Nothing needs it when all are off.
     */
    private String readOriginalSignature(File srcApkFile, ZFile srcZFile, RepatchVerifier.RunAudit audit)
            throws IOException {
        if (spec.sigBypassLevel() <= Constants.SIGBYPASS_LV_DISABLE
                && spec.manifestOverrides().gmsReplacementPackage == null
                && !spec.manifestOverrides().declareFakeSignature
                && !spec.manifestOverrides().useMicroG) {
            return null;
        }
        PatchLedger prevLedger = readPatchLedger(srcZFile);
        if (prevLedger != null && prevLedger.originalSignature != null && !prevLedger.originalSignature.isEmpty()) {
            logger.i("Re-patching already-patched APK: preserving original signature from patch_ledger.json");
            audit.originalSignatureSource = "patch_ledger.json";
            audit.expectedOriginalSignature = prevLedger.originalSignature;
            return prevLedger.originalSignature;
        }
        StoredEntry prevCfgEntry = srcZFile.get(CONFIG_ASSET_PATH);
        if (prevCfgEntry != null) {
            try (InputStream cfgIn = prevCfgEntry.open();
                    InputStreamReader reader = new InputStreamReader(cfgIn, StandardCharsets.UTF_8)) {
                PatchConfig prevCfg = new Gson().fromJson(reader, PatchConfig.class);
                if (prevCfg != null && prevCfg.originalSignature != null && !prevCfg.originalSignature.isEmpty()) {
                    logger.i("Re-patching already-patched APK: preserving original signature from config.json");
                    audit.originalSignatureSource = "config.json";
                    audit.expectedOriginalSignature = prevCfg.originalSignature;
                    return prevCfg.originalSignature;
                }
            } catch (Throwable ignored) {}
        }
        String signature = ApkSignatureHelper.getApkSignInfo(srcApkFile.getAbsolutePath());
        if (signature == null || signature.isEmpty()) {
            throw new PatchException("Could not read the original apk's signature");
        }
        logger.d("Original signature\n" + signature);
        audit.originalSignatureSource = "input APK cert";
        audit.expectedOriginalSignature = signature;
        return signature;
    }

    private ManifestParser.Pair readManifest(ZFile srcZFile) throws IOException {
        StoredEntry manifestEntry = srcZFile.get(ANDROID_MANIFEST_XML);
        if (manifestEntry == null) {
            throw new PatchException("Provided file is not a valid apk");
        }
        try (InputStream is = manifestEntry.open()) {
            ManifestParser.Pair pair = ManifestParser.parseManifestFile(is);
            if (pair == null) {
                throw new PatchException("Failed to parse AndroidManifest.xml");
            }
            if (PROXY_APP_COMPONENT_FACTORY.equals(pair.appComponentFactory)) {
                logger.i("Source APK is already patched; recovering true appComponentFactory...");
                StoredEntry configEntry = srcZFile.get(CONFIG_ASSET_PATH);
                String recoveredFactory = null;
                if (configEntry != null) {
                    try (InputStream cfgIs = configEntry.open()) {
                        byte[] cfgBytes = cfgIs.readAllBytes();
                        com.google.gson.JsonObject obj = new Gson()
                                .fromJson(
                                        new String(cfgBytes, StandardCharsets.UTF_8), com.google.gson.JsonObject.class);
                        if (obj != null
                                && obj.has("appComponentFactory")
                                && !obj.get("appComponentFactory").isJsonNull()) {
                            String f = obj.get("appComponentFactory").getAsString();
                            if (f != null && !f.isEmpty() && !f.equals(PROXY_APP_COMPONENT_FACTORY)) {
                                recoveredFactory = f;
                            }
                        }
                    } catch (Throwable t) {
                        logger.d("Failed to read previous config.json: " + t.getMessage());
                    }
                }
                pair.appComponentFactory = recoveredFactory;
            }
            logger.d("original appComponentFactory class: " + pair.appComponentFactory);
            logger.d("original minSdkVersion: " + pair.minSdkVersion);
            return pair;
        }
    }

    /** Repacks a split unchanged, dropping only the signatures that no longer apply to it. */
    private void packSplit(ZFile srcZFile, ZFile dstZFile, int index, int total) throws IOException {
        logger.stage(Logger.Stage.PACKING_SPLIT, index, total);
        logger.i("Packing split apk...");
        dstZFile.mergeFrom(
                srcZFile,
                name -> dstZFile.get(name) != null || isSignatureEntry(name) || name.equals(ORIGINAL_APK_ASSET_PATH));
    }

    /**
     * Points the manifest at LSPatch's component factory and records the patch config in it.
     *
     * The config is written twice on purpose: into the manifest as metadata, where the *manager* can
     * read it from an installed app without opening the apk, and into an asset, where the *loader*
     * reads it at startup without a package manager.
     */
    private void rewriteManifest(
            ZFile srcZFile,
            ZFile dstZFile,
            byte[] configBytes,
            String packageName,
            int minSdkVersion,
            String originalSignature,
            int index,
            int total,
            RepatchVerifier.RunAudit audit)
            throws IOException {
        logger.stage(Logger.Stage.REWRITING, index, total);
        logger.i("Patching apk...");
        String metadata = Base64.getEncoder().encodeToString(configBytes);
        StoredEntry manifestEntry = Objects.requireNonNull(srcZFile.get(ANDROID_MANIFEST_XML));
        byte[] sourceManifestBytes;
        PatchLedger prevLedger = readPatchLedger(srcZFile);
        boolean wasAlreadyPatched = prevLedger != null || srcZFile.get(CONFIG_ASSET_PATH) != null;
        if (wasAlreadyPatched) {
            logger.i("Disarming previous LSPatch injections from manifest before repatching...");
            String prevOrigFactory = prevLedger != null ? prevLedger.originalAppComponentFactory : null;
            if (prevOrigFactory == null && srcZFile.get(CONFIG_ASSET_PATH) != null) {
                try (InputStream cfgIn = srcZFile.get(CONFIG_ASSET_PATH).open();
                     InputStreamReader reader = new InputStreamReader(cfgIn, StandardCharsets.UTF_8)) {
                    PatchConfig prevCfg = new Gson().fromJson(reader, PatchConfig.class);
                    if (prevCfg != null) prevOrigFactory = prevCfg.appComponentFactory;
                } catch (Throwable ignored) {}
            }
            sourceManifestBytes = unpatchManifestFile(manifestEntry.open(), packageName, prevOrigFactory, prevLedger);
            audit.removedMetaDataNodes.addAll(audit.inputMetaDataNodes);
        } else {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            try (InputStream in = manifestEntry.open()) {
                byte[] b = new byte[8192];
                int r;
                while ((r = in.read(b)) > 0) raw.write(b, 0, r);
            }
            sourceManifestBytes = raw.toByteArray();
        }
        audit.addedMetaDataNodes.add("meta-data[name=lspatch, len=" + metadata.length()
                + ",sha256=" + RepatchVerifier.sha256Hex(metadata).substring(0, 12) + "...]");
        if (spec.manifestOverrides().declareFakeSignature && originalSignature != null) {
            audit.addedMetaDataNodes.add("meta-data[name=fake-signature, len=" + originalSignature.length()
                    + ",sha256=" + RepatchVerifier.sha256Hex(originalSignature).substring(0, 12) + "...]");
        }
        try (InputStream is = new ByteArrayInputStream(
                modifyManifestFile(new ByteArrayInputStream(sourceManifestBytes), metadata, packageName, minSdkVersion, originalSignature))) {
            dstZFile.add(ANDROID_MANIFEST_XML, is);
        } catch (IOException e) {
            throw new PatchException("Error when modifying manifest", e);
        }

        logger.i("Adding config...");
        try (InputStream is = new ByteArrayInputStream(configBytes)) {
            dstZFile.add(CONFIG_ASSET_PATH, is);
        } catch (IOException e) {
            throw new PatchException("Error when saving config", e);
        }
    }

    /**
     * Adds the metaloader dex as the companion dex after the last dex file.
     */
    private String injectLoader(
            ZFile srcZFile, ZFile dstZFile, int index, int total, RepatchVerifier.RunAudit audit)
            throws IOException {
        logger.stage(Logger.Stage.INJECTING, index, total);
        logger.i("Adding metaloader dex...");
        PatchLedger prevLedger = readPatchLedger(srcZFile);
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(Constants.META_LOADER_DEX_ASSET_PATH)) {
            if (is == null) throw new PatchException("The metaloader dex is missing from this build");
            int maxDex = 0;
            for (StoredEntry entry : srcZFile.entries()) {
                String name = entry.getCentralDirectoryHeader().getName();
                if (isDexEntry(name)) {
                    boolean inLedger = prevLedger != null && prevLedger.addedDexEntries != null
                            && prevLedger.addedDexEntries.contains(name);
                    boolean isMeta = isMetaloaderDex(entry);
                    if (inLedger || isMeta) {
                        String reason = inLedger ? "recorded in patch_ledger.addedDexEntries" : "matched isMetaloaderDex()";
                        audit.skippedDexReasons.put(name, reason);
                        logger.i("Found previously injected metaloader dex (" + name + "), skipping (" + reason + ")");
                        continue;
                    }
                    if (name.equals("classes.dex")) {
                        if (maxDex < 1) maxDex = 1;
                    } else {
                        try {
                            int idx = Integer.parseInt(name.substring(7, name.length() - 4));
                            if (idx > maxDex) maxDex = idx;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            int stubDexIndex = maxDex + 1;
            String stubDexName = stubDexIndex == 1 ? "classes.dex" : "classes" + stubDexIndex + ".dex";
            dstZFile.add(stubDexName, is);
            return stubDexName;
        } catch (PatchException e) {
            throw e;
        } catch (IOException e) {
            throw new PatchException("Error when adding dex", e);
        }
    }

    /**
     * Returns true when entry-hook (factory shim) mode can safely replace the manifest rewrite:
     * requires original outer DEX files NOT to be present (so the shim class does not collide with
     * the app's own class definition) and a qualified {@code appComponentFactory} class name.
     */
    public static boolean shouldUseEntryHookMode(boolean keepOriginalOuterDex, String appComponentFactory) {
        return !keepOriginalOuterDex
                && appComponentFactory != null
                && !appComponentFactory.isEmpty()
                && appComponentFactory.contains(".")
                && !appComponentFactory.startsWith(".")
                && !appComponentFactory.endsWith(".")
                && !PROXY_APP_COMPONENT_FACTORY.equals(appComponentFactory);
    }

    /**
     * Generates and injects a minimal factory shim DEX defining {@code originalFactory} as a
     * direct subclass of {@link Constants#PROXY_APP_COMPONENT_FACTORY}, allowing the manifest to
     * keep the original {@code appComponentFactory} attribute.
     */
    void injectFactoryShim(ZFile dstZFile, int shimDexIndex, String originalFactory) throws PatchException {
        String shimDexName = shimDexIndex <= 1 ? "classes.dex" : "classes" + shimDexIndex + ".dex";
        try {
            byte[] shimBytes = DexShimBuilder.buildFactoryShim(originalFactory, PROXY_APP_COMPONENT_FACTORY);
            try (InputStream shimIn = new ByteArrayInputStream(shimBytes)) {
                dstZFile.add(shimDexName, shimIn);
            }
            logger.i("Injected dynamic factory shim " + originalFactory + " as " + shimDexName);
        } catch (IOException | IllegalArgumentException e) {
            throw new PatchException("Error when adding factory shim dex", e);
        }
    }

    /** The framework itself: the loader dex and its native library, for a manager-free patch. */
    private void addLoaderPayload(ZFile dstZFile) throws IOException {
        logger.i("Adding loader dex...");
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(LOADER_DEX_ASSET_PATH)) {
            if (is == null) throw new PatchException("The loader dex is missing from this build");
            dstZFile.add(LOADER_DEX_ASSET_PATH, is);
        } catch (PatchException e) {
            throw e;
        } catch (IOException e) {
            throw new PatchException("Error when adding assets", e);
        }

        logger.i("Adding native lib...");
        for (String arch : ARCHES) {
            if (!spec.manifestOverrides().keepAbis.isEmpty()
                    && !spec.manifestOverrides().keepAbis.contains(arch)) {
                logger.d("Skipping loader native lib for stripped arch: " + arch);
                continue;
            }
            String entryName = "assets/lspatch/so/" + arch + "/liblspatch.so";
            try (InputStream is = getClass().getClassLoader().getResourceAsStream(entryName)) {
                if (is == null) throw new PatchException("Missing native library for " + arch);
                // Stored, not deflated: it is mapped straight out of the apk at runtime.
                dstZFile.add(entryName, is, false);
            } catch (PatchException e) {
                throw e;
            } catch (IOException e) {
                throw new PatchException("Error when adding native lib for " + arch, e);
            }
            logger.d("added " + entryName);

            String storageEntryName = "assets/lspatch/so/" + arch + "/liblspatch_storage.so";
            try (InputStream is = getClass().getClassLoader().getResourceAsStream(storageEntryName)) {
                if (is != null) {
                    dstZFile.add(storageEntryName, is, false);
                    logger.d("added " + storageEntryName);
                }
            } catch (Throwable t) {
                logger.d("Failed to add " + storageEntryName + ": " + t.getMessage());
            }
        }
    }

    private void addStoragePayload(ZFile dstZFile) throws IOException {
        logger.i("Adding storage spoofing native lib...");
        for (String arch : ARCHES) {
            if (!spec.manifestOverrides().keepAbis.isEmpty()
                    && !spec.manifestOverrides().keepAbis.contains(arch)) {
                logger.d("Skipping storage native lib for stripped arch: " + arch);
                continue;
            }
            String storageEntryName = "assets/lspatch/so/" + arch + "/liblspatch_storage.so";
            if (dstZFile.get(storageEntryName) != null) {
                continue;
            }
            try (InputStream is = getClass().getClassLoader().getResourceAsStream(storageEntryName)) {
                if (is != null) {
                    dstZFile.add(storageEntryName, is, false);
                    logger.d("added " + storageEntryName);
                }
            } catch (Throwable t) {
                logger.d("Failed to add " + storageEntryName + ": " + t.getMessage());
            }
        }
    }

    private void addMemEditPayload(ZFile dstZFile, boolean includeGgApk) throws IOException {
        for (String arch : ARCHES) {
            if (!spec.manifestOverrides().keepAbis.isEmpty()
                    && !spec.manifestOverrides().keepAbis.contains(arch)) {
                continue;
            }
            String entryName = "assets/lspatch/so/" + arch + "/liblspatch_memedit.so";
            if (dstZFile.get(entryName) != null) continue;
            try (InputStream is = getClass().getClassLoader().getResourceAsStream(entryName)) {
                if (is != null) {
                    dstZFile.add(entryName, is, false);
                }
            } catch (Throwable ignored) {}
        }
        if (includeGgApk && dstZFile.get("assets/lspatch/gg.apk") == null) {
            try (InputStream is = getClass().getClassLoader().getResourceAsStream("assets/lspatch/gg.apk")) {
                if (is != null) {
                    dstZFile.add("assets/lspatch/gg.apk", is, true);
                }
            } catch (Throwable ignored) {}
        }
    }

    /** Embeds a backup archive into integrated APKs for automatic restore on first launch. */
    private void addEmbeddedBackup(ZFile dstZFile, String backupPath) throws IOException {
        File backupFile = new File(backupPath);
        if (!backupFile.exists() || !backupFile.isFile()) {
            logger.e("Embedded backup file not found: " + backupPath);
            return;
        }
        logger.i("Embedding backup data: " + backupFile.getName());
        try (InputStream is = new java.io.FileInputStream(backupFile)) {
            dstZFile.add(Constants.BACKUP_ASSET_PATH, is, false);
        } catch (IOException e) {
            throw new PatchException("Error when embedding backup archive", e);
        }
    }

    /**
     * Bakes each module apk in under its own package name.
     *
     * The entry name is the module's package, which is what the loader enumerates by -- so a module
     * appearing twice cannot be represented, and the first one wins. A module that cannot be read is
     * reported and skipped rather than failing the patch, because one bad module apk should not cost
     * the user the whole build.
     */
    private void embedModules(ZFile dstZFile, int index, int total) {
        if (spec.modules().isEmpty()) return;
        logger.stage(Logger.Stage.EMBEDDING, index, total);
        logger.i("Embedding modules...");
        Set<String> embedded = new LinkedHashSet<>();
        for (File module : spec.modules()) {
            try (ZFile apk = ZFile.openReadOnly(module);
                    InputStream fileIs = new java.io.FileInputStream(module);
                    InputStream xmlIs = Objects.requireNonNull(apk.get(ANDROID_MANIFEST_XML))
                            .open()) {
                ManifestParser.Pair manifest = Objects.requireNonNull(ManifestParser.parseManifestFile(xmlIs));
                String packageName = manifest.packageName;
                if (!embedded.add(packageName)) {
                    logger.e("  - " + packageName + " given more than once, keeping the first");
                    continue;
                }
                logger.i("  - " + packageName);
                dstZFile.add(EMBEDDED_MODULES_ASSET_PATH + packageName + ".apk", fileIs, false);
            } catch (NullPointerException | IOException e) {
                logger.e(module + " does not exist or is not a valid apk file.");
            }
        }
    }

    /**
     * Copies every remaining entry from the source APK directly into the destination APK,
     * preserving compression and alignment without embedding origin.apk.
     */
    private void copyRemainingEntries(ZFile srcZFile, ZFile dstZFile, RepatchVerifier.RunAudit audit)
            throws IOException {
        logger.d("Merging remaining entries from original apk...");
        List<String> keepAbis = spec.manifestOverrides().keepAbis;
        PatchLedger prevLedgerForCopy = readPatchLedger(srcZFile);
        dstZFile.mergeFrom(srcZFile, name -> {
            boolean inLedger = prevLedgerForCopy != null && prevLedgerForCopy.addedDexEntries != null
                    && prevLedgerForCopy.addedDexEntries.contains(name);
            boolean isOldMetaDex = isDexEntry(name) && isMetaloaderDex(srcZFile.get(name));
            if (inLedger || isOldMetaDex) {
                audit.skippedDexReasons.putIfAbsent(name,
                        inLedger ? "recorded in patch_ledger.addedDexEntries" : "matched isMetaloaderDex()");
                return true;
            }
            if (dstZFile.get(name) != null
                    || isSignatureEntry(name)
                    || name.equals(ANDROID_MANIFEST_XML)
                    || name.equals(ORIGINAL_APK_ASSET_PATH)
                    || name.startsWith("assets/lspatch/")) {
                return true;
            }
            if (!keepAbis.isEmpty() && name.startsWith("lib/")) {
                int firstSlash = name.indexOf('/');
                int secondSlash = name.indexOf('/', firstSlash + 1);
                if (secondSlash > firstSlash) {
                    String abi = name.substring(firstSlash + 1, secondSlash);
                    if (!keepAbis.contains(abi)) {
                        logger.d("Stripping native lib for excluded ABI (" + abi + "): " + name);
                        return true;
                    }
                }
            }
            return false;
        });
    }

    private static boolean isMetaloaderDex(StoredEntry entry) {
        if (entry == null) return false;
        long size = entry.getCentralDirectoryHeader().getUncompressedSize();
        if (size > 65536 || size <= 0) return false;
        try (InputStream is = entry.open()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) size);
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) != -1) {
                baos.write(buf, 0, r);
            }
            String content = new String(baos.toByteArray(), StandardCharsets.ISO_8859_1);
            return content.contains("Lorg/lsposed/lspatch/metaloader/LSPAppComponentFactoryStub;");
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isDexEntry(String name) {
        return name.startsWith("classes") && name.endsWith(".dex");
    }

    private static boolean isSignatureEntry(String name) {
        return name.startsWith("META-INF/")
                && (name.endsWith(".SF")
                        || name.endsWith(".MF")
                        || name.endsWith(".RSA")
                        || name.endsWith(".DSA")
                        || name.endsWith(".EC")
                        || name.startsWith("META-INF/SIG-"));
    }

    private byte[] modifyManifestFile(
            InputStream is, String metadata, String packageName, int minSdkVersion, String originalSignature)
            throws IOException {
        byte[] inputManifestBytes;
        try (InputStream in = is) {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                raw.write(buf, 0, n);
            }
            inputManifestBytes = raw.toByteArray();
        }

        ModificationProperty property = new ModificationProperty();

        // The loader is built against 28; an app declaring less would be refused the APIs it uses.
        if (minSdkVersion < 28) {
            property.addUsesSdkAttribute(new AttributeItem(NodeValue.UsesSDK.MIN_SDK_VERSION, 28));
        }
        property.addApplicationAttribute(new AttributeItem(NodeValue.Application.DEBUGGABLE, spec.debuggable()));
        property.addApplicationAttribute(new AttributeItem("appComponentFactory", PROXY_APP_COMPONENT_FACTORY));
        property.addMetaData(new ModificationProperty.MetaData("lspatch", metadata));
        String effectivePackageName = (spec.manifestOverrides().newPackageName != null
                && !spec.manifestOverrides().newPackageName.isEmpty())
                ? spec.manifestOverrides().newPackageName
                : packageName;
        addBackupProvider(property, effectivePackageName);
        applyManifestOverrides(property, packageName, originalSignature, inputManifestBytes);
        // TODO: replace query_all with queries -> manager
        if (spec.useManager()) {
            property.addUsesPermission("android.permission.QUERY_ALL_PACKAGES");
        }
        if (spec.manifestOverrides().embeddedBackupPath != null) {
            property.addUsesPermission("android.permission.REQUEST_INSTALL_PACKAGES");
            ModificationProperty.Activity slimAct =
                    new ModificationProperty.Activity("org.lsposed.lspatch.loader.SelfSlimActivity");
            slimAct.setExported(false);
            property.addActivity(slimAct);
        }

        ByteArrayOutputStream os = new ByteArrayOutputStream();
        try (InputStream in = new ByteArrayInputStream(inputManifestBytes)) {
            new ManifestEditor(in, os, property).processManifest();
        }
        os.flush();
        byte[] manifestBytes = os.toByteArray();
        if (spec.manifestOverrides().useMicroG) {
            String vendor = spec.manifestOverrides().microGVendor != null
                    ? spec.manifestOverrides().microGVendor.trim()
                    : "app.morphe";
            if (vendor.isEmpty()) vendor = "app.morphe";
            String microGPkg = vendor + ".android.gms";
            manifestBytes = renameC2dmForGmsReplacement(manifestBytes, microGPkg);
            manifestBytes = renameMicroGPermissionsInManifest(manifestBytes, vendor);
            manifestBytes = addQueriesForMicroG(manifestBytes, microGPkg);
        } else if (spec.manifestOverrides().gmsReplacementPackage != null) {
            String replacementPkg = spec.manifestOverrides().gmsReplacementPackage;
            manifestBytes = renameC2dmForGmsReplacement(manifestBytes, replacementPkg);
            manifestBytes = addQueriesForMicroG(manifestBytes, replacementPkg);
        }
        return manifestBytes;
    }

    /**
     * Applies the caller's chosen manifest overrides on top of the loader's own rewrites.
     *
     * Each is set only when the caller asked for it, so an app the user did not want changed keeps
     * every attribute exactly as its author wrote it. A version-code override decides what the
     * installer may replace the app with; a label override replaces the launcher name; a target-SDK
     * override changes the compatibility behaviours the platform applies; the two booleans flip
     * install-time and network policy an app otherwise fixes against a module's needs.
     */
    private void applyManifestOverrides(
            ModificationProperty property, String packageName, String originalSignature, byte[] inputManifestBytes)
            throws IOException {
        ManifestOverrides o = spec.manifestOverrides();
        if (o.isEmpty()) return;
        String effectivePackageName = packageName;
        if (o.newPackageName != null && !o.newPackageName.isEmpty()) {
            effectivePackageName = o.newPackageName;
            logger.i("Override packageName (cloning): " + packageName + " -> " + o.newPackageName);
            property.addManifestAttribute(new AttributeItem(NodeValue.Manifest.PACKAGE, o.newPackageName).setNamespace(null));
            final String oldPkg = packageName;
            final String newPkg = o.newPackageName;
            property.setAuthorityMapper(oldAuth -> {
                if (oldAuth == null) return null;
                if (oldAuth.contains(oldPkg)) {
                    return oldAuth.replace(oldPkg, newPkg);
                }
                return newPkg + "." + oldAuth;
            });
            property.setPermissionMapper((type, permission) -> {
                if (permission == null) return null;
                if (permission.contains(oldPkg)) {
                    return permission.replace(oldPkg, newPkg);
                }
                return permission;
            });
        }
        if (o.versionCode != null) {
            logger.i("Override versionCode: " + o.versionCode);
            property.addManifestAttribute(new AttributeItem(NodeValue.Manifest.VERSION_CODE, o.versionCode));
        }
        if (o.label != null) {
            logger.i("Override label: " + o.label);
            property.addApplicationAttribute(new AttributeItem(NodeValue.Application.LABEL, o.label));
        }
        if (o.targetSdkVersion != null) {
            logger.i("Override targetSdkVersion: " + o.targetSdkVersion);
            property.addUsesSdkAttribute(new AttributeItem(NodeValue.UsesSDK.TARGET_SDK_VERSION, o.targetSdkVersion));
        }
        if (o.extractNativeLibs != null) {
            logger.i("Override extractNativeLibs: " + o.extractNativeLibs);
            property.addApplicationAttribute(
                    new AttributeItem(NodeValue.Application.EXTRACTNATIVELIBS, o.extractNativeLibs));
        }
        if (o.usesCleartextTraffic != null) {
            logger.i("Override usesCleartextTraffic: " + o.usesCleartextTraffic);
            property.addApplicationAttribute(new AttributeItem("usesCleartextTraffic", o.usesCleartextTraffic));
        }
        // The editor keys uses-permission by name and drops a name the manifest already carries, so
        // handing it one the app declares is harmless -- the added set need not be filtered first.
        for (String permission : o.addedPermissions) {
            logger.i("Add permission: " + permission);
            property.addUsesPermission(permission);
        }
        if (o.injectDocumentsProvider) {
            addDocumentsProvider(property, effectivePackageName);
        }
        if (o.gmsReplacementPackage != null) {
            if (!Constants.isGmsReplacement(o.gmsReplacementPackage)) {
                throw new PatchException(o.gmsReplacementPackage + " cannot stand in for "
                        + Constants.REAL_GMS_PACKAGE_NAME + "; give the package of an installed replacement");
            }
            addGmsReplacementSupport(property, o.gmsReplacementPackage, originalSignature);
        }
        if (o.useMicroG) {
            String vendor = (o.microGVendor != null && !o.microGVendor.trim().isEmpty())
                    ? o.microGVendor.trim()
                    : "app.morphe";
            String microGPkg = vendor + ".android.gms";
            String spoofedSigMetaName = microGPkg + Constants.GMS_REPLACEMENT_SIGNATURE_METADATA_SUFFIX;
            boolean hasSpoofedSig = hasMetaData(inputManifestBytes, spoofedSigMetaName);
            String microGPkgMetaName = vendor + ".MICROG_PACKAGE_NAME";
            boolean hasMicroGPkgMeta = hasMetaData(inputManifestBytes, microGPkgMetaName)
                    || hasMetaData(inputManifestBytes, "app.revanced.MICROG_PACKAGE_NAME");
            if (hasSpoofedSig) {
                logger.i("MicroG integration: preserving existing " + spoofedSigMetaName + " in manifest");
            } else if (originalSignature != null && !originalSignature.isEmpty()) {
                logger.i("MicroG integration enabled: declaring signature metadata for " + microGPkg);
                property.addMetaData(new ModificationProperty.MetaData(
                        spoofedSigMetaName, sha1Hex(originalSignature)));
            }
            if (!hasMicroGPkgMeta) {
                property.addMetaData(new ModificationProperty.MetaData(microGPkgMetaName, microGPkg));
            }
            property.addUsesPermission("android.permission.QUERY_ALL_PACKAGES");
        }
        if (o.storageRedirectEnabled) {
            logger.i("Storage redirection enabled: ensuring MANAGE_EXTERNAL_STORAGE permission");
            property.addUsesPermission("android.permission.MANAGE_EXTERNAL_STORAGE");
        }
        if (o.crashDebugger) {
            logger.i("Crash debugger enabled: ensuring POST_NOTIFICATIONS permission");
            property.addUsesPermission("android.permission.POST_NOTIFICATIONS");
        }
        if (o.declareFakeSignature) {
            logger.i("Add fake signature");
            property.addMetaData(new ModificationProperty.MetaData("fake-signature", originalSignature));
            property.addUsesPermission("android.permission.FAKE_PACKAGE_SIGNATURE");
        }
        if (o.accessibilityDummy) {
            addAccessibilityDummyService(property);
        }
        if (o.notificationListenerDummy) {
            addNotificationListenerDummyService(property);
        }
    }

    private static boolean hasMetaData(byte[] manifestBytes, String metaName) {
        if (manifestBytes == null || metaName == null) return false;
        final boolean[] found = new boolean[] {false};
        try {
            new AxmlReader(manifestBytes).accept(new AxmlVisitor() {
                @Override
                public NodeVisitor child(String ns, String name) {
                    if ("manifest".equals(name)) {
                        return new NodeVisitor(super.child(ns, name)) {
                            @Override
                            public NodeVisitor child(String cNs, String cName) {
                                if ("application".equals(cName)) {
                                    return new NodeVisitor(super.child(cNs, cName)) {
                                        @Override
                                        public NodeVisitor child(String mNs, String mName) {
                                            if ("meta-data".equals(mName)) {
                                                return new NodeVisitor(super.child(mNs, mName)) {
                                                    @Override
                                                    public void attr(String aNs, String aName, int id, int type, Object obj) {
                                                        if ("name".equals(aName) && metaName.equals(obj)) {
                                                            found[0] = true;
                                                        }
                                                    }
                                                };
                                            }
                                            return super.child(mNs, mName);
                                        }
                                    };
                                }
                                return super.child(cNs, cName);
                            }
                        };
                    }
                    return super.child(ns, name);
                }
            });
        } catch (Throwable ignored) {}
        return found[0];
    }

    /**
     * Declares the app's original certificate to the chosen replacement, which otherwise sees LSPatch's.
     *
     * A replacement reads {@code <its package>.SPOOFED_PACKAGE_SIGNATURE} from the calling app's manifest --
     * the certificate's SHA-1 in lower-case hex -- and needs no ROM support. The key is built from the package so
     * any such build is addressable, not one particular vendor.
     */
    private void addGmsReplacementSupport(
            ModificationProperty property, String gmsReplacementPackage, String originalSignature) {
        logger.i("Declare the original signature to " + gmsReplacementPackage);
        property.addMetaData(new ModificationProperty.MetaData(
                gmsReplacementPackage + Constants.GMS_REPLACEMENT_SIGNATURE_METADATA_SUFFIX,
                sha1Hex(originalSignature)));
    }

    /**
     * Renames every {@code com.google.android.c2dm.*} string in the manifest to the chosen replacement's
     * namespace, so the pushes it delivers reach the app. Returns the manifest unchanged when none was chosen,
     * and when the one chosen kept Google's C2DM names, which are then already the right ones.
     *
     * A replacement that renamed them looks the app's push receiver up by its own RECEIVE action, and the
     * receiver only
     * accepts a sender holding {@code com.google.android.c2dm.permission.SEND} -- a signature permission of
     * Google Play services that no other build can hold -- so both the intent-filter action and the permissions
     * have to move with it. The manifest editor maps permissions but never descends into intent filters, so this
     * is a pass of its own over every attribute. The target namespace is derived from the package name, so this
     * works for any such build; one whose package yields no namespace is left alone and reported.
     */
    private byte[] renameC2dmForGmsReplacement(byte[] manifest, String gmsReplacementPackage) throws IOException {
        if (gmsReplacementPackage == null) return manifest;
        String targetPrefix = Constants.gmsReplacementC2dmPrefix(gmsReplacementPackage);
        if (targetPrefix == null) {
            logger.i("Push names left alone: " + gmsReplacementPackage + " keeps Google's C2DM namespace");
            return manifest;
        }
        logger.i("Rename C2DM names to " + targetPrefix + "*");
        AxmlWriter writer = new AxmlWriter();
        new AxmlReader(manifest).accept(new AxmlVisitor(writer) {
            @Override
            public NodeVisitor child(String ns, String name) {
                return new C2dmRenamer(super.child(ns, name), targetPrefix);
            }
        });
        return writer.toByteArray();
    }

    private static final class C2dmRenamer extends NodeVisitor {
        private final String targetPrefix;

        C2dmRenamer(NodeVisitor nv, String targetPrefix) {
            super(nv);
            this.targetPrefix = targetPrefix;
        }

        @Override
        public NodeVisitor child(String ns, String name) {
            return new C2dmRenamer(super.child(ns, name), targetPrefix);
        }

        @Override
        public void attr(String ns, String name, int resourceId, int type, Object obj) {
            if (obj instanceof String && ((String) obj).startsWith(Constants.GOOGLE_C2DM_PREFIX)) {
                obj = targetPrefix + ((String) obj).substring(Constants.GOOGLE_C2DM_PREFIX.length());
            }
            super.attr(ns, name, resourceId, type, obj);
        }
    }

    private byte[] renameMicroGPermissionsInManifest(byte[] manifest, String vendor) throws IOException {
        if ("com.google".equals(vendor)) return manifest;
        logger.i("Rename MicroG manifest permissions to vendor: " + vendor);
        AxmlWriter writer = new AxmlWriter();
        new AxmlReader(manifest).accept(new AxmlVisitor(writer) {
            @Override
            public NodeVisitor child(String ns, String name) {
                return new MicroGPermissionRenamer(super.child(ns, name), vendor);
            }
        });
        return writer.toByteArray();
    }

    private static final class MicroGPermissionRenamer extends NodeVisitor {
        private final String vendor;

        MicroGPermissionRenamer(NodeVisitor nv, String vendor) {
            super(nv);
            this.vendor = vendor;
        }

        @Override
        public NodeVisitor child(String ns, String name) {
            return new MicroGPermissionRenamer(super.child(ns, name), vendor);
        }

        @Override
        public void attr(String ns, String name, int resourceId, int type, Object obj) {
            if (obj instanceof String) {
                String s = (String) obj;
                if (MicroGConstants.PERMISSIONS.contains(s)) {
                    obj = s.replace("com.google", vendor);
                }
            }
            super.attr(ns, name, resourceId, type, obj);
        }
    }

    private byte[] addQueriesForMicroG(byte[] manifest, String microGPkg) throws IOException {
        AxmlWriter writer = new AxmlWriter();
        final boolean[] hasQueries = new boolean[] {false};
        final boolean[] hasPackage = new boolean[] {false};

        AxmlReader reader = new AxmlReader(manifest);
        reader.accept(new AxmlVisitor(writer) {
            @Override
            public NodeVisitor child(String ns, String name) {
                if ("manifest".equals(name)) {
                    return new NodeVisitor(super.child(ns, name)) {
                        @Override
                        public NodeVisitor child(String childNs, String childName) {
                            if ("queries".equals(childName)) {
                                hasQueries[0] = true;
                                return new NodeVisitor(super.child(childNs, childName)) {
                                    @Override
                                    public NodeVisitor child(String pkgNs, String pkgName) {
                                        return new NodeVisitor(super.child(pkgNs, pkgName)) {
                                            @Override
                                            public void attr(
                                                    String aNs, String aName, int resourceId, int type, Object obj) {
                                                if (microGPkg.equals(obj)) {
                                                    hasPackage[0] = true;
                                                }
                                                super.attr(aNs, aName, resourceId, type, obj);
                                            }
                                        };
                                    }

                                    @Override
                                    public void end() {
                                        if (!hasPackage[0]) {
                                            NodeVisitor pkgNode = super.child(null, "package");
                                            pkgNode.attr(
                                                    "http://schemas.android.com/apk/res/android",
                                                    "name",
                                                    0x01010003,
                                                    NodeVisitor.TYPE_STRING,
                                                    microGPkg);
                                            pkgNode.end();
                                            hasPackage[0] = true;
                                        }
                                        super.end();
                                    }
                                };
                            }
                            return super.child(childNs, childName);
                        }

                        @Override
                        public void end() {
                            if (!hasQueries[0]) {
                                NodeVisitor queriesNode = super.child(null, "queries");
                                NodeVisitor pkgNode = queriesNode.child(null, "package");
                                pkgNode.attr(
                                        "http://schemas.android.com/apk/res/android",
                                        "name",
                                        0x01010003,
                                        NodeVisitor.TYPE_STRING,
                                        microGPkg);
                                pkgNode.end();
                                queriesNode.end();
                                hasQueries[0] = true;
                            }
                            super.end();
                        }
                    };
                }
                return super.child(ns, name);
            }
        });
        return writer.toByteArray();
    }

    /** SHA-1 of a certificate given as hex, as lower-case hex. */
    static String sha1Hex(String certificateHex) {
        byte[] certificate = new byte[certificateHex.length() / 2];
        for (int i = 0; i < certificate.length; i++) {
            certificate[i] = (byte) Integer.parseInt(certificateHex.substring(2 * i, 2 * i + 2), 16);
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-1").digest(certificate);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Declares the loader's {@code DocumentsProvider} so the app's private data shows up in the
     * system file picker.
     *
     * The authority is per-package so two patched apps never collide. {@code MANAGE_DOCUMENTS} is the
     * platform-signature permission the Documents UI holds, so gating the provider behind it means
     * only the system can bind it -- access still flows through the user granting a tree, not through
     * any app reaching the authority directly. {@code exported} and {@code grantUriPermissions} are
     * passed as real booleans; a string {@code "true"} would be read back as false and quietly
     * un-export the provider.
     */
    private void addDocumentsProvider(ModificationProperty property, String packageName) {
        String authority = packageName + Constants.DOCUMENTS_PROVIDER_AUTHORITY_SUFFIX;
        logger.i("Add documents provider: " + authority);
        property.addDeleteProviderAuthorities(authority);
        List<AttributeItem> attributes = new ArrayList<>();
        attributes.add(new AttributeItem(NodeValue.Application.NAME, Constants.DOCUMENTS_PROVIDER_CLASS));
        attributes.add(new AttributeItem(NodeValue.Application.Provider.AUTHORITIES, authority));
        attributes.add(new AttributeItem("exported", Boolean.TRUE));
        attributes.add(new AttributeItem("grantUriPermissions", Boolean.TRUE));
        attributes.add(
                new AttributeItem(NodeValue.Application.Component.PERMISSION, "android.permission.MANAGE_DOCUMENTS"));
        property.addProvider(attributes, "android.content.action.DOCUMENTS_PROVIDER");
    }

    /**
     * Declares LSPatch's authenticated backup/restore ContentProvider so the manager can access
     * the app's private data directory cleanly even when storage redirection is off.
     */
    private void addBackupProvider(ModificationProperty property, String packageName) {
        String authority = packageName + Constants.BACKUP_PROVIDER_AUTHORITY_SUFFIX;
        property.addDeleteProviderAuthorities(authority);
        List<AttributeItem> attributes = new ArrayList<>();
        attributes.add(new AttributeItem(NodeValue.Application.NAME, Constants.BACKUP_PROVIDER_CLASS));
        attributes.add(new AttributeItem(NodeValue.Application.Provider.AUTHORITIES, authority));
        attributes.add(new AttributeItem("exported", Boolean.TRUE));
        property.addProvider(attributes, null);
    }

    private void addAccessibilityDummyService(ModificationProperty property) {
        logger.i("Add dummy accessibility service: " + Constants.DUMMY_ACCESSIBILITY_SERVICE_CLASS);
        List<AttributeItem> attributes = new ArrayList<>();
        attributes.add(new AttributeItem(NodeValue.Application.NAME, Constants.DUMMY_ACCESSIBILITY_SERVICE_CLASS));
        attributes.add(new AttributeItem(NodeValue.Application.Component.PERMISSION, "android.permission.BIND_ACCESSIBILITY_SERVICE"));
        attributes.add(new AttributeItem("exported", Boolean.TRUE));
        property.addService(attributes, "android.accessibilityservice.AccessibilityService");
    }

    private void addNotificationListenerDummyService(ModificationProperty property) {
        logger.i("Add dummy notification listener service: " + Constants.DUMMY_NOTIFICATION_LISTENER_SERVICE_CLASS);
        List<AttributeItem> attributes = new ArrayList<>();
        attributes.add(new AttributeItem(NodeValue.Application.NAME, Constants.DUMMY_NOTIFICATION_LISTENER_SERVICE_CLASS));
        attributes.add(new AttributeItem(NodeValue.Application.Component.PERMISSION, "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"));
        attributes.add(new AttributeItem("exported", Boolean.TRUE));
        property.addService(attributes, "android.service.notification.NotificationListenerService");
    }

    private void replaceAppIcon(ZFile srcZFile, ZFile dstZFile, String iconPath) {
        try {
            logger.i("Replacing app icon with custom image: " + iconPath);
            File iconFile = new File(iconPath);
            byte[] iconPngBytes = loadIconAsPngBytes(iconFile);
            if (iconPngBytes == null || iconPngBytes.length == 0) {
                logger.e("Failed to read custom icon bytes; skipping icon replacement");
                return;
            }

            // 1. Parse AndroidManifest.xml from dstZFile to find all icon resource IDs
            Set<Integer> iconResIds = new LinkedHashSet<>();
            StoredEntry manifestEntry = dstZFile.get(ANDROID_MANIFEST_XML);
            if (manifestEntry == null) manifestEntry = srcZFile.get(ANDROID_MANIFEST_XML);
            if (manifestEntry != null) {
                try (InputStream is = manifestEntry.open()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = is.read(buf)) != -1) {
                        baos.write(buf, 0, r);
                    }
                    AxmlParser parser = new AxmlParser(baos.toByteArray());
                    while (true) {
                        int type = parser.next();
                        if (type == AxmlParser.END_FILE) break;
                        if (type == AxmlParser.START_TAG) {
                            String tagName = parser.getName();
                            if ("application".equals(tagName) || "activity".equals(tagName) || "activity-alias".equals(tagName)) {
                                int attrCount = parser.getAttributeCount();
                                for (int i = 0; i < attrCount; i++) {
                                    int attrRes = parser.getAttrResId(i);
                                    if (attrRes == 0x01010002 || attrRes == 0x0101052c) { // icon or roundIcon
                                        Object val = parser.getAttrValue(i);
                                        if (val instanceof Integer && ((Integer) val) != 0) {
                                            iconResIds.add((Integer) val);
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    logger.d("Failed to parse manifest icon attributes: " + t.getMessage());
                }
            }

            logger.i("Discovered icon resource IDs from manifest: " + iconResIds);

            // 2. Read resources.arsc to resolve file paths
            StoredEntry arscEntry = dstZFile.get("resources.arsc");
            if (arscEntry == null) arscEntry = srcZFile.get("resources.arsc");
            Set<String> matchedIconFiles = new LinkedHashSet<>();
            Set<String> xmlIconFiles = new LinkedHashSet<>();

            if (arscEntry != null) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream is = arscEntry.open()) {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = is.read(buf)) != -1) {
                        baos.write(buf, 0, r);
                    }
                }
                byte[] arscBytes = baos.toByteArray();
                ArscParser arscParser = new ArscParser(arscBytes);
                Set<String> resolvedFiles = arscParser.resolveResourceFiles(iconResIds);
                matchedIconFiles.addAll(resolvedFiles);

                // Check if any resolved file is an adaptive-icon XML, and resolve child drawables
                Set<Integer> childResIds = new LinkedHashSet<>();
                for (String file : resolvedFiles) {
                    if (file.endsWith(".xml")) {
                        xmlIconFiles.add(file);
                        StoredEntry xmlEntry = dstZFile.get(file);
                        if (xmlEntry == null) xmlEntry = srcZFile.get(file);
                        if (xmlEntry != null) {
                            try (InputStream is = xmlEntry.open()) {
                                ByteArrayOutputStream xBaos = new ByteArrayOutputStream();
                                byte[] xBuf = new byte[8192];
                                int xr;
                                while ((xr = is.read(xBuf)) != -1) {
                                    xBaos.write(xBuf, 0, xr);
                                }
                                AxmlParser xmlParser = new AxmlParser(xBaos.toByteArray());
                                while (true) {
                                    int type = xmlParser.next();
                                    if (type == AxmlParser.END_FILE) break;
                                    if (type == AxmlParser.START_TAG) {
                                        int attrCount = xmlParser.getAttributeCount();
                                        for (int i = 0; i < attrCount; i++) {
                                            int attrRes = xmlParser.getAttrResId(i);
                                            if (attrRes == 0x01010199) { // android:drawable
                                                Object val = xmlParser.getAttrValue(i);
                                                if (val instanceof Integer && ((Integer) val) != 0) {
                                                    childResIds.add((Integer) val);
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }

                if (!childResIds.isEmpty()) {
                    logger.d("Discovered child drawable resources in adaptive icons: " + childResIds);
                    Set<String> childFiles = arscParser.resolveResourceFiles(childResIds);
                    matchedIconFiles.addAll(childFiles);
                }

                // If any XML files were found, patch resources.arsc in-place (.xml -> .png)
                if (!xmlIconFiles.isEmpty()) {
                    logger.i("Patching adaptive icon XML references in resources.arsc: " + xmlIconFiles);
                    byte[] patchedArsc = arscParser.patchXmlExtensionsToPng(xmlIconFiles);
                    dstZFile.add("resources.arsc", new ByteArrayInputStream(patchedArsc), false);
                }
            }

            // Fallback scan: add standard launcher icon files if none found
            if (matchedIconFiles.isEmpty()) {
                for (StoredEntry entry : dstZFile.entries()) {
                    String name = entry.getCentralDirectoryHeader().getName();
                    if (name.startsWith("res/") && (name.contains("ic_launcher") || name.contains("app_icon"))) {
                        matchedIconFiles.add(name);
                    }
                }
            }

            logger.i("Replacing " + matchedIconFiles.size() + " icon assets across all densities...");
            for (String file : matchedIconFiles) {
                logger.d("Replacing icon file: " + file);
                dstZFile.add(file, new ByteArrayInputStream(iconPngBytes), false);
                if (file.endsWith(".xml")) {
                    String pngPath = file.substring(0, file.length() - 4) + ".png";
                    dstZFile.add(pngPath, new ByteArrayInputStream(iconPngBytes), false);
                }
            }
            logger.i("App icon successfully replaced!");
        } catch (Throwable t) {
            logger.e("Failed to replace app icon: " + t.getMessage());
        }
    }

    private byte[] loadIconAsPngBytes(File imageFile) throws IOException {
        if (!imageFile.exists() || !imageFile.isFile()) {
            throw new PatchException("Custom icon file does not exist: " + imageFile);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream is = new java.io.FileInputStream(imageFile)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) != -1) {
                baos.write(buf, 0, r);
            }
        }
        byte[] rawBytes = baos.toByteArray();
        if (rawBytes.length >= 8
                && (rawBytes[0] & 0xFF) == 0x89
                && rawBytes[1] == 'P'
                && rawBytes[2] == 'N'
                && rawBytes[3] == 'G'
                && rawBytes[4] == 0x0D
                && rawBytes[5] == 0x0A
                && rawBytes[6] == 0x1A
                && rawBytes[7] == 0x0A) {
            return rawBytes;
        }

        try {
            Class<?> bfClass = Class.forName("android.graphics.BitmapFactory");
            Method decodeByteArray = bfClass.getMethod("decodeByteArray", byte[].class, int.class, int.class);
            Object bitmap = decodeByteArray.invoke(null, rawBytes, 0, rawBytes.length);
            if (bitmap != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Class<?> compressFormatClass = Class.forName("android.graphics.Bitmap$CompressFormat");
                Object pngFormat = Enum.valueOf((Class<Enum>) compressFormatClass, "PNG");
                Method compress = bitmap.getClass().getMethod("compress", compressFormatClass, int.class, java.io.OutputStream.class);
                compress.invoke(bitmap, pngFormat, 100, out);
                return out.toByteArray();
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> imageIoClass = Class.forName("javax.imageio.ImageIO");
            Method readMethod = imageIoClass.getMethod("read", InputStream.class);
            Object bufferedImage = readMethod.invoke(null, new ByteArrayInputStream(rawBytes));
            if (bufferedImage != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Method writeMethod = imageIoClass.getMethod("write", Class.forName("java.awt.image.RenderedImage"), String.class, java.io.OutputStream.class);
                boolean ok = (Boolean) writeMethod.invoke(null, bufferedImage, "PNG", out);
                if (ok && out.size() > 0) {
                    return out.toByteArray();
                }
            }
        } catch (Throwable ignored) {
        }

        return rawBytes;
    }

    private static class ArscParser {
        private final byte[] data;
        private final List<String> globalStrings = new ArrayList<>();
        private int stringPoolPos = -1;
        private boolean isUtf8 = false;

        ArscParser(byte[] data) {
            this.data = data;
            parseStringPool();
        }

        private void parseStringPool() {
            if (data.length < 12) return;
            int pos = 12;
            if (pos + 28 > data.length) return;
            int type = getShort(pos);
            if (type != 0x0001) return;
            stringPoolPos = pos;
            int flags = getInt(pos + 16);
            isUtf8 = (flags & (1 << 8)) != 0;
            int stringCount = getInt(pos + 8);
            int stringsStart = getInt(pos + 20);
            int stringsDataStart = pos + stringsStart;

            int offsetsPos = pos + 28;
            for (int i = 0; i < stringCount; i++) {
                if (offsetsPos + 4 > data.length) break;
                int strOffset = stringsDataStart + getInt(offsetsPos);
                offsetsPos += 4;
                if (strOffset >= data.length) {
                    globalStrings.add("");
                    continue;
                }
                if (isUtf8) {
                    int p = strOffset;
                    int u16len = data[p++] & 0xFF;
                    if ((u16len & 0x80) != 0) p++;
                    if (p >= data.length) {
                        globalStrings.add("");
                        continue;
                    }
                    int u8len = data[p++] & 0xFF;
                    if ((u8len & 0x80) != 0) {
                        if (p >= data.length) {
                            globalStrings.add("");
                            continue;
                        }
                        u8len = ((u8len & 0x7F) << 8) | (data[p++] & 0xFF);
                    }
                    if (p + u8len <= data.length) {
                        globalStrings.add(new String(data, p, u8len, StandardCharsets.UTF_8));
                    } else {
                        globalStrings.add("");
                    }
                } else {
                    int p = strOffset;
                    int u16len = getShort(p);
                    p += 2;
                    if ((u16len & 0x8000) != 0) {
                        u16len = ((u16len & 0x7FFF) << 16) | getShort(p);
                        p += 2;
                    }
                    int byteLen = u16len * 2;
                    if (p + byteLen <= data.length) {
                        globalStrings.add(new String(data, p, byteLen, StandardCharsets.UTF_16LE));
                    } else {
                        globalStrings.add("");
                    }
                }
            }
        }

        private int getShort(int offset) {
            if (offset < 0 || offset + 2 > data.length) return 0;
            return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
        }

        private int getInt(int offset) {
            if (offset < 0 || offset + 4 > data.length) return 0;
            return (data[offset] & 0xFF)
                    | ((data[offset + 1] & 0xFF) << 8)
                    | ((data[offset + 2] & 0xFF) << 16)
                    | ((data[offset + 3] & 0xFF) << 24);
        }

        public Set<String> resolveResourceFiles(Set<Integer> targetResIds) {
            Set<String> files = new LinkedHashSet<>();
            if (stringPoolPos < 0) return files;
            int chunkSize = getInt(stringPoolPos + 4);
            int pkgPos = stringPoolPos + chunkSize;
            while (pkgPos + 8 <= data.length) {
                int chunkType = getShort(pkgPos);
                int chunkHeaderSize = getShort(pkgPos + 2);
                int currentChunkSize = getInt(pkgPos + 4);
                if (currentChunkSize <= 0 || pkgPos + currentChunkSize > data.length) break;

                if (chunkType == 0x0200) { // RES_TABLE_PACKAGE_TYPE
                    int pkgId = getInt(pkgPos + 8);
                    int innerPos = pkgPos + chunkHeaderSize;
                    while (innerPos + 8 <= pkgPos + currentChunkSize) {
                        int innerType = getShort(innerPos);
                        int innerHeaderSize = getShort(innerPos + 2);
                        int innerChunkSize = getInt(innerPos + 4);
                        if (innerChunkSize <= 0 || innerPos + innerChunkSize > pkgPos + currentChunkSize) break;

                        if (innerType == 0x0201) { // RES_TABLE_TYPE_TYPE
                            int typeId = data[innerPos + 8] & 0xFF;
                            int entryCount = getInt(innerPos + 12);
                            int entriesStart = getInt(innerPos + 16);
                            int offsetTablePos = innerPos + innerHeaderSize;

                            for (int entryIdx = 0; entryIdx < entryCount; entryIdx++) {
                                if (offsetTablePos + 4 > innerPos + innerChunkSize) break;
                                int entryOffset = getInt(offsetTablePos);
                                offsetTablePos += 4;
                                if (entryOffset == -1 || entryOffset == 0xFFFFFFFF) continue;

                                int resId = (pkgId << 24) | (typeId << 16) | entryIdx;
                                if (targetResIds.contains(resId)) {
                                    int entryPtr = innerPos + entriesStart + entryOffset;
                                    if (entryPtr + 8 <= data.length) {
                                        int eSize = getShort(entryPtr);
                                        int eFlags = getShort(entryPtr + 2);
                                        if ((eFlags & 1) == 0) { // Simple entry
                                            int valPtr = entryPtr + eSize;
                                            if (valPtr + 8 <= data.length) {
                                                int dataType = data[valPtr + 3] & 0xFF;
                                                int strIdx = getInt(valPtr + 4);
                                                if (dataType == 3 && strIdx >= 0 && strIdx < globalStrings.size()) {
                                                    String file = globalStrings.get(strIdx);
                                                    if (file != null && !file.isEmpty()) {
                                                        files.add(file);
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        innerPos += innerChunkSize;
                    }
                }
                pkgPos += currentChunkSize;
            }
            return files;
        }

        public byte[] patchXmlExtensionsToPng(Set<String> xmlFiles) {
            byte[] copy = Arrays.copyOf(data, data.length);
            for (String xmlFile : xmlFiles) {
                if (!xmlFile.endsWith(".xml")) continue;
                String pngFile = xmlFile.substring(0, xmlFile.length() - 4) + ".png";
                byte[] targetUtf8 = xmlFile.getBytes(StandardCharsets.UTF_8);
                byte[] replUtf8 = pngFile.getBytes(StandardCharsets.UTF_8);
                replaceBytes(copy, targetUtf8, replUtf8);

                byte[] targetUtf16 = xmlFile.getBytes(StandardCharsets.UTF_16LE);
                byte[] replUtf16 = pngFile.getBytes(StandardCharsets.UTF_16LE);
                replaceBytes(copy, targetUtf16, replUtf16);
            }
            return copy;
        }

        private static void replaceBytes(byte[] src, byte[] target, byte[] replacement) {
            if (target.length != replacement.length) return;
            for (int i = 0; i <= src.length - target.length; i++) {
                boolean match = true;
                for (int j = 0; j < target.length; j++) {
                    if (src[i + j] != target[j]) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    System.arraycopy(replacement, 0, src, i, replacement.length);
                    i += target.length - 1;
                }
            }
        }
    }
}

package org.lsposed.lspatch.signing;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import com.android.apksig.SigningCertificateLineage;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Universal APK v3 signing key rotation & lineage engine imported from Keystore Manager.
 *
 * <p>Supports PKCS12, BKS (v2), and JKS keystores via BouncyCastle, headered and headerless
 * {@link SigningCertificateLineage} parsing, uncapped lineage creation/extension, and
 * signing + verification with either {@code old + primary + lineage} (v1+v2+v3) or
 * {@code primary + lineage} (v3-only on Android 9+ / API 28+).
 */
public final class KeyRotationEngine {

    private static volatile Provider sFallbackBc;

    private KeyRotationEngine() {}

    public static void ensureBc() {
        // Keep Android's built-in BC provider untouched; use an explicit fallback instance only.
    }

    private static Provider getFallbackBc() {
        Provider p = sFallbackBc;
        if (p == null) {
            try {
                p = new BouncyCastleProvider();
                sFallbackBc = p;
            } catch (Throwable ignored) {}
        }
        return p;
    }

    public static final class LoadedSigner {
        public final String alias;
        public final PrivateKey privateKey;
        public final X509Certificate cert;
        public final String format;

        public LoadedSigner(String alias, PrivateKey privateKey, X509Certificate cert, String format) {
            this.alias = alias;
            this.privateKey = privateKey;
            this.cert = cert;
            this.format = format;
        }
    }

    public static final class SignRequest {
        public File inputApk;
        public File outputApk;
        public LoadedSigner primarySigner;
        public LoadedSigner oldSigner; // optional (enables v1/v2 alongside v3 lineage)
        public byte[] lineageBytes;    // optional
        public boolean v1Enabled = true;
        public boolean v2Enabled = true;
        public boolean v3Enabled = true;
        public int minSdkVersion = 0;  // 0 = auto
    }

    public static String formatDigest(byte[] data, String algo) {
        try {
            MessageDigest md = MessageDigest.getInstance(algo);
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format(Locale.US, "%02X", d[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static KeyStore loadKeyStore(byte[] bytes, String format, String storePass) throws Exception {
        String[] tryTypes = format == null || format.isEmpty()
                ? new String[]{"BKS", "PKCS12", "JKS"}
                : new String[]{format.toUpperCase(Locale.US), "BKS", "PKCS12", "JKS"};
        Exception lastErr = null;
        char[] passChars = storePass.toCharArray();
        // 1. Platform providers first (native Android BC for BKS & Conscrypt for PKCS12)
        for (String type : tryTypes) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(new ByteArrayInputStream(bytes), passChars);
                return ks;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        // 2. Fallback to bundled BouncyCastleProvider instance
        Provider bc = getFallbackBc();
        if (bc != null) {
            for (String type : tryTypes) {
                try {
                    KeyStore ks = KeyStore.getInstance(type, bc);
                    ks.load(new ByteArrayInputStream(bytes), passChars);
                    return ks;
                } catch (Exception e) {
                    lastErr = e;
                }
            }
        }
        throw lastErr != null ? lastErr : new Exception("Unable to open keystore");
    }

    public static LoadedSigner loadSigner(
            byte[] bytes,
            String format,
            String storePass,
            String alias,
            String keyPass) throws Exception {
        KeyStore ks = loadKeyStore(bytes, format, storePass);
        String resolvedAlias = alias;
        if (resolvedAlias == null || resolvedAlias.trim().isEmpty() || !ks.containsAlias(resolvedAlias)) {
            Enumeration<String> en = ks.aliases();
            while (en.hasMoreElements()) {
                String a = en.nextElement();
                if (ks.isKeyEntry(a)) {
                    resolvedAlias = a;
                    break;
                }
            }
        }
        if (resolvedAlias == null || !ks.containsAlias(resolvedAlias)) {
            throw new Exception("No private key entry found in keystore");
        }
        String kp = (keyPass == null || keyPass.isEmpty()) ? storePass : keyPass;
        Key key = ks.getKey(resolvedAlias, kp.toCharArray());
        if (!(key instanceof PrivateKey)) {
            throw new Exception("Alias '" + resolvedAlias + "' is not a private key");
        }
        Certificate cert = ks.getCertificate(resolvedAlias);
        if (!(cert instanceof X509Certificate)) {
            throw new Exception("Alias '" + resolvedAlias + "' has no X.509 certificate");
        }
        return new LoadedSigner(resolvedAlias, (PrivateKey) key, (X509Certificate) cert, ks.getType());
    }

    public static SigningCertificateLineage parseLineage(byte[] lineageBytes) throws Exception {
        try {
            return SigningCertificateLineage.readFromBytes(lineageBytes);
        } catch (IllegalArgumentException e) {
            return SigningCertificateLineage.readFromV3AttributeValue(lineageBytes);
        }
    }

    public static void createLineageChain(List<LoadedSigner> signers, File outFile) throws Exception {
        if (signers == null || signers.size() < 2) {
            throw new IllegalArgumentException("Need at least 2 signing keys to build a lineage");
        }
        SigningCertificateLineage.SignerConfig prev =
                new SigningCertificateLineage.SignerConfig.Builder(
                        signers.get(0).privateKey, signers.get(0).cert).build();
        SigningCertificateLineage.SignerConfig next =
                new SigningCertificateLineage.SignerConfig.Builder(
                        signers.get(1).privateKey, signers.get(1).cert).build();
        SigningCertificateLineage lineage = new SigningCertificateLineage.Builder(prev, next).build();
        prev = next;
        for (int i = 2; i < signers.size(); i++) {
            next = new SigningCertificateLineage.SignerConfig.Builder(
                    signers.get(i).privateKey, signers.get(i).cert).build();
            lineage = lineage.spawnDescendant(prev, next);
            prev = next;
        }
        lineage.writeToFile(outFile);
    }

    public static void extendLineageChain(
            byte[] existingLineageBytes,
            LoadedSigner currentLastSigner,
            List<LoadedSigner> newSigners,
            File outFile) throws Exception {
        if (existingLineageBytes == null || existingLineageBytes.length == 0) {
            throw new IllegalArgumentException("Existing lineage file is empty");
        }
        if (newSigners == null || newSigners.isEmpty()) {
            throw new IllegalArgumentException("Pick at least 1 new signing key to append");
        }
        SigningCertificateLineage lineage = parseLineage(existingLineageBytes);
        SigningCertificateLineage.SignerConfig prev =
                new SigningCertificateLineage.SignerConfig.Builder(
                        currentLastSigner.privateKey, currentLastSigner.cert).build();
        for (LoadedSigner ns : newSigners) {
            SigningCertificateLineage.SignerConfig next =
                    new SigningCertificateLineage.SignerConfig.Builder(ns.privateKey, ns.cert).build();
            lineage = lineage.spawnDescendant(prev, next);
            prev = next;
        }
        lineage.writeToFile(outFile);
    }

    public static String describeLineage(byte[] lineageBytes) {
        try {
            SigningCertificateLineage lineage = parseLineage(lineageBytes);
            List<X509Certificate> certs = lineage.getCertificatesInLineage();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < certs.size(); i++) {
                X509Certificate c = certs.get(i);
                sb.append("Signer #").append(i + 1).append(": ")
                        .append(c.getSubjectX500Principal().getName()).append('\n')
                        .append("  SHA-1: ").append(formatDigest(c.getEncoded(), "SHA-1")).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "Invalid lineage file: " + e.getMessage();
        }
    }

    public static String signAndVerify(SignRequest req) throws Exception {
        List<ApkSigner.SignerConfig> configs = new ArrayList<>();
        ApkSigner.SignerConfig primaryCfg = new ApkSigner.SignerConfig.Builder(
                "primary", req.primarySigner.privateKey, Collections.singletonList(req.primarySigner.cert)
        ).build();

        ApkSigner.Builder builder;
        boolean hasLineage = req.lineageBytes != null && req.lineageBytes.length > 0;

        if (hasLineage) {
            SigningCertificateLineage lineage = parseLineage(req.lineageBytes);
            if (req.oldSigner != null) {
                ApkSigner.SignerConfig oldCfg = new ApkSigner.SignerConfig.Builder(
                        "old", req.oldSigner.privateKey, Collections.singletonList(req.oldSigner.cert)
                ).build();
                configs.add(oldCfg);
                configs.add(primaryCfg);
                builder = new ApkSigner.Builder(configs)
                        .setSigningCertificateLineage(lineage)
                        .setMinSdkVersionForRotation(28)
                        .setV1SigningEnabled(req.v1Enabled)
                        .setV2SigningEnabled(req.v2Enabled)
                        .setV3SigningEnabled(true);
            } else {
                // V3-only key rotation: no oldest signer needed (Android 9+ / API 28+)
                configs.add(primaryCfg);
                builder = new ApkSigner.Builder(configs)
                        .setSigningCertificateLineage(lineage)
                        .setMinSdkVersion(Math.max(28, req.minSdkVersion))
                        .setMinSdkVersionForRotation(28)
                        .setV1SigningEnabled(false)
                        .setV2SigningEnabled(false)
                        .setV3SigningEnabled(true);
            }
        } else {
            configs.add(primaryCfg);
            builder = new ApkSigner.Builder(configs)
                    .setV1SigningEnabled(req.v1Enabled)
                    .setV2SigningEnabled(req.v2Enabled)
                    .setV3SigningEnabled(req.v3Enabled);
            if (req.minSdkVersion > 0) {
                builder.setMinSdkVersion(req.minSdkVersion);
            }
        }

        builder.setInputApk(req.inputApk)
                .setOutputApk(req.outputApk)
                .setCreatedBy("LSPatch Key Rotation")
                .build()
                .sign();

        ApkVerifier verifier = new ApkVerifier.Builder(req.outputApk)
                .setMinCheckedPlatformVersion(hasLineage && req.oldSigner == null ? 28 : 23)
                .build();
        ApkVerifier.Result result = verifier.verify();

        StringBuilder sb = new StringBuilder();
        sb.append(result.isVerified() ? "✓ Signature verified" : "⚠ Verification warning").append('\n');
        sb.append("Schemes: ");
        List<String> schemes = new ArrayList<>();
        if (result.isVerifiedUsingV1Scheme()) schemes.add("v1");
        if (result.isVerifiedUsingV2Scheme()) schemes.add("v2");
        if (result.isVerifiedUsingV3Scheme()) schemes.add("v3");
        sb.append(schemes.isEmpty() ? "none" : String.join(", ", schemes)).append('\n');

        List<X509Certificate> certs = result.getSignerCertificates();
        if (certs != null && !certs.isEmpty()) {
            for (int i = 0; i < certs.size(); i++) {
                X509Certificate c = certs.get(i);
                sb.append("Signer #").append(i + 1).append(": ")
                        .append(c.getSubjectX500Principal().getName()).append('\n')
                        .append("  SHA-1: ").append(formatDigest(c.getEncoded(), "SHA-1")).append('\n');
            }
        }
        if (hasLineage) {
            sb.append("Lineage rotation attached (in-place update ready on Android 9+)\n");
        }
        if (!result.getErrors().isEmpty()) {
            sb.append("Errors: ").append(result.getErrors()).append('\n');
        }
        return sb.toString().trim();
    }
}

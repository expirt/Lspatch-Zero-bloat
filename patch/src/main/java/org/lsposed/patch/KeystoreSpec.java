package org.lsposed.patch;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.Security;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * The key a patched apk is signed with.
 *
 * Supports all common Android keystore formats ({@code BKS} v1/v2, {@code PKCS12}, {@code JKS},
 * and platform default) with automatic format detection via BouncyCastle.
 */
public final class KeystoreSpec {

    static {
        try {
            if (Security.getProvider("BC") != null) {
                Security.removeProvider("BC");
            }
            Security.addProvider(new BouncyCastleProvider());
        } catch (Throwable ignored) {}
    }

    /** Where the bundled keystore lives inside this jar. */
    private static final String BUILT_IN_RESOURCE = "assets/keystore";

    private static final String DEFAULT_PASSWORD = "123456";
    private static final String DEFAULT_ALIAS = "key0";
    private static final String DEFAULT_ALIAS_PASSWORD = "123456";

    private final File file;
    private final String password;
    private final String alias;
    private final String aliasPassword;

    private KeystoreSpec(File file, String password, String alias, String aliasPassword) {
        this.file = file;
        this.password = password != null ? password : "";
        this.alias = alias != null ? alias : "";
        this.aliasPassword = (aliasPassword == null || aliasPassword.isEmpty()) ? this.password : aliasPassword;
    }

    /** The keystore bundled with the patcher, with its well-known credentials. */
    public static KeystoreSpec builtIn() {
        return new KeystoreSpec(null, DEFAULT_PASSWORD, DEFAULT_ALIAS, DEFAULT_ALIAS_PASSWORD);
    }

    public static KeystoreSpec of(File file, String password, String alias, String aliasPassword) {
        if (file == null) return builtIn();
        return new KeystoreSpec(file, password, alias, aliasPassword);
    }

    public boolean isBuiltIn() {
        return file == null;
    }

    public File file() {
        return file;
    }

    public String alias() {
        return alias;
    }

    public String aliasPassword() {
        return aliasPassword;
    }

    /** Resolves the configured alias, or falls back to the first private key entry in the keystore. */
    public String resolveAlias(KeyStore keyStore) throws Exception {
        if (!alias.isEmpty() && keyStore.containsAlias(alias) && keyStore.isKeyEntry(alias)) {
            return alias;
        }
        Enumeration<String> en = keyStore.aliases();
        while (en.hasMoreElements()) {
            String candidate = en.nextElement();
            if (keyStore.isKeyEntry(candidate)) {
                return candidate;
            }
        }
        return alias;
    }

    /** Opens the keystore bytes, from the jar's own resources or from disk. */
    InputStream open(ClassLoader loader) throws IOException {
        if (file == null) {
            InputStream is = loader.getResourceAsStream(BUILT_IN_RESOURCE);
            if (is == null) throw new PatchException("The built-in keystore is missing from this build");
            return is;
        }
        return new FileInputStream(file);
    }

    private byte[] readAll(ClassLoader loader) throws IOException {
        try (InputStream is = open(loader);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private List<String> candidateTypes() {
        List<String> order = new ArrayList<>();
        String lower = file != null ? file.getName().toLowerCase(Locale.US) : "";
        if (lower.endsWith(".bks")) {
            order.add("BKS");
            order.add("PKCS12");
            order.add("JKS");
        } else if (lower.endsWith(".jks")) {
            order.add("JKS");
            order.add("PKCS12");
            order.add("BKS");
        } else if (lower.endsWith(".p12") || lower.endsWith(".pfx")) {
            order.add("PKCS12");
            order.add("BKS");
            order.add("JKS");
        } else {
            order.add(KeyStore.getDefaultType());
            order.add("PKCS12");
            order.add("BKS");
            order.add("JKS");
        }
        // Deduplicate while preserving order
        List<String> unique = new ArrayList<>();
        for (String t : order) {
            if (t != null && !unique.contains(t)) unique.add(t);
        }
        return unique;
    }

    KeyStore load(ClassLoader loader) throws IOException {
        byte[] bytes = readAll(loader);
        char[] passChars = password.toCharArray();
        Exception lastErr = null;
        for (String type : candidateTypes()) {
            try {
                KeyStore keyStore;
                if ("BKS".equalsIgnoreCase(type) || "JKS".equalsIgnoreCase(type)) {
                    try {
                        keyStore = KeyStore.getInstance(type, "BC");
                    } catch (Throwable ignored) {
                        keyStore = KeyStore.getInstance(type);
                    }
                } else {
                    keyStore = KeyStore.getInstance(type);
                }
                keyStore.load(new ByteArrayInputStream(bytes), passChars);
                return keyStore;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        throw new PatchException(
                "Failed to load signing keystore (tried BKS, PKCS12, JKS)", lastErr);
    }

    @Override
    public String toString() {
        return isBuiltIn() ? "built-in keystore" : file.getPath();
    }
}

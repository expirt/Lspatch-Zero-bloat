package org.lsposed.patch;

import org.lsposed.lspatch.share.FeatureConfig;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Optional overrides applied to the patched app's manifest.
 *
 * The patcher already rewrites a handful of manifest attributes as a side effect of injecting the
 * loader (the component factory, the debuggable flag, a minimum SDK floor). This groups the ones a
 * caller may *choose* to change, so the manifest surface is one typed object rather than a growing
 * list of loose parameters -- adding another overridable attribute is a field here and a line in
 * {@link ApkPatcher}, nothing more.
 *
 * Every scalar field is nullable and means "leave as the original app had it" when null, so the
 * empty overrides are a no-op and an unpatched attribute is never touched. {@link #addedPermissions}
 * follows the same rule with an empty list.
 */
public final class ManifestOverrides {

    /**
     * A new {@code android:versionCode}, or null to keep the app's own.
     *
     * This is the number the installer orders versions by, distinct from the version name the user
     * sees. Pinning it low -- 1 is the usual choice -- keeps a later patched build from being refused
     * as a downgrade, since the installer rejects a version code below the one already installed; any
     * value is accepted. The app itself normally still reports its real version, which is compiled
     * into its code rather than read from this attribute.
     */
    public final Integer versionCode;

    /** A new {@code android:label} for the app -- what the launcher and settings show it as. */
    public final String label;

    /** A new {@code android:targetSdkVersion}, or null to keep the app's own. */
    public final Integer targetSdkVersion;

    /**
     * Force {@code android:extractNativeLibs}. An app that ships it {@code false} keeps its native
     * libraries page-aligned inside the apk; forcing {@code true} makes the installer extract them,
     * which some patched apps need to load a module's own native code. Null leaves it alone.
     */
    public final Boolean extractNativeLibs;

    /**
     * Force {@code android:usesCleartextTraffic}. Turning it on lets a debugging or
     * traffic-inspecting module reach plain-HTTP endpoints an app would otherwise refuse. Null
     * leaves it alone.
     */
    public final Boolean usesCleartextTraffic;

    /**
     * Extra {@code <uses-permission>} entries to declare, so a module can use a permission the app
     * itself never asked for -- {@code INTERNET} being the usual one. Never null; empty adds nothing.
     * A name the app already declares is a no-op (the manifest editor skips duplicates), so this is
     * always additive and safe to hand the app's own permissions.
     */
    public final List<String> addedPermissions;

    /**
     * Whether to inject a {@code DocumentsProvider} that exposes the app's private data directory
     * through the Storage Access Framework, so an external file manager can browse it without root.
     * The provider class ships in the loader; this only decides whether the {@code <provider>} is
     * declared. Off by default -- it widens the app's data-isolation surface.
     */
    public final boolean injectDocumentsProvider;

    /**
     * The replacement to redirect the app's Google Play services traffic to, or null to leave it alone.
     *
     * A patched app is re-signed, so Google Play services rejects it wherever it checks the caller's certificate.
     * A replacement answers the same requests under its own package; the redirect ships in the loader, while
     * the patch declares the original certificate in the metadata that build reads and renames the app's C2DM
     * names to its namespace. Which build is used is the user's choice, so it is carried as a package name --
     * nothing here is specific to one vendor. A build that installs as Google Play services itself needs none of
     * this; see {@link #declareFakeSignature}.
     *
     * The app must also be able to see the chosen package, which its own {@code <queries>} do not cover: a
     * local-mode app already holds {@code QUERY_ALL_PACKAGES}, and an integrated one needs it added.
     */
    public final String gmsReplacementPackage;

    /**
     * Whether to declare the original certificate as {@code fake-signature}, with {@code FAKE_PACKAGE_SIGNATURE}, for a
     * ROM with signature spoofing to report in place of LSPatch's. A replacement installed as Google Play services
     * itself reads no metadata of its own, so this is how that setup sees the original certificate. Only takes
     * effect on a ROM that implements the spoofing.
     */
    public final boolean declareFakeSignature;

    public final boolean storageRedirectEnabled;
    public final String containerPath;
    public final boolean storageSpoofing;
    public final boolean redirectInternal;
    public final boolean redirectExternal;
    public final boolean redirectDatabases;
    public final boolean redirectPreferences;
    public final boolean redirectConstructors;
    public final boolean redirectLogging;

    public final boolean useMicroG;
    public final String microGVendor;

    public final List<String> keepAbis;
    public final boolean sslUnpinning;
    public final boolean crashDebugger;
    public final List<String> customRules;
    public final String newPackageName;
    public final boolean accessibilityDummy;
    public final boolean notificationListenerDummy;
    public final boolean liveMemoryEditor;
    public final String appIconPath;
    public final FeatureConfig features;
    public final String embeddedBackupPath;

    private ManifestOverrides(Builder b) {
        this.versionCode = b.versionCode;
        this.label = b.label;
        this.targetSdkVersion = b.targetSdkVersion;
        this.extractNativeLibs = b.extractNativeLibs;
        this.usesCleartextTraffic = b.usesCleartextTraffic;
        this.addedPermissions = Collections.unmodifiableList(new ArrayList<>(b.addedPermissions));
        this.injectDocumentsProvider = b.injectDocumentsProvider;
        this.gmsReplacementPackage = b.gmsReplacementPackage;
        this.declareFakeSignature = b.declareFakeSignature;
        this.storageRedirectEnabled = b.storageRedirectEnabled;
        this.containerPath = b.containerPath;
        this.storageSpoofing = b.storageSpoofing;
        this.redirectInternal = b.redirectInternal;
        this.redirectExternal = b.redirectExternal;
        this.redirectDatabases = b.redirectDatabases;
        this.redirectPreferences = b.redirectPreferences;
        this.redirectConstructors = b.redirectConstructors;
        this.redirectLogging = b.redirectLogging;
        this.useMicroG = b.useMicroG;
        this.microGVendor = (b.microGVendor != null && !b.microGVendor.isEmpty()) ? b.microGVendor : "app.revanced";
        this.keepAbis = Collections.unmodifiableList(new ArrayList<>(b.keepAbis));
        this.sslUnpinning = b.sslUnpinning;
        this.crashDebugger = b.crashDebugger;
        this.customRules = Collections.unmodifiableList(new ArrayList<>(b.customRules));
        this.newPackageName = b.newPackageName;
        this.accessibilityDummy = b.accessibilityDummy;
        this.notificationListenerDummy = b.notificationListenerDummy;
        this.liveMemoryEditor = b.liveMemoryEditor;
        this.appIconPath = b.appIconPath;
        this.features = (b.features != null && !b.features.isEmpty()) ? b.features.copy() : null;
        this.embeddedBackupPath = b.embeddedBackupPath;
    }

    /** True when nothing is overridden, so the patcher can skip the work entirely. */
    public boolean isEmpty() {
        return versionCode == null
                && label == null
                && targetSdkVersion == null
                && extractNativeLibs == null
                && usesCleartextTraffic == null
                && addedPermissions.isEmpty()
                && !injectDocumentsProvider
                && gmsReplacementPackage == null
                && !declareFakeSignature
                && !storageRedirectEnabled
                && !useMicroG
                && keepAbis.isEmpty()
                && !sslUnpinning
                && !crashDebugger
                && customRules.isEmpty()
                && newPackageName == null
                && !accessibilityDummy
                && !notificationListenerDummy
                && !liveMemoryEditor
                && appIconPath == null
                && features == null
                && embeddedBackupPath == null;
    }

    /**
     * Canonicalises a permission the way a user is likely to type it.
     *
     * A bare token ({@code "INTERNET"}, or lower-case {@code "internet"}) is the framework name
     * {@code android.permission.INTERNET} with its prefix and casing left off, so it is completed
     * and upper-cased. Anything already dotted -- a fully-qualified framework name, or a vendor
     * permission like {@code com.android.launcher.permission.INSTALL_SHORTCUT} -- is a real name as
     * written and only trimmed. Blank in, empty out.
     *
     * Shared so the CLI and the manager never drift into two spellings of the same permission.
     */
    public static String normalizePermission(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.indexOf('.') >= 0) return trimmed;
        return "android.permission." + trimmed.toUpperCase(java.util.Locale.ROOT);
    }

    public static ManifestOverrides none() {
        return new Builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Integer versionCode;
        private String label;
        private Integer targetSdkVersion;
        private Boolean extractNativeLibs;
        private Boolean usesCleartextTraffic;
        // A set behind an ordered facade: duplicates a caller passes are collapsed here, while the
        // order the user added them in is what the report and the re-patch see.
        private final LinkedHashSet<String> addedPermissions = new LinkedHashSet<>();
        private boolean injectDocumentsProvider;
        private String gmsReplacementPackage;
        private boolean declareFakeSignature;

        public Builder versionCode(Integer versionCode) {
            this.versionCode = versionCode;
            return this;
        }

        public Builder label(String label) {
            this.label = (label == null || label.isBlank()) ? null : label;
            return this;
        }

        public Builder targetSdkVersion(Integer targetSdkVersion) {
            this.targetSdkVersion = targetSdkVersion;
            return this;
        }

        public Builder extractNativeLibs(Boolean extractNativeLibs) {
            this.extractNativeLibs = extractNativeLibs;
            return this;
        }

        public Builder usesCleartextTraffic(Boolean usesCleartextTraffic) {
            this.usesCleartextTraffic = usesCleartextTraffic;
            return this;
        }

        /** Adds one permission; blank names are ignored so a stray argument cannot empty a tag. */
        public Builder addPermission(String permission) {
            if (permission != null && !permission.isBlank()) {
                this.addedPermissions.add(permission.trim());
            }
            return this;
        }

        public Builder permissions(List<String> permissions) {
            if (permissions != null) {
                permissions.forEach(this::addPermission);
            }
            return this;
        }

        public Builder injectDocumentsProvider(boolean injectDocumentsProvider) {
            this.injectDocumentsProvider = injectDocumentsProvider;
            return this;
        }

        public Builder gmsReplacementPackage(String gmsReplacementPackage) {
            this.gmsReplacementPackage =
                    (gmsReplacementPackage != null && !gmsReplacementPackage.isEmpty()) ? gmsReplacementPackage : null;
            return this;
        }

        public Builder declareFakeSignature(boolean declareFakeSignature) {
            this.declareFakeSignature = declareFakeSignature;
            return this;
        }

        private boolean storageRedirectEnabled;
        private String containerPath;
        private boolean storageSpoofing = true;
        private List<String> customRules = Collections.emptyList();
        private boolean redirectInternal = true;
        private boolean redirectExternal = true;
        private boolean redirectDatabases = true;
        private boolean redirectPreferences = true;
        private boolean redirectConstructors = true;
        private boolean redirectLogging;

        public Builder storageRedirectEnabled(boolean storageRedirectEnabled) {
            this.storageRedirectEnabled = storageRedirectEnabled;
            this.storageSpoofing = storageRedirectEnabled;
            return this;
        }

        public Builder containerPath(String containerPath) {
            this.containerPath = containerPath;
            return this;
        }

        public Builder storageSpoofing(boolean storageSpoofing) {
            this.storageSpoofing = storageSpoofing;
            return this;
        }

        public Builder customRules(List<String> customRules) {
            this.customRules = (customRules != null) ? customRules : Collections.emptyList();
            return this;
        }

        public Builder redirectInternal(boolean redirectInternal) {
            this.redirectInternal = redirectInternal;
            return this;
        }

        public Builder redirectExternal(boolean redirectExternal) {
            this.redirectExternal = redirectExternal;
            return this;
        }

        public Builder redirectDatabases(boolean redirectDatabases) {
            this.redirectDatabases = redirectDatabases;
            return this;
        }

        public Builder redirectPreferences(boolean redirectPreferences) {
            this.redirectPreferences = redirectPreferences;
            return this;
        }

        public Builder redirectConstructors(boolean redirectConstructors) {
            this.redirectConstructors = redirectConstructors;
            return this;
        }

        public Builder redirectLogging(boolean redirectLogging) {
            this.redirectLogging = redirectLogging;
            return this;
        }

        private boolean useMicroG;
        private String microGVendor = "app.revanced";

        private List<String> keepAbis = Collections.emptyList();
        private boolean sslUnpinning;
        private boolean crashDebugger;

        public Builder useMicroG(boolean useMicroG) {
            this.useMicroG = useMicroG;
            return this;
        }

        public Builder microGVendor(String microGVendor) {
            this.microGVendor = (microGVendor != null && !microGVendor.isEmpty()) ? microGVendor : "app.revanced";
            return this;
        }

        public Builder keepAbis(List<String> keepAbis) {
            this.keepAbis = (keepAbis != null) ? keepAbis : Collections.emptyList();
            return this;
        }

        public Builder sslUnpinning(boolean sslUnpinning) {
            this.sslUnpinning = sslUnpinning;
            return this;
        }

        public Builder crashDebugger(boolean crashDebugger) {
            this.crashDebugger = crashDebugger;
            return this;
        }

        private String newPackageName;
        private boolean accessibilityDummy;
        private boolean notificationListenerDummy;
        private boolean liveMemoryEditor;
        private String appIconPath;
        private FeatureConfig features;
        private String embeddedBackupPath;

        public Builder newPackageName(String newPackageName) {
            this.newPackageName = (newPackageName == null || newPackageName.isBlank()) ? null : newPackageName.trim();
            return this;
        }

        public Builder accessibilityDummy(boolean accessibilityDummy) {
            this.accessibilityDummy = accessibilityDummy;
            return this;
        }

        public Builder notificationListenerDummy(boolean notificationListenerDummy) {
            this.notificationListenerDummy = notificationListenerDummy;
            return this;
        }

        public Builder liveMemoryEditor(boolean liveMemoryEditor) {
            this.liveMemoryEditor = liveMemoryEditor;
            return this;
        }

        public Builder appIconPath(String appIconPath) {
            this.appIconPath = (appIconPath == null || appIconPath.isBlank()) ? null : appIconPath.trim();
            return this;
        }

        public Builder features(FeatureConfig features) {
            this.features = (features == null || features.isEmpty()) ? null : features.copy();
            return this;
        }

        public Builder embeddedBackupPath(String embeddedBackupPath) {
            this.embeddedBackupPath =
                    (embeddedBackupPath == null || embeddedBackupPath.isBlank()) ? null : embeddedBackupPath.trim();
            return this;
        }

        public ManifestOverrides build() {
            return new ManifestOverrides(this);
        }
    }
}

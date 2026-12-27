package org.lsposed.lspatch.share;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

/**
 * Shared configuration for per-app Identity Randomizer & Anti-Detection features.
 * Persisted in {@link PatchConfig} (embedded in config.json) and dynamically served by
 * Manager for Local-mode (dynamic) patched apps.
 */
public class FeatureConfig {

    // --- Anti-Detection ---
    public boolean antiDetectionEnabled;
    public java.util.Map<String, Integer> permissionSpoofModes;
    public boolean requestAllPermissionsOnLaunch;
    public boolean hideLspatchTraces;
    public boolean hidePackages;
    public boolean hideDevOptions;
    public boolean disableFlagSecure;
    public boolean hideRootFiles;
    public boolean maskProcMaps;
    public boolean antiDebug;
    public boolean hideVpn;
    public boolean hideWifiScan;
    public boolean spoofInstaller;

    // --- Identity Randomizer / Spoofer ---
    public boolean identitySpoofEnabled;
    public boolean identitySeedEnabled;
    public String identitySeed;
    public int identityIndex;
    public String androidId;
    public String widevineId;
    public String advertisingId;
    public String gsfId;
    public String appSetId;
    public String oaid;
    public String batterySerial;
    public int spoofedUserId = -1;
    public String mediaStoreVersion;
    public String bootId;

    // Build / Device fingerprint
    public String devicePreset;
    public String brand;
    public String manufacturer;
    public String model;
    public String device;
    public String product;
    public String hardware;
    public String board;
    public String bootloader;
    public String fingerprint;
    public String serial;

    // Network / Wi-Fi / Bluetooth
    public String wifiMac;
    public String wifiBssid;
    public String wifiSsid;
    public String bluetoothMac;
    public String bluetoothName;
    public String ethernetMac;
    public boolean randomizeDiscoveredBtMac;
    public boolean hideWifiInfo;
    public boolean hideSimOperatorInfo;
    public boolean hideDnsServers;

    // Telephony / SIM / Carrier
    public String imei;
    public String imsi;
    public String iccid;
    public String phoneNumber;
    public String carrierName;
    public String carrierMccMnc;
    public String countryIso;

    // WebView / User-Agent
    public String userAgent;
    public String systemUserAgent;

    // GPU / Environment
    public String gpuRenderer;
    public String gpuVendor;
    public boolean hideCpuGpuInfo;
    public boolean randomizeMemoryStorage;
    public int fakeTotalRamMb;
    public int fakeAvailRamMb;
    public int fakeTotalStorageGb;
    public int fakeAvailStorageGb;
    public String timezone;
    public String locale;
    public int batteryLevel;

    // --- Dynamic Storage Redirection ---
    public Boolean storageRedirectEnabled;

    // --- Dynamic Live Memory Editor (GG Vessel) ---
    public Boolean liveMemoryEditor;
    public Boolean storageSpoofing;
    public String containerPath;
    public Boolean redirectInternal;
    public Boolean redirectExternal;
    public Boolean redirectDatabases;
    public Boolean redirectPreferences;

    // --- Location & Motion ---
    public boolean spoofLocation;
    public double fakeLatitude;
    public double fakeLongitude;
    public boolean sensorNoise;

    // --- Display & Hardware ---
    public int screenWidth;
    public int screenHeight;
    public int screenDpi;
    public boolean spoofCpuRam;

    // --- Environment & Uptime ---
    public boolean spoofUptime;
    public long fakeUptimeMs;

    // --- Account, Analytics & Clipboard Privacy ---
    public boolean hideAccounts;
    public boolean spoofFirebaseId;
    public String firebaseId;
    public boolean isolateClipboard;

    // --- Time, Files & Install Traces ---
    public long spoofInstallTimeMs;
    public long spoofUserCreationTimeMs;
    public boolean randomizeFileTimestamps;
    public boolean randomizeInputMethod;

    // --- Attribution & Tracking SDKs ---
    public boolean hideMetaInstallReferrer;
    public boolean disableAppsFlyer;
    public boolean disableCrashlytics;

    // --- Forced Custom Font ---
    public boolean customFontEnabled;
    public String customFontPath;

    public FeatureConfig() {}

    public FeatureConfig copy() {
        FeatureConfig c = new FeatureConfig();
        c.antiDetectionEnabled = antiDetectionEnabled;
        if (permissionSpoofModes != null) {
            c.permissionSpoofModes = new java.util.HashMap<>(permissionSpoofModes);
        }
        c.requestAllPermissionsOnLaunch = requestAllPermissionsOnLaunch;
        c.hideLspatchTraces = hideLspatchTraces;
        c.hidePackages = hidePackages;
        c.hideDevOptions = hideDevOptions;
        c.disableFlagSecure = disableFlagSecure;
        c.hideRootFiles = hideRootFiles;
        c.maskProcMaps = maskProcMaps;
        c.antiDebug = antiDebug;
        c.hideVpn = hideVpn;
        c.hideWifiScan = hideWifiScan;
        c.spoofInstaller = spoofInstaller;

        c.identitySpoofEnabled = identitySpoofEnabled;
        c.identitySeedEnabled = identitySeedEnabled;
        c.identitySeed = identitySeed;
        c.identityIndex = identityIndex;
        c.androidId = androidId;
        c.widevineId = widevineId;
        c.advertisingId = advertisingId;
        c.gsfId = gsfId;
        c.appSetId = appSetId;
        c.oaid = oaid;
        c.batterySerial = batterySerial;
        c.spoofedUserId = spoofedUserId;
        c.mediaStoreVersion = mediaStoreVersion;
        c.bootId = bootId;

        c.devicePreset = devicePreset;
        c.brand = brand;
        c.manufacturer = manufacturer;
        c.model = model;
        c.device = device;
        c.product = product;
        c.hardware = hardware;
        c.board = board;
        c.bootloader = bootloader;
        c.fingerprint = fingerprint;
        c.serial = serial;

        c.wifiMac = wifiMac;
        c.wifiBssid = wifiBssid;
        c.wifiSsid = wifiSsid;
        c.bluetoothMac = bluetoothMac;
        c.bluetoothName = bluetoothName;
        c.ethernetMac = ethernetMac;
        c.randomizeDiscoveredBtMac = randomizeDiscoveredBtMac;
        c.hideWifiInfo = hideWifiInfo;
        c.hideSimOperatorInfo = hideSimOperatorInfo;
        c.hideDnsServers = hideDnsServers;

        c.imei = imei;
        c.imsi = imsi;
        c.iccid = iccid;
        c.phoneNumber = phoneNumber;
        c.carrierName = carrierName;
        c.carrierMccMnc = carrierMccMnc;
        c.countryIso = countryIso;

        c.userAgent = userAgent;
        c.systemUserAgent = systemUserAgent;
        c.gpuRenderer = gpuRenderer;
        c.gpuVendor = gpuVendor;
        c.hideCpuGpuInfo = hideCpuGpuInfo;
        c.randomizeMemoryStorage = randomizeMemoryStorage;
        c.fakeTotalRamMb = fakeTotalRamMb;
        c.fakeAvailRamMb = fakeAvailRamMb;
        c.fakeTotalStorageGb = fakeTotalStorageGb;
        c.fakeAvailStorageGb = fakeAvailStorageGb;
        c.timezone = timezone;
        c.locale = locale;
        c.batteryLevel = batteryLevel;

        c.storageRedirectEnabled = storageRedirectEnabled;
        c.liveMemoryEditor = liveMemoryEditor;
        c.storageSpoofing = storageSpoofing;
        c.containerPath = containerPath;
        c.redirectInternal = redirectInternal;
        c.redirectExternal = redirectExternal;
        c.redirectDatabases = redirectDatabases;
        c.redirectPreferences = redirectPreferences;

        c.spoofLocation = spoofLocation;
        c.fakeLatitude = fakeLatitude;
        c.fakeLongitude = fakeLongitude;
        c.sensorNoise = sensorNoise;
        c.screenWidth = screenWidth;
        c.screenHeight = screenHeight;
        c.screenDpi = screenDpi;
        c.spoofCpuRam = spoofCpuRam;
        c.spoofUptime = spoofUptime;
        c.fakeUptimeMs = fakeUptimeMs;
        c.hideAccounts = hideAccounts;
        c.spoofFirebaseId = spoofFirebaseId;
        c.firebaseId = firebaseId;
        c.isolateClipboard = isolateClipboard;
        c.spoofInstallTimeMs = spoofInstallTimeMs;
        c.spoofUserCreationTimeMs = spoofUserCreationTimeMs;
        c.randomizeFileTimestamps = randomizeFileTimestamps;
        c.randomizeInputMethod = randomizeInputMethod;
        c.hideMetaInstallReferrer = hideMetaInstallReferrer;
        c.disableAppsFlyer = disableAppsFlyer;
        c.disableCrashlytics = disableCrashlytics;
        c.customFontEnabled = customFontEnabled;
        c.customFontPath = customFontPath;
        return c;
    }

    public boolean hasAnyAntiDetection() {
        return antiDetectionEnabled
                || hideLspatchTraces
                || hidePackages
                || hideDevOptions
                || disableFlagSecure
                || hideRootFiles
                || maskProcMaps
                || antiDebug
                || hideVpn
                || hideWifiScan
                || spoofInstaller
                || hideAccounts
                || isolateClipboard
                || sensorNoise;
    }

    public boolean hasAnyBuildSpoof() {
        return nonEmpty(brand)
                || nonEmpty(manufacturer)
                || nonEmpty(model)
                || nonEmpty(device)
                || nonEmpty(product)
                || nonEmpty(hardware)
                || nonEmpty(board)
                || nonEmpty(bootloader)
                || nonEmpty(fingerprint)
                || nonEmpty(serial);
    }

    public boolean hasAnyIdentitySpoof() {
        return identitySpoofEnabled
                || identitySeedEnabled
                || nonEmpty(androidId)
                || nonEmpty(widevineId)
                || nonEmpty(advertisingId)
                || nonEmpty(gsfId)
                || nonEmpty(appSetId)
                || nonEmpty(oaid)
                || nonEmpty(batterySerial)
                || spoofedUserId >= 0
                || nonEmpty(mediaStoreVersion)
                || nonEmpty(bootId)
                || hasAnyBuildSpoof()
                || nonEmpty(wifiMac)
                || nonEmpty(wifiBssid)
                || nonEmpty(wifiSsid)
                || nonEmpty(bluetoothMac)
                || nonEmpty(bluetoothName)
                || nonEmpty(ethernetMac)
                || randomizeDiscoveredBtMac
                || hideWifiInfo
                || hideSimOperatorInfo
                || hideDnsServers
                || nonEmpty(imei)
                || nonEmpty(imsi)
                || nonEmpty(iccid)
                || nonEmpty(phoneNumber)
                || nonEmpty(carrierName)
                || nonEmpty(carrierMccMnc)
                || nonEmpty(countryIso)
                || nonEmpty(userAgent)
                || nonEmpty(systemUserAgent)
                || spoofLocation
                || screenWidth > 0
                || spoofUptime
                || spoofFirebaseId
                || hideCpuGpuInfo
                || randomizeMemoryStorage
                || fakeTotalRamMb > 0
                || fakeAvailRamMb > 0
                || fakeTotalStorageGb > 0
                || fakeAvailStorageGb > 0
                || spoofInstallTimeMs > 0L
                || spoofUserCreationTimeMs > 0L
                || randomizeFileTimestamps
                || randomizeInputMethod
                || hideMetaInstallReferrer
                || disableAppsFlyer
                || disableCrashlytics
                || (customFontEnabled && nonEmpty(customFontPath))
                || nonEmpty(gpuRenderer)
                || nonEmpty(timezone)
                || nonEmpty(locale)
                || batteryLevel > 0;
    }

    public boolean hasAnyStorageOverride() {
        return storageRedirectEnabled != null
                || storageSpoofing != null
                || nonEmpty(containerPath)
                || redirectInternal != null
                || redirectExternal != null
                || redirectDatabases != null
                || redirectPreferences != null;
    }

    public boolean isEmpty() {
        return !hasAnyAntiDetection()
                && !hasAnyIdentitySpoof()
                && !hasAnyStorageOverride()
                && liveMemoryEditor == null
                && !requestAllPermissionsOnLaunch
                && (permissionSpoofModes == null || permissionSpoofModes.isEmpty());
    }

    public boolean needsNativeHooks() {
        return maskProcMaps
                || hideRootFiles
                || hideDevOptions
                || hideLspatchTraces
                || nonEmpty(bootId)
                || hasAnyBuildSpoof();
    }

    public static boolean nonEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    public void enableAllAntiDetection() {
        antiDetectionEnabled = true;
        hideLspatchTraces = true;
        hidePackages = true;
        hideDevOptions = true;
        disableFlagSecure = true;
        hideRootFiles = true;
        maskProcMaps = true;
    }

    public static final class DevicePreset {
        public final String name;
        public final String brand;
        public final String manufacturer;
        public final String model;
        public final String device;
        public final String product;
        public final String hardware;
        public final String board;
        public final String bootloader;
        public final String fingerprint;

        public DevicePreset(
                String name,
                String brand,
                String manufacturer,
                String model,
                String device,
                String product,
                String hardware,
                String board,
                String bootloader,
                String fingerprint) {
            this.name = name;
            this.brand = brand;
            this.manufacturer = manufacturer;
            this.model = model;
            this.device = device;
            this.product = product;
            this.hardware = hardware;
            this.board = board;
            this.bootloader = bootloader;
            this.fingerprint = fingerprint;
        }
    }

    public static final DevicePreset[] DEVICE_PRESETS = new DevicePreset[] {
        new DevicePreset(
                "Google Pixel 9 Pro",
                "google",
                "Google",
                "Pixel 9 Pro",
                "caiman",
                "caiman",
                "caiman",
                "caiman",
                "caiman-1.4-12345678",
                "google/caiman/caiman:15/AP4A.250205.002/12874123:user/release-keys"),
        new DevicePreset(
                "Samsung Galaxy S24 Ultra",
                "samsung",
                "samsung",
                "SM-S928B",
                "e3q",
                "e3qxxx",
                "qcom",
                "pineapple",
                "S928BXXS4AXK4",
                "samsung/e3qxxx/e3q:14/UP1A.231005.007/S928BXXS4AXK4:user/release-keys"),
        new DevicePreset(
                "OnePlus 12",
                "OnePlus",
                "OnePlus",
                "CPH2581",
                "OP5929L1",
                "CPH2581EEA",
                "qcom",
                "pineapple",
                "unknown",
                "OnePlus/CPH2581EEA/OP5929L1:14/UKQ1.230924.001/T.182f9f2_1-1:user/release-keys"),
        new DevicePreset(
                "Xiaomi 14 Ultra",
                "Xiaomi",
                "Xiaomi",
                "24030PN60G",
                "aurora",
                "aurora_global",
                "qcom",
                "pineapple",
                "unknown",
                "Xiaomi/aurora_global/aurora:14/UKQ1.231003.002/V816.0.9.0.UNAMIXM:user/release-keys"),
        new DevicePreset(
                "Nothing Phone (2)",
                "Nothing",
                "Nothing",
                "A065",
                "Pong",
                "Pong",
                "qcom",
                "taro",
                "unknown",
                "Nothing/Pong/Pong:14/UQ1A.240205.004/2408281910:user/release-keys"),
        new DevicePreset(
                "Sony Xperia 1 VI",
                "Sony",
                "Sony",
                "XQ-EC54",
                "XQ-EC54",
                "XQ-EC54_EEA",
                "qcom",
                "pineapple",
                "xboot",
                "Sony/XQ-EC54_EEA/XQ-EC54:14/69.0.A.2.50/069000A00200500020240801:user/release-keys"),
    };

    private static final String[][] CARRIERS = new String[][] {
        {"T-Mobile", "310260", "us"},
        {"AT&T", "310410", "us"},
        {"Verizon", "311480", "us"},
        {"Vodafone", "23415", "gb"},
        {"Telekom.de", "26201", "de"},
        {"Orange", "20801", "fr"},
        {"Docomo", "44010", "jp"},
    };

    private static final String[] WIFI_SSIDS = new String[] {
        "Home_WiFi_5G", "TP-Link_A4F2", "NETGEAR72-5G", "ASUS_AX3000", "Linksys04192", "Studio_5GHz"
    };

    private static final SecureRandom RNG = new SecureRandom();

    public void applyDevicePreset(DevicePreset preset) {
        if (preset == null) return;
        this.devicePreset = preset.name;
        this.brand = preset.brand;
        this.manufacturer = preset.manufacturer;
        this.model = preset.model;
        this.device = preset.device;
        this.product = preset.product;
        // Keep hardware/board real so MediaCodec & GPU drivers match the actual SoC
        this.hardware = null;
        this.board = null;
        this.bootloader = preset.bootloader;
        this.fingerprint = preset.fingerprint;
        this.userAgent = buildDefaultUserAgent(preset.model);
    }

    public static String buildDefaultUserAgent(String modelName) {
        String m = nonEmpty(modelName) ? modelName : "Pixel 9 Pro";
        return "Mozilla/5.0 (Linux; Android 14; " + m + ") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    }

    public void regenerateAll(boolean pickNewPreset) {
        if (identitySeedEnabled && nonEmpty(identitySeed)) {
            regenerateFromSeed(identitySeed, identityIndex, pickNewPreset);
            return;
        }
        regenerateWithRandom(RNG, pickNewPreset);
    }

    public void regenerateFromSeed(String seed, int index, boolean pickNewPreset) {
        this.identitySeed = seed;
        this.identityIndex = Math.max(0, index);
        long seedLong = deriveSeedLong(seed, this.identityIndex);
        regenerateWithRandom(new Random(seedLong), pickNewPreset);
    }

    private static long deriveSeedLong(String seed, int index) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((seed + ":" + index).getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest, 0, 8).getLong();
        } catch (Exception e) {
            return (seed + ":" + index).hashCode();
        }
    }

    private static UUID deterministicUuid(Random rng) {
        byte[] bytes = new byte[16];
        rng.nextBytes(bytes);
        bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x40);
        bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80);
        ByteBuffer bb = ByteBuffer.wrap(bytes);
        return new UUID(bb.getLong(), bb.getLong());
    }

    private void regenerateWithRandom(Random rng, boolean pickNewPreset) {
        this.identitySpoofEnabled = true;
        this.androidId = randomHex(rng, 16);
        this.widevineId = randomHex(rng, 32);
        this.advertisingId = deterministicUuid(rng).toString();
        this.gsfId = randomDecDigits(rng, 19);
        this.appSetId = deterministicUuid(rng).toString();
        this.oaid = deterministicUuid(rng).toString();
        this.batterySerial = "BAT" + randomAlphaNumUpper(rng, 11);
        this.mediaStoreVersion = "v" + (100 + rng.nextInt(900)) + "." + rng.nextInt(10);
        this.bootId = deterministicUuid(rng).toString();

        if (pickNewPreset || !nonEmpty(this.model)) {
            DevicePreset preset = DEVICE_PRESETS[rng.nextInt(DEVICE_PRESETS.length)];
            applyDevicePreset(preset);
        } else {
            this.userAgent = buildDefaultUserAgent(this.model);
        }
        this.serial = randomAlphaNumUpper(rng, 10);

        this.wifiMac = randomMac(rng);
        this.wifiBssid = randomMac(rng);
        this.wifiSsid = WIFI_SSIDS[rng.nextInt(WIFI_SSIDS.length)];
        this.bluetoothMac = randomMac(rng);
        this.bluetoothName = nonEmpty(this.model) ? this.model : "Android Device";
        this.ethernetMac = randomMac(rng);

        String[] carrier = CARRIERS[rng.nextInt(CARRIERS.length)];
        this.carrierName = carrier[0];
        this.carrierMccMnc = carrier[1];
        this.countryIso = carrier[2];
        this.imei = randomImei(rng);
        this.imsi = this.carrierMccMnc + randomDecDigits(rng, 15 - this.carrierMccMnc.length());
        this.iccid = "89" + (this.carrierMccMnc.length() >= 3 ? this.carrierMccMnc.substring(0, 3) : "144") + randomDecDigits(rng, 14);
        this.phoneNumber = "+" + (countryIso.equals("us") ? "1" : "44") + randomDecDigits(rng, 10);

        this.spoofedUserId = 10 + rng.nextInt(90);
        this.systemUserAgent = "Dalvik/2.1.0 (Linux; U; Android 14; " + this.model + " Build/" + randomAlphaNumUpper(rng, 6) + ")";

        this.gpuRenderer = null;
        this.gpuVendor = null;

        // Keep device timezone & locale untouched unless explicitly overridden by the user
        // so message timestamps and UI language stay accurate.
        this.timezone = null;
        this.locale = null;

        this.batteryLevel = 15 + rng.nextInt(81);

        final int[][] screens = new int[][] {
            {1080, 2400, 420},
            {1440, 3120, 560},
            {1080, 2340, 400},
            {1220, 2712, 480},
        };
        int[] scr = screens[rng.nextInt(screens.length)];
        this.screenWidth = scr[0];
        this.screenHeight = scr[1];
        this.screenDpi = scr[2];

        // Do not auto-enable uptime spoofing: shifting elapsedRealtime() desyncs
        // ExoPlayer / MediaCodec / mediaserver clocks and stalls video playback.
        this.spoofUptime = false;
        this.fakeUptimeMs = (10L + rng.nextInt(600)) * 60_000L;

        this.spoofFirebaseId = true;
        this.firebaseId = randomHex(rng, 22);

        // Anchor timestamps to a fixed epoch (2025-01-01T00:00:00Z) so identical seed+index
        // always yields the exact same install & user-creation timestamps.
        final long baseEpoch = 1735689600000L;
        this.spoofInstallTimeMs = baseEpoch + (rng.nextInt(365) * 86_400_000L) + (rng.nextInt(86_400) * 1000L);
        this.spoofUserCreationTimeMs = baseEpoch - ((30L + rng.nextInt(365)) * 86_400_000L) + (rng.nextInt(86_400) * 1000L);

        final double[][] coords = new double[][] {
            {40.7128, -74.0060},
            {51.5074, -0.1278},
            {52.5200, 13.4050},
            {35.6762, 139.6503},
            {1.3521, 103.8198},
        };
        double[] c = coords[rng.nextInt(coords.length)];
        this.spoofLocation = true;
        this.fakeLatitude = c[0] + ((rng.nextDouble() - 0.5) * 0.05);
        this.fakeLongitude = c[1] + ((rng.nextDouble() - 0.5) * 0.05);

        this.sensorNoise = true;
        this.spoofCpuRam = true;
        this.randomizeDiscoveredBtMac = true;
        this.randomizeMemoryStorage = true;
        final int[] ramTotalsMb = new int[] {4096, 6144, 8192, 12288, 16384};
        this.fakeTotalRamMb = ramTotalsMb[rng.nextInt(ramTotalsMb.length)];
        this.fakeAvailRamMb = Math.max(512, (this.fakeTotalRamMb * (35 + rng.nextInt(41))) / 100);
        final int[] storageTotalsGb = new int[] {64, 128, 256, 512};
        this.fakeTotalStorageGb = storageTotalsGb[rng.nextInt(storageTotalsGb.length)];
        this.fakeAvailStorageGb = Math.max(8, (this.fakeTotalStorageGb * (25 + rng.nextInt(56))) / 100);
        this.randomizeFileTimestamps = true;
        this.randomizeInputMethod = true;
    }

    public static String randomHex(int length) {
        return randomHex(RNG, length);
    }

    public static String randomHex(Random rng, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(Integer.toHexString(rng.nextInt(16)));
        }
        return sb.toString();
    }

    public static String randomAlphaNumUpper(int length) {
        return randomAlphaNumUpper(RNG, length);
    }

    public static String randomAlphaNumUpper(Random rng, int length) {
        final String chars = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZ";
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(chars.charAt(rng.nextInt(chars.length())));
        }
        return sb.toString();
    }

    public static String randomDecDigits(int length) {
        return randomDecDigits(RNG, length);
    }

    public static String randomDecDigits(Random rng, int length) {
        if (length <= 0) return "";
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) ('0' + rng.nextInt(10)));
        }
        return sb.toString();
    }

    public static String randomMac() {
        return randomMac(RNG);
    }

    public static String randomMac(Random rng) {
        byte[] mac = new byte[6];
        rng.nextBytes(mac);
        mac[0] = (byte) ((mac[0] & (byte) 0xFC) | (byte) 0x02); // locally administered, unicast
        return String.format(
                Locale.ROOT,
                "%02x:%02x:%02x:%02x:%02x:%02x",
                mac[0] & 0xff,
                mac[1] & 0xff,
                mac[2] & 0xff,
                mac[3] & 0xff,
                mac[4] & 0xff,
                mac[5] & 0xff);
    }

    public static String randomImei() {
        return randomImei(RNG);
    }

    public static String randomImei(Random rng) {
        int[] digits = new int[15];
        digits[0] = 3;
        digits[1] = 5;
        for (int i = 2; i < 14; i++) {
            digits[i] = rng.nextInt(10);
        }
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int d = digits[i];
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
        }
        digits[14] = (10 - (sum % 10)) % 10;
        StringBuilder sb = new StringBuilder(15);
        for (int d : digits) sb.append((char) ('0' + d));
        return sb.toString();
    }
}

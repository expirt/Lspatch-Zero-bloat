package org.lsposed.spoof.tester;

import android.bluetooth.BluetoothAdapter;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.hardware.camera2.CameraManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.MediaDrm;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class SpoofProbe {

    private SpoofProbe() {}

    public static List<TestCategory> buildCategories() {
        List<TestCategory> list = new ArrayList<>();

        TestCategory catHardware = new TestCategory("hardware", "Hardware & Build Fingerprint", "Android OS Build fields & kernel properties");
        catHardware.addItem("build_manufacturer", "Manufacturer", "Build.MANUFACTURER");
        catHardware.addItem("build_brand", "Brand", "Build.BRAND");
        catHardware.addItem("build_model", "Model", "Build.MODEL");
        catHardware.addItem("build_device", "Device", "Build.DEVICE");
        catHardware.addItem("build_product", "Product", "Build.PRODUCT");
        catHardware.addItem("build_hardware", "Hardware", "Build.HARDWARE");
        catHardware.addItem("build_board", "Board", "Build.BOARD");
        catHardware.addItem("build_bootloader", "Bootloader", "Build.BOOTLOADER");
        catHardware.addItem("build_fingerprint", "Fingerprint", "Build.FINGERPRINT");
        catHardware.addItem("build_serial", "Serial Number", "Build.SERIAL");
        catHardware.addItem("boot_id", "Kernel Boot ID", "/proc/sys/kernel/random/boot_id");
        catHardware.addItem("prop_release", "OS Release", "ro.build.version.release");
        list.add(catHardware);

        TestCategory catIds = new TestCategory("ids", "Persistent Identifiers", "System, Framework & DRM Unique IDs");
        catIds.addItem("android_id", "Android ID", "Settings.Secure.ANDROID_ID");
        catIds.addItem("widevine_id", "Widevine DRM ID", "MediaDrm.PROPERTY_DEVICE_UNIQUE_ID");
        catIds.addItem("gsf_id", "Google Services ID (GSF)", "content://com.google.android.gsf.gservices");
        catIds.addItem("user_id", "User ID & Serial", "UserHandle.myUserId() / UserManager");
        catIds.addItem("mediastore_ver", "MediaStore Version", "MediaStore.getVersion(ctx)");
        catIds.addItem("battery_serial", "Battery Serial", "Battery sticky intent serial extra");
        list.add(catIds);

        TestCategory catTelephony = new TestCategory("telephony", "Telephony & Carrier", "SIM, Network & Device Identifiers");
        catTelephony.addItem("imei", "IMEI / Device ID", "TelephonyManager.getImei()");
        catTelephony.addItem("imsi", "IMSI (Subscriber ID)", "TelephonyManager.getSubscriberId()");
        catTelephony.addItem("iccid", "SIM Serial Number", "TelephonyManager.getSimSerialNumber()");
        catTelephony.addItem("phone_number", "Phone Number", "TelephonyManager.getLine1Number()");
        catTelephony.addItem("carrier_name", "Carrier Name", "TelephonyManager.getNetworkOperatorName()");
        catTelephony.addItem("carrier_mcc_mnc", "Carrier MCC/MNC", "TelephonyManager.getNetworkOperator()");
        catTelephony.addItem("country_iso", "Country ISO", "TelephonyManager.getNetworkCountryIso()");
        list.add(catTelephony);

        TestCategory catNetwork = new TestCategory("network", "Network & Connectivity", "Wi-Fi & Bluetooth Identifiers");
        catNetwork.addItem("wifi_mac", "Wi-Fi MAC (WifiInfo)", "WifiInfo.getMacAddress()");
        catNetwork.addItem("wifi_mac_netif", "Wi-Fi MAC (Interface)", "NetworkInterface.getByName(\"wlan0\")");
        catNetwork.addItem("wifi_ssid", "Wi-Fi SSID", "WifiInfo.getSSID()");
        catNetwork.addItem("wifi_bssid", "Wi-Fi BSSID", "WifiInfo.getBSSID()");
        catNetwork.addItem("bt_mac", "Bluetooth MAC", "BluetoothAdapter.getAddress()");
        catNetwork.addItem("bt_name", "Bluetooth Name", "BluetoothAdapter.getName()");
        catNetwork.addItem("eth_mac", "Ethernet MAC", "NetworkInterface.getByName(\"eth0\")");
        catNetwork.addItem("wifi_ip", "Wi-Fi IP Address", "WifiInfo.getIpAddress()");
        catNetwork.addItem("dns_servers", "DNS Servers", "LinkProperties.getDnsServers()");
        list.add(catNetwork);

        TestCategory catEnv = new TestCategory("env", "Environment, Hardware & WebView", "User-Agent, Locale, Memory, Storage & Uptime");
        catEnv.addItem("webview_ua", "WebView User-Agent", "WebSettings.getDefaultUserAgent(ctx)");
        catEnv.addItem("system_ua", "System User-Agent", "System.getProperty(\"http.agent\")");
        catEnv.addItem("locale_tz", "Locale & Timezone", "Locale.getDefault() / TimeZone.getDefault()");
        catEnv.addItem("memory_info", "System RAM", "ActivityManager.getMemoryInfo()");
        catEnv.addItem("storage_info", "Internal Storage", "StatFs.getAvailableBytes() / getTotalBytes()");
        catEnv.addItem("battery_level", "Battery Level", "BatteryManager / ACTION_BATTERY_CHANGED");
        catEnv.addItem("uptime_ms", "System Uptime", "SystemClock.elapsedRealtime()");
        list.add(catEnv);

        TestCategory catTraces = new TestCategory("traces", "Time, Files & Input Traces", "Install times, file mtime & default IME");
        catTraces.addItem("install_time", "Install / Update Time", "PackageInfo.firstInstallTime / lastUpdateTime");
        catTraces.addItem("user_creation_time", "User Creation Time", "UserManager.getUserCreationTime()");
        catTraces.addItem("file_timestamp", "File Timestamp", "File.lastModified() on app file");
        catTraces.addItem("input_method", "Default Input Method", "Settings.Secure.DEFAULT_INPUT_METHOD");
        list.add(catTraces);

        TestCategory catAntiDet = new TestCategory("antidetect", "Anti-Detection & Environment", "Protection against root/debugging/LSPatch scans");
        catAntiDet.addItem("dev_options", "Developer Options", "Settings.Global.DEVELOPMENT_SETTINGS_ENABLED");
        catAntiDet.addItem("adb_enabled", "ADB Debugging", "Settings.Global.ADB_ENABLED");
        catAntiDet.addItem("root_su", "Root Binaries (su)", "/system/bin/su, /system/xbin/su, etc.");
        catAntiDet.addItem("proc_maps", "Proc Maps Traces", "/proc/self/maps scanning for lspatch/xposed");
        catAntiDet.addItem("installer_pkg", "App Installer Source", "PackageManager.getInstallerPackageName()");
        list.add(catAntiDet);

        TestCategory catPerms = new TestCategory("perms", "Permissions & Blank Data Spoofing", "Blank response on sensitive data access");
        catPerms.addItem("perm_contacts", "Contacts Provider", "ContactsContract.Contacts (Row Count)");
        catPerms.addItem("perm_calendar", "Calendar Provider", "CalendarContract.Events (Row Count)");
        catPerms.addItem("perm_location", "Location Access", "LocationManager.getLastKnownLocation()");
        catPerms.addItem("perm_camera", "Camera Manager", "CameraManager.getCameraIdList()");
        list.add(catPerms);

        TestCategory catStorage = new TestCategory("storage", "Storage & Transparent Paths", "Path virtualization & container redirect");
        catStorage.addItem("files_dir", "Internal Files Dir", "Context.getFilesDir()");
        catStorage.addItem("database_path", "Database Path", "Context.getDatabasePath(\"test.db\")");
        list.add(catStorage);

        return list;
    }

    public static void runAllProbes(Context ctx, List<TestCategory> categories) {
        for (TestCategory cat : categories) {
            for (TestItem item : cat.items) {
                probeItem(ctx, item);
            }
        }
    }

    private static void probeItem(Context ctx, TestItem item) {
        try {
            switch (item.key) {
                // Hardware
                case "build_manufacturer":
                    item.update(Build.MANUFACTURER, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_brand":
                    item.update(Build.BRAND, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_model":
                    item.update(Build.MODEL, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_device":
                    item.update(Build.DEVICE, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_product":
                    item.update(Build.PRODUCT, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_hardware":
                    item.update(Build.HARDWARE, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_board":
                    item.update(Build.BOARD, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_bootloader":
                    item.update(Build.BOOTLOADER, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_fingerprint":
                    item.update(Build.FINGERPRINT, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "build_serial":
                    String serial = Build.SERIAL;
                    if (Build.UNKNOWN.equals(serial) && Build.VERSION.SDK_INT >= 26) {
                        try {
                            if (ctx.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                                serial = Build.getSerial();
                            }
                        } catch (Throwable ignored) {}
                    }
                    item.update(serial, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "boot_id":
                    item.update(readBootId(), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "prop_release":
                    item.update(getSystemProp("ro.build.version.release", Build.VERSION.RELEASE), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;

                // Identifiers
                case "android_id":
                    String aid = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
                    item.update(aid, aid != null ? "ACTIVE" : "NULL", aid != null ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_WARNING);
                    break;
                case "widevine_id":
                    item.update(readWidevineId(), "READ OK", MaterialThemeHelper.C_SUCCESS);
                    break;
                case "gsf_id":
                    item.update(readGsfId(ctx), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "user_id":
                    probeUserId(ctx, item);
                    break;
                case "mediastore_ver":
                    if (Build.VERSION.SDK_INT >= 29) {
                        item.update(android.provider.MediaStore.getVersion(ctx), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    } else {
                        item.update("API < 29", "UNSUPPORTED", MaterialThemeHelper.C_TEXT_MUTED);
                    }
                    break;
                case "battery_serial":
                    android.content.Intent bat = ctx.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                    String bSer = bat != null ? bat.getStringExtra("serial") : null;
                    if (bSer == null && bat != null) bSer = bat.getStringExtra("battery_serial");
                    item.update(bSer != null ? bSer : "<none>", bSer != null ? "DETECTED" : "UNSET", MaterialThemeHelper.C_PRIMARY);
                    break;

                // Telephony
                case "imei":
                case "imsi":
                case "iccid":
                case "phone_number":
                case "carrier_name":
                case "carrier_mcc_mnc":
                case "country_iso":
                    probeTelephonyItem(ctx, item);
                    break;

                // Network
                case "wifi_mac":
                case "wifi_mac_netif":
                case "wifi_ssid":
                case "wifi_bssid":
                case "bt_mac":
                case "bt_name":
                    probeNetworkItem(ctx, item);
                    break;
                case "eth_mac":
                    item.update(readNetIfMac("eth0"), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "wifi_ip":
                    probeWifiIp(ctx, item);
                    break;
                case "dns_servers":
                    probeDnsServers(ctx, item);
                    break;

                // Environment & Hardware
                case "webview_ua":
                    item.update(android.webkit.WebSettings.getDefaultUserAgent(ctx), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "system_ua":
                    String sysUa = System.getProperty("http.agent");
                    item.update(sysUa != null ? sysUa : "<null>", "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "locale_tz":
                    item.update(Locale.getDefault().toString() + " | " + java.util.TimeZone.getDefault().getID(), "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "memory_info":
                    probeMemoryInfo(ctx, item);
                    break;
                case "storage_info":
                    probeStorageInfo(ctx, item);
                    break;
                case "battery_level":
                    android.content.Intent bi = ctx.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                    int lvl = bi != null ? bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) : -1;
                    item.update(lvl >= 0 ? (lvl + "%") : "<unknown>", "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "uptime_ms":
                    long up = android.os.SystemClock.elapsedRealtime();
                    item.update((up / 1000) + "s (" + up + " ms)", "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;

                // Time, Files & Input Traces
                case "install_time":
                    probeInstallTime(ctx, item);
                    break;
                case "user_creation_time":
                    probeUserCreationTime(ctx, item);
                    break;
                case "file_timestamp":
                    probeFileTimestamp(ctx, item);
                    break;
                case "input_method":
                    String ime = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
                    item.update(ime != null ? ime : "<null>", "READ OK", MaterialThemeHelper.C_PRIMARY);
                    break;

                // Anti-detection
                case "dev_options":
                    int dev = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
                    item.update(dev == 1 ? "1 (Enabled)" : "0 (Disabled / Hidden)", dev == 0 ? "HIDDEN / OFF" : "ENABLED", dev == 0 ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_WARNING);
                    break;
                case "adb_enabled":
                    int adb = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
                    item.update(adb == 1 ? "1 (Enabled)" : "0 (Disabled / Hidden)", adb == 0 ? "HIDDEN / OFF" : "ENABLED", adb == 0 ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_WARNING);
                    break;
                case "root_su":
                    String suCheck = checkRootBinaries();
                    item.update(suCheck, suCheck.contains("Clean") ? "CLEAN" : "FOUND", suCheck.contains("Clean") ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_ERROR);
                    break;
                case "proc_maps":
                    String mapsCheck = checkProcMaps();
                    item.update(mapsCheck, mapsCheck.contains("Clean") ? "MASKED" : "DETECTED", mapsCheck.contains("Clean") ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_ERROR);
                    break;
                case "installer_pkg":
                    String installer = getInstaller(ctx);
                    item.update(installer, "DETECTED", "com.android.vending".equals(installer) ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_PRIMARY);
                    break;

                // Permissions & Blank
                case "perm_contacts":
                    probeBlankContacts(ctx, item);
                    break;
                case "perm_calendar":
                    probeBlankCalendar(ctx, item);
                    break;
                case "perm_location":
                    probeLocation(ctx, item);
                    break;
                case "perm_camera":
                    probeCamera(ctx, item);
                    break;

                // Storage
                case "files_dir":
                    File fd = ctx.getFilesDir();
                    item.update(fd != null ? fd.getAbsolutePath() : "<null>", "RESOLVED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "database_path":
                    File db = ctx.getDatabasePath("spoof_test.db");
                    item.update(db != null ? db.getAbsolutePath() : "<null>", "RESOLVED", MaterialThemeHelper.C_PRIMARY);
                    break;

                default:
                    item.update("Not implemented", "SKIPPED", MaterialThemeHelper.C_TEXT_MUTED);
                    break;
            }
        } catch (Throwable t) {
            item.update("Error: " + t.getClass().getSimpleName() + " - " + t.getMessage(), "EXCEPTION", MaterialThemeHelper.C_WARNING);
        }
    }

    private static String readBootId() {
        try {
            File f = new File("/proc/sys/kernel/random/boot_id");
            if (f.exists()) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String line = br.readLine();
                    if (line != null) return line.trim();
                }
            }
        } catch (Throwable t) {
            return "Exception: " + t.getMessage();
        }
        return "<unavailable>";
    }

    private static String readWidevineId() {
        MediaDrm drm = null;
        try {
            UUID widevineUuid = new UUID(0xEDEF8BA979D64ACEL, 0xA3C827DCD51D21EDL);
            drm = new MediaDrm(widevineUuid);
            byte[] id = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID);
            if (id != null && id.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (byte b : id) {
                    sb.append(String.format("%02x", b));
                }
                return sb.toString();
            }
            return "<empty>";
        } catch (Throwable t) {
            return "N/A (" + t.getClass().getSimpleName() + ")";
        } finally {
            if (drm != null) {
                try {
                    drm.close();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static String readGsfId(Context ctx) {
        try {
            Uri uri = Uri.parse("content://com.google.android.gsf.gservices");
            String[] proj = new String[]{"android_id"};
            try (Cursor c = ctx.getContentResolver().query(uri, null, null, proj, null)) {
                if (c != null && c.moveToFirst()) {
                    if (c.getColumnCount() >= 2) {
                        return c.getString(1);
                    }
                }
            }
            return "<no-data>";
        } catch (Throwable t) {
            return "N/A (" + t.getClass().getSimpleName() + ")";
        }
    }

    private static void probeTelephonyItem(Context ctx, TestItem item) {
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) {
                item.update("<TelephonyManager unavailable>", "UNAVAILABLE", MaterialThemeHelper.C_WARNING);
                return;
            }
            switch (item.key) {
                case "imei":
                    if (Build.VERSION.SDK_INT >= 26) {
                        try {
                            item.update(tm.getImei(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                        } catch (SecurityException se) {
                            item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                        }
                    } else {
                        item.update(tm.getDeviceId(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    }
                    break;
                case "imsi":
                    try {
                        item.update(tm.getSubscriberId(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    } catch (SecurityException se) {
                        item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "iccid":
                    try {
                        item.update(tm.getSimSerialNumber(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    } catch (SecurityException se) {
                        item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "phone_number":
                    try {
                        String num = tm.getLine1Number();
                        item.update(num != null && !num.isEmpty() ? num : "<empty>", "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    } catch (SecurityException se) {
                        item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "carrier_name":
                    item.update(tm.getNetworkOperatorName(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "carrier_mcc_mnc":
                    item.update(tm.getNetworkOperator(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
                case "country_iso":
                    item.update(tm.getNetworkCountryIso(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    break;
            }
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static void probeNetworkItem(Context ctx, TestItem item) {
        try {
            switch (item.key) {
                case "wifi_mac":
                    WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        WifiInfo wi = wm.getConnectionInfo();
                        String mac = wi != null ? wi.getMacAddress() : "<null>";
                        item.update(mac, "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    } else {
                        item.update("<WifiManager null>", "UNAVAILABLE", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "wifi_mac_netif":
                    try {
                        NetworkInterface ni = NetworkInterface.getByName("wlan0");
                        if (ni != null) {
                            byte[] mac = ni.getHardwareAddress();
                            if (mac != null) {
                                StringBuilder sb = new StringBuilder();
                                for (byte b : mac) {
                                    sb.append(String.format("%02X:", b));
                                }
                                if (sb.length() > 0) sb.setLength(sb.length() - 1);
                                item.update(sb.toString(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                            } else {
                                item.update("<null hardware address>", "NULL", MaterialThemeHelper.C_WARNING);
                            }
                        } else {
                            item.update("<wlan0 interface null>", "UNAVAILABLE", MaterialThemeHelper.C_WARNING);
                        }
                    } catch (Throwable t) {
                        item.update("N/A (" + t.getMessage() + ")", "ERROR", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "wifi_ssid":
                    WifiManager wm2 = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm2 != null) {
                        WifiInfo wi = wm2.getConnectionInfo();
                        item.update(wi != null ? wi.getSSID() : "<null>", "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    }
                    break;
                case "wifi_bssid":
                    WifiManager wm3 = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm3 != null) {
                        WifiInfo wi = wm3.getConnectionInfo();
                        item.update(wi != null ? wi.getBSSID() : "<null>", "DETECTED", MaterialThemeHelper.C_PRIMARY);
                    }
                    break;
                case "bt_mac":
                    try {
                        BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                        if (ba != null) {
                            item.update(ba.getAddress(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                        } else {
                            item.update("<No BT adapter>", "UNAVAILABLE", MaterialThemeHelper.C_TEXT_MUTED);
                        }
                    } catch (SecurityException se) {
                        item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                    }
                    break;
                case "bt_name":
                    try {
                        BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                        if (ba != null) {
                            item.update(ba.getName(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
                        } else {
                            item.update("<No BT adapter>", "UNAVAILABLE", MaterialThemeHelper.C_TEXT_MUTED);
                        }
                    } catch (SecurityException se) {
                        item.update("Restricted (SecurityException)", "RESTRICTED", MaterialThemeHelper.C_WARNING);
                    }
                    break;
            }
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static String checkRootBinaries() {
        String[] paths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/data/local/su", "/data/local/bin/su", "/data/local/xbin/su"};
        List<String> found = new ArrayList<>();
        for (String p : paths) {
            try {
                if (new File(p).exists()) {
                    found.add(p);
                }
            } catch (Throwable ignored) {}
        }
        if (found.isEmpty()) {
            return "Clean (0 binaries found)";
        }
        return "Found: " + String.join(", ", found);
    }

    private static String checkProcMaps() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.contains("lspatch") || lower.contains("xposed") || lower.contains("edxposed")) {
                    return "Traces detected in memory maps!";
                }
            }
            return "Clean (Proc maps masked)";
        } catch (Throwable t) {
            return "Clean (Unable to read /proc/self/maps: " + t.getMessage() + ")";
        }
    }

    private static String getInstaller(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            if (Build.VERSION.SDK_INT >= 30) {
                InstallSourceInfo isi = pm.getInstallSourceInfo(ctx.getPackageName());
                if (isi != null) {
                    String inst = isi.getInstallingPackageName();
                    return inst != null ? inst : "<null>";
                }
            } else {
                String inst = pm.getInstallerPackageName(ctx.getPackageName());
                return inst != null ? inst : "<null>";
            }
        } catch (Throwable t) {
            return "Error: " + t.getMessage();
        }
        return "<unknown>";
    }

    private static void probeBlankContacts(Context ctx, TestItem item) {
        int granted = ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS);
        if (granted != PackageManager.PERMISSION_GRANTED) {
            item.update("Permission Not Granted (checkSelfPermission != 0)", "DENIED", MaterialThemeHelper.C_WARNING);
            return;
        }
        try (Cursor c = ctx.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI, null, null, null, null)) {
            if (c != null) {
                int count = c.getCount();
                if (count == 0) {
                    item.update("Granted + 0 Rows Returned (Blank Mode Active)", "BLANK MODE OK", MaterialThemeHelper.C_SUCCESS);
                } else {
                    item.update("Granted + " + count + " contacts exposed", "REAL DATA", MaterialThemeHelper.C_PRIMARY);
                }
            } else {
                item.update("Granted + Cursor is null", "NULL CURSOR", MaterialThemeHelper.C_WARNING);
            }
        } catch (SecurityException se) {
            item.update("SecurityException: " + se.getMessage(), "SECURITY ERROR", MaterialThemeHelper.C_ERROR);
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static void probeBlankCalendar(Context ctx, TestItem item) {
        int granted = ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR);
        if (granted != PackageManager.PERMISSION_GRANTED) {
            item.update("Permission Not Granted", "DENIED", MaterialThemeHelper.C_WARNING);
            return;
        }
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Events.CONTENT_URI, null, null, null, null)) {
            if (c != null) {
                int count = c.getCount();
                if (count == 0) {
                    item.update("Granted + 0 Events Returned (Blank Mode Active)", "BLANK MODE OK", MaterialThemeHelper.C_SUCCESS);
                } else {
                    item.update("Granted + " + count + " events exposed", "REAL DATA", MaterialThemeHelper.C_PRIMARY);
                }
            } else {
                item.update("Granted + Cursor is null", "NULL CURSOR", MaterialThemeHelper.C_WARNING);
            }
        } catch (SecurityException se) {
            item.update("SecurityException: " + se.getMessage(), "SECURITY ERROR", MaterialThemeHelper.C_ERROR);
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static void probeLocation(Context ctx, TestItem item) {
        int granted = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION);
        if (granted != PackageManager.PERMISSION_GRANTED) {
            item.update("Permission Not Granted", "DENIED", MaterialThemeHelper.C_WARNING);
            return;
        }
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null) {
                Location loc = lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER);
                if (loc != null) {
                    item.update("Lat: " + loc.getLatitude() + ", Lng: " + loc.getLongitude(), "LOCATION DATA", MaterialThemeHelper.C_PRIMARY);
                } else {
                    item.update("Granted + Location is null (Blank/Unset)", "BLANK / NULL", MaterialThemeHelper.C_SUCCESS);
                }
            }
        } catch (SecurityException se) {
            item.update("SecurityException: " + se.getMessage(), "SECURITY ERROR", MaterialThemeHelper.C_ERROR);
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static void probeCamera(Context ctx, TestItem item) {
        int granted = ctx.checkSelfPermission(android.Manifest.permission.CAMERA);
        if (granted != PackageManager.PERMISSION_GRANTED) {
            item.update("Permission Not Granted", "DENIED", MaterialThemeHelper.C_WARNING);
            return;
        }
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm != null) {
                String[] cams = cm.getCameraIdList();
                if (cams != null && cams.length > 0) {
                    item.update("Cameras: [" + String.join(", ", cams) + "]", "CAMERAS FOUND", MaterialThemeHelper.C_PRIMARY);
                } else {
                    item.update("Granted + 0 Cameras Listed (Blank Mode)", "BLANK / EMPTY", MaterialThemeHelper.C_SUCCESS);
                }
            }
        } catch (SecurityException se) {
            item.update("SecurityException: " + se.getMessage(), "SECURITY ERROR", MaterialThemeHelper.C_ERROR);
        } catch (Throwable t) {
            item.update("Exception: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_ERROR);
        }
    }

    private static String getSystemProp(String key, String defVal) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            return (String) get.invoke(null, key, defVal);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static void probeUserId(Context ctx, TestItem item) {
        int uid = -1;
        long serial = -1L;
        try {
            Method m = android.os.UserHandle.class.getMethod("myUserId");
            uid = (Integer) m.invoke(null);
            android.os.UserManager um = (android.os.UserManager) ctx.getSystemService(Context.USER_SERVICE);
            if (um != null) {
                serial = um.getSerialNumberForUser(android.os.Process.myUserHandle());
            }
        } catch (Throwable ignored) {}
        item.update("userId=" + uid + ", serial=" + serial, "READ OK", MaterialThemeHelper.C_PRIMARY);
    }

    private static String readNetIfMac(String ifName) {
        try {
            NetworkInterface nif = NetworkInterface.getByName(ifName);
            if (nif == null) return "<no " + ifName + ">";
            byte[] mac = nif.getHardwareAddress();
            if (mac == null) return "<null>";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mac.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format(Locale.ROOT, "%02x", mac[i] & 0xff));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "Err: " + t.getMessage();
        }
    }

    private static void probeWifiIp(Context ctx, TestItem item) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
            int ip = info != null ? info.getIpAddress() : 0;
            String formatted = String.format(Locale.ROOT, "%d.%d.%d.%d",
                    ip & 0xff, (ip >> 8) & 0xff, (ip >> 16) & 0xff, (ip >> 24) & 0xff);
            item.update(formatted + " (raw=" + ip + ")", ip == 0 ? "HIDDEN / 0" : "DETECTED",
                    ip == 0 ? MaterialThemeHelper.C_SUCCESS : MaterialThemeHelper.C_PRIMARY);
        } catch (Throwable t) {
            item.update("Err: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_WARNING);
        }
    }

    private static void probeDnsServers(Context ctx, TestItem item) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network net = cm != null ? cm.getActiveNetwork() : null;
            android.net.LinkProperties lp = net != null ? cm.getLinkProperties(net) : null;
            List<java.net.InetAddress> dns = lp != null ? lp.getDnsServers() : Collections.emptyList();
            if (dns.isEmpty()) {
                item.update("<empty / hidden>", "HIDDEN / EMPTY", MaterialThemeHelper.C_SUCCESS);
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < dns.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(dns.get(i).getHostAddress());
                }
                item.update(sb.toString(), "DETECTED", MaterialThemeHelper.C_PRIMARY);
            }
        } catch (Throwable t) {
            item.update("Err: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_WARNING);
        }
    }

    private static void probeMemoryInfo(Context ctx, TestItem item) {
        android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mi);
        long availMb = mi.availMem / (1024L * 1024L);
        long totalMb = mi.totalMem / (1024L * 1024L);
        item.update("Avail: " + availMb + " MB / Total: " + totalMb + " MB", "READ OK", MaterialThemeHelper.C_PRIMARY);
    }

    private static void probeStorageInfo(Context ctx, TestItem item) {
        android.os.StatFs sf = new android.os.StatFs(ctx.getFilesDir().getAbsolutePath());
        double availGb = sf.getAvailableBytes() / (1024.0 * 1024.0 * 1024.0);
        double totalGb = sf.getTotalBytes() / (1024.0 * 1024.0 * 1024.0);
        item.update(String.format(Locale.ROOT, "Avail: %.2f GB / Total: %.2f GB", availGb, totalGb),
                "READ OK", MaterialThemeHelper.C_PRIMARY);
    }

    private static void probeInstallTime(Context ctx, TestItem item) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yy-MM-dd HH:mm:ss", Locale.US);
            item.update("First: " + fmt.format(new java.util.Date(pi.firstInstallTime))
                            + " | Update: " + fmt.format(new java.util.Date(pi.lastUpdateTime)),
                    "READ OK", MaterialThemeHelper.C_PRIMARY);
        } catch (Throwable t) {
            item.update("Err: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_WARNING);
        }
    }

    private static void probeUserCreationTime(Context ctx, TestItem item) {
        try {
            android.os.UserManager um = (android.os.UserManager) ctx.getSystemService(Context.USER_SERVICE);
            long ct = um != null ? um.getUserCreationTime(android.os.Process.myUserHandle()) : 0L;
            if (ct > 0L) {
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yy-MM-dd HH:mm:ss", Locale.US);
                item.update(fmt.format(new java.util.Date(ct)) + " (" + ct + ")", "READ OK", MaterialThemeHelper.C_PRIMARY);
            } else {
                item.update("0 / unavailable", "UNSET", MaterialThemeHelper.C_TEXT_MUTED);
            }
        } catch (Throwable t) {
            item.update("Err: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_WARNING);
        }
    }

    private static void probeFileTimestamp(Context ctx, TestItem item) {
        try {
            File f = new File(ctx.getFilesDir(), "probe_ts.tmp");
            if (!f.exists()) f.createNewFile();
            long mod = f.lastModified();
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yy-MM-dd HH:mm:ss", Locale.US);
            item.update(fmt.format(new java.util.Date(mod)) + " (" + mod + ")", "READ OK", MaterialThemeHelper.C_PRIMARY);
        } catch (Throwable t) {
            item.update("Err: " + t.getMessage(), "ERROR", MaterialThemeHelper.C_WARNING);
        }
    }
}

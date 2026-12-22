package org.lsposed.lspatch.loader;

import android.bluetooth.BluetoothAdapter;
import android.content.ContentResolver;
import android.content.Context;
import android.database.MatrixCursor;
import android.media.MediaDrm;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.os.Build;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.webkit.WebSettings;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.lsposed.lspatch.share.FeatureConfig;

/**
 * Runtime Identity Spoofer for per-app / per-clone Android identifier isolation.
 */
public final class IdentitySpoofer {

    private static final String TAG = "LSPatch-Identity";
    private static volatile boolean sPreInstalled = false;
    private static volatile boolean sAppInstalled = false;
    private static volatile File sBootIdFile = null;

    private IdentitySpoofer() {}

    public static void install(Context context, ClassLoader appClassLoader, FeatureConfig fc) {
        installPreApp(context, fc);
        installAppHooks(appClassLoader, fc);
    }

    public static void installPreApp(Context context, FeatureConfig fc) {
        if (fc == null || !fc.hasAnyIdentitySpoof()) return;
        if (sPreInstalled) return;
        synchronized (IdentitySpoofer.class) {
            if (sPreInstalled) return;
            sPreInstalled = true;
            Log.i(TAG, "Installing pre-app Identity Spoofer...");

            if (FeatureConfig.nonEmpty(fc.androidId)) {
                hookAndroidId(fc.androidId.trim());
            }
            if (FeatureConfig.nonEmpty(fc.widevineId)) {
                hookWidevineId(fc.widevineId.trim());
            }
            if (fc.hasAnyBuildSpoof()) {
                hookBuildAndProps(fc);
            }
            if (FeatureConfig.nonEmpty(fc.gsfId)) {
                hookGsfId(fc.gsfId.trim());
            }
            if (FeatureConfig.nonEmpty(fc.bootId)) {
                prepareAndHookBootId(context, fc.bootId.trim());
            }
            if (FeatureConfig.nonEmpty(fc.wifiMac)
                    || FeatureConfig.nonEmpty(fc.wifiBssid)
                    || FeatureConfig.nonEmpty(fc.wifiSsid)
                    || FeatureConfig.nonEmpty(fc.bluetoothMac)
                    || FeatureConfig.nonEmpty(fc.bluetoothName)) {
                hookWifiAndBluetooth(fc);
            }
            if (FeatureConfig.nonEmpty(fc.imei)
                    || FeatureConfig.nonEmpty(fc.imsi)
                    || FeatureConfig.nonEmpty(fc.iccid)
                    || FeatureConfig.nonEmpty(fc.phoneNumber)
                    || FeatureConfig.nonEmpty(fc.carrierName)
                    || FeatureConfig.nonEmpty(fc.carrierMccMnc)
                    || FeatureConfig.nonEmpty(fc.countryIso)) {
                hookTelephony(fc);
            }
            if (FeatureConfig.nonEmpty(fc.userAgent)) {
                hookUserAgent(fc.userAgent.trim());
            }
            if (FeatureConfig.nonEmpty(fc.gpuRenderer) || FeatureConfig.nonEmpty(fc.gpuVendor)) {
                hookGpu(fc);
            }
            if (FeatureConfig.nonEmpty(fc.timezone)) {
                hookTimezone(fc.timezone.trim());
            }
            if (FeatureConfig.nonEmpty(fc.locale)) {
                hookLocale(fc.locale.trim());
            }
            if (fc.batteryLevel > 0 && fc.batteryLevel <= 100) {
                hookBattery(fc.batteryLevel);
            }
            if (fc.spoofLocation) {
                hookLocation(fc);
            }
            if (fc.screenWidth > 0 && fc.screenHeight > 0) {
                hookDisplayMetrics(fc);
            }
            if (fc.spoofUptime) {
                hookUptime(fc);
            }
            if (FeatureConfig.nonEmpty(fc.batterySerial)) {
                hookBatterySerial(fc.batterySerial.trim());
            }
            if (fc.spoofedUserId >= 0) {
                hookUserId(fc.spoofedUserId);
            }
            if (FeatureConfig.nonEmpty(fc.mediaStoreVersion)) {
                hookMediaStoreVersion(fc.mediaStoreVersion.trim());
            }
            if (FeatureConfig.nonEmpty(fc.ethernetMac)
                    || fc.randomizeDiscoveredBtMac
                    || fc.hideWifiInfo
                    || fc.hideDnsServers) {
                hookExtraNetworkPrivacy(fc);
            }
            if (fc.hideSimOperatorInfo) {
                hookHideSimOperator();
            }
            if (fc.hideCpuGpuInfo
                    && !FeatureConfig.nonEmpty(fc.gpuRenderer)
                    && !FeatureConfig.nonEmpty(fc.gpuVendor)) {
                FeatureConfig masked = fc.copy();
                masked.gpuRenderer = "Mali-G78";
                masked.gpuVendor = "ARM";
                hookGpu(masked);
            }
            if (fc.randomizeMemoryStorage
                    || fc.fakeTotalRamMb > 0
                    || fc.fakeAvailRamMb > 0
                    || fc.fakeTotalStorageGb > 0
                    || fc.fakeAvailStorageGb > 0) {
                hookRandomizeMemoryStorage(context, fc);
            }
            if (FeatureConfig.nonEmpty(fc.systemUserAgent)) {
                hookSystemUserAgent(fc.systemUserAgent.trim());
            }
            if (fc.spoofInstallTimeMs > 0L) {
                hookInstallTime(context.getPackageName(), fc.spoofInstallTimeMs);
            }
            if (fc.spoofUserCreationTimeMs > 0L) {
                hookUserCreationTime(fc.spoofUserCreationTimeMs);
            }
            if (fc.randomizeFileTimestamps) {
                hookFileTimestamps(context.getPackageName(), fc);
            }
            if (fc.randomizeInputMethod) {
                hookInputMethod();
            }
        }
    }

    public static void installAppHooks(ClassLoader appClassLoader, FeatureConfig fc) {
        if (fc == null || appClassLoader == null) return;
        if (sAppInstalled) return;
        synchronized (IdentitySpoofer.class) {
            if (sAppInstalled) return;
            sAppInstalled = true;
            if (FeatureConfig.nonEmpty(fc.advertisingId) || FeatureConfig.nonEmpty(fc.appSetId)) {
                hookGmsIds(appClassLoader, fc);
            }
            if (fc.spoofFirebaseId && FeatureConfig.nonEmpty(fc.firebaseId)) {
                hookFirebaseId(appClassLoader, fc.firebaseId.trim());
            }
            if (FeatureConfig.nonEmpty(fc.oaid)) {
                hookOaid(appClassLoader, fc.oaid.trim());
            }
            if (fc.hideMetaInstallReferrer) {
                hookHideInstallReferrer(appClassLoader);
            }
            if (fc.disableAppsFlyer) {
                hookDisableAppsFlyer(appClassLoader);
            }
            if (fc.disableCrashlytics) {
                hookDisableCrashlytics(appClassLoader);
            }
        }
    }

    public static File getBootIdFile() {
        return sBootIdFile;
    }

    private static void hookAndroidId(final String androidId) {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length >= 2 && Settings.Secure.ANDROID_ID.equals(param.args[1])) {
                    param.setResult(androidId);
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(Settings.Secure.class, "getString", hook);
            XposedBridge.hookAllMethods(Settings.Secure.class, "getStringForUser", hook);
            XposedBridge.hookAllMethods(Settings.System.class, "getString", hook);
            XposedBridge.hookAllMethods(Settings.System.class, "getStringForUser", hook);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Settings ANDROID_ID", t);
        }
    }

    private static void hookWidevineId(final String widevineHex) {
        final byte[] spoofBytes = parseHexOrUtf8(widevineHex);
        try {
            XposedBridge.hookAllMethods(MediaDrm.class, "getPropertyByteArray", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 1 && MediaDrm.PROPERTY_DEVICE_UNIQUE_ID.equals(param.args[0])) {
                        param.setResult(spoofBytes.clone());
                    }
                }
            });
            XposedBridge.hookAllMethods(MediaDrm.class, "getPropertyString", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 1 && MediaDrm.PROPERTY_DEVICE_UNIQUE_ID.equals(param.args[0])) {
                        param.setResult(widevineHex);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook MediaDrm Widevine ID", t);
        }
    }

    private static void hookBuildAndProps(FeatureConfig fc) {
        try {
            if (FeatureConfig.nonEmpty(fc.brand)) setBuildField("BRAND", fc.brand);
            if (FeatureConfig.nonEmpty(fc.manufacturer)) setBuildField("MANUFACTURER", fc.manufacturer);
            if (FeatureConfig.nonEmpty(fc.model)) setBuildField("MODEL", fc.model);
            if (FeatureConfig.nonEmpty(fc.device)) setBuildField("DEVICE", fc.device);
            if (FeatureConfig.nonEmpty(fc.product)) setBuildField("PRODUCT", fc.product);
            if (FeatureConfig.nonEmpty(fc.hardware)) setBuildField("HARDWARE", fc.hardware);
            if (FeatureConfig.nonEmpty(fc.board)) setBuildField("BOARD", fc.board);
            if (FeatureConfig.nonEmpty(fc.bootloader)) setBuildField("BOOTLOADER", fc.bootloader);
            if (FeatureConfig.nonEmpty(fc.fingerprint)) setBuildField("FINGERPRINT", fc.fingerprint);
            if (FeatureConfig.nonEmpty(fc.serial)) {
                setBuildField("SERIAL", fc.serial);
                XposedBridge.hookAllMethods(Build.class, "getSerial", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(fc.serial);
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to update Build fields", t);
        }

        final Map<String, String> props = new HashMap<>();
        if (FeatureConfig.nonEmpty(fc.brand)) {
            props.put("ro.product.brand", fc.brand);
            props.put("ro.product.system.brand", fc.brand);
            props.put("ro.product.vendor.brand", fc.brand);
            props.put("ro.product.odm.brand", fc.brand);
        }
        if (FeatureConfig.nonEmpty(fc.manufacturer)) {
            props.put("ro.product.manufacturer", fc.manufacturer);
            props.put("ro.product.system.manufacturer", fc.manufacturer);
            props.put("ro.product.vendor.manufacturer", fc.manufacturer);
        }
        if (FeatureConfig.nonEmpty(fc.model)) {
            props.put("ro.product.model", fc.model);
            props.put("ro.product.system.model", fc.model);
            props.put("ro.product.vendor.model", fc.model);
            props.put("ro.product.odm.model", fc.model);
        }
        if (FeatureConfig.nonEmpty(fc.device)) {
            props.put("ro.product.device", fc.device);
            props.put("ro.product.system.device", fc.device);
            props.put("ro.product.vendor.device", fc.device);
            props.put("ro.build.product", fc.device);
        }
        if (FeatureConfig.nonEmpty(fc.product)) {
            props.put("ro.product.name", fc.product);
            props.put("ro.product.system.name", fc.product);
            props.put("ro.product.vendor.name", fc.product);
        }
        if (FeatureConfig.nonEmpty(fc.hardware)) {
            props.put("ro.hardware", fc.hardware);
        }
        if (FeatureConfig.nonEmpty(fc.board)) {
            props.put("ro.board.platform", fc.board);
            props.put("ro.product.board", fc.board);
        }
        if (FeatureConfig.nonEmpty(fc.bootloader)) {
            props.put("ro.bootloader", fc.bootloader);
        }
        if (FeatureConfig.nonEmpty(fc.fingerprint)) {
            props.put("ro.build.fingerprint", fc.fingerprint);
            props.put("ro.system.build.fingerprint", fc.fingerprint);
            props.put("ro.vendor.build.fingerprint", fc.fingerprint);
            props.put("ro.odm.build.fingerprint", fc.fingerprint);
            props.put("ro.bootimage.build.fingerprint", fc.fingerprint);
        }
        if (FeatureConfig.nonEmpty(fc.serial)) {
            props.put("ro.serialno", fc.serial);
            props.put("ro.boot.serialno", fc.serial);
        }

        if (!props.isEmpty()) {
            try {
                Class<?> sysProps = Class.forName("android.os.SystemProperties");
                XposedBridge.hookAllMethods(sysProps, "get", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args.length >= 1 && param.args[0] instanceof String) {
                            String v = props.get(param.args[0]);
                            if (v != null) param.setResult(v);
                        }
                    }
                });
            } catch (Throwable t) {
                Log.d(TAG, "SystemProperties hook note: " + t.getMessage());
            }
        }
    }

    private static void setBuildField(String name, String value) {
        try {
            XposedHelpers.setStaticObjectField(Build.class, name, value);
        } catch (Throwable ignored) {}
    }

    private static void hookGsfId(final String gsfId) {
        try {
            XposedBridge.hookAllMethods(ContentResolver.class, "query", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 4 && param.args[0] instanceof Uri) {
                        Uri uri = (Uri) param.args[0];
                        if ("com.google.android.gsf.gservices".equals(uri.getAuthority())) {
                            Object selArgsObj = param.args[3];
                            if (selArgsObj instanceof String[]) {
                                String[] selArgs = (String[]) selArgsObj;
                                for (String s : selArgs) {
                                    if ("android_id".equals(s)) {
                                        MatrixCursor c = new MatrixCursor(new String[] {"key", "value"});
                                        c.addRow(new Object[] {"android_id", gsfId});
                                        param.setResult(c);
                                        return;
                                    }
                                }
                            }
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook GSF ID", t);
        }
    }

    private static void hookGmsIds(ClassLoader appClassLoader, FeatureConfig fc) {
        if (appClassLoader == null) return;
        if (FeatureConfig.nonEmpty(fc.advertisingId)) {
            try {
                Class<?> adInfoClass = XposedHelpers.findClassIfExists(
                        "com.google.android.gms.ads.identifier.AdvertisingIdClient$Info", appClassLoader);
                if (adInfoClass != null) {
                    XposedBridge.hookAllMethods(adInfoClass, "getId", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            param.setResult(fc.advertisingId.trim());
                        }
                    });
                }
            } catch (Throwable t) {
                Log.d(TAG, "AAID hook note: " + t.getMessage());
            }
        }
        if (FeatureConfig.nonEmpty(fc.appSetId)) {
            try {
                Class<?> appSetClass =
                        XposedHelpers.findClassIfExists("com.google.android.gms.appset.AppSetIdInfo", appClassLoader);
                if (appSetClass != null) {
                    XposedBridge.hookAllMethods(appSetClass, "getId", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            param.setResult(fc.appSetId.trim());
                        }
                    });
                }
            } catch (Throwable t) {
                Log.d(TAG, "AppSetId hook note: " + t.getMessage());
            }
        }
    }

    private static void prepareAndHookBootId(Context context, String bootId) {
        try {
            File dir = new File(context.getNoBackupFilesDir(), "lspatch");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "spoof_boot_id");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write((bootId + "\n").getBytes(StandardCharsets.UTF_8));
            }
            sBootIdFile = f;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to prepare spoof_boot_id file", t);
        }
    }

    private static void hookWifiAndBluetooth(FeatureConfig fc) {
        try {
            if (FeatureConfig.nonEmpty(fc.wifiMac)) {
                final String mac = fc.wifiMac.trim();
                final byte[] macBytes = parseMacBytes(mac);
                XposedBridge.hookAllMethods(WifiInfo.class, "getMacAddress", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(mac);
                    }
                });
                if (macBytes != null) {
                    XposedBridge.hookAllMethods(NetworkInterface.class, "getHardwareAddress", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getResult() != null) {
                                param.setResult(macBytes.clone());
                            }
                        }
                    });
                }
            }
            if (FeatureConfig.nonEmpty(fc.wifiBssid)) {
                final String bssid = fc.wifiBssid.trim();
                XposedBridge.hookAllMethods(WifiInfo.class, "getBSSID", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(bssid);
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.wifiSsid)) {
                String raw = fc.wifiSsid.trim();
                final String quoted = raw.startsWith("\"") ? raw : ("\"" + raw + "\"");
                XposedBridge.hookAllMethods(WifiInfo.class, "getSSID", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(quoted);
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.bluetoothMac)) {
                final String btMac = fc.bluetoothMac.trim().toUpperCase(Locale.ROOT);
                XposedBridge.hookAllMethods(BluetoothAdapter.class, "getAddress", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(btMac);
                    }
                });
                XposedBridge.hookAllMethods(Settings.Secure.class, "getString", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args.length >= 2 && "bluetooth_address".equals(param.args[1])) {
                            param.setResult(btMac);
                        }
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.bluetoothName)) {
                final String btName = fc.bluetoothName.trim();
                XposedBridge.hookAllMethods(BluetoothAdapter.class, "getName", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(btName);
                    }
                });
                XposedBridge.hookAllMethods(Settings.Secure.class, "getString", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args.length >= 2 && "bluetooth_name".equals(param.args[1])) {
                            param.setResult(btName);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook WiFi/Bluetooth", t);
        }
    }

    private static void hookTelephony(FeatureConfig fc) {
        try {
            if (FeatureConfig.nonEmpty(fc.imei)) {
                final String imei = fc.imei.trim();
                XC_MethodHook imeiHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(imei);
                    }
                };
                XposedBridge.hookAllMethods(TelephonyManager.class, "getImei", imeiHook);
                XposedBridge.hookAllMethods(TelephonyManager.class, "getMeid", imeiHook);
                XposedBridge.hookAllMethods(TelephonyManager.class, "getDeviceId", imeiHook);
            }
            if (FeatureConfig.nonEmpty(fc.imsi)) {
                final String imsi = fc.imsi.trim();
                XposedBridge.hookAllMethods(TelephonyManager.class, "getSubscriberId", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(imsi);
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.iccid)) {
                final String iccid = fc.iccid.trim();
                XposedBridge.hookAllMethods(TelephonyManager.class, "getSimSerialNumber", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(iccid);
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.phoneNumber)) {
                final String phone = fc.phoneNumber.trim();
                XposedBridge.hookAllMethods(TelephonyManager.class, "getLine1Number", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(phone);
                    }
                });
            }
            if (FeatureConfig.nonEmpty(fc.carrierMccMnc)) {
                final String mccMnc = fc.carrierMccMnc.trim();
                XC_MethodHook opHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(mccMnc);
                    }
                };
                XposedBridge.hookAllMethods(TelephonyManager.class, "getSimOperator", opHook);
                XposedBridge.hookAllMethods(TelephonyManager.class, "getNetworkOperator", opHook);
            }
            if (FeatureConfig.nonEmpty(fc.carrierName)) {
                final String opName = fc.carrierName.trim();
                XC_MethodHook opNameHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(opName);
                    }
                };
                XposedBridge.hookAllMethods(TelephonyManager.class, "getSimOperatorName", opNameHook);
                XposedBridge.hookAllMethods(TelephonyManager.class, "getNetworkOperatorName", opNameHook);
            }
            if (FeatureConfig.nonEmpty(fc.countryIso)) {
                final String iso = fc.countryIso.trim().toLowerCase(Locale.ROOT);
                XC_MethodHook isoHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(iso);
                    }
                };
                XposedBridge.hookAllMethods(TelephonyManager.class, "getSimCountryIso", isoHook);
                XposedBridge.hookAllMethods(TelephonyManager.class, "getNetworkCountryIso", isoHook);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Telephony", t);
        }
    }

    private static void hookUserAgent(final String ua) {
        try {
            XposedBridge.hookAllMethods(WebSettings.class, "getDefaultUserAgent", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(ua);
                }
            });
            // Hook Chromium/AOSP WebSettings subclass methods when WebSettings implementation is resolved
            Class<?> contentSettings = null;
            try {
                contentSettings = Class.forName("com.android.webview.chromium.ContentSettingsAdapter");
            } catch (Throwable ignored) {}
            if (contentSettings != null) {
                XposedBridge.hookAllMethods(contentSettings, "getUserAgentString", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(ua);
                    }
                });
            }
        } catch (Throwable t) {
            Log.d(TAG, "UserAgent hook note: " + t.getMessage());
        }
    }

    private static byte[] parseHexOrUtf8(String input) {
        String clean = input.replaceAll("[^0-9a-fA-F]", "");
        if (clean.length() >= 16 && clean.length() % 2 == 0) {
            int len = clean.length() / 2;
            byte[] out = new byte[len];
            for (int i = 0; i < len; i++) {
                out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
        return input.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] parseMacBytes(String mac) {
        String[] parts = mac.split("[:-]");
        if (parts.length != 6) return null;
        try {
            byte[] out = new byte[6];
            for (int i = 0; i < 6; i++) {
                out[i] = (byte) Integer.parseInt(parts[i], 16);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void hookGpu(final FeatureConfig fc) {
        try {
            XposedBridge.hookAllMethods(android.opengl.GLES20.class, "glGetString", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 1 && param.args[0] instanceof Integer) {
                        int name = (Integer) param.args[0];
                        if (name == android.opengl.GLES20.GL_RENDERER && FeatureConfig.nonEmpty(fc.gpuRenderer)) {
                            param.setResult(fc.gpuRenderer.trim());
                        } else if (name == android.opengl.GLES20.GL_VENDOR && FeatureConfig.nonEmpty(fc.gpuVendor)) {
                            param.setResult(fc.gpuVendor.trim());
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook GPU GLES20.glGetString", t);
        }
    }

    private static void hookTimezone(final String tzId) {
        try {
            final java.util.TimeZone tz = java.util.TimeZone.getTimeZone(tzId);
            java.util.TimeZone.setDefault(tz);
            XposedBridge.hookAllMethods(java.util.TimeZone.class, "getDefault", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(tz);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook TimeZone.getDefault", t);
        }
    }

    private static void hookLocale(final String localeTag) {
        try {
            final java.util.Locale loc = java.util.Locale.forLanguageTag(localeTag);
            java.util.Locale.setDefault(loc);
            XposedBridge.hookAllMethods(java.util.Locale.class, "getDefault", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(loc);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Locale.getDefault", t);
        }
    }

    private static void hookBattery(final int level) {
        try {
            XposedBridge.hookAllMethods(android.os.BatteryManager.class, "getIntProperty", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 1 && param.args[0] instanceof Integer) {
                        if ((Integer) param.args[0] == android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) {
                            param.setResult(level);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook BatteryManager.getIntProperty", t);
        }
        try {
            XposedBridge.hookAllMethods(android.content.Intent.class, "getIntExtra", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 1 && param.args[0] instanceof String) {
                        String key = (String) param.args[0];
                        if (android.os.BatteryManager.EXTRA_LEVEL.equals(key)) {
                            param.setResult(level);
                        } else if (android.os.BatteryManager.EXTRA_SCALE.equals(key)) {
                            param.setResult(100);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Intent.getIntExtra for battery", t);
        }
    }

    private static void hookLocation(final FeatureConfig fc) {
        try {
            XposedBridge.hookAllMethods(android.location.LocationManager.class, "getLastKnownLocation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    String provider = param.args.length > 0 && param.args[0] instanceof String
                            ? (String) param.args[0] : android.location.LocationManager.GPS_PROVIDER;
                    android.location.Location loc = new android.location.Location(provider);
                    loc.setLatitude(fc.fakeLatitude);
                    loc.setLongitude(fc.fakeLongitude);
                    loc.setAccuracy(5.0f);
                    loc.setTime(System.currentTimeMillis());
                    loc.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
                    param.setResult(loc);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook LocationManager", t);
        }
    }

    private static void hookDisplayMetrics(final FeatureConfig fc) {
        try {
            XC_MethodHook metricsHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof android.util.DisplayMetrics) {
                        android.util.DisplayMetrics dm = (android.util.DisplayMetrics) param.args[0];
                        dm.widthPixels = fc.screenWidth;
                        dm.heightPixels = fc.screenHeight;
                        if (fc.screenDpi > 0) {
                            dm.densityDpi = fc.screenDpi;
                            dm.density = fc.screenDpi / 160f;
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(android.view.Display.class, "getMetrics", metricsHook);
            XposedBridge.hookAllMethods(android.view.Display.class, "getRealMetrics", metricsHook);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook DisplayMetrics", t);
        }
    }

    private static void hookUptime(final FeatureConfig fc) {
        try {
            final long baseOffset = fc.fakeUptimeMs > 0 ? fc.fakeUptimeMs : 3600_000L;
            final long startReal = android.os.SystemClock.elapsedRealtime();
            final long startRealNanos = android.os.SystemClock.elapsedRealtimeNanos();
            final long baseOffsetNanos = baseOffset * 1_000_000L;
            XposedBridge.hookAllMethods(android.os.SystemClock.class, "elapsedRealtime", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    long real = (Long) param.getResult();
                    param.setResult(baseOffset + Math.max(0L, real - startReal));
                }
            });
            XposedBridge.hookAllMethods(android.os.SystemClock.class, "elapsedRealtimeNanos", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    long real = (Long) param.getResult();
                    param.setResult(baseOffsetNanos + Math.max(0L, real - startRealNanos));
                }
            });
            // Do NOT hook SystemClock.uptimeMillis(): Looper, Handler, Choreographer, and
            // RecyclerView compare uptimeMillis() against kernel CLOCK_MONOTONIC; altering it
            // freezes UI message-list updates and animations.
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook SystemClock uptime", t);
        }
    }

    private static void hookFirebaseId(ClassLoader appClassLoader, final String fakeId) {
        try {
            Class<?> fis = Class.forName("com.google.firebase.installations.FirebaseInstallations", false, appClassLoader);
            XposedBridge.hookAllMethods(fis, "getId", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Class<?> tasks = Class.forName("com.google.android.gms.tasks.Tasks", false, appClassLoader);
                        Object task = XposedHelpers.callStaticMethod(tasks, "forResult", fakeId);
                        param.setResult(task);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookBatterySerial(final String fakeSerial) {
        try {
            XposedBridge.hookAllMethods(android.content.Intent.class, "getStringExtra", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && ("serial".equals(param.args[0]) || "battery_serial".equals(param.args[0]))) {
                        param.setResult(fakeSerial);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookUserId(final int userId) {
        try {
            // Do NOT hook UserHandle.myUserId(): system_server IPCs (getApplicationInfo,
            // ContentResolver, PackageManager) pass myUserId() and return null for non-existent users.
            XposedBridge.hookAllMethods(android.os.UserManager.class, "getSerialNumberForUser", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult((long) (userId + 1000));
                }
            });
            XposedBridge.hookAllMethods(android.os.UserManager.class, "getUserSerialNumber", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(userId + 1000);
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookMediaStoreVersion(final String version) {
        try {
            XposedBridge.hookAllMethods(android.provider.MediaStore.class, "getVersion", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(version);
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookExtraNetworkPrivacy(FeatureConfig fc) {
        if (FeatureConfig.nonEmpty(fc.ethernetMac)) {
            final byte[] macBytes = parseMacBytes(fc.ethernetMac.trim());
            if (macBytes != null) {
                try {
                    XposedBridge.hookAllMethods(NetworkInterface.class, "getHardwareAddress", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            NetworkInterface nif = (NetworkInterface) param.thisObject;
                            String name = nif.getName();
                            if (name != null && name.startsWith("eth")) {
                                param.setResult(macBytes.clone());
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
        }
        if (fc.randomizeDiscoveredBtMac) {
            try {
                XposedBridge.hookAllMethods(android.bluetooth.BluetoothDevice.class, "getAddress", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        String orig = (String) param.getResult();
                        if (orig != null && !orig.isEmpty()) {
                            int h = orig.hashCode();
                            param.setResult(String.format(Locale.ROOT, "02:%02X:%02X:%02X:%02X:%02X",
                                    (h) & 0xff, (h >> 8) & 0xff, (h >> 16) & 0xff, (h >> 24) & 0xff,
                                    (h * 31) & 0xff, (h * 17) & 0xff));
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }
        if (fc.hideWifiInfo) {
            try {
                XposedBridge.hookAllMethods(WifiInfo.class, "getSSID", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult("<unknown ssid>");
                    }
                });
                XposedBridge.hookAllMethods(WifiInfo.class, "getBSSID", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult("02:00:00:00:00:00");
                    }
                });
                XposedBridge.hookAllMethods(WifiInfo.class, "getMacAddress", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult("02:00:00:00:00:00");
                    }
                });
                XposedBridge.hookAllMethods(WifiInfo.class, "getIpAddress", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(0);
                    }
                });
            } catch (Throwable ignored) {}
        }
        if (fc.hideDnsServers) {
            try {
                XposedBridge.hookAllMethods(android.net.LinkProperties.class, "getDnsServers", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(java.util.Collections.emptyList());
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    private static void hookHideSimOperator() {
        String[] methods = {
            "getSimOperatorName", "getNetworkOperatorName",
            "getSimOperator", "getNetworkOperator",
            "getSimCountryIso", "getNetworkCountryIso"
        };
        for (String m : methods) {
            try {
                XposedBridge.hookAllMethods(TelephonyManager.class, m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult("");
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    private static void hookRandomizeMemoryStorage(Context context, final FeatureConfig fc) {
        String seedStr = (fc != null && fc.identitySeedEnabled && FeatureConfig.nonEmpty(fc.identitySeed))
                ? (fc.identitySeed + ":" + fc.identityIndex)
                : context.getPackageName();
        int h = seedStr.hashCode() & 0x7fffffff;
        final long ramDelta = ((long) (256 + (h % 1792))) * 1024L * 1024L;
        final long storageDelta = ((long) (4 + (h % 28))) * 1024L * 1024L * 1024L;
        final long customTotalRam = (fc != null && fc.fakeTotalRamMb > 0) ? fc.fakeTotalRamMb * 1024L * 1024L : 0L;
        final long customAvailRam = (fc != null && fc.fakeAvailRamMb > 0) ? fc.fakeAvailRamMb * 1024L * 1024L : 0L;
        final long customTotalStorage = (fc != null && fc.fakeTotalStorageGb > 0) ? fc.fakeTotalStorageGb * 1024L * 1024L * 1024L : 0L;
        final long customAvailStorage = (fc != null && fc.fakeAvailStorageGb > 0) ? fc.fakeAvailStorageGb * 1024L * 1024L * 1024L : 0L;

        try {
            XposedBridge.hookAllMethods(android.app.ActivityManager.class, "getMemoryInfo", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof android.app.ActivityManager.MemoryInfo) {
                        android.app.ActivityManager.MemoryInfo mi =
                                (android.app.ActivityManager.MemoryInfo) param.args[0];
                        if (customTotalRam > 0L) {
                            mi.totalMem = customTotalRam;
                        } else if (fc != null && fc.randomizeMemoryStorage && mi.totalMem > ramDelta) {
                            mi.totalMem -= ramDelta;
                        }
                        if (customAvailRam > 0L) {
                            mi.availMem = Math.min(customAvailRam, mi.totalMem);
                        } else if (fc != null && fc.randomizeMemoryStorage && mi.availMem > ramDelta) {
                            mi.availMem -= ramDelta / 2;
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
        try {
            XC_MethodHook availStorageHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (customAvailStorage > 0L) {
                        param.setResult(customAvailStorage);
                        return;
                    }
                    Object res = param.getResult();
                    if (fc != null && fc.randomizeMemoryStorage && res instanceof Long && (Long) res > storageDelta) {
                        param.setResult((Long) res - storageDelta);
                    }
                }
            };
            XposedBridge.hookAllMethods(android.os.StatFs.class, "getAvailableBytes", availStorageHook);
            XposedBridge.hookAllMethods(android.os.StatFs.class, "getFreeBytes", availStorageHook);
            XposedBridge.hookAllMethods(android.os.StatFs.class, "getTotalBytes", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (customTotalStorage > 0L) {
                        param.setResult(customTotalStorage);
                        return;
                    }
                    Object res = param.getResult();
                    if (fc != null && fc.randomizeMemoryStorage && res instanceof Long && (Long) res > storageDelta) {
                        param.setResult((Long) res - storageDelta);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookSystemUserAgent(final String ua) {
        try {
            System.setProperty("http.agent", ua);
            XposedBridge.hookAllMethods(System.class, "getProperty", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && "http.agent".equals(param.args[0])) {
                        param.setResult(ua);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookInstallTime(final String pkgName, final long timeMs) {
        try {
            Class<?> apm = Class.forName("android.app.ApplicationPackageManager");
            XposedBridge.hookAllMethods(apm, "getPackageInfo", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res instanceof android.content.pm.PackageInfo) {
                        android.content.pm.PackageInfo pi = (android.content.pm.PackageInfo) res;
                        if (pkgName.equals(pi.packageName)) {
                            pi.firstInstallTime = timeMs;
                            pi.lastUpdateTime = timeMs;
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookUserCreationTime(final long timeMs) {
        try {
            XposedBridge.hookAllMethods(android.os.UserManager.class, "getUserCreationTime", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(timeMs);
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookFileTimestamps(String pkgName, FeatureConfig fc) {
        String seedStr = (fc != null && fc.identitySeedEnabled && FeatureConfig.nonEmpty(fc.identitySeed))
                ? (fc.identitySeed + ":" + fc.identityIndex)
                : pkgName;
        final long offsetMs = ((long) (60 + (seedStr.hashCode() & 0xffff))) * 1000L;
        try {
            XposedBridge.hookAllMethods(File.class, "lastModified", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res instanceof Long && (Long) res > offsetMs) {
                        param.setResult((Long) res - offsetMs);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookInputMethod() {
        try {
            XposedBridge.hookAllMethods(Settings.Secure.class, "getString", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 2 && Settings.Secure.DEFAULT_INPUT_METHOD.equals(param.args[1])) {
                        param.setResult("com.android.inputmethod.latin/.LatinIME");
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookOaid(ClassLoader appClassLoader, final String fakeOaid) {
        try {
            Class<?> mdid = Class.forName("com.bun.miitmdid.core.MdidSdkHelper", false, appClassLoader);
            XposedBridge.hookAllMethods(mdid, "InitSdk", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 3 && param.args[2] != null) {
                        try {
                            Object listener = param.args[2];
                            Class<?> supplierCls = Class.forName("com.bun.miitmdid.interfaces.IdSupplier", false, appClassLoader);
                            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                                    appClassLoader,
                                    new Class<?>[]{supplierCls},
                                    (p, method, args) -> {
                                        String m = method.getName();
                                        if ("isSupported".equals(m)) return true;
                                        if ("getOAID".equals(m) || "getVAID".equals(m) || "getAAID".equals(m)) return fakeOaid;
                                        return null;
                                    });
                            XposedHelpers.callMethod(listener, "OnSupport", true, proxy);
                            param.setResult(0);
                        } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookHideInstallReferrer(ClassLoader appClassLoader) {
        try {
            Class<?> details = Class.forName("com.android.installreferrer.api.ReferrerDetails", false, appClassLoader);
            XposedBridge.hookAllMethods(details, "getInstallReferrer", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult("utm_source=google-play&utm_medium=organic");
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookDisableAppsFlyer(ClassLoader appClassLoader) {
        try {
            Class<?> af = Class.forName("com.appsflyer.AppsFlyerLib", false, appClassLoader);
            String[] methods = {"init", "start", "startTracking", "logEvent", "trackEvent"};
            for (String m : methods) {
                XposedBridge.hookAllMethods(af, m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static void hookDisableCrashlytics(ClassLoader appClassLoader) {
        try {
            Class<?> fc = Class.forName("com.google.firebase.crashlytics.FirebaseCrashlytics", false, appClassLoader);
            XposedBridge.hookAllMethods(fc, "setCrashlyticsCollectionEnabled", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0) param.args[0] = Boolean.FALSE;
                }
            });
            String[] noopMethods = {"recordException", "log", "sendUnsentReports"};
            for (String m : noopMethods) {
                XposedBridge.hookAllMethods(fc, m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }
}

package org.lsposed.lspatch.loader;

import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.telephony.TelephonyManager;
import android.util.Log;

import org.lsposed.lspatch.share.FeatureConfig;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Deep environment & geolocation spoofing layer (inspired by Lecheeel/Portal).
 *
 * <p>Closes common side-channel leaks that expose a spoofed GPS location:
 * <ul>
 *   <li>Hides mock-location flags ({@link Location#isFromMockProvider}, {@link Location#isMock})</li>
 *   <li>Blocks raw GNSS/NMEA listener leaks when {@code spoofLocation} is enabled</li>
 *   <li>Masks Wi-Fi BSSID scan results ({@link WifiManager#getScanResults})</li>
 *   <li>Masks cell-tower lookups ({@link TelephonyManager#getAllCellInfo}, {@code getCellLocation},
 *       {@code getNeighboringCellInfo}) when spoofing location or hiding SIM info</li>
 * </ul>
 */
public final class PortalSpoofer {

    private static final String TAG = "LSPatch-Portal";
    private static final AtomicBoolean sInstalled = new AtomicBoolean(false);

    private PortalSpoofer() {}

    public static void install(FeatureConfig fc) {
        if (fc == null) return;
        boolean spoofLoc = fc.spoofLocation;
        boolean hideWifi = fc.hideWifiScan || spoofLoc;
        boolean hideCell = fc.hideSimOperatorInfo || spoofLoc;
        if (!spoofLoc && !hideWifi && !hideCell) return;
        if (!sInstalled.compareAndSet(false, true)) return;

        if (spoofLoc) {
            hookMockFlags();
            hookGnssAndNmeaLeaks();
        }
        if (hideWifi) {
            hookWifiScanResults();
        }
        if (hideCell) {
            hookCellTowerLeaks();
        }
        Log.i(TAG, "PortalSpoofer armed (mock/gnss=" + spoofLoc + ", wifi=" + hideWifi + ", cell=" + hideCell + ")");
    }

    private static void hookMockFlags() {
        try {
            XposedBridge.hookAllMethods(Location.class, "isFromMockProvider", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                XposedBridge.hookAllMethods(Location.class, "isMock", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.FALSE);
                    }
                });
            }
        } catch (Throwable t) {
            Log.d(TAG, "hookMockFlags skipped: " + t.getMessage());
        }
    }

    private static void hookGnssAndNmeaLeaks() {
        try {
            XposedBridge.hookAllMethods(LocationManager.class, "addNmeaListener", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
            XposedBridge.hookAllMethods(LocationManager.class, "registerGnssMeasurementsCallback", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
            XposedBridge.hookAllMethods(LocationManager.class, "registerGnssStatusCallback", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
        } catch (Throwable t) {
            Log.d(TAG, "hookGnssAndNmeaLeaks skipped: " + t.getMessage());
        }
    }

    private static void hookWifiScanResults() {
        try {
            XposedBridge.hookAllMethods(WifiManager.class, "getScanResults", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Collections.emptyList());
                }
            });
        } catch (Throwable t) {
            Log.d(TAG, "hookWifiScanResults skipped: " + t.getMessage());
        }
    }

    private static void hookCellTowerLeaks() {
        try {
            XposedBridge.hookAllMethods(TelephonyManager.class, "getAllCellInfo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Collections.emptyList());
                }
            });
            XposedBridge.hookAllMethods(TelephonyManager.class, "getCellLocation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
            XposedBridge.hookAllMethods(TelephonyManager.class, "getNeighboringCellInfo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Collections.emptyList());
                }
            });
        } catch (Throwable t) {
            Log.d(TAG, "hookCellTowerLeaks skipped: " + t.getMessage());
        }
    }
}

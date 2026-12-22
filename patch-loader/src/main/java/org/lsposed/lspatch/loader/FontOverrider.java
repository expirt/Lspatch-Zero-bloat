package org.lsposed.lspatch.loader;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Map;
import org.lsposed.lspatch.share.Constants;
import org.lsposed.lspatch.share.FeatureConfig;

/**
 * Forces a custom TTF/OTF font across all Views, Paints, Resources.getFont, and Typeface factories,
 * even when the target app explicitly loads or forces its own bundled font.
 */
public final class FontOverrider {

    private static final String TAG = "LSPatch-Font";
    private static volatile boolean sInstalled = false;
    private static final ThreadLocal<Boolean> sInHook = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private FontOverrider() {}

    public static void install(Context context, FeatureConfig fc, String managerPackage) {
        if (context == null || fc == null || !fc.customFontEnabled || !FeatureConfig.nonEmpty(fc.customFontPath)) {
            return;
        }
        if (sInstalled) return;
        synchronized (FontOverrider.class) {
            if (sInstalled) return;
            File fontFile = resolveFontFile(context, fc.customFontPath.trim(), managerPackage);
            if (fontFile == null || !fontFile.exists() || fontFile.length() == 0L) {
                Log.w(TAG, "Custom font file unavailable: " + fc.customFontPath);
                return;
            }
            Typeface base;
            try {
                base = Typeface.createFromFile(fontFile);
            } catch (Throwable t) {
                Log.e(TAG, "Failed to load custom font: " + fontFile.getAbsolutePath(), t);
                return;
            }
            if (base == null) return;

            final Typeface[] variants = new Typeface[] {
                base,
                safeCreateVariant(base, Typeface.BOLD),
                safeCreateVariant(base, Typeface.ITALIC),
                safeCreateVariant(base, Typeface.BOLD_ITALIC),
            };
            sInstalled = true;
            overrideStaticDefaults(variants);
            installHooks(variants);
            Log.i(TAG, "Forced custom font installed from " + fontFile.getAbsolutePath());
        }
    }

    private static Typeface safeCreateVariant(Typeface base, int style) {
        try {
            Typeface tf = Typeface.create(base, style);
            return tf != null ? tf : base;
        } catch (Throwable ignored) {
            return base;
        }
    }

    private static File resolveFontFile(Context context, String rawPath, String managerPackage) {
        File direct = new File(rawPath);
        if (direct.exists() && direct.isFile() && direct.canRead()) {
            return direct;
        }
        File cacheDir = new File(context.getNoBackupFilesDir(), "lspatch");
        File localFont = new File(cacheDir, "forced_font.ttf");
        File stampFile = new File(cacheDir, "forced_font.stamp");

        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (managerPackage != null && !managerPackage.isEmpty()) candidates.add(managerPackage);
        if (Constants.MANAGER_PACKAGE_NAME != null && !Constants.MANAGER_PACKAGE_NAME.isEmpty()) {
            candidates.add(Constants.MANAGER_PACKAGE_NAME);
        }
        candidates.add("org.expirt.lspatch");
        candidates.add("io.github.expirt.lspatch");

        for (String pkg : candidates) {
            try {
                Uri uri = Uri.parse("content://" + pkg + Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX);
                Bundle res = context.getContentResolver().call(uri, "getCustomFontFd", context.getPackageName(), null);
                if (res == null) continue;
                ParcelFileDescriptor pfd = res.getParcelable("pfd");
                if (pfd == null) continue;
                String stamp = res.getString("fontStamp", "");
                try (ParcelFileDescriptor autoClose = pfd) {
                    if (localFont.exists() && localFont.length() > 0L && stampFile.exists() && !stamp.isEmpty()) {
                        String existingStamp = Files.readString(stampFile.toPath(), StandardCharsets.UTF_8);
                        if (stamp.equals(existingStamp)) {
                            return localFont;
                        }
                    }
                    if (!cacheDir.exists()) cacheDir.mkdirs();
                    try (FileInputStream in = new FileInputStream(autoClose.getFileDescriptor());
                            FileOutputStream out = new FileOutputStream(localFont)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                    }
                    if (!stamp.isEmpty()) {
                        Files.writeString(stampFile.toPath(), stamp, StandardCharsets.UTF_8);
                    }
                    return localFont;
                }
            } catch (Throwable ignored) {}
        }
        return localFont.exists() && localFont.length() > 0L ? localFont : null;
    }

    @SuppressWarnings("unchecked")
    private static void overrideStaticDefaults(Typeface[] variants) {
        Typeface base = variants[0];
        Typeface bold = variants[1];
        String[] fields = {"DEFAULT", "SANS_SERIF", "SERIF", "MONOSPACE"};
        for (String name : fields) {
            try {
                Field f = Typeface.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(null, base);
            } catch (Throwable ignored) {}
        }
        try {
            Field f = Typeface.class.getDeclaredField("DEFAULT_BOLD");
            f.setAccessible(true);
            f.set(null, bold);
        } catch (Throwable ignored) {}
        try {
            Field sDefaults = Typeface.class.getDeclaredField("sDefaults");
            sDefaults.setAccessible(true);
            Typeface[] arr = (Typeface[]) sDefaults.get(null);
            if (arr != null && arr.length >= 4) {
                arr[0] = variants[0];
                arr[1] = variants[1];
                arr[2] = variants[2];
                arr[3] = variants[3];
            }
        } catch (Throwable ignored) {}
        try {
            Field sysMap = Typeface.class.getDeclaredField("sSystemFontMap");
            sysMap.setAccessible(true);
            Object mapObj = sysMap.get(null);
            if (mapObj instanceof Map) {
                Map<String, Typeface> map = (Map<String, Typeface>) mapObj;
                for (String key : new java.util.ArrayList<>(map.keySet())) {
                    map.put(key, base);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void installHooks(final Typeface[] variants) {
        final Typeface base = variants[0];

        XC_MethodHook returnBaseHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (sInHook.get()) return;
                param.setResult(base);
            }
        };

        try {
            XposedBridge.hookAllMethods(Typeface.class, "createFromAsset", returnBaseHook);
            XposedBridge.hookAllMethods(Typeface.class, "createFromFile", returnBaseHook);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                XposedBridge.hookAllMethods(Typeface.Builder.class, "build", returnBaseHook);
                XposedBridge.hookAllMethods(Resources.class, "getFont", returnBaseHook);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                XposedBridge.hookAllMethods(Typeface.CustomFallbackBuilder.class, "build", returnBaseHook);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Typeface creation methods", t);
        }

        try {
            XposedBridge.hookAllMethods(Typeface.class, "create", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sInHook.get()) return;
                    if (param.args.length == 2 && param.args[1] instanceof Integer) {
                        int style = ((Integer) param.args[1]) & 3;
                        param.setResult(variants[style]);
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                            && param.args.length == 3
                            && param.args[1] instanceof Integer
                            && param.args[2] instanceof Boolean) {
                        int weight = (Integer) param.args[1];
                        boolean italic = (Boolean) param.args[2];
                        int style = (weight >= 600 ? Typeface.BOLD : 0) | (italic ? Typeface.ITALIC : 0);
                        param.setResult(variants[style]);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Typeface.create", t);
        }

        try {
            XposedBridge.hookAllMethods(TextView.class, "setTypeface", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sInHook.get() || param.args.length == 0) return;
                    sInHook.set(Boolean.TRUE);
                    try {
                        int style = 0;
                        if (param.args.length >= 2 && param.args[1] instanceof Integer) {
                            style = ((Integer) param.args[1]) & 3;
                        } else if (param.args[0] instanceof Typeface) {
                            style = ((Typeface) param.args[0]).getStyle() & 3;
                        }
                        param.args[0] = variants[style];
                    } finally {
                        sInHook.set(Boolean.FALSE);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook TextView.setTypeface", t);
        }

        try {
            XposedBridge.hookAllMethods(Paint.class, "setTypeface", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sInHook.get() || param.args.length == 0) return;
                    int style = 0;
                    if (param.args[0] instanceof Typeface) {
                        style = ((Typeface) param.args[0]).getStyle() & 3;
                    }
                    param.args[0] = variants[style];
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Paint.setTypeface", t);
        }
    }
}

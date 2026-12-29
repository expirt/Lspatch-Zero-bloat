package org.lsposed.lspatch.loader;

import static org.lsposed.lspatch.share.Constants.CONFIG_ASSET_PATH;
import static org.lsposed.lspatch.share.Constants.DOCUMENTS_PROVIDER_CLASS;
import static org.lsposed.lspatch.share.Constants.DUMMY_ACCESSIBILITY_SERVICE_CLASS;
import static org.lsposed.lspatch.share.Constants.ORIGINAL_APK_ASSET_PATH;

import android.app.ActivityThread;
import android.app.LoadedApk;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.CompatibilityInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.system.Os;
import android.app.AppComponentFactory;
import android.util.Log;
import org.json.JSONObject;
import dalvik.system.PathClassLoader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XposedInit;
import io.github.libxposed.service.IXposedService;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;
import org.json.JSONObject;
import org.lsposed.lspatch.loader.util.FileUtils;
import org.lsposed.lspatch.loader.util.XLog;
import org.lsposed.lspatch.service.EmbeddedRemoteServices;
import org.lsposed.lspatch.service.LocalApplicationService;
import org.lsposed.lspatch.service.RemoteApplicationService;
import org.lsposed.lspatch.share.Constants;
import org.lsposed.lspatch.share.FeatureConfig;
import org.lsposed.lspatch.share.LSPConfig;
import org.lsposed.lspatch.share.remote.FrameworkInfo;
import org.lsposed.lspatch.share.remote.LSPatchXposedService;
import org.matrix.vector.Startup;
import org.matrix.vector.impl.core.VectorModuleManager;
import org.matrix.vector.impl.di.LegacyFrameworkDelegate;
import org.matrix.vector.impl.di.VectorBootstrap;
import org.matrix.vector.ipc.IFrameworkService;

/**
 * Created by Windysha
 */
@SuppressWarnings("unused")
public class LSPApplication {

    private static final String TAG = "LSPatch";
    private static final int FIRST_APP_ZYGOTE_ISOLATED_UID = 90000;
    private static final int PER_USER_RANGE = 100000;

    private static ActivityThread activityThread;
    private static LoadedApk stubLoadedApk;
    private static LoadedApk appLoadedApk;

    private static JSONObject config;
    private static FeatureConfig activeFeatures;

    public static FeatureConfig getActiveFeatures() {
        return activeFeatures;
    }

    public static boolean isIsolated() {
        return (android.os.Process.myUid() % PER_USER_RANGE) >= FIRST_APP_ZYGOTE_ISOLATED_UID;
    }

    public static void onLoad() throws RemoteException, IOException {
        if (isIsolated()) {
            XLog.d(TAG, "Skip isolated process");
            return;
        }
        activityThread = ActivityThread.currentActivityThread();
        var context = createLoadedApkWithContext();
        if (context == null) {
            XLog.e(TAG, "Error when creating context");
            return;
        }

        // Unpack & verify embedded backup archive (if present in Integrated APK) with UI, then auto-restart
        SelfSlimmer.initIfNeeded(context, config);

        if (config.optBoolean("crashDebugger")) {
            CrashDebugger.install(context);
        }
        XcrCrashCapture.install(context);
        XcrCrashCapture.stage("service_init");

        Log.d(TAG, "Initialize service client");
        IFrameworkService service;
        String managerPackage = null;
        if (config.optBoolean("useManager")) {
            managerPackage = config.optString("managerPackageName", Constants.MANAGER_PACKAGE_NAME);
            if (managerPackage.isEmpty()) managerPackage = Constants.MANAGER_PACKAGE_NAME;
            Log.i(TAG, "Manager package: " + managerPackage);
            service = new RemoteApplicationService(context, managerPackage);
        } else {
            service = new LocalApplicationService(context);
        }

        activeFeatures = resolveFeatures(context, managerPackage);
        XcrCrashCapture.stage("features_loaded");

        disableProfile(context);

        // patch_loader.cpp built the framework loader with a parent that already defines XResources'
        // synthetic super, so XResources resolves cleanly. Publish that parent as Vector's
        // dummyClassLoader so XposedBridge.initXResources() short-circuits instead of building its own
        // device-Resources super and re-parenting the framework loader.
        ClassLoader frameworkLoader = XposedBridge.class.getClassLoader();
        if (frameworkLoader != null && frameworkLoader.getParent() != null) {
            XposedBridge.dummyClassLoader = frameworkLoader.getParent();
        }

        Startup.initXposed(false, ActivityThread.currentProcessName(), context.getApplicationInfo().dataDir, service);
        Startup.bootstrapXposed(false);
        // The target app's LoadedApk was built by hand (createLoadedApkWithContext) before these hooks
        // existed, so its constructor never registered it with LoadedApkTracker. Register it now so
        // createAppFactory / createOrUpdateClassLoaderLocked drive its modern + legacy package
        // lifecycle exactly once when realizeLoadedApk() builds the class loader below -- and, crucially,
        // so onPackageLoaded fires *before* the app's AppComponentFactory static initializer runs. A
        // packed app can wire an anti-tamper check into that <clinit> (e.g. via a hijacked
        // androidx.core.app.CoreComponentFactory -> System.loadLibrary -> JNI_OnLoad), and until the
        // lifecycle and signature bypass are armed it would run unopposed.
        Startup.trackLoadedApk(appLoadedApk);

        // Install Identity Spoofer and Anti-Detection early (framework hooks) so even AppComponentFactory <clinit>
        // sees the spoofed identity and clean environment.
        if (activeFeatures != null) {
            try {
                IdentitySpoofer.installPreApp(context, activeFeatures);
                SelfTestReporter.markStageOk("identityPreApp", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("identityPreApp", t);
                Log.e(TAG, "IdentitySpoofer.installPreApp failed", t);
            }
            try {
                AntiDetection.install(context, activeFeatures, context.getPackageName());
                SelfTestReporter.markStageOk("antiDetect", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("antiDetect", t);
                Log.e(TAG, "AntiDetection.install failed", t);
            }
            try {
                PermissionSpoofer.init(activeFeatures);
                FirstLaunchPermissionRequester.init(activeFeatures);
                SelfTestReporter.markStageOk("permSpoof", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("permSpoof", t);
                Log.e(TAG, "PermissionSpoofer.init failed", t);
            }
            try {
                FontOverrider.install(context, activeFeatures, managerPackage);
                SelfTestReporter.markStageOk("fontOverride", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("fontOverride", t);
                Log.e(TAG, "FontOverrider.install failed", t);
            }
        }

        // WARN: Since it uses `XResource`, the following class should not be initialized
        // before forkPostCommon is invoke. Otherwise, you will get failure of XResources
        Log.i(TAG, "Load modules");
        XcrCrashCapture.stage("modules_loading");
        try {
            loadModulesAndDeliver(context);
            int modCount = 0;
            try {
                if (service.getLegacyModules() != null) modCount += service.getLegacyModules().size();
            } catch (Throwable ignored) {}
            try {
                if (service.getModules() != null) modCount += service.getModules().size();
            } catch (Throwable ignored) {}
            SelfTestReporter.setModuleCount(modCount);
        } catch (Throwable t) {
            SelfTestReporter.recordError("modules", t);
            Log.e(TAG, "loadModulesAndDeliver failed", t);
        }
        Log.i(TAG, "Modules initialized");
        XcrCrashCapture.complete();

        // Install signature bypass before the class loader -- and thus the app factory's <clinit> -- is
        // realized, so a signature/APK read performed from that initializer already sees the spoof.
        try {
            SigBypass.doSigBypass(context, config.optInt("sigBypassLevel"));
            SelfTestReporter.markStageOk("sigBypass", "Level " + config.optInt("sigBypassLevel"));
        } catch (Throwable t) {
            SelfTestReporter.recordError("sigBypass", t);
            Log.e(TAG, "SigBypass.doSigBypass failed", t);
        }

        // Realize the target's class loader now that hooks, modules and signature bypass are all armed.
        // getClassLoader() -> createOrUpdateClassLoaderLocked -> createAppFactory triggers
        // onPackageLoaded (pre-<clinit>) then, on return, onPackageReady and legacy handleLoadPackage.
        realizeLoadedApk();

        switchAllClassLoader();

        // Only once the app's class loader exists: GoogleApiAvailability belongs to the client library the app
        // ships, not to the framework, so there is nothing to hook before this point. Unconditional because it
        // does nothing unless the redirect armed, which keeps the choice read in one place.
        GmsRedirector.answerAvailabilityChecks(appLoadedApk.getClassLoader());
        String activeGmsTarget = GmsRedirector.getTargetGms();
        if (activeGmsTarget != null) {
            MicroGAuthHooks.installCredentialHooks(appLoadedApk.getClassLoader(), activeGmsTarget);
        }

        if (activeFeatures != null) {
            try {
                IdentitySpoofer.installAppHooks(appLoadedApk.getClassLoader(), activeFeatures);
                SelfTestReporter.markStageOk("identityAppHooks", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("identityAppHooks", t);
                Log.e(TAG, "IdentitySpoofer.installAppHooks failed", t);
            }
        }

        if (config.optBoolean("useMicroG")) {
            try {
                MicroGSupport.init(config.optString("microGVendor", "app.morphe"));
                MicroGLogger.install(context, appLoadedApk.getClassLoader());
                SelfTestReporter.markStageOk("microG", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("microG", t);
                Log.e(TAG, "MicroGSupport failed", t);
            }
        }

        if (config.optBoolean("sslUnpinning")) {
            try {
                SSLUnpinning.install(context, appLoadedApk.getClassLoader());
                SelfTestReporter.markStageOk("sslUnpin", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("sslUnpin", t);
                Log.e(TAG, "SSLUnpinning failed", t);
            }
        }

        boolean lmeEnabled = config.optBoolean("liveMemoryEditor", false);
        if (activeFeatures != null && activeFeatures.liveMemoryEditor != null) {
            lmeEnabled = activeFeatures.liveMemoryEditor;
        }
        if (lmeEnabled) {
            try {
                LiveMemoryEditor.install(context, service);
                SelfTestReporter.markStageOk("liveMemoryEditor", "Installed");
            } catch (Throwable t) {
                SelfTestReporter.recordError("liveMemoryEditor", t);
                Log.e(TAG, "LiveMemoryEditor failed", t);
            }
        }

        // LSPatchDocumentsProvider and DummyAccessibilityService reside in meta-loader (base APK companion dex),
        // so they are already directly resolvable by appClassLoader without any ClassLoader bridging.

        Log.i(TAG, "LSPatch bootstrap completed");
        SelfTestReporter.scheduleReport(context, config, activeFeatures, managerPackage);
    }

    private static FeatureConfig resolveFeatures(Context context, String managerPackage) {
        File cacheFile = new File(new File(context.getNoBackupFilesDir(), "lspatch"), "features_cache.json");

        if (config.optBoolean("useManager")) {
            java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
            if (managerPackage != null && !managerPackage.isEmpty()) candidates.add(managerPackage);
            if (Constants.MANAGER_PACKAGE_NAME != null && !Constants.MANAGER_PACKAGE_NAME.isEmpty()) {
                candidates.add(Constants.MANAGER_PACKAGE_NAME);
            }
            candidates.add("org.expirt.lspatch");
            candidates.add("io.github.expirt.lspatch");
            for (String pkg : candidates) {
                try {
                    Uri uri = Uri.parse("content://" + pkg + Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX);
                    Bundle res = context.getContentResolver().call(uri, "getAppFeatures", context.getPackageName(), null);
                    if (res != null && res.containsKey("featuresJson")) {
                        String json = res.getString("featuresJson");
                        if (json == null || json.isEmpty()) {
                            try {
                                if (cacheFile.exists()) cacheFile.delete();
                            } catch (Throwable ignored) {}
                            Log.i(TAG, "Manager cleared dynamic features (" + pkg + ")");
                            break;
                        }
                        try {
                            String existing = cacheFile.exists()
                                    ? Files.readString(cacheFile.toPath(), StandardCharsets.UTF_8)
                                    : null;
                            if (!json.equals(existing)) {
                                File parent = cacheFile.getParentFile();
                                if (parent != null && !parent.exists()) parent.mkdirs();
                                Files.writeString(cacheFile.toPath(), json, StandardCharsets.UTF_8);
                            }
                        } catch (Throwable ignored) {}
                        FeatureConfig fc = parseFeatureConfig(json);
                        if (fc != null) {
                            Log.i(TAG, "Loaded dynamic features from manager (" + pkg + ")");
                            SelfTestReporter.setFeaturesSource("manager:" + pkg);
                            return fc;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (cacheFile.exists()) {
                try {
                    String cached = Files.readString(cacheFile.toPath(), StandardCharsets.UTF_8);
                    FeatureConfig fc = parseFeatureConfig(cached);
                    if (fc != null) {
                        Log.i(TAG, "Loaded dynamic features from local cache");
                        SelfTestReporter.setFeaturesSource("cache");
                        return fc;
                    }
                } catch (Throwable ignored) {}
            }
        }

        JSONObject embedded = config.optJSONObject("features");
        if (embedded != null) {
            try {
                FeatureConfig fc = parseFeatureConfig(embedded.toString());
                if (fc != null) SelfTestReporter.setFeaturesSource("embedded");
                return fc;
            } catch (Throwable t) {
                Log.w(TAG, "Failed to parse embedded features config", t);
            }
        }
        return null;
    }

    /**
     * Parses FeatureConfig using framework org.json + reflection so loader.dex never collides
     * with an app's own R8-shrunk com.google.gson classes.
     */
    private static FeatureConfig parseFeatureConfig(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(json);
            FeatureConfig fc = new FeatureConfig();
            for (java.lang.reflect.Field field : FeatureConfig.class.getFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                String name = field.getName();
                if (!obj.has(name) || obj.isNull(name)) continue;
                Class<?> t = field.getType();
                try {
                    if (t == boolean.class) {
                        field.setBoolean(fc, obj.optBoolean(name));
                    } else if (t == Boolean.class) {
                        field.set(fc, Boolean.valueOf(obj.optBoolean(name)));
                    } else if (t == int.class) {
                        field.setInt(fc, obj.optInt(name));
                    } else if (t == Integer.class) {
                        field.set(fc, Integer.valueOf(obj.optInt(name)));
                    } else if (t == long.class) {
                        field.setLong(fc, obj.optLong(name));
                    } else if (t == Long.class) {
                        field.set(fc, Long.valueOf(obj.optLong(name)));
                    } else if (t == double.class) {
                        field.setDouble(fc, obj.optDouble(name));
                    } else if (t == Double.class) {
                        field.set(fc, Double.valueOf(obj.optDouble(name)));
                    } else if (t == String.class) {
                        field.set(fc, obj.optString(name, null));
                    } else if (t == String[].class) {
                        org.json.JSONArray arr = obj.optJSONArray(name);
                        if (arr != null) {
                            String[] out = new String[arr.length()];
                            for (int i = 0; i < arr.length(); i++) {
                                out[i] = arr.optString(i, null);
                            }
                            field.set(fc, out);
                        }
                    } else if (java.util.Map.class.isAssignableFrom(t)) {
                        JSONObject mapObj = obj.optJSONObject(name);
                        if (mapObj != null) {
                            java.util.Map<String, Integer> map = new java.util.HashMap<>();
                            java.util.Iterator<String> keys = mapObj.keys();
                            while (keys.hasNext()) {
                                String k = keys.next();
                                if (!mapObj.isNull(k)) {
                                    map.put(k, Integer.valueOf(mapObj.optInt(k)));
                                }
                            }
                            field.set(fc, map);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            return fc;
        } catch (Throwable t) {
            Log.w(TAG, "parseFeatureConfig failed", t);
            return null;
        }
    }

    /** The loader class the app's class loader must be taught to resolve for issue #65. */
    private static final String DOCUMENTS_PROVIDER_CLASS = "org.lsposed.lspatch.loader.LSPatchDocumentsProvider";

    /**
     * Makes the injected DocumentsProvider resolvable by the app's class loader.
     *
     * A manifest-declared component is instantiated by the platform from the app's class loader,
     * which holds only the original apk and its splits; the provider class lives in the loader's own
     * in-memory dex, which that loader never consults, so installContentProviders fails it at startup.
     * The class cannot simply be grafted onto the app loader's dex path: ART binds an in-memory dex to
     * the class-loader context it was defined under, so defining the class a second time elsewhere is
     * rejected (the "ClassLoaderContext mismatch" the log shows).
     *
     * Instead, splice a filtering loader in front of the app loader as its parent. Standard delegation
     * consults it on every lookup, but it answers with exactly one class -- the provider, loaded by the
     * loader that already owns it -- and defers everything else to the app loader's real parent. The
     * app's own classes are still found in its own dexes exactly as before; only the one class the app
     * never had now resolves. The provider depends only on the framework, so nothing else is pulled in.
     */
    private static void bridgeDocumentsProviderClass() {
        try {
            final ClassLoader loaderClassLoader = LSPApplication.class.getClassLoader();

            // 1. Hook AppComponentFactory.instantiateProvider to return the provider directly
            try {
                XC_MethodHook providerHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        if (DOCUMENTS_PROVIDER_CLASS.equals(param.args[1])) {
                            try {
                                Class<?> providerClass = loaderClassLoader.loadClass(DOCUMENTS_PROVIDER_CLASS);
                                Object instance = providerClass.getConstructor().newInstance();
                                param.setResult(instance);
                                Log.i(TAG, "Documents provider: instantiated via AppComponentFactory hook");
                            } catch (Throwable t) {
                                Log.e(TAG, "Failed to instantiate documents provider directly in hook", t);
                            }
                        }
                    }
                };
                Method baseInstantiate = AppComponentFactory.class.getMethod("instantiateProvider", ClassLoader.class, String.class);
                XposedBridge.hookMethod(baseInstantiate, providerHook);

                XC_MethodHook serviceHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        String name = param.args.length > 1 ? String.valueOf(param.args[1]) : null;
                        if (DUMMY_ACCESSIBILITY_SERVICE_CLASS.equals(name)
                                || Constants.DUMMY_NOTIFICATION_LISTENER_SERVICE_CLASS.equals(name)) {
                            try {
                                Class<?> serviceClass = loaderClassLoader.loadClass(name);
                                Object instance = serviceClass.getConstructor().newInstance();
                                param.setResult(instance);
                                Log.i(TAG, "Dummy service instantiated via AppComponentFactory hook: " + name);
                            } catch (Throwable t) {
                                Log.e(TAG, "Failed to instantiate dummy service directly in hook: " + name, t);
                            }
                        }
                    }
                };
                try {
                    Method baseInstantiateService = AppComponentFactory.class.getMethod("instantiateService", ClassLoader.class, String.class, Intent.class);
                    XposedBridge.hookMethod(baseInstantiateService, serviceHook);
                } catch (Throwable ignored) {}

                if (appLoadedApk != null) {
                    Class<?> factoryClass = null;
                    try {
                        Object factory = XposedHelpers.getObjectField(appLoadedApk, "mAppComponentFactory");
                        if (factory != null) {
                            factoryClass = factory.getClass();
                        }
                    } catch (Throwable ignored) {}

                    if (factoryClass == null) {
                        try {
                            ApplicationInfo ai = (ApplicationInfo) XposedHelpers.getObjectField(appLoadedApk, "mApplicationInfo");
                            if (ai != null && ai.appComponentFactory != null) {
                                factoryClass = appLoadedApk.getClassLoader().loadClass(ai.appComponentFactory);
                            }
                        } catch (Throwable ignored) {}
                    }

                    if (factoryClass != null && factoryClass != AppComponentFactory.class) {
                        try {
                            Method m = factoryClass.getMethod("instantiateProvider", ClassLoader.class, String.class);
                            if (m.getDeclaringClass() != AppComponentFactory.class) {
                                XposedBridge.hookMethod(m, providerHook);
                                Log.i(TAG, "Hooked custom AppComponentFactory for DocumentsProvider: " + factoryClass.getName());
                            }
                        } catch (Throwable ignored) {}
                        try {
                            Method ms = factoryClass.getMethod("instantiateService", ClassLoader.class, String.class, Intent.class);
                            if (ms.getDeclaringClass() != AppComponentFactory.class) {
                                XposedBridge.hookMethod(ms, serviceHook);
                                Log.i(TAG, "Hooked custom AppComponentFactory for DummyAccessibilityService: " + factoryClass.getName());
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Failed to hook AppComponentFactory for components", t);
            }

            // 2. Splice filtering bridge ClassLoader into all relevant classloaders
            ClassLoader appClassLoader = appLoadedApk != null ? appLoadedApk.getClassLoader() : null;
            bridgeClassLoader(appClassLoader, loaderClassLoader);
            if (stubLoadedApk != null && stubLoadedApk.getClassLoader() != null) {
                bridgeClassLoader(stubLoadedApk.getClassLoader(), loaderClassLoader);
            }
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            if (contextClassLoader != null && contextClassLoader != appClassLoader) {
                bridgeClassLoader(contextClassLoader, loaderClassLoader);
            }
            Log.i(TAG, "Documents provider & Dummy accessibility service: bridged into app class loaders");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to expose the components to the app class loader", t);
        }
    }

    private static class DocumentsProviderBridgeClassLoader extends ClassLoader {
        private final ClassLoader loaderClassLoader;

        DocumentsProviderBridgeClassLoader(ClassLoader parent, ClassLoader loaderClassLoader) {
            super(parent);
            this.loaderClassLoader = loaderClassLoader;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (DOCUMENTS_PROVIDER_CLASS.equals(name) || DUMMY_ACCESSIBILITY_SERVICE_CLASS.equals(name)) {
                return loaderClassLoader.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (DOCUMENTS_PROVIDER_CLASS.equals(name) || DUMMY_ACCESSIBILITY_SERVICE_CLASS.equals(name)) {
                return loaderClassLoader.loadClass(name);
            }
            throw new ClassNotFoundException(name);
        }
    }

    private static void bridgeClassLoader(ClassLoader target, ClassLoader loaderClassLoader) {
        if (target == null || target == loaderClassLoader) return;
        try {
            ClassLoader realParent = target.getParent();
            if (realParent instanceof DocumentsProviderBridgeClassLoader) {
                return;
            }
            ClassLoader bridge = new DocumentsProviderBridgeClassLoader(realParent, loaderClassLoader);
            XposedHelpers.setObjectField(target, "parent", bridge);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to bridge ClassLoader: " + target, t);
        }
    }

    /**
     * Loads the modern modules and delivers embed-mode service binders for the already-built target
     * {@code LoadedApk}.
     *
     * <p>The package lifecycle itself is no longer replayed here. {@link #onLoad} registers the target
     * with {@code LoadedApkTracker} ({@code Startup.trackLoadedApk}) so the {@code createAppFactory} and
     * {@code createOrUpdateClassLoaderLocked} hooks {@code bootstrapXposed} installs dispatch
     * {@code onPackageLoaded} (before the app factory {@code <clinit>}), {@code onPackageReady} and the
     * legacy {@code handleLoadPackage} exactly once when {@link #realizeLoadedApk} builds the class
     * loader. Only the resource-directory registration -- normally done by the {@code LoadedApk}
     * constructor hook, which never saw this hand-built instance -- is still performed manually.</p>
     */
    private static void loadModulesAndDeliver(Context context) {
        // Instantiate modern (libxposed) modules; guarded internally so the app-attach hook, were it
        // ever to fire, cannot load a second generation on top.
        try {
            XposedInit.loadModules(activityThread);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load modern modules", t);
        }

        var appInfo = (ApplicationInfo) XposedHelpers.getObjectField(appLoadedApk, "mApplicationInfo");
        var resDir = (String) XposedHelpers.getObjectField(appLoadedApk, "mResDir");
        var packageName = appInfo.packageName;

        // Embed mode only: hand each embedded module its io.github.libxposed.service.IXposedService
        // binder in-process, so a module that reads or writes its config through XposedServiceHelper --
        // rather than through the hook-side XposedInterface -- works even with no companion app. In
        // manager mode this is deliberately skipped: the hook reads through its manager-backed
        // IModuleService (LoadedModule.service) and the companion app is handed the IXposedService by
        // the manager's push, both onto the one manager store. Delivering a host-local IXposedService
        // here as well would let the hook read a store the companion never writes.
        // Pass asBinder() (not the typed Stub) so the module's asInterface builds a marshalling proxy
        // across the class-loader boundary.
        if (!config.optBoolean("useManager")) {
            FrameworkInfo frameworkInfo = new FrameworkInfo(
                    "LSPatch",
                    LSPConfig.instance.VERSION_NAME + " (" + LSPConfig.instance.VERSION_CODE + ")",
                    LSPConfig.instance.VERSION_CODE,
                    IXposedService.PROP_CAP_REMOTE);
            for (String modulePkg : VectorModuleManager.INSTANCE.loadedModulePackages()) {
                try {
                    ClassLoader moduleCl = VectorModuleManager.INSTANCE.getModuleClassLoader(modulePkg);
                    if (moduleCl == null) continue;
                    Class<?> helper = moduleCl.loadClass("io.github.libxposed.service.XposedServiceHelper");
                    if (helper.getClassLoader() == LSPatchXposedService.class.getClassLoader()) {
                        // The module did not bundle the service client, so loadClass fell back to the
                        // framework's own XposedServiceHelper, which carries no module listener. Nothing
                        // to deliver -- a module that uses the service ships its own copy.
                        continue;
                    }
                    var stub = EmbeddedRemoteServices.get(context).xposedService(modulePkg, frameworkInfo, packageName);
                    Method onBinderReceived = helper.getDeclaredMethod("onBinderReceived", IBinder.class);
                    onBinderReceived.setAccessible(true);
                    onBinderReceived.invoke(null, stub.asBinder());
                    Log.i(TAG, "Delivered XposedService to " + modulePkg);
                } catch (ClassNotFoundException e) {
                    // Module does not use the libxposed service API; nothing to deliver.
                } catch (Throwable t) {
                    Log.w(TAG, "XposedService delivery failed for " + modulePkg, t);
                }
            }
        }

        // Armed before the class loader for the same reason: the app's GMS client may already run from that
        // initializer.
        var gmsReplacementPackage = config.optString("gmsReplacementPackage", null);
        if (gmsReplacementPackage != null && !gmsReplacementPackage.isEmpty()) {
            GmsRedirector.activate(context, gmsReplacementPackage);
        } else if (config.optBoolean("useMicroG")) {
            String vendor = config.optString("microGVendor", "app.morphe").trim();
            if (vendor.isEmpty()) vendor = "app.morphe";
            GmsRedirector.activate(context, vendor + ".android.gms");
        }
        if (GmsRedirector.getTargetGms() != null) {
            MicroGAuthHooks.install(context, GmsRedirector.getTargetGms());
        }

        boolean srEnabled = config.optBoolean("storageRedirectEnabled", false);
        JSONObject effectiveSrConfig = config;
        if (activeFeatures != null && activeFeatures.hasAnyStorageOverride()) {
            if (activeFeatures.storageRedirectEnabled != null) {
                srEnabled = activeFeatures.storageRedirectEnabled;
            } else if (FeatureConfig.nonEmpty(activeFeatures.containerPath)) {
                // Explicitly setting a dynamic containerPath implies enabling redirection
                // even when the APK's baked-in config.json had storageRedirectEnabled=false.
                srEnabled = true;
            }
            if (srEnabled) {
                try {
                    effectiveSrConfig = new JSONObject(config.toString());
                    effectiveSrConfig.put("storageRedirectEnabled", true);
                    if (activeFeatures.storageSpoofing != null) {
                        effectiveSrConfig.put("storageSpoofing", activeFeatures.storageSpoofing);
                    }
                    if (FeatureConfig.nonEmpty(activeFeatures.containerPath)) {
                        effectiveSrConfig.put("containerPath", activeFeatures.containerPath.trim());
                    }
                    if (activeFeatures.redirectInternal != null) {
                        effectiveSrConfig.put("redirectInternal", activeFeatures.redirectInternal);
                    }
                    if (activeFeatures.redirectExternal != null) {
                        effectiveSrConfig.put("redirectExternal", activeFeatures.redirectExternal);
                    }
                    if (activeFeatures.redirectDatabases != null) {
                        effectiveSrConfig.put("redirectDatabases", activeFeatures.redirectDatabases);
                    }
                    if (activeFeatures.redirectPreferences != null) {
                        effectiveSrConfig.put("redirectPreferences", activeFeatures.redirectPreferences);
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (srEnabled) {
            try {
                StorageRedirector.activate(context, effectiveSrConfig);
                SelfTestReporter.markStageOk("storageRedirect", "Activated");
            } catch (Throwable t) {
                SelfTestReporter.recordError("storageRedirect", t);
                Log.e(TAG, "StorageRedirector.activate failed", t);
            }
        }
        if (activeFeatures != null) {
            StorageRedirector.applyNativeFeatures(context, effectiveSrConfig, activeFeatures);
        }

        // Register the resource directory for legacy resource hooking. The LoadedApk constructor hook
        // normally does this, but the target's LoadedApk was hand-built before that hook existed.
        // Guarded on its own: registering the res dir loads XResources, whose runtime superclass may be
        // unavailable, and that must not stop the rest of bootstrap. The package lifecycle callbacks
        // (onPackageLoaded/onPackageReady/handleLoadPackage) are dispatched by the LoadedApk hooks when
        // realizeLoadedApk() builds the class loader -- see onLoad and loadModulesAndDeliver's javadoc.
        LegacyFrameworkDelegate delegate = VectorBootstrap.INSTANCE.getDelegate();
        if (delegate != null) {
            try {
                if (!delegate.isResourceHookingDisabled()) {
                    delegate.setPackageNameForResDir(packageName, resDir);
                }
            } catch (Throwable t) {
                // Resource hooking needs XResources, whose runtime superclass is provided by a dummy
                // class loader inserted as the framework loader's parent. On this device that parent
                // satisfies a plain loadClass, but not the superclass resolution ART performs while
                // defining XResources, so XResources fails to link. Method hooking does not touch this
                // path, so it is only warned about; see the project notes for the open investigation.
                Log.w(TAG, "setPackageNameForResDir failed; legacy resource hooking is unavailable", t);
            }
        }
    }

    private static Context createLoadedApkWithContext() {
        try {
            var mBoundApplication = XposedHelpers.getObjectField(activityThread, "mBoundApplication");

            stubLoadedApk = (LoadedApk) XposedHelpers.getObjectField(mBoundApplication, "info");
            var appInfo = (ApplicationInfo) XposedHelpers.getObjectField(mBoundApplication, "appInfo");
            var compatInfo = (CompatibilityInfo) XposedHelpers.getObjectField(mBoundApplication, "compatInfo");
            var baseClassLoader = stubLoadedApk.getClassLoader();

            try (var is = baseClassLoader.getResourceAsStream(CONFIG_ASSET_PATH)) {
                BufferedReader streamReader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                config = new JSONObject(streamReader.lines().collect(Collectors.joining()));
            } catch (Throwable e) {
                Log.e(TAG, "Failed to parse config file", e);
                return null;
            }
            Log.i(TAG, "Use manager: " + config.optBoolean("useManager"));
            Log.i(TAG, "Signature bypass level: " + config.optInt("sigBypassLevel"));

            Path originPath = Paths.get(appInfo.dataDir, "cache/lspatch/origin/");
            Path cacheApkPath = null;
            try (ZipFile sourceFile = new ZipFile(appInfo.sourceDir)) {
                var entry = sourceFile.getEntry(ORIGINAL_APK_ASSET_PATH);
                if (entry != null) {
                    cacheApkPath = originPath.resolve(entry.getCrc() + ".apk");
                }
            }

            if (cacheApkPath != null) {
                appInfo.sourceDir = cacheApkPath.toString();
                appInfo.publicSourceDir = cacheApkPath.toString();

                if (!Files.exists(cacheApkPath)) {
                    Log.i(TAG, "Extract original apk");
                    FileUtils.deleteFolderIfExists(originPath);
                    Files.createDirectories(originPath);
                    try (InputStream is = baseClassLoader.getResourceAsStream(ORIGINAL_APK_ASSET_PATH)) {
                        Files.copy(is, cacheApkPath);
                    }
                }
                cacheApkPath.toFile().setWritable(false);
            } else {
                Log.i(TAG, "Running directly from installed apk (zero-bloat mode)");
            }

            // The patched manifest names the metaloader stub as the AppComponentFactory, so appInfo has
            // to be pointed back at whatever the original declared -- and at nothing when it declared
            // none, since the stub class is absent from the original apk. A packed app may in turn name
            // a factory it does not actually ship, which is dropped the same way.
            Path apkToCheck = cacheApkPath != null ? cacheApkPath : Paths.get(appInfo.sourceDir);
            var originalFactory = config.has("appComponentFactory") ? config.optString("appComponentFactory") : null;
            if (originalFactory != null
                    && (originalFactory.isEmpty() || originalFactory.contains("LSPAppComponentFactoryStub"))) {
                originalFactory = null;
            }
            if (originalFactory != null && !originalApkHasClass(apkToCheck, originalFactory)) {
                Log.w(TAG, "Original AppComponentFactory not found: " + originalFactory);
                originalFactory = null;
            }
            appInfo.appComponentFactory = originalFactory;

            @SuppressWarnings("unchecked")
            var mPackages = (Map<String, WeakReference<LoadedApk>>) XposedHelpers.getObjectField(activityThread, "mPackages");
            mPackages.remove(appInfo.packageName);
            appLoadedApk = activityThread.getPackageInfoNoCheck(appInfo, compatInfo);
            mPackages.put(appInfo.packageName, new WeakReference<>(appLoadedApk));
            XposedHelpers.setObjectField(mBoundApplication, "info", appLoadedApk);
            // The class loader is deliberately NOT built here. Building it runs the app's
            // AppComponentFactory <clinit>, which a packed app can turn into a native anti-tamper gate;
            // it must not run until the LoadedApk hooks, modules and signature bypass are armed. onLoad
            // arms them and then calls realizeLoadedApk().
            Log.i(TAG, "hooked app initialized: " + appLoadedApk);

            return (Context) XposedHelpers.callStaticMethod(
                    Class.forName("android.app.ContextImpl"), "createAppContext", activityThread, stubLoadedApk);
        } catch (Throwable e) {
            Log.e(TAG, "createLoadedApk", e);
            return null;
        }
    }

    /**
     * Whether the original apk contains a class its manifest declares.
     *
     * The probe has to run against the original apk rather than the outer one: unless the patch injected
     * the dex, the outer apk carries only the metaloader stub, so its class loader can never resolve a
     * class belonging to the app itself and would report every declaration as missing.
     *
     * A throwaway loader is used so that the app's own stays unbuilt. {@code loadClass} resolves a class
     * without running its static initializer, so a factory whose {@code <clinit>} is an anti-tamper gate
     * still runs no earlier than {@link #realizeLoadedApk()}.
     */
    private static boolean originalApkHasClass(Path apkPath, String className) {
        try {
            new PathClassLoader(apkPath.toString(), ClassLoader.getSystemClassLoader()).loadClass(className);
            return true;
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "AppComponentFactory probe failed: " + className, t);
            return false;
        }
    }

    /**
     * Builds the target app's class loader, now that the LoadedApk hooks, modules and signature bypass
     * are armed. This is the point where the app's {@code AppComponentFactory} is instantiated and its
     * {@code <clinit>} runs; the {@code createAppFactory} hook fires {@code onPackageLoaded} immediately
     * before that, and the {@code createOrUpdateClassLoaderLocked} hook fires {@code onPackageReady} and
     * the legacy {@code handleLoadPackage} on return. It then repoints any ActivityClientRecord still
     * holding the stub LoadedApk at the real one.
     */
    private static void realizeLoadedApk() {
        appLoadedApk.getClassLoader();

        var activityClientRecordClass = XposedHelpers.findClass(
                "android.app.ActivityThread$ActivityClientRecord", ActivityThread.class.getClassLoader());
        var fixActivityClientRecord = (BiConsumer<Object, Object>) (k, v) -> {
            if (activityClientRecordClass.isInstance(v)) {
                var pkgInfo = XposedHelpers.getObjectField(v, "packageInfo");
                if (pkgInfo == stubLoadedApk) {
                    Log.d(TAG, "fix loadedapk from ActivityClientRecord");
                    XposedHelpers.setObjectField(v, "packageInfo", appLoadedApk);
                }
            }
        };
        var mActivities = (Map<?, ?>) XposedHelpers.getObjectField(activityThread, "mActivities");
        mActivities.forEach(fixActivityClientRecord);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                var mLaunchingActivities =
                        (Map<?, ?>) XposedHelpers.getObjectField(activityThread, "mLaunchingActivities");
                mLaunchingActivities.forEach(fixActivityClientRecord);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void disableProfile(Context context) {
        final ArrayList<String> codePaths = new ArrayList<>();
        var appInfo = context.getApplicationInfo();
        var pkgName = context.getPackageName();
        if (appInfo == null) return;
        if ((appInfo.flags & ApplicationInfo.FLAG_HAS_CODE) != 0) {
            codePaths.add(appInfo.sourceDir);
        }
        if (appInfo.splitSourceDirs != null) {
            Collections.addAll(codePaths, appInfo.splitSourceDirs);
        }

        if (codePaths.isEmpty()) {
            // If there are no code paths there's no need to setup a profile file and register with
            // the runtime,
            return;
        }

        // AOSP's Environment.getDataProfilesDePackageDirectory(userId, pkg); the HiddenApiBridge no
        // longer exposes it, and the path has been stable for many releases.
        var profileDir = new File("/data/misc/profiles/cur/" + (appInfo.uid / PER_USER_RANGE) + "/" + pkgName);

        var attrs = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("r--------"));

        for (int i = codePaths.size() - 1; i >= 0; i--) {
            String splitName = i == 0 ? null : appInfo.splitNames[i - 1];
            File curProfileFile = new File(profileDir, splitName == null ? "primary.prof" : splitName + ".split.prof")
                    .getAbsoluteFile();
            Log.d(TAG, "Processing " + curProfileFile.getAbsolutePath());
            try {
                if (!curProfileFile.exists()) {
                    Files.createFile(curProfileFile.toPath(), attrs);
                    continue;
                }
                if (!curProfileFile.canWrite() && Files.size(curProfileFile.toPath()) == 0) {
                    Log.d(TAG, "Skip profile " + curProfileFile.getAbsolutePath());
                    continue;
                }
                if (curProfileFile.exists() && !curProfileFile.delete()) {
                    try (var writer = new FileOutputStream(curProfileFile)) {
                        Log.d(TAG, "Failed to delete, try to clear content " + curProfileFile.getAbsolutePath());
                    } catch (Throwable e) {
                        Log.e(TAG, "Failed to delete and clear profile file " + curProfileFile.getAbsolutePath(), e);
                    }
                    Os.chmod(curProfileFile.getAbsolutePath(), 00400);
                }
            } catch (Throwable e) {
                Log.e(TAG, "Failed to disable profile file " + curProfileFile.getAbsolutePath(), e);
            }
        }
    }

    private static void switchAllClassLoader() {
        var fields = LoadedApk.class.getDeclaredFields();
        for (Field field : fields) {
            if (field.getType() == ClassLoader.class) {
                var obj = XposedHelpers.getObjectField(appLoadedApk, field.getName());
                XposedHelpers.setObjectField(stubLoadedApk, field.getName(), obj);
            }
        }
    }
}

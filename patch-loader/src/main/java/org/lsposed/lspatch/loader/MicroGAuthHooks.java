package org.lsposed.lspatch.loader;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AuthenticatorDescription;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.credentials.Credential;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialResponse;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.util.Log;

import org.lsposed.lspatch.share.Constants;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Runtime Google Sign-In & Account hooks for MicroG / GMS replacements (inspired by MicroGLogin).
 *
 * 1. Maps AccountManager.getAuthToken / blockingGetAuthToken requests for "com.google" to the
 *    replacement GmsCore's registered authenticator account type (e.g. "app.revanced").
 * 2. Restricts CHOOSE_ACCOUNT intents to the replacement's account type and restores "com.google"
 *    in Activity.dispatchActivityResult.
 * 3. Rewrites Google ID credential type strings and converts MicroG's Bundle credential responses
 *    to Android 14+ framework GetCredentialResponse / GetCredentialException objects.
 */
public final class MicroGAuthHooks {

    private static final String TAG = "LSPatch-MicroGAuth";
    private static final String GOOGLE_ACCOUNT_TYPE = "com.google";
    private static final String EXTRA_ALLOWABLE_ACCOUNT_TYPES = "allowableAccountTypes";
    private static final String EXTRA_ALLOWABLE_ACCOUNTS = "allowableAccounts";
    private static final String EXTRA_SELECTED_ACCOUNT = "selectedAccount";

    private static final String GOOGLE_ID_TOKEN_CREDENTIAL =
            "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
    private static final String EXTRA_GET_RESPONSE =
            "android.service.credentials.extra.GET_CREDENTIAL_RESPONSE";
    private static final String EXTRA_GET_EXCEPTION =
            "android.service.credentials.extra.GET_CREDENTIAL_EXCEPTION";
    private static final String PROVIDER_CREDENTIAL_TYPE =
            "androidx.credentials.provider.extra.EXTRA_CREDENTIAL_TYPE";
    private static final String PROVIDER_CREDENTIAL_DATA =
            "androidx.credentials.provider.extra.EXTRA_CREDENTIAL_DATA";
    private static final String GOOGLE_ID_PROFILE_PICTURE_URI =
            "com.google.android.libraries.identity.googleid.BUNDLE_KEY_PROFILE_PICTURE_URI";
    private static final String PROVIDER_EXCEPTION_TYPE =
            "androidx.credentials.provider.extra.CREATE_CREDENTIAL_EXCEPTION_TYPE";
    private static final String PROVIDER_EXCEPTION_MESSAGE =
            "androidx.credentials.provider.extra.CREATE_CREDENTIAL_EXCEPTION_MESSAGE";

    private static final String PREFS_SESSION = "lspatch_microg_session";
    private static final String KEY_SAVED_ACCOUNT_NAME = "account_name";

    private static volatile Context appContext;
    private static volatile String cachedTargetPackage;
    private static volatile String cachedAccountType;
    private static volatile boolean justSignedOut = false;
    private static boolean authHooksInstalled = false;
    private static boolean credentialHooksInstalled = false;
    private static final ConcurrentHashMap<Integer, String> pendingPickerCodes = new ConcurrentHashMap<>();

    private static Field intentExtrasField;
    static {
        try {
            intentExtrasField = Intent.class.getDeclaredField("mExtras");
            intentExtrasField.setAccessible(true);
        } catch (Throwable ignored) {}
    }

    private MicroGAuthHooks() {}

    public static synchronized void install(Context context, String targetGms) {
        if (authHooksInstalled || targetGms == null || targetGms.isEmpty()) return;
        appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        cachedTargetPackage = targetGms;
        authHooksInstalled = true;

        hookAccountManager();
        hookAccountPicker();
        Log.i(TAG, "Installed AccountManager & AccountPicker hooks for " + targetGms);
    }

    public static synchronized void installCredentialHooks(ClassLoader appClassLoader, String targetGms) {
        if (credentialHooksInstalled || appClassLoader == null || targetGms == null) return;
        hookSignOutClear(appClassLoader);
        String vendor = Constants.gmsReplacementVendor(targetGms);
        if (vendor == null) return;

        Class<?> reqClass;
        try {
            reqClass = appClassLoader.loadClass("com.google.android.gms.identitycredentials.GetCredentialRequest");
        } catch (ClassNotFoundException e) {
            return;
        }
        credentialHooksInstalled = true;
        final String targetCredType = vendor + ".android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";

        try {
            XposedBridge.hookAllConstructors(reqClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    rewriteObjectTree(param.thisObject, GOOGLE_ID_TOKEN_CREDENTIAL, targetCredType, appClassLoader);
                }
            });
            Method sendMethod = ResultReceiver.class.getDeclaredMethod("send", int.class, Bundle.class);
            XposedBridge.hookMethod(sendMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Bundle data = (Bundle) param.args[1];
                    if (data != null) {
                        rewriteObjectTree(data, targetCredType, GOOGLE_ID_TOKEN_CREDENTIAL, appClassLoader);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            convertCredentialResults(data);
                        }
                    }
                }
            });
            Log.i(TAG, "Installed CredentialType hooks for " + targetGms);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to install CredentialType hooks", t);
        }
    }

    private static String resolveTargetAccountType(AccountManager am) {
        String existing = cachedAccountType;
        if (existing != null) return existing;
        String target = cachedTargetPackage;
        if (am == null || target == null) return null;
        try {
            for (AuthenticatorDescription desc : am.getAuthenticatorTypes()) {
                if (target.equals(desc.packageName)) {
                    cachedAccountType = desc.type;
                    return desc.type;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to resolve authenticator type for " + target, t);
        }
        return null;
    }

    private static void hookAccountManager() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0) return;
                if (!(param.args[0] instanceof Account)) return;
                Account account = (Account) param.args[0];
                if (!GOOGLE_ACCOUNT_TYPE.equals(account.type)) return;
                String targetType = resolveTargetAccountType((AccountManager) param.thisObject);
                if (targetType == null || targetType.equals(account.type)) return;
                param.args[0] = new Account(account.name, targetType);
            }
        };
        for (String name : new String[]{"getAuthToken", "blockingGetAuthToken"}) {
            try {
                XposedBridge.hookAllMethods(AccountManager.class, name, hook);
            } catch (Throwable t) {
                Log.w(TAG, "Failed to hook AccountManager." + name, t);
            }
        }
    }

    private static void hookAccountPicker() {
        try {
            for (Method m : Instrumentation.class.getDeclaredMethods()) {
                if (!"execStartActivity".equals(m.getName()) || Modifier.isAbstract(m.getModifiers())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null) return;
                        int intentIdx = -1;
                        for (int i = 0; i < param.args.length; i++) {
                            if (param.args[i] instanceof Intent) {
                                intentIdx = i;
                                break;
                            }
                        }
                        if (intentIdx < 0) return;
                        Intent intent = (Intent) param.args[intentIdx];
                        if (!GmsRedirector.isChooseAccountAction(intent.getAction())) return;
                        Context context = param.args[0] instanceof Context ? (Context) param.args[0] : null;
                        if (context == null) return;
                        String targetType = resolveTargetAccountType(AccountManager.get(context));
                        if (targetType == null) return;

                        restrictPickerIntent(intent, targetType);
                        int reqCode = (intentIdx + 1 < param.args.length && param.args[intentIdx + 1] instanceof Integer)
                                ? (Integer) param.args[intentIdx + 1]
                                : -1;
                        Activity targetActivity = findTargetActivity(param.args, context);
                        if (!justSignedOut && reqCode >= 0 && targetActivity != null) {
                            String savedName = getSavedAccountName(context, targetType);
                            if (savedName != null) {
                                Log.i(TAG, "Auto-selecting remembered account for CHOOSE_ACCOUNT: " + savedName);
                                Intent resultIntent = new Intent();
                                resultIntent.putExtra(AccountManager.KEY_ACCOUNT_NAME, savedName);
                                resultIntent.putExtra(AccountManager.KEY_ACCOUNT_TYPE, GOOGLE_ACCOUNT_TYPE);
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    try {
                                        XposedHelpers.callMethod(
                                                targetActivity,
                                                "onActivityResult",
                                                reqCode,
                                                Activity.RESULT_OK,
                                                resultIntent
                                        );
                                    } catch (Throwable t) {
                                        Log.w(TAG, "Failed to deliver cached CHOOSE_ACCOUNT result", t);
                                    }
                                });
                                param.setResult(null);
                                return;
                            }
                        }
                        if (reqCode >= 0) {
                            pendingPickerCodes.put(reqCode, targetType);
                        }
                    }
                });
            }

            XposedBridge.hookAllMethods(Activity.class, "dispatchActivityResult", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 4) return;
                    if (!(param.args[1] instanceof Integer)) return;
                    String targetType = pendingPickerCodes.remove((Integer) param.args[1]);
                    if (targetType == null || !(param.args[3] instanceof Intent)) return;
                    Intent data = (Intent) param.args[3];
                    if (targetType.equals(data.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE))) {
                        data.putExtra(AccountManager.KEY_ACCOUNT_TYPE, GOOGLE_ACCOUNT_TYPE);
                    }
                    int resultCode = (param.args[2] instanceof Integer) ? (Integer) param.args[2] : Activity.RESULT_CANCELED;
                    if (resultCode == Activity.RESULT_OK) {
                        String chosenName = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
                        if (chosenName != null && !chosenName.isEmpty() && param.thisObject instanceof Context) {
                            saveAccountName((Context) param.thisObject, chosenName);
                            justSignedOut = false;
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "Failed to install AccountPicker hooks", t);
        }
    }

    private static Activity findTargetActivity(Object[] args, Context fallback) {
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof Activity) return (Activity) arg;
            }
        }
        return fallback instanceof Activity ? (Activity) fallback : null;
    }

    private static String getSavedAccountName(Context context, String targetType) {
        if (context == null || targetType == null) return null;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_SESSION, Context.MODE_PRIVATE);
            String saved = prefs.getString(KEY_SAVED_ACCOUNT_NAME, null);
            if (saved == null || saved.isEmpty()) return null;
            Account[] accounts = AccountManager.get(context).getAccountsByType(targetType);
            for (Account a : accounts) {
                if (saved.equals(a.name)) return saved;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void saveAccountName(Context context, String accountName) {
        if (context == null || accountName == null || accountName.isEmpty()) return;
        try {
            context.getSharedPreferences(PREFS_SESSION, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SAVED_ACCOUNT_NAME, accountName)
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static void clearSavedAccount(Context context) {
        justSignedOut = true;
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS_SESSION, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_SAVED_ACCOUNT_NAME)
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static void hookSignOutClear(ClassLoader cl) {
        try {
            Class<?> signInClient = XposedHelpers.findClassIfExists(
                    "com.google.android.gms.auth.api.signin.GoogleSignInClient", cl);
            if (signInClient == null) return;
            XC_MethodHook clearHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    clearSavedAccount(appContext);
                }
            };
            XposedBridge.hookAllMethods(signInClient, "signOut", clearHook);
            XposedBridge.hookAllMethods(signInClient, "revokeAccess", clearHook);
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static void restrictPickerIntent(Intent intent, String targetType) {
        String[] origTypes = intent.getStringArrayExtra(EXTRA_ALLOWABLE_ACCOUNT_TYPES);
        Set<String> mapped = new LinkedHashSet<>();
        if (origTypes == null) {
            mapped.add(targetType);
        } else {
            for (String t : origTypes) {
                mapped.add(GOOGLE_ACCOUNT_TYPE.equals(t) ? targetType : t);
            }
        }
        intent.putExtra(EXTRA_ALLOWABLE_ACCOUNT_TYPES, mapped.toArray(new String[0]));

        ArrayList<Account> accounts = intent.getParcelableArrayListExtra(EXTRA_ALLOWABLE_ACCOUNTS);
        if (accounts != null) {
            ArrayList<Account> replaced = new ArrayList<>(accounts.size());
            for (Account a : accounts) {
                replaced.add(GOOGLE_ACCOUNT_TYPE.equals(a.type) ? new Account(a.name, targetType) : a);
            }
            intent.putParcelableArrayListExtra(EXTRA_ALLOWABLE_ACCOUNTS, replaced);
        }

        Account selected = intent.getParcelableExtra(EXTRA_SELECTED_ACCOUNT);
        if (selected != null && GOOGLE_ACCOUNT_TYPE.equals(selected.type)) {
            intent.putExtra(EXTRA_SELECTED_ACCOUNT, new Account(selected.name, targetType));
        }
    }

    private static void convertCredentialResults(Bundle data) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return;
        for (String key : data.keySet()) {
            Object val = data.get(key);
            if (!(val instanceof Intent)) continue;
            Bundle extras = null;
            try {
                extras = intentExtrasField != null ? (Bundle) intentExtrasField.get(val) : ((Intent) val).getExtras();
            } catch (Throwable ignored) {}
            if (extras == null) continue;

            Object respObj = extras.get(EXTRA_GET_RESPONSE);
            if (respObj instanceof Bundle) {
                Bundle resp = (Bundle) respObj;
                String type = resp.getString(PROVIDER_CREDENTIAL_TYPE);
                if (type != null) {
                    Bundle credData = resp.getBundle(PROVIDER_CREDENTIAL_DATA);
                    if (credData == null) credData = new Bundle();
                    String pic = credData.getString(GOOGLE_ID_PROFILE_PICTURE_URI);
                    if (pic != null) {
                        credData.putParcelable(GOOGLE_ID_PROFILE_PICTURE_URI, Uri.parse(pic));
                    }
                    extras.putParcelable(EXTRA_GET_RESPONSE, new GetCredentialResponse(new Credential(type, credData)));
                }
            }

            Object errObj = extras.get(EXTRA_GET_EXCEPTION);
            if (errObj instanceof Bundle) {
                Bundle err = (Bundle) errObj;
                String type = err.getString(PROVIDER_EXCEPTION_TYPE);
                if (type != null) {
                    extras.putSerializable(EXTRA_GET_EXCEPTION, new GetCredentialException(type, err.getString(PROVIDER_EXCEPTION_MESSAGE)));
                }
            }
        }
    }

    private static void rewriteObjectTree(Object root, String from, String to, ClassLoader cl) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        visit(root, from, to, cl, seen, 0);
    }

    private static void visit(Object o, String from, String to, ClassLoader cl, Set<Object> seen, int depth) {
        if (o == null || depth > 5 || !seen.add(o)) return;
        if (o instanceof Bundle) {
            Bundle b = (Bundle) o;
            for (String key : new ArrayList<>(b.keySet())) {
                Object v = b.get(key);
                if (from.equals(v)) {
                    b.putString(key, to);
                } else {
                    visit(v, from, to, cl, seen, depth + 1);
                }
            }
        } else if (o instanceof Intent) {
            try {
                Object extras = intentExtrasField != null ? intentExtrasField.get(o) : ((Intent) o).getExtras();
                visit(extras, from, to, cl, seen, depth + 1);
            } catch (Throwable ignored) {}
        } else if (o instanceof List<?>) {
            for (Object item : (List<?>) o) {
                visit(item, from, to, cl, seen, depth + 1);
            }
        } else {
            Class<?> cls = o.getClass();
            while (cls != null && cls.getClassLoader() == cl) {
                for (Field f : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(o);
                        if (from.equals(v)) {
                            f.set(o, to);
                        } else {
                            visit(v, from, to, cl, seen, depth + 1);
                        }
                    } catch (Throwable ignored) {}
                }
                cls = cls.getSuperclass();
            }
        }
    }
}

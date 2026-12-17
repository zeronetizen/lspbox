package com.lspbox.credmodule;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.FileWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.Executor;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Handles credential create/get requests inside the target app
 * process, for environments where a system credential provider
 * cannot be registered or selected. Shows a confirmation dialog
 * and completes the request locally with standard response JSON.
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "LSPBoxCred";

    static void log(String message) {
        Log.i(TAG, message);
        try (FileWriter w = new FileWriter("/sdcard/lspbox/log.txt",
                true)) {
            w.write("CRED " + message + "\n");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp)
            throws Throwable {
        ClassLoader cl = lp.classLoader;
        int installed = 0;
        try {
            Class<?> manager = Class.forName(
                    "androidx.credentials.CredentialManager", false, cl);
            for (Method m : manager.getDeclaredMethods()) {
                String name = m.getName();
                if (name.equals("createCredentialAsync")) {
                    XposedBridge.hookMethod(m, new CreateHandler(cl));
                    installed++;
                } else if (name.equals("getCredentialAsync")) {
                    XposedBridge.hookMethod(m, new GetHandler(cl));
                    installed++;
                }
            }
        } catch (Throwable t) {
            log("no androidx credential manager in " + lp.packageName);
        }
        try {
            Class<?> platform = Class.forName(
                    "android.credentials.CredentialManager", false, cl);
            for (Method m : platform.getDeclaredMethods()) {
                String name = m.getName();
                if (name.equals("createCredential")) {
                    XposedBridge.hookMethod(m,
                            new PlatformCreateHandler(cl));
                    installed++;
                } else if (name.equals("getCredential")) {
                    XposedBridge.hookMethod(m,
                            new PlatformGetHandler(cl));
                    installed++;
                }
            }
        } catch (Throwable t) {
            log("no platform credential manager in " + lp.packageName);
        }
        log("installed in " + lp.packageName + " handlers=" + installed);
    }

    private static String findJson(Object request) {
        if (request == null) return null;
        Class<?> c = request.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(request);
                    if (v instanceof String
                            && ((String) v).trim().startsWith("{")) {
                        return (String) v;
                    }
                    if (v instanceof android.os.Bundle) {
                        android.os.Bundle bundle = (android.os.Bundle) v;
                        for (String key : bundle.keySet()) {
                            Object item = bundle.get(key);
                            if (item instanceof String
                                    && ((String) item).trim()
                                            .startsWith("{")) {
                                return (String) item;
                            }
                            if (item instanceof android.os.Bundle) {
                                String json = findJson(item);
                                if (json != null) return json;
                            }
                        }
                    }
                    if (v instanceof List) {
                        for (Object item : (List<?>) v) {
                            String json = findJson(item);
                            if (json != null) return json;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static String origin(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(
                    ctx.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            Signature sig = pi.signingInfo.getApkContentsSigners()[0];
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(sig.toByteArray());
            return "android:apk-key-hash:" + Base64.encodeToString(
                    hash, Base64.URL_SAFE | Base64.NO_PADDING
                            | Base64.NO_WRAP);
        } catch (Throwable t) {
            return "android:apk-key-hash:unknown";
        }
    }

    private static void deliver(Object callback, Object executor,
                                Object response, Throwable error) {
        Runnable task = () -> {
            try {
                if (error == null) {
                    Method onResult = findMethod(callback.getClass(),
                            "onResult", 1);
                    onResult.setAccessible(true);
                    onResult.invoke(callback, response);
                } else {
                    Method onError = findMethod(callback.getClass(),
                            "onError", 1);
                    onError.setAccessible(true);
                    onError.invoke(callback, error);
                }
            } catch (Throwable t) {
                log("deliver failed: " + t);
            }
        };
        if (executor instanceof Executor) {
            ((Executor) executor).execute(task);
        } else {
            task.run();
        }
    }

    private static Method findMethod(Class<?> c, String name, int argc) {
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name)
                        && m.getParameterCount() == argc) {
                    return m;
                }
            }
            for (Class<?> iface : c.getInterfaces()) {
                Method m = findMethod(iface, name, argc);
                if (m != null) return m;
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Throwable makeError(ClassLoader cl, boolean create,
                                    String message) {
        return makeError(cl, create, message, false);
    }

    private static Throwable makeError(ClassLoader cl, boolean create,
                                    String message, boolean platform) {
        if (platform) {
            String[] pnames = create
                    ? new String[]{"android.credentials"
                            + ".CreateCredentialCancellationException",
                            "android.credentials"
                                    + ".CreateCredentialUnknownException"}
                    : new String[]{"android.credentials"
                            + ".GetCredentialCancellationException",
                            "android.credentials"
                                    + ".GetCredentialUnknownException"};
            for (String name : pnames) {
                try {
                    Class<?> c = Class.forName(name, false, cl);
                    try {
                        return (Throwable) c.getConstructor(String.class)
                                .newInstance(message);
                    } catch (Throwable ignored) {
                        return (Throwable) c.getConstructor()
                                .newInstance();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        String[] names = create
                ? new String[]{"androidx.credentials.exceptions"
                        + ".CreateCredentialCancellationException",
                        "androidx.credentials.exceptions"
                                + ".CreateCredentialUnknownException"}
                : new String[]{"androidx.credentials.exceptions"
                        + ".GetCredentialCancellationException",
                        "androidx.credentials.exceptions"
                                + ".GetCredentialUnknownException"};
        for (String name : names) {
            try {
                Class<?> c = Class.forName(name, false, cl);
                try {
                    return (Throwable) c.getConstructor(String.class)
                            .newInstance(message);
                } catch (Throwable ignored) {
                    return (Throwable) c.getConstructor().newInstance();
                }
            } catch (Throwable ignored) {
            }
        }
        return new RuntimeException(message);
    }

    private abstract static class BaseHandler extends XC_MethodHook {
        final ClassLoader cl;
        final boolean create;
        boolean platform;

        BaseHandler(ClassLoader cl, boolean create) {
            this.cl = cl;
            this.create = create;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            Object[] args = param.args;
            Context ctx = null;
            Object request = null;
            Object executor = null;
            Object callback = null;
            for (Object arg : args) {
                if (arg instanceof Context) ctx = (Context) arg;
                else if (arg instanceof Executor) executor = arg;
                else if (arg != null && findMethod(arg.getClass(),
                        "onResult", 1) != null
                        && findMethod(arg.getClass(), "onError", 1)
                                != null) {
                    callback = arg;
                } else if (arg != null) {
                    request = arg;
                }
            }
            if (ctx == null || callback == null) {
                log("unrecognized call shape, passing through");
                return;
            }
            String json = findJson(request);
            log((create ? "create" : "get") + " request in "
                    + ctx.getPackageName() + " json="
                    + (json == null ? "missing" : json.length() + " chars"));
            if (json == null) return;
            param.setResult(null);
            final Context fctx = ctx;
            final Object fexecutor = executor;
            final Object fcallback = callback;
            Runnable confirm = () -> showConfirm(fctx, json,
                    fexecutor, fcallback);
            if (ctx instanceof Activity) {
                new Handler(Looper.getMainLooper()).post(confirm);
            } else {
                complete(fctx, json, fexecutor, fcallback);
            }
        }

        private void showConfirm(Context ctx, String json,
                                 Object executor, Object callback) {
            try {
                new AlertDialog.Builder(ctx)
                        .setTitle(create ? "添加凭证" : "验证凭证")
                        .setMessage("LSPBox 凭证模块将在本机完成"
                                + (create ? "添加" : "验证") + "。")
                        .setPositiveButton("完成", (d, w) ->
                                complete(ctx, json, executor, callback))
                        .setNegativeButton("取消", (d, w) ->
                                deliver(callback, executor, null,
                                        makeError(cl, create,
                                                "cancelled", platform)))
                        .show();
            } catch (Throwable t) {
                log("dialog failed, completing directly: " + t);
                complete(ctx, json, executor, callback);
            }
        }

        private void complete(Context ctx, String json,
                              Object executor, Object callback) {
            new Thread(() -> {
                try {
                    JSONObject options = new JSONObject(json);
                    String responseJson = create
                            ? WebAuthnCore.createEntry(ctx, options,
                                    origin(ctx))
                            : WebAuthnCore.assertEntry(ctx, options,
                                    origin(ctx));
                    Object response;
                    if (platform) {
                        android.os.Bundle bundle =
                                new android.os.Bundle();
                        bundle.putString(create
                                ? "androidx.credentials"
                                        + ".BUNDLE_KEY_REGISTRATION_RESPONSE_JSON"
                                : "androidx.credentials"
                                        + ".BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                                responseJson);
                        if (create) {
                            Class<?> c = Class.forName(
                                    "android.credentials"
                                            + ".CreateCredentialResponse",
                                    false, cl);
                            response = c.getConstructor(
                                    android.os.Bundle.class)
                                    .newInstance(bundle);
                        } else {
                            Class<?> cred = Class.forName(
                                    "android.credentials"
                                            + ".PublicKeyCredential",
                                    false, cl);
                            Object credential = cred.getConstructor(
                                    android.os.Bundle.class)
                                    .newInstance(bundle);
                            Class<?> resp = Class.forName(
                                    "android.credentials"
                                            + ".GetCredentialResponse",
                                    false, cl);
                            Class<?> credBase = Class.forName(
                                    "android.credentials.Credential",
                                    false, cl);
                            response = resp.getConstructor(credBase)
                                    .newInstance(credential);
                        }
                    } else if (create) {
                        Class<?> c = Class.forName(
                                "androidx.credentials"
                                        + ".CreatePublicKeyCredentialResponse",
                                false, cl);
                        response = c.getConstructor(String.class)
                                .newInstance(responseJson);
                    } else {
                        Class<?> cred = Class.forName(
                                "androidx.credentials"
                                        + ".PublicKeyCredential",
                                false, cl);
                        Object credential = cred
                                .getConstructor(String.class)
                                .newInstance(responseJson);
                        Class<?> resp = Class.forName(
                                "androidx.credentials"
                                        + ".GetCredentialResponse",
                                false, cl);
                        Class<?> credBase = Class.forName(
                                "androidx.credentials.Credential",
                                false, cl);
                        response = resp.getConstructor(credBase)
                                .newInstance(credential);
                    }
                    log((create ? "create" : "get") + " completed");
                    deliver(callback, executor, response, null);
                } catch (Throwable t) {
                    log((create ? "create" : "get") + " failed: " + t);
                    deliver(callback, executor, null,
                            makeError(cl, create, String.valueOf(t), platform));
                }
            }).start();
        }
    }

    private static class PlatformCreateHandler extends BaseHandler {
        PlatformCreateHandler(ClassLoader cl) {
            super(cl, true);
            platform = true;
        }
    }

    private static class PlatformGetHandler extends BaseHandler {
        PlatformGetHandler(ClassLoader cl) {
            super(cl, false);
            platform = true;
        }
    }

    private static class CreateHandler extends BaseHandler {
        CreateHandler(ClassLoader cl) {
            super(cl, true);
        }
    }

    private static class GetHandler extends BaseHandler {
        GetHandler(ClassLoader cl) {
            super(cl, false);
        }
    }
}

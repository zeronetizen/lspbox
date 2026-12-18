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
    private static final String MODULE_VERSION = "0.12.0";
    private static final java.util.List<Class<?>> shapeResponses =
            new java.util.ArrayList<>();

    static void log(String message) {
        Log.i(TAG, message);
        try (FileWriter w = new FileWriter("/sdcard/lspbox/log.txt",
                true)) {
            w.write("CRED " + message + "\n");
        } catch (Throwable ignored) {
        }
        postLogLine("CRED " + message);
    }

    // If the manager saved a log link to shared storage, post
    // each line there too (batched on a background thread).
    private static final java.util.concurrent.BlockingQueue<String>
            logQueue = new java.util.concurrent.LinkedBlockingQueue<>();
    private static volatile boolean logPosterStarted;

    private static void postLogLine(String line) {
        logQueue.offer(line);
        if (!logPosterStarted) {
            synchronized (MainHook.class) {
                if (!logPosterStarted) {
                    logPosterStarted = true;
                    Thread t = new Thread(MainHook::logPosterLoop);
                    t.setDaemon(true);
                    t.start();
                }
            }
        }
    }

    private static void logPosterLoop() {
        String link = null;
        while (true) {
            try {
                String first = logQueue.take();
                StringBuilder batch = new StringBuilder(first);
                String next;
                while ((next = logQueue.poll()) != null) {
                    batch.append("\n").append(next);
                }
                if (link == null) {
                    try {
                        link = new String(java.nio.file.Files
                                .readAllBytes(new java.io.File(
                                        "/sdcard/lspbox/log-link.txt")
                                        .toPath()),
                                java.nio.charset.StandardCharsets.UTF_8)
                                .trim();
                    } catch (Throwable ignored) {
                        link = "";
                    }
                }
                if (link.isEmpty()) continue;
                java.net.HttpURLConnection conn =
                        (java.net.HttpURLConnection)
                                new java.net.URL(link).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("Content-Type",
                        "text/plain; charset=utf-8");
                try (java.io.OutputStream out =
                        conn.getOutputStream()) {
                    out.write(batch.toString().getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                }
                conn.getResponseCode();
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    // Debug aid: list app files; if the manager left a
    // delete-pattern file, remove matching app files once.
    private static void debugFiles() {
        try {
            Class<?> at = Class.forName(
                    "android.app.ActivityThread");
            Object app = at.getMethod("currentApplication")
                    .invoke(null);
            if (app == null) {
                log("debug files: no application yet");
                new Handler(Looper.getMainLooper())
                        .postDelayed(
                                () -> debugFiles(), 3000);
                return;
            }
            java.io.File dir = ((Context) app).getFilesDir();
            String pattern = null;
            try {
                pattern = new String(
                        java.nio.file.Files.readAllBytes(
                                new java.io.File(
                                        "/sdcard/lspbox/"
                                                + "delete-pattern.txt")
                                        .toPath()),
                        java.nio.charset.StandardCharsets.UTF_8)
                        .trim();
            } catch (Throwable ignored) {
            }
            java.util.List<java.io.File> all =
                    new java.util.ArrayList<>();
            collectFiles(dir, all, 0);
            for (java.io.File f : all) {
                log("app file " + f.getPath()
                        .substring(dir.getPath().length())
                        + " " + f.length());
                if (pattern != null && !pattern.isEmpty()
                        && f.getName().contains(pattern)) {
                    boolean ok = f.delete();
                    log("app file deleted " + f.getName()
                            + " " + ok);
                }
            }
            if (pattern != null && !pattern.isEmpty()) {
                new java.io.File("/sdcard/lspbox/"
                        + "delete-pattern.txt").delete();
            }
        } catch (Throwable t) {
            log("debug files failed: " + t);
        }
    }

    private static void collectFiles(java.io.File dir,
            java.util.List<java.io.File> out, int depth) {
        if (depth > 3) return;
        java.io.File[] files = dir.listFiles();
        if (files == null) return;
        for (java.io.File f : files) {
            out.add(f);
            if (f.isDirectory()) {
                collectFiles(f, out, depth + 1);
            }
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp)
            throws Throwable {
        log("module " + MODULE_VERSION + " in " + lp.packageName
                + " process=" + lp.processName
                + " sdk=" + android.os.Build.VERSION.SDK_INT
                + " release=" + android.os.Build.VERSION.RELEASE
                + " model=" + android.os.Build.MODEL
                + " brand=" + android.os.Build.BRAND
                + " device=" + android.os.Build.DEVICE);
        VaultKeyStore.namespace = lp.packageName;
        ClassLoader cl = lp.classLoader;
        debugFiles();
        installAvailabilityAnswers();
        installVaultKeyStore();
        installFeatureAnswers();
        installPromptAnswers();
        installKeyInfoAnswers();
        installCryptoLog();
        selfCheckAvailability();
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
                } else if (name.equals("clearCredentialStateAsync")) {
                    XposedBridge.hookMethod(m, new ClearHandler());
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
                } else if (name.equals("clearCredentialState")) {
                    XposedBridge.hookMethod(m, new ClearHandler());
                    installed++;
                }
            }
        } catch (Throwable t) {
            log("no platform credential manager in " + lp.packageName);
        }
        installed += scanBySignature(lp);
        log("installed in " + lp.packageName + " handlers=" + installed);
    }

    // Apps often pre-check device lock and biometric availability
    // before calling the credential entry; in a container those
    // checks fail and the call never happens. Answer them as
    // available so the request reaches the handler above.
    private void installAvailabilityAnswers() {
        try {
            Class<?> keyguard = Class.forName(
                    "android.app.KeyguardManager");
            for (String name : new String[]{"isDeviceSecure",
                    "isKeyguardSecure", "isDeviceLocked",
                    "isKeyguardLocked"}) {
                try {
                    XposedBridge.hookMethod(
                            keyguard.getDeclaredMethod(name),
                            name.contains("Locked")
                                    ? new FalseAnswer()
                                    : new TrueAnswer());
                    log("availability answer installed: " + name);
                } catch (Throwable t) {
                    log("availability answer failed: " + name
                            + " " + t);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> biometric = Class.forName(
                    "android.hardware.biometrics.BiometricManager");
            for (Method m : biometric.getDeclaredMethods()) {
                if (m.getName().equals("canAuthenticate")) {
                    try {
                        XposedBridge.hookMethod(m, new ZeroAnswer());
                        log("availability answer installed:"
                                + " canAuthenticate/"
                                + m.getParameterTypes().length);
                    } catch (Throwable t) {
                        log("availability answer failed:"
                                + " canAuthenticate " + t);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Method dialogShow = android.app.Dialog.class
                    .getMethod("show");
            XposedBridge.hookMethod(dialogShow, new DialogLogger());
        } catch (Throwable ignored) {
        }
        try {
            Method start = android.app.Activity.class.getMethod(
                    "startActivity", android.content.Intent.class);
            XposedBridge.hookMethod(start, new StartLogger());
            Method startForResult = android.app.Activity.class
                    .getMethod("startActivityForResult",
                            android.content.Intent.class, int.class);
            XposedBridge.hookMethod(startForResult,
                    new StartLogger());
        } catch (Throwable ignored) {
        }
        try {
            Method getInt = android.provider.Settings.Secure.class
                    .getMethod("getInt",
                            android.content.ContentResolver.class,
                            String.class, int.class);
            XposedBridge.hookMethod(getInt, new SecureLogger());
        } catch (Throwable ignored) {
        }
        try {
            Method getService = Context.class.getMethod(
                    "getSystemService", Class.class);
            XposedBridge.hookMethod(getService,
                    new ServiceLogger());
        } catch (Throwable t) {
            log("service logger failed: " + t);
        }
        try {
            Class<?> prefsImpl = Class.forName(
                    "android.app.SharedPreferencesImpl");
            XposedBridge.hookMethod(prefsImpl.getDeclaredMethod(
                    "getBoolean", String.class, boolean.class),
                    new PrefsLogger());
        } catch (Throwable t) {
            log("prefs logger failed: " + t);
        }
        log("availability answers installed");
    }

    // Verify framework-class answers actually fire in this
    // process by calling them ourselves once at load.
    private static void selfCheckAvailability() {
        new Thread(() -> {
            try {
                Thread.sleep(3000);
                Class<?> at = Class.forName(
                        "android.app.ActivityThread");
                Object app = at.getMethod("currentApplication")
                        .invoke(null);
                if (app == null) {
                    log("selfcheck no application");
                    return;
                }
                android.content.Context ctx =
                        (android.content.Context) app;
                android.app.KeyguardManager km =
                        ctx.getSystemService(
                                android.app.KeyguardManager.class);
                log("selfcheck isDeviceSecure="
                        + (km == null ? "null"
                                : km.isDeviceSecure()));
                Object bm = ctx.getSystemService(
                        "biometric");
                if (bm != null) {
                    Object r = bm.getClass().getMethod(
                            "canAuthenticate", int.class)
                            .invoke(bm, 0x800f);
                    log("selfcheck canAuthenticate=" + r);
                } else {
                    log("selfcheck biometric null");
                }
            } catch (Throwable t) {
                log("selfcheck failed: " + t);
            }
        }).start();
    }

    private static void installVaultKeyStore() {
        try {
            java.security.Security.insertProviderAt(
                    VaultKeyStore.provider(), 1);
            Method ks1 = java.security.KeyStore.class.getMethod(
                    "getInstance", String.class);
            XposedBridge.hookMethod(ks1, new VaultRedirect());
            Method ks2 = java.security.KeyStore.class.getMethod(
                    "getInstance", String.class, String.class);
            XposedBridge.hookMethod(ks2, new VaultRedirect());
            Method gen = java.security.KeyPairGenerator.class
                    .getMethod("getInstance", String.class,
                            String.class);
            XposedBridge.hookMethod(gen, new VaultGenRedirect());
            Method sgen = javax.crypto.KeyGenerator.class
                    .getMethod("getInstance", String.class,
                            String.class);
            XposedBridge.hookMethod(sgen,
                    new VaultSecretRedirect());
            log("vault key store installed");
        } catch (Throwable t) {
            log("vault install failed: " + t);
        }
    }

    private static class VaultRedirect extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            String type = (String) param.args[0];
            String provider = param.args.length > 1
                    ? (String) param.args[1] : null;
            if ("AndroidKeyStore".equals(type)
                    && !"LSPBoxVault".equals(provider)) {
                java.security.KeyStore ks =
                        java.security.KeyStore.getInstance(
                                "AndroidKeyStore", "LSPBoxVault");
                ks.load(null);
                param.setResult(ks);
                log("vault keystore handed out");
            }
        }
    }

    private static class VaultSecretRedirect
            extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            String alg = (String) param.args[0];
            String provider = (String) param.args[1];
            if ("AndroidKeyStore".equals(provider)) {
                param.setResult(
                        javax.crypto.KeyGenerator.getInstance(
                                alg, "LSPBoxVault"));
                log("vault secret generator handed out "
                        + alg);
            }
        }
    }

    private static class VaultGenRedirect extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            String provider = (String) param.args[1];
            if ("AndroidKeyStore".equals(provider)) {
                // getInstance below names our provider, so
                // this redirect does not re-enter.
                param.setResult(java.security.KeyPairGenerator
                        .getInstance((String) param.args[0],
                                "LSPBoxVault"));
                log("vault generator handed out "
                        + param.args[0]);
            }
        }
    }

    private static void installFeatureAnswers() {
        try {
            Class<?> impl = Class.forName(
                    "android.app.ApplicationPackageManager");
            Method m = impl.getDeclaredMethod(
                    "hasSystemFeature", String.class);
            XposedBridge.hookMethod(m, new FeatureAnswer());
            try {
                Method m2 = impl.getDeclaredMethod(
                        "hasSystemFeature", String.class,
                        int.class);
                XposedBridge.hookMethod(m2,
                        new FeatureAnswer());
            } catch (Throwable ignored) {
            }
            log("feature answers installed");
        } catch (Throwable t) {
            log("feature answers failed: " + t);
        }
    }

    private static class FeatureAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            String name = (String) param.args[0];
            log("feature query " + name);
            if (name != null && (name.contains("credential")
                    || name.contains("biometric")
                    || name.contains("fingerprint")
                    || name.contains("face")
                    || name.contains("strongbox")
                    || name.contains("keystore"))) {
                param.setResult(true);
                log("feature true " + name);
            }
        }
    }

    private static void installVariableProbe() {
        try {
            Method m = java.util.HashMap.class.getMethod(
                    "put", Object.class, Object.class);
            XposedBridge.hookMethod(m, new VariableProbe());
            log("variable probe installed");
        } catch (Throwable t) {
            log("variable probe failed: " + t);
        }
    }

    private static class VariableProbe extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            Object key = param.args[0];
            if (key instanceof String) {
                String k = (String) key;
                if (k.startsWith("device.")) {
                    log("variable " + k + "=" + param.args[1]);
                    StringBuilder sb = new StringBuilder(
                            "variable stack");
                    StackTraceElement[] st =
                            new Throwable().getStackTrace();
                    for (int i = 0; i < Math.min(12,
                            st.length); i++) {
                        sb.append(" | ").append(
                                st[i].getClassName())
                                .append('.')
                                .append(st[i].getMethodName());
                    }
                    log(sb.toString());
                }
            }
        }
    }

    private static void installCryptoLog() {
        try {
            Method m1 = java.security.Signature.class
                    .getMethod("initSign",
                            java.security.PrivateKey.class);
            XposedBridge.hookMethod(m1, new CryptoLogger());
            Method m2 = java.security.Signature.class
                    .getMethod("initVerify",
                            java.security.PublicKey.class);
            XposedBridge.hookMethod(m2, new CryptoLogger());
            Method sign = java.security.Signature.class
                    .getMethod("sign");
            XposedBridge.hookMethod(sign, new CryptoLogger());
            log("crypto log installed");
        } catch (Throwable t) {
            log("crypto log failed: " + t);
        }
    }

    private static class CryptoLogger extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param)
                throws Throwable {
            log("crypto " + param.args.length + " args result="
                    + (param.getResult() == null
                            ? "null"
                            : param.getResult().getClass()
                                    .getSimpleName()));
        }
    }

    private static void installPromptAnswers() {
        try {
            Class<?> prompt = Class.forName(
                    "android.hardware.biometrics.BiometricPrompt");
            int n = 0;
            for (Method m : prompt.getDeclaredMethods()) {
                if ("authenticate".equals(m.getName())) {
                    XposedBridge.hookMethod(m,
                            new PromptAnswer());
                    n++;
                }
            }
            log("prompt answers installed=" + n);
        } catch (Throwable t) {
            log("prompt answers failed: " + t);
        }
    }

    private static class PromptAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            Object callback = null;
            Object crypto = null;
            for (Object arg : param.args) {
                if (arg == null) {
                    continue;
                }
                String name = arg.getClass().getName();
                if (name.contains("AuthenticationCallback")) {
                    callback = arg;
                }
                if (name.contains("CryptoObject")) {
                    crypto = arg;
                }
            }
            log("prompt authenticate callback="
                    + (callback != null));
            if (callback == null) {
                return;
            }
            param.setResult(null);
            final Object cb = callback;
            final Object co = crypto;
            new Thread(() -> {
                try {
                    Class<?> resultClass = Class.forName(
                            "android.hardware.biometrics"
                                    + ".BiometricPrompt"
                                    + "$AuthenticationResult");
                    java.lang.reflect.Constructor<?> ctor =
                            resultClass.getDeclaredConstructors()[0];
                    ctor.setAccessible(true);
                    Class<?>[] types =
                            ctor.getParameterTypes();
                    Object[] args = new Object[types.length];
                    for (int i = 0; i < types.length; i++) {
                        if (types[i].getName()
                                .contains("CryptoObject")) {
                            args[i] = co;
                        } else if (types[i] == int.class) {
                            args[i] = 0;
                        } else if (types[i] == boolean.class) {
                            args[i] = false;
                        }
                    }
                    Object result = ctor.newInstance(args);
                    Method success = cb.getClass().getMethod(
                            "onAuthenticationSucceeded",
                            resultClass);
                    success.invoke(cb, result);
                    log("prompt succeeded delivered");
                } catch (Throwable t) {
                    log("prompt deliver failed: " + t);
                }
            }).start();
        }
    }

    private static void installKeyInfoAnswers() {
        try {
            Method m = javax.crypto.SecretKeyFactory.class
                    .getMethod("getKeySpec", javax.crypto.SecretKey.class,
                            Class.class);
            XposedBridge.hookMethod(m, new KeyInfoAnswer());
            Method m2 = java.security.KeyFactory.class
                    .getMethod("getKeySpec",
                            java.security.Key.class, Class.class);
            XposedBridge.hookMethod(m2, new KeyInfoAnswer());
            Class<?> info = Class.forName(
                    "android.security.keystore.KeyInfo");
            for (Method mm : info.getDeclaredMethods()) {
                if (mm.getName().startsWith("get")
                        || mm.getName().startsWith("is")) {
                    XposedBridge.hookMethod(mm,
                            new KeyInfoMethodAnswer(mm));
                }
            }
            log("keyinfo answers installed");
        } catch (Throwable t) {
            log("keyinfo answers failed: " + t);
        }
    }

    private static class KeyInfoAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            Class<?> spec = (Class<?>) param.args[1];
            if (spec != null && spec.getName()
                    .endsWith("KeyInfo")) {
                Object info = null;
                try {
                    Class<?> unsafeClass = Class.forName(
                            "sun.misc.Unsafe");
                    java.lang.reflect.Field f =
                            unsafeClass.getDeclaredField(
                                    "theUnsafe");
                    f.setAccessible(true);
                    Object unsafe = f.get(null);
                    info = unsafeClass.getMethod(
                            "allocateInstance", Class.class)
                            .invoke(unsafe, spec);
                } catch (Throwable t) {
                    log("keyinfo allocate failed: " + t);
                }
                if (info != null) {
                    param.setResult(info);
                }
                log("keyinfo answered");
            }
        }
    }

    private static class KeyInfoMethodAnswer
            extends XC_MethodHook {
        private final Method method;

        KeyInfoMethodAnswer(Method method) {
            this.method = method;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            String name = method.getName();
            Class<?> rt = method.getReturnType();
            log("keyinfo query " + name);
            if (name.contains("ValidityDuration")) {
                param.setResult(300);
            } else if (rt == boolean.class) {
                param.setResult(true);
            } else if (rt == int.class) {
                param.setResult(0);
            } else if (rt == long.class) {
                param.setResult(0L);
            } else if (rt == String.class) {
                param.setResult("");
            } else if (rt.isArray()) {
                param.setResult(
                        java.lang.reflect.Array.newInstance(
                                rt.getComponentType(), 0));
            }
        }
    }

    private static class KeyInfoHandler
            implements java.lang.reflect.InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method,
                Object[] args) {
            String name = method.getName();
            Class<?> rt = method.getReturnType();
            log("keyinfo query " + name);
            if (rt == boolean.class) {
                return true;
            }
            if (rt == int.class) {
                return 0;
            }
            if (rt == long.class) {
                return 0L;
            }
            if (rt == String.class) {
                return "";
            }
            if (rt.isArray()) {
                return java.lang.reflect.Array.newInstance(
                        rt.getComponentType(), 0);
            }
            return null;
        }
    }

    private static class StateAnswer extends XC_MethodHook {
        private final String label;
        private final ClassLoader loader;

        StateAnswer(String label, ClassLoader loader) {
            this.label = label;
            this.loader = loader;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            if (!label.contains("secureui")) {
                return;
            }
            Object passed = findPassed(loader);
            if (passed == null) {
                log("state no passed constant");
                return;
            }
            param.setResult(passed);
            log("state answered " + label + "=" + passed);
        }
    }

    private static Object passedConstant;
    private static java.util.List<String> scanClassNames =
            new java.util.ArrayList<>();

    private static Object findPassed(ClassLoader loader) {
        if (passedConstant != null) {
            return passedConstant;
        }
        for (String name : scanClassNames) {
            try {
                Class<?> c = Class.forName(name, false, loader);
                if (!c.isEnum()) {
                    continue;
                }
                for (Object constant : c.getEnumConstants()) {
                    if ("PASSED".equals(
                            ((Enum<?>) constant).name())) {
                        passedConstant = constant;
                        log("state passed class " + name);
                        return constant;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static class SecureStateSetter extends XC_MethodHook {
        private final ClassLoader loader;

        SecureStateSetter(ClassLoader loader) {
            this.loader = loader;
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param)
                throws Throwable {
            Object passed = findPassed(loader);
            log("secure state passed=" + passed);
            if (passed == null) {
                return;
            }
            Object self = param.thisObject;
            if (self.getClass().getName()
                    .endsWith("secureui.b")) {
                secureInstances.add(self);
                startSecureKeeper(loader);
            }
            log("secure state construct "
                    + self.getClass().getName());
            for (java.lang.reflect.Field f : self.getClass()
                    .getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object flow = f.get(self);
                    if (flow == null) {
                        continue;
                    }
                    java.util.List<java.lang.reflect.Field>
                            flowFields = new java.util.ArrayList<>();
                    for (Class<?> fc = flow.getClass();
                            fc != null && fc != Object.class;
                            fc = fc.getSuperclass()) {
                        for (java.lang.reflect.Field ff
                                : fc.getDeclaredFields()) {
                            flowFields.add(ff);
                        }
                    }
                    for (java.lang.reflect.Field vf
                            : flowFields) {
                        vf.setAccessible(true);
                        Object v = vf.get(flow);
                        if (vf.getName().contains("_state")) {
                            vf.set(flow, passed);
                            log("secure state set "
                                    + f.getName() + "."
                                    + vf.getName());
                        }
                        if (v != null && !vf.getType()
                                .isPrimitive()) {
                            for (Class<?> vc = v.getClass();
                                    vc != null
                                            && vc != Object.class;
                                    vc = vc.getSuperclass()) {
                                for (java.lang.reflect.Field sf
                                        : vc.getDeclaredFields()) {
                                    if (sf.getName().contains(
                                            "_state")
                                            && !java.lang.reflect
                                                    .Modifier
                                                    .isStatic(sf
                                                            .getModifiers())) {
                                        sf.setAccessible(true);
                                        sf.set(v, passed);
                                        log("secure state set "
                                                + f.getName()
                                                + "."
                                                + vf.getName()
                                                + "."
                                                + sf.getName());
                                    }
                                }
                            }
                        }
                        if (v instanceof Enum
                                && v.getClass() == passed
                                        .getClass()) {
                            vf.set(flow, passed);
                            log("secure state set "
                                    + f.getName() + "."
                                    + vf.getName());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void installSecureStateEarly(
            XC_LoadPackage.LoadPackageParam lp) {
        try {
            java.util.Set<String> names =
                    new java.util.LinkedHashSet<>();
            if (lp.appInfo != null
                    && lp.appInfo.sourceDir != null) {
                collectClassNames(lp.appInfo.sourceDir, names);
            }
            if (lp.appInfo != null
                    && lp.appInfo.splitSourceDirs != null) {
                for (String split
                        : lp.appInfo.splitSourceDirs) {
                    collectClassNames(split, names);
                }
            }
            scanClassNames = new java.util.ArrayList<>(names);
            log("secure state names=" + names.size());
        } catch (Throwable t) {
            log("secure state names failed: " + t);
        }
        String[] names = {
            "com.pickle.client.platform.secureui.b",
        };
        for (String name : names) {
            try {
                Class<?> c = Class.forName(name, false,
                        lp.classLoader);
                for (java.lang.reflect.Constructor<?> ctor
                        : c.getDeclaredConstructors()) {
                    XposedBridge.hookMethod(ctor,
                            new SecureStateSetter(
                                    lp.classLoader));
                }
                log("secure state early installed " + name);
            } catch (Throwable t) {
                log("secure state early failed " + name
                        + ": " + t);
            }
        }
    }

    private static final java.util.List<Object> secureInstances =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile boolean secureKeeperStarted;

    private static void startSecureKeeper(
            final ClassLoader loader) {
        if (secureKeeperStarted) {
            return;
        }
        secureKeeperStarted = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(500);
                        Object passed = findPassed(loader);
                        if (passed == null) {
                            continue;
                        }
                        for (Object self : secureInstances) {
                            applySecureState(self, passed);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        log("secure keeper started");
    }

    private static void applySecureState(Object self,
            Object passed) {
        for (java.lang.reflect.Field f : self.getClass()
                .getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object flow = f.get(self);
                if (flow == null) {
                    continue;
                }
                for (Class<?> fc = flow.getClass();
                        fc != null && fc != Object.class;
                        fc = fc.getSuperclass()) {
                    for (java.lang.reflect.Field vf
                            : fc.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier
                                .isStatic(vf.getModifiers())) {
                            continue;
                        }
                        vf.setAccessible(true);
                        if (vf.getName().contains("_state")) {
                            vf.set(flow, passed);
                        }
                        Object v = vf.get(flow);
                        if (v == null || vf.getType()
                                .isPrimitive()) {
                            continue;
                        }
                        for (Class<?> vc = v.getClass();
                                vc != null
                                        && vc != Object.class;
                                vc = vc.getSuperclass()) {
                            for (java.lang.reflect.Field sf
                                    : vc.getDeclaredFields()) {
                                if (sf.getName().contains(
                                        "_state")
                                        && !java.lang.reflect
                                                .Modifier
                                                .isStatic(sf
                                                        .getModifiers())) {
                                    sf.setAccessible(true);
                                    sf.set(v, passed);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static class ServiceLogger extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String name = ((Class<?>) param.args[0]).getName();
                if (name.contains("Keyguard")
                        || name.contains("Biometric")
                        || name.contains("Credential")) {
                    log("getSystemService " + name + " -> "
                            + (param.getResult() == null ? "null"
                                    : param.getResult().getClass()
                                            .getName()));
                    StringBuilder stack = new StringBuilder();
                    StackTraceElement[] frames =
                            new Throwable().getStackTrace();
                    for (int i = 0; i < Math.min(14, frames.length);
                            i++) {
                        stack.append(frames[i].getClassName())
                                .append(".")
                                .append(frames[i].getMethodName())
                                .append(" | ");
                    }
                    log("service stack " + stack);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static class PrefsLogger extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String key = (String) param.args[0];
                String lower = key.toLowerCase();
                if (lower.contains("lock") || lower.contains("secure")
                        || lower.contains("passkey")
                        || lower.contains("credential")
                        || lower.contains("biometric")) {
                    log("prefs getBoolean " + key + "="
                            + param.getResult());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static class SecureLogger extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                log("secure getInt " + param.args[1]
                        + "=" + param.getResult());
            } catch (Throwable ignored) {
            }
        }
    }

    private static class DialogLogger extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                android.app.Dialog dialog =
                        (android.app.Dialog) param.thisObject;
                StringBuilder text = new StringBuilder();
                collectText(dialog.getWindow().getDecorView(), text);
                log("dialog shown: " + text);
            StringBuilder stack = new StringBuilder();
            StackTraceElement[] frames =
                    new Throwable().getStackTrace();
            for (int i = 0; i < Math.min(18, frames.length); i++) {
                stack.append(frames[i].getClassName()).append(".")
                        .append(frames[i].getMethodName())
                        .append(" | ");
            }
            log("dialog stack " + stack);
            } catch (Throwable ignored) {
            }
        }
        private void collectText(android.view.View view,
                                 StringBuilder out) {
            if (view instanceof android.widget.TextView) {
                CharSequence t =
                        ((android.widget.TextView) view).getText();
                if (t != null && t.length() > 0) {
                    out.append(t).append(" | ");
                }
            }
            if (view instanceof android.view.ViewGroup) {
                android.view.ViewGroup group =
                        (android.view.ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    collectText(group.getChildAt(i), out);
                }
            }
        }
    }

    private static class StartLogger extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                android.content.Intent intent =
                        (android.content.Intent) param.args[0];
                log("startActivity action=" + intent.getAction()
                        + " component=" + intent.getComponent());
            } catch (Throwable ignored) {
            }
        }
    }

    // Library entry classes may be renamed by the app shrinker.
    // Find them by method shape instead: a context, a request, a
    // cancellation signal, an executor and a result callback.
    private int scanBySignature(XC_LoadPackage.LoadPackageParam lp) {
        int installed = 0;
        try {
            java.util.List<String> paths = new java.util.ArrayList<>();
            if (lp.appInfo != null) {
                if (lp.appInfo.sourceDir != null) {
                    paths.add(lp.appInfo.sourceDir);
                }
                if (lp.appInfo.splitSourceDirs != null) {
                    for (String split : lp.appInfo.splitSourceDirs) {
                        paths.add(split);
                    }
                }
            }
            java.util.Set<String> classNames =
                    new java.util.LinkedHashSet<>();
            for (String path : paths) {
                try {
                    collectClassNames(path, classNames);
                } catch (Throwable t) {
                    log("dex read skipped " + path + ": " + t);
                }
            }
            log("scan class names=" + classNames.size());
            scanClassNames = new java.util.ArrayList<>(
                    classNames);
            final int[] nearCount = new int[1];
            for (String name : classNames) {
                if (name.startsWith("android.")
                        || name.startsWith("java.")
                        || name.startsWith("kotlin.")) {
                    continue;
                }
                Class<?> candidate;
                Method[] methods;
                try {
                    candidate = Class.forName(name, false,
                            lp.classLoader);
                    methods = candidate.getDeclaredMethods();
                } catch (Throwable t) {
                    continue;
                }
                try {
                    candidate.getDeclaredConstructor(String.class,
                            android.os.Bundle.class);
                    if (!name.contains("google")
                            && !name.contains("androidx")) {
                        shapeResponses.add(candidate);
                    }
                } catch (Throwable ignored) {
                }
                if (name.endsWith("BiometricManager")) {
                    for (Method m : methods) {
                        if (m.getName().equals("canAuthenticate")
                                && m.getReturnType() == int.class) {
                            log("availability candidate " + name
                                    + ".canAuthenticate");
                            XposedBridge.hookMethod(m,
                                    new ZeroAnswer());
                        }
                    }
                }
                for (Method m : methods) {
                    if (java.lang.reflect.Modifier.isStatic(
                            m.getModifiers())
                            && m.getParameterTypes().length == 4
                            && Context.class.isAssignableFrom(
                                    m.getParameterTypes()[1])
                            && (m.getParameterTypes()[3].getName()
                                    .contains("Continuation")
                                || findMethod(
                                    m.getParameterTypes()[3],
                                    "resumeWith", 1) != null)
                            && m.getReturnType() == Object.class
                            && requestLike(m.getParameterTypes()[2])) {
                        log("entry candidate " + name + "."
                                + m.getName() + " request="
                                + m.getParameterTypes()[2].getName());
                        XposedBridge.hookMethod(m,
                                new EntryHandler(lp.classLoader));
                        installed++;
                        continue;
                    }
                    if (!java.lang.reflect.Modifier.isStatic(
                            m.getModifiers())
                            && m.getParameterTypes().length == 3
                            && Context.class.isAssignableFrom(
                                    m.getParameterTypes()[0])
                            && (m.getParameterTypes()[2].getName()
                                    .contains("Continuation")
                                || findMethod(
                                    m.getParameterTypes()[2],
                                    "resumeWith", 1) != null)
                            && m.getReturnType() == Object.class
                            && requestLike(m.getParameterTypes()[1])) {
                        log("entry candidate " + name + "."
                                + m.getName() + " request="
                                + m.getParameterTypes()[1].getName());
                        XposedBridge.hookMethod(m,
                                new EntryHandler(lp.classLoader));
                        installed++;
                        continue;
                    }
                    if (java.lang.reflect.Modifier.isStatic(
                            m.getModifiers())
                            && m.getParameterTypes().length >= 3
                            && m.getParameterTypes().length <= 5
                            && m.getReturnType() == Object.class) {
                        boolean hasContext = false;
                        boolean hasContinuation = false;
                        for (Class<?> param
                                : m.getParameterTypes()) {
                            if (Context.class.isAssignableFrom(param)) {
                                hasContext = true;
                            }
                            if (findMethod(param, "resumeWith", 1)
                                    != null) {
                                hasContinuation = true;
                            }
                        }
                        if (hasContext && hasContinuation
                                && nearCount[0]++ < 80) {
                            StringBuilder shape = new StringBuilder();
                            for (Class<?> param
                                    : m.getParameterTypes()) {
                                if (shape.length() > 0) {
                                    shape.append(',');
                                }
                                shape.append(param.getSimpleName());
                            }
                            log("near entry " + name + "."
                                    + m.getName() + "(" + shape + ")");
                        }
                    }
                    String mn = m.getName();
                    if (!mn.equals("onCreateCredential")
                            && !mn.equals("onGetCredential")) {
                        continue;
                    }
                    if (java.lang.reflect.Modifier.isAbstract(
                            m.getModifiers())) {
                        continue;
                    }
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length >= 3) {
                        StringBuilder shape = new StringBuilder();
                        for (Class<?> param : params) {
                            if (shape.length() > 0) shape.append(',');
                            shape.append(param.getSimpleName());
                        }
                        log("shape " + name + "." + m.getName()
                                + "(" + shape + ") -> "
                                + m.getReturnType().getSimpleName());
                    }
                    if (params.length != 5) continue;
                    boolean hasContext = false;
                    boolean hasExecutor = false;
                    boolean hasCallback = false;
                    for (Class<?> param : params) {
                        if (Context.class.isAssignableFrom(param)) {
                            hasContext = true;
                        }
                        if (Executor.class.isAssignableFrom(param)) {
                            hasExecutor = true;
                        }
                        if (findMethod(param, "onResult", 1) != null
                                && findMethod(param, "onError", 1)
                                        != null) {
                            hasCallback = true;
                        }
                    }
                    String lowerMethod = m.getName().toLowerCase();
                    boolean namedEntry = lowerMethod
                            .contains("createcredential")
                            || lowerMethod.contains("getcredential");
                    if (!hasContext || !hasExecutor
                            || (!hasCallback && !namedEntry)) {
                        continue;
                    }
                    String requestName = params[1].getName()
                            .toLowerCase();
                    String methodName = m.getName().toLowerCase();
                    boolean create = requestName.contains("create")
                            || methodName.contains("createcredential");
                    boolean get = requestName.contains("get")
                            || methodName.contains("getcredential");
                    log("candidate " + name + "." + m.getName()
                            + " request=" + params[1].getName());
                    if (!create && !get) continue;
                    XposedBridge.hookMethod(m, create
                            ? new CreateHandler(lp.classLoader)
                            : new GetHandler(lp.classLoader));
                    installed++;
                }
            }
        } catch (Throwable t) {
            log("signature scan failed: " + t);
        }
        return installed;
    }


    // Guest paths are virtualized for Java IO but not for native
    // dex opening, so read dex bytes through ZipFile and pull
    // class descriptors out of the string table.
    private static void collectClassNames(String apkPath,
            java.util.Set<String> out) throws Exception {
        try (java.util.zip.ZipFile zip =
                new java.util.zip.ZipFile(apkPath)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry>
                    entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes")
                        || !name.endsWith(".dex")) {
                    continue;
                }
                java.io.ByteArrayOutputStream buffer =
                        new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in =
                        zip.getInputStream(entry)) {
                    byte[] chunk = new byte[65536];
                    int n;
                    while ((n = in.read(chunk)) > 0) {
                        buffer.write(chunk, 0, n);
                    }
                }
                parseDexStrings(buffer.toByteArray(), out);
            }
        }
    }

    private static int u32(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static void parseDexStrings(byte[] dex,
            java.util.Set<String> out) {
        if (dex.length < 112) return;
        int stringCount = u32(dex, 56);
        int stringIdsOffset = u32(dex, 60);
        for (int i = 0; i < stringCount; i++) {
            int offset = u32(dex, stringIdsOffset + i * 4);
            // uleb128 length, then MUTF-8 bytes
            int pos = offset;
            int shift = 0;
            while (pos < dex.length) {
                int b = dex[pos++] & 0xff;
                shift += 7;
                if ((b & 0x80) == 0) break;
                if (shift > 28) break;
            }
            int start = pos;
            while (pos < dex.length && dex[pos] != 0) pos++;
            if (pos - start < 3) continue;
            String text = new String(dex, start, pos - start,
                    java.nio.charset.StandardCharsets.UTF_8);
            if (text.startsWith("L") && text.endsWith(";")) {
                out.add(text.substring(1, text.length() - 1)
                        .replace('/', '.'));
            }
        }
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
                    if (onError == null) {
                        onError = findErrorMethod(callback.getClass());
                    }
                    onError.setAccessible(true);
                    Object err = error;
                    Class<?> want = onError.getParameterTypes()[0];
                    if (!want.isInstance(err)) {
                        try {
                            err = want.getConstructor(String.class)
                                    .newInstance(
                                            String.valueOf(
                                                    error
                                                            .getMessage()));
                        } catch (Throwable ignored) {
                            try {
                                err = want.getConstructor()
                                        .newInstance();
                            } catch (Throwable ignored2) {
                            }
                        }
                    }
                    onError.invoke(callback, err);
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

    private static Method findErrorMethod(Class<?> c) {
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == 1
                        && m.getReturnType() == void.class
                        && !m.getName().equals("onResult")) {
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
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
        boolean cancelled = message != null
                && message.contains("cancelled");
        boolean noCredential = message != null
                && message.contains("no matching credential");
        boolean already = message != null
                && message.contains("already registered");
        String[] names;
        if (platform) {
            names = create
                    ? new String[]{"android.credentials"
                            + (cancelled
                                    ? ".CreateCredentialCancellationException"
                                    : already
                                    ? ".CreateCredentialInterruptedException"
                                    : ".CreateCredentialUnknownException")}
                    : new String[]{"android.credentials"
                            + (cancelled
                                    ? ".GetCredentialCancellationException"
                                    : noCredential
                                    ? ".NoCredentialException"
                                    : ".GetCredentialUnknownException")};
        } else {
            names = create
                    ? new String[]{"androidx.credentials.exceptions"
                            + (cancelled
                                    ? ".CreateCredentialCancellationException"
                                    : already
                                    ? ".CreateCredentialInterruptedException"
                                    : ".CreateCredentialUnknownException")}
                    : new String[]{"androidx.credentials.exceptions"
                            + (cancelled
                                    ? ".GetCredentialCancellationException"
                                    : noCredential
                                    ? ".NoCredentialException"
                                    : ".GetCredentialUnknownException")};
        }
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

    private static class ClearHandler extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            Object executor = null;
            Object callback = null;
            for (Object arg : param.args) {
                if (arg instanceof Executor) executor = arg;
                else if (arg != null && findMethod(arg.getClass(),
                        "onResult", 1) != null) callback = arg;
            }
            if (callback == null) return;
            log("clear credential state answered");
            param.setResult(null);
            deliver(callback, executor, null, null);
        }
    }

    private static String describeJson(String json) {
        try {
            JSONObject options = new JSONObject(json);
            JSONObject rp = options.optJSONObject("rp");
            String rpId = rp == null
                    ? options.optString("rpId", "")
                    : rp.optString("id", "");
            JSONObject user = options.optJSONObject("user");
            String name = user == null ? ""
                    : user.optString("name", "");
            return rpId + (name.isEmpty() ? "" : "\n" + name);
        } catch (Throwable t) {
            return "";
        }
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
            log("entry invoked args=" + param.args.length);
            Object[] args = param.args;
            Context ctx = null;
            Object request = null;
            Object executor = null;
            Object callback = null;
            for (Object arg : args) {
                if (arg instanceof Context) ctx = (Context) arg;
                else if (arg instanceof Executor) executor = arg;
                else if (arg != null && findMethod(arg.getClass(),
                        "onResult", 1) != null) {
                    callback = arg;
                } else if (arg != null
                        && !(arg instanceof android.os.CancellationSignal)) {
                    request = arg;
                }
            }
            StringBuilder shapes = new StringBuilder();
            for (Object arg : args) {
                shapes.append(arg == null ? "null"
                        : arg.getClass().getName()).append(" ");
            }
            log("call args: " + shapes
                    + "ctx=" + (ctx != null)
                    + " callback=" + (callback != null)
                    + " request=" + (request != null));
            if (ctx == null || callback == null) {
                log("unrecognized call shape, passing through");
                return;
            }
            String json = findJson(request);
            log((create ? "create" : "get") + " request in "
                    + ctx.getPackageName() + " json="
                    + (json == null ? "missing" : json.length() + " chars"));
            param.setResult(null);
            if (json == null) {
                deliver(callback, executor, null,
                        new RuntimeException("request json missing"));
                return;
            }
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
                                + (create ? "添加" : "验证") + "。\n"
                                + describeJson(json))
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
                    if (responseJson == null) {
                        deliver(callback, executor, null,
                                makeError(cl, create,
                                        "no matching credential",
                                        platform));
                        return;
                    }
                    Object response = null;
                    try {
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
                    } catch (Throwable namedFailure) {
                        log("named response build failed: "
                                + namedFailure);
                    }
                    if (response == null) {
                        response = buildByShape(callback, responseJson);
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



    // Create requests carry a JSON string field; get requests
    // carry a list of options. Both sit next to bundle fields.
    private static boolean requestLike(Class<?> type) {
        boolean hasString = false;
        boolean hasList = false;
        boolean hasBundle = false;
        for (Class<?> c = type; c != null && c != Object.class;
                c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() == String.class) hasString = true;
                if (List.class.isAssignableFrom(f.getType())) {
                    hasList = true;
                }
                if (f.getType() == android.os.Bundle.class) {
                    hasBundle = true;
                }
            }
        }
        return hasBundle || hasList;
    }

    // Entry-level handler for the suspend create/get functions.
    // Some environments never reach the provider implementations,
    // so handle the request here and resume the continuation.
    private static class EntryHandler extends XC_MethodHook {
        final ClassLoader cl;
        EntryHandler(ClassLoader cl) { this.cl = cl; }

        @Override
        protected void beforeHookedMethod(MethodHookParam param)
                throws Throwable {
            log("entry invoked args=" + param.args.length);
            Object[] args = param.args;
            Context ctx = null;
            Object request = null;
            Object continuation = null;
            for (Object arg : args) {
                if (arg instanceof Context) ctx = (Context) arg;
                else if (arg != null && findMethod(arg.getClass(),
                        "resumeWith", 1) != null) {
                    continuation = arg;
                } else if (arg != null) {
                    request = arg;
                }
            }
            if (ctx == null || request == null
                    || continuation == null) {
                return;
            }
            boolean create = true;
            for (Class<?> c = request.getClass(); c != null;
                    c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (List.class.isAssignableFrom(f.getType())) {
                        create = false;
                    }
                }
            }
            String json = findJson(request);
            log("entry " + (create ? "create" : "get") + " in "
                    + ctx.getPackageName() + " json="
                    + (json == null ? "missing"
                            : json.length() + " chars"));
            if (json == null) return;
            param.setResult(coroutineSuspended(cl));
            final boolean fcreate = create;
            final Context fctx = ctx;
            final Object fcontinuation = continuation;
            Runnable confirm = () -> showConfirm(fctx, json,
                    fcontinuation, fcreate);
            if (ctx instanceof Activity) {
                new Handler(Looper.getMainLooper()).post(confirm);
            } else {
                complete(ctx, json, continuation, fcreate);
            }
        }

        private void showConfirm(Context ctx, String json,
                                 Object continuation, boolean create) {
            try {
                new AlertDialog.Builder(ctx)
                        .setTitle(create ? "添加凭证" : "验证凭证")
                        .setMessage("LSPBox 凭证模块将在本机完成"
                                + (create ? "添加" : "验证") + "。\n"
                                + describeJson(json))
                        .setPositiveButton("完成", (d, w) ->
                                complete(ctx, json, continuation, create))
                        .setNegativeButton("取消", (d, w) ->
                                resume(continuation, null,
                                        makeError(cl, create,
                                                "cancelled")))
                        .show();
            } catch (Throwable t) {
                log("entry dialog failed: " + t);
                complete(ctx, json, continuation, create);
            }
        }

        private void complete(Context ctx, String json,
                              Object continuation, boolean create) {
            new Thread(() -> {
                try {
                    JSONObject options = new JSONObject(json);
                    String responseJson = create
                            ? WebAuthnCore.createEntry(ctx, options,
                                    origin(ctx))
                            : WebAuthnCore.assertEntry(ctx, options,
                                    origin(ctx));
                    if (responseJson == null) {
                        resume(continuation, null,
                                makeError(cl, create,
                                        "no matching credential"));
                        return;
                    }
                    Object response = buildEntryResponse(
                            responseJson, create);
                    log("entry " + (create ? "create" : "get")
                            + " completed response="
                            + (response == null ? "null"
                                    : response.getClass().getName()));
                    resume(continuation, response, null);
                } catch (Throwable t) {
                    log("entry failed: " + t);
                    resume(continuation, null,
                            makeError(cl, create,
                                    String.valueOf(t.getMessage())));
                }
            }).start();
        }

        private Object buildEntryResponse(String responseJson,
                                          boolean create)
                throws Exception {
            android.os.Bundle bundle = new android.os.Bundle();
            bundle.putString("androidx.credentials"
                    + ".BUNDLE_KEY_REGISTRATION_RESPONSE_JSON",
                    responseJson);
            bundle.putString("androidx.credentials"
                    + ".BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                    responseJson);
            Object inner = null;
            for (Class<?> c : shapeResponses) {
                try {
                    java.lang.reflect.Constructor<?> ctor = c
                            .getDeclaredConstructor(String.class,
                                    android.os.Bundle.class);
                    ctor.setAccessible(true);
                    Object built = ctor.newInstance(responseJson, bundle);
                    if (create) return built;
                    inner = built;
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (inner == null) return null;
            // Wrap the credential in a response class whose single
            // constructor parameter accepts it.
            for (Class<?> c : shapeResponses) {
                for (java.lang.reflect.Constructor<?> ctor
                        : c.getDeclaredConstructors()) {
                    Class<?>[] params = ctor.getParameterTypes();
                    if (params.length == 1
                            && params[0].isAssignableFrom(
                                    inner.getClass())) {
                        ctor.setAccessible(true);
                        return ctor.newInstance(inner);
                    }
                }
            }
            return inner;
        }

        private void resume(Object continuation, Object value,
                            Throwable error) {
            try {
                Object result = value;
                if (error != null) {
                    Class<?> failure = Class.forName(
                            "kotlin.Result$Failure", false, cl);
                    java.lang.reflect.Constructor<?> ctor = failure
                            .getDeclaredConstructor(Throwable.class);
                    ctor.setAccessible(true);
                    result = ctor.newInstance(error);
                }
                Method resumeWith = findMethod(
                        continuation.getClass(), "resumeWith", 1);
                resumeWith.setAccessible(true);
                resumeWith.invoke(continuation, result);
            } catch (Throwable t) {
                log("resume failed: " + t);
            }
        }
    }

    private static Object coroutineSuspended(ClassLoader cl)
            throws Exception {
        Class<?> singletons = Class.forName(
                "kotlin.coroutines.intrinsics.CoroutineSingletons",
                false, cl);
        for (Object constant : singletons.getEnumConstants()) {
            if (constant.toString().equals("COROUTINE_SUSPENDED")) {
                return constant;
            }
        }
        throw new IllegalStateException("no suspended marker");
    }

    // Response classes may also be renamed. The callback result
    // type names the response class; build it by constructor shape.
    private static Object buildByShape(Object callback,
                                       String responseJson)
            throws Exception {
        Method onResult = findMethod(callback.getClass(), "onResult", 1);
        Class<?> responseClass = onResult.getParameterTypes()[0];
        log("building response by shape: " + responseClass.getName());
        try {
            return responseClass.getConstructor(String.class)
                    .newInstance(responseJson);
        } catch (Throwable ignored) {
        }
        try {
            android.os.Bundle bundle = new android.os.Bundle();
            bundle.putString("androidx.credentials"
                    + ".BUNDLE_KEY_REGISTRATION_RESPONSE_JSON",
                    responseJson);
            bundle.putString("androidx.credentials"
                    + ".BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                    responseJson);
            java.lang.reflect.Constructor<?> ctor = responseClass
                    .getDeclaredConstructor(String.class,
                            android.os.Bundle.class);
            ctor.setAccessible(true);
            return ctor.newInstance(responseJson, bundle);
        } catch (Throwable ignored) {
        }
        for (java.lang.reflect.Constructor<?> ctor
                : responseClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length != 1) continue;
            Class<?> inner = params[0];
            try {
                Object credential = inner.getConstructor(String.class)
                        .newInstance(responseJson);
                ctor.setAccessible(true);
                return ctor.newInstance(credential);
            } catch (Throwable ignored) {
            }
            try {
                android.os.Bundle bundle = new android.os.Bundle();
                bundle.putString("androidx.credentials"
                        + ".BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                        responseJson);
                bundle.putString("androidx.credentials"
                        + ".BUNDLE_KEY_REGISTRATION_RESPONSE_JSON",
                        responseJson);
                java.lang.reflect.Constructor<?> innerCtor = inner
                        .getDeclaredConstructor(String.class,
                                android.os.Bundle.class);
                innerCtor.setAccessible(true);
                Object credential = innerCtor.newInstance(
                        responseJson, bundle);
                ctor.setAccessible(true);
                return ctor.newInstance(credential);
            } catch (Throwable ignored) {
            }
            // Inner type may be abstract with a concrete subclass
            // nearby; scan its package siblings is not possible, so
            // try a Bundle constructor shape next.
            try {
                android.os.Bundle bundle = new android.os.Bundle();
                bundle.putString("androidx.credentials"
                        + ".BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                        responseJson);
                bundle.putString("androidx.credentials"
                        + ".BUNDLE_KEY_REGISTRATION_RESPONSE_JSON",
                        responseJson);
                Object credential = inner
                        .getConstructor(android.os.Bundle.class)
                        .newInstance(bundle);
                ctor.setAccessible(true);
                return ctor.newInstance(credential);
            } catch (Throwable ignored) {
            }
        }
        throw new IllegalStateException(
                "no response constructor shape for "
                        + responseClass.getName());
    }

    private static class TrueAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            log("availability true");
            param.setResult(Boolean.TRUE);
        }
    }

    private static class NamedTrueAnswer extends XC_MethodHook {
        private final String label;

        NamedTrueAnswer(String label) {
            this.label = label;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            // The most-called query is answered false: it reads
            // as a locked-state check, the rest as availability.
            boolean value = true;
            log("gate answer " + label + "=" + value);
            param.setResult(value);
        }
    }

    private static class FalseAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            log("availability false");
            param.setResult(false);
        }
    }

    private static class ZeroAnswer extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            log("availability zero");
            param.setResult(0);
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

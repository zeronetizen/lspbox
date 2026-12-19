package com.lspbox.framework;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.InMemoryDexClassLoader;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Resident runtime loader inside GBox.
 *
 * On each container app process start, reads the shared config file
 * (/sdcard/lspbox/config.json) written by the manager app and loads
 * enabled modules whose scope covers the starting package.
 *
 * Config format:
 * {"modules":[{"file":"example.apk","enabled":true,"scope":["com.example.app"]}]}
 * Module files live in /sdcard/lspbox/modules/. A module is a standard
 * legacy module APK: assets/xposed_init names the entry class, which
 * implements IXposedHookLoadPackage.
 */
public class Loader implements IXposedHookLoadPackage {
    private static final String TAG = "LSPBox";
    private static final File BASE_DIR = new File("/sdcard/lspbox");
    private static final File MODULE_DIR = new File(BASE_DIR, "modules");
    private static final File CONFIG_FILE = new File(BASE_DIR, "config.json");
    private static final File LOG_FILE = new File(BASE_DIR, "log.txt");
    private static final File BODY_VERSION_FILE =
            new File(BASE_DIR, "body-version.txt");
    // Keep in sync with versions.json "body".
    static final String BODY_VERSION = "0.17.5";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        log("I", "load pkg=" + lpparam.packageName
                + " process=" + lpparam.processName);
        if ("com.gbox.android".equals(lpparam.packageName)) {
            writeBodyVersion();
            startInstallWatcher();
            hookDialogFilter(lpparam);
        }
        try {
            JSONObject config = readConfig();
            if (config == null) {
                log("I", "no config at " + CONFIG_FILE + ", nothing to load");
                return;
            }
            JSONArray modules = config.optJSONArray("modules");
            if (modules == null) {
                log("I", "config has no modules for " + lpparam.packageName);
                return;
            }
            log("I", "config modules=" + modules.length()
                    + " for " + lpparam.packageName);
            for (int i = 0; i < modules.length(); i++) {
                JSONObject m = modules.optJSONObject(i);
                if (m == null) continue;
                if (!m.optBoolean("enabled", false)) {
                    log("I", "module disabled: " + m.optString("file"));
                    continue;
                }
                if (!inScope(m.optJSONArray("scope"), lpparam.packageName)) {
                    log("I", "module out of scope for " + lpparam.packageName
                            + ": " + m.optString("file")
                            + " scope=" + m.optJSONArray("scope"));
                    continue;
                }
                String file = m.optString("file", "");
                if (file.isEmpty()) {
                    log("W", "module entry has empty file for "
                            + lpparam.packageName);
                    continue;
                }
                loadModule(file.startsWith("/") ? new File(file) : new File(MODULE_DIR, file), lpparam);
            }
        } catch (Throwable t) {
            log("E", "loader failed" + ": " + t);
        }
    }

    // The manager cannot query the host-installed body version from
    // inside the container, so the body reports it through shared storage.
    private void writeBodyVersion() {
        try {
            //noinspection ResultOfMethodCallIgnored
            BASE_DIR.mkdirs();
            try (FileWriter w = new FileWriter(BODY_VERSION_FILE)) {
                w.write(BODY_VERSION);
            }
            log("I", "body version reported " + BODY_VERSION
                    + " to " + BODY_VERSION_FILE);
        } catch (Throwable t) {
            log("W", "body version report failed: " + t);
        }
    }


    // Body self-update: the manager (inside the container) downloads the
    // new body APK into the shared updates directory and drops an
    // install-request file naming it. This code runs in the host body
    // process, so it can hand the APK to the system installer, which
    // shows the usual install confirmation on the host.
    private static volatile boolean installWatcherStarted;

    private void startInstallWatcher() {
        if (installWatcherStarted) return;
        installWatcherStarted = true;
        Thread t = new Thread(new InstallWatcher(), "lspbox-install");
        t.setDaemon(true);
        t.start();
        log("I", "install watcher started");
    }

    static class InstallWatcher implements Runnable {
        @Override
        public void run() {
            File request = new File(BASE_DIR, "install-request.txt");
            while (true) {
                try {
                    Thread.sleep(3000);
                    if (!request.isFile()) continue;
                    String name = readText(request).trim();
                    // Consume first so a failure does not loop forever.
                    //noinspection ResultOfMethodCallIgnored
                    request.delete();
                    if (name.isEmpty() || name.contains("/")
                            || name.contains("\\")) {
                        log("W", "bad install request: " + name);
                        continue;
                    }
                    File apk = new File(new File(BASE_DIR, "updates"),
                            name);
                    if (!apk.isFile() || apk.length() == 0) {
                        log("W", "install request apk missing: " + apk);
                        continue;
                    }
                    log("I", "system install requested: " + name);
                    systemInstall(apk);
                } catch (Throwable e) {
                    log("E", "install watcher failed: " + e);
                }
            }
        }
    }

    private static String readText(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private static android.content.Context hostContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object app = at.getMethod("currentApplication").invoke(null);
        return (android.content.Context) app;
    }

    private static void systemInstall(File apk) {
        try {
            android.content.Context ctx = hostContext();
            if (ctx == null) {
                log("E", "system install: no host context yet");
                return;
            }
            registerInstallReceiver(ctx);
            android.content.pm.PackageInstaller installer =
                    ctx.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller
                                    .SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session =
                    installer.openSession(sessionId);
            try (java.io.OutputStream out = session.openWrite(
                    "apk", 0, apk.length());
                 FileInputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            android.content.Intent intent = new android.content.Intent(
                    "com.lspbox.INSTALL_STATUS");
            intent.setPackage(ctx.getPackageName());
            android.app.PendingIntent pending =
                    android.app.PendingIntent.getBroadcast(ctx, sessionId,
                            intent,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent
                                            .FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
            session.close();
            log("I", "system install session committed: " + apk.getName());
        } catch (Throwable e) {
            log("E", "system install failed: " + e);
        }
    }

    private static volatile boolean installReceiverRegistered;

    private static void registerInstallReceiver(
            android.content.Context ctx) {
        if (installReceiverRegistered) return;
        installReceiverRegistered = true;
        android.content.BroadcastReceiver receiver =
                new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(android.content.Context c,
                                          android.content.Intent intent) {
                        int status = intent.getIntExtra(
                                android.content.pm.PackageInstaller
                                        .EXTRA_STATUS, -999);
                        log("I", "system install status=" + status);
                        if (status == android.content.pm.PackageInstaller
                                .STATUS_PENDING_USER_ACTION) {
                            android.content.Intent confirm =
                                    (android.content.Intent) intent
                                            .getParcelableExtra(
                                                    android.content.Intent
                                                            .EXTRA_INTENT);
                            if (confirm != null) {
                                confirm.addFlags(android.content.Intent
                                        .FLAG_ACTIVITY_NEW_TASK);
                                c.startActivity(confirm);
                            }
                        }
                    }
                };
        android.content.IntentFilter filter =
                new android.content.IntentFilter(
                        "com.lspbox.INSTALL_STATUS");
        try {
            // Android 13+ requires an export flag; older versions do
            // not have the three-argument overload.
            ctx.getClass().getMethod("registerReceiver",
                    android.content.BroadcastReceiver.class,
                    android.content.IntentFilter.class, int.class)
                    .invoke(ctx, receiver, filter, 4 /* NOT_EXPORTED */);
        } catch (Throwable e) {
            ctx.registerReceiver(receiver, filter);
        }
    }

    private void hookDialogFilter(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(android.app.Dialog.class, "show",
                    new DialogHook());
            log("I", "dialog filter hooked");
        } catch (Throwable t) {
            log("W", "dialog filter failed: " + t);
        }
    }

    static class DialogHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                android.app.Dialog dialog = (android.app.Dialog) param.thisObject;
                StringBuilder sb = new StringBuilder();
                collectText(dialog.getWindow().getDecorView(), sb);
                String text = sb.toString();
                if (text.contains("HMS") || text.contains("Hms")
                        || text.contains("华为")) {
                    dialog.dismiss();
                    // The HMS prompt lives in a transparent BridgeActivity;
                    // dismissing only the dialog leaves that window on top.
                    android.content.Context ctx = dialog.getContext();
                    while (ctx instanceof android.content.ContextWrapper
                            && !(ctx instanceof android.app.Activity)) {
                        ctx = ((android.content.ContextWrapper) ctx)
                                .getBaseContext();
                    }
                    if (ctx instanceof android.app.Activity) {
                        android.app.Activity host =
                                (android.app.Activity) ctx;
                        String name = host.getClass().getName();
                        if (name.startsWith("com.huawei.")) {
                            log("I", "hms dialog suppressed, finishing "
                                    + name);
                            host.finish();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private void collectText(android.view.View view, StringBuilder sb) {
            if (view instanceof android.widget.TextView) {
                CharSequence t = ((android.widget.TextView) view).getText();
                if (t != null) sb.append(t).append(' ');
            }
            if (view instanceof android.view.ViewGroup) {
                android.view.ViewGroup group = (android.view.ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    collectText(group.getChildAt(i), sb);
                }
            }
        }
    }

    private static void log(String level, String msg) {
        Log.i(TAG, msg);
        try {
            //noinspection ResultOfMethodCallIgnored
            BASE_DIR.mkdirs();
            if (LOG_FILE.length() > 512 * 1024) {
                //noinspection ResultOfMethodCallIgnored
                LOG_FILE.renameTo(new File(BASE_DIR, "log.old.txt"));
            }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            try (FileWriter w = new FileWriter(LOG_FILE, true)) {
                w.write(ts + " " + level + " " + msg + "\n");
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean inScope(JSONArray scope, String pkg) {
        if (scope == null) return false;
        for (int i = 0; i < scope.length(); i++) {
            if (pkg.equals(scope.optString(i))) return true;
        }
        return false;
    }

    private JSONObject readConfig() {
        if (!CONFIG_FILE.isFile()) return null;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(CONFIG_FILE), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        } catch (Throwable t) {
            log("E", "read config failed" + ": " + t);
            return null;
        }
        try {
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            log("E", "parse config failed" + ": " + t);
            return null;
        }
    }

    private void loadModule(File apk, XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            if (!apk.isFile()) {
                log("W", "module file missing: " + apk);
                return;
            }
            String entry = readEntryClass(apk);
            if (entry == null) {
                log("W", "no entry class in " + apk.getName());
                return;
            }
            loadModuleInMemory(apk, entry, lpparam);
        } catch (Throwable t) {
            log("E", "load module failed: " + apk.getName() + ": " + t);
            Log.e(TAG, "load module failed: " + apk.getName(), t);
        }
    }

    // The container virtualizes guest paths (/data/data/<pkg>, /sdcard)
    // for Java file IO, but ART opens dex zip files natively, bypassing
    // that virtualization: the guest path does not exist on the host, so
    // DexClassLoader finds no classes. Read the dex bytes through Java IO
    // (which is virtualized and works) and load them from memory instead.
    // Limitation: modules with native libraries are not supported.
    private void loadModuleInMemory(File apk, String entry,
                                    XC_LoadPackage.LoadPackageParam lpparam)
            throws Throwable {
        List<ByteBuffer> dexes = new ArrayList<>();
        try (ZipFile zip = new ZipFile(apk)) {
            List<String> names = new ArrayList<>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (name.matches("classes[0-9]*\\.dex")) names.add(name);
            }
            Collections.sort(names);
            for (String name : names) {
                try (InputStream in = zip.getInputStream(zip.getEntry(name));
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    dexes.add(ByteBuffer.wrap(out.toByteArray()));
                }
            }
        }
        if (dexes.isEmpty()) {
            log("W", "no dex in " + apk.getName());
            return;
        }
        log("I", "module dex read: " + apk.getName()
                + " dexes=" + dexes.size());
        ClassLoader parent = new DelegatingParent(
                lpparam.classLoader, Loader.class.getClassLoader());
        InMemoryDexClassLoader cl = new InMemoryDexClassLoader(
                dexes.toArray(new ByteBuffer[0]), parent);
        Class<?> cls = cl.loadClass(entry);
        Object instance = cls.newInstance();
        if (instance instanceof IXposedHookLoadPackage) {
            ((IXposedHookLoadPackage) instance).handleLoadPackage(lpparam);
            log("I", "loaded module " + apk.getName()
                    + " into " + lpparam.packageName);
        } else {
            log("W", "entry class does not implement loader interface: "
                    + entry);
        }
    }

    // Parent for module class loaders: target app classes resolve through
    // the app class loader, framework/Xposed API classes through the
    // loader that loaded this framework (so interface identity matches).
    private static class DelegatingParent extends ClassLoader {
        private final ClassLoader frameworkLoader;

        DelegatingParent(ClassLoader appLoader, ClassLoader frameworkLoader) {
            super(appLoader);
            this.frameworkLoader = frameworkLoader;
        }

        @Override
        protected Class<?> findClass(String name)
                throws ClassNotFoundException {
            if (frameworkLoader != null) {
                return frameworkLoader.loadClass(name);
            }
            throw new ClassNotFoundException(name);
        }
    }

    private String readEntryClass(File apk) {
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry e = zip.getEntry("assets/xposed_init");
            if (e == null) return null;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    zip.getInputStream(e), "UTF-8"))) {
                String line = r.readLine();
                return line == null ? null : line.trim();
            }
        } catch (Throwable t) {
            log("E", "read entry class failed" + ": " + t);
            return null;
        }
    }
}

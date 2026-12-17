package com.lspbox.framework;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;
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

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        log("I", "load pkg=" + lpparam.packageName
                + " process=" + lpparam.processName);
        if ("com.gbox.android".equals(lpparam.packageName)) {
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
            // Android 14+ refuses to load dex from writable storage
            // (e.g. /sdcard), surfacing as ClassNotFoundException.
            // Copy the module into the target app's private data dir
            // and mark it read-only before loading.
            File local = copyModuleLocal(apk, lpparam);
            File optDir = new File(lpparam.appInfo.dataDir, "lspbox-opt");
            loadModuleFrom(local, entry, optDir, lpparam);
        } catch (Throwable t) {
            log("E", "load module failed: " + apk.getName() + ": " + t);
            Log.e(TAG, "load module failed: " + apk.getName(), t);
        }
    }

    private File copyModuleLocal(File apk,
                                 XC_LoadPackage.LoadPackageParam lpparam)
            throws Exception {
        File dir = new File(lpparam.appInfo.dataDir, "lspbox-modules");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String safe = apk.getName().replaceAll("[^A-Za-z0-9._-]", "_");
        File local = new File(dir, safe);
        File tmp = new File(dir, safe + ".tmp");
        try (java.io.FileInputStream in = new java.io.FileInputStream(apk);
             java.io.FileOutputStream out =
                     new java.io.FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (local.exists()) {
            //noinspection ResultOfMethodCallIgnored
            local.setWritable(true);
            //noinspection ResultOfMethodCallIgnored
            local.delete();
        }
        if (!tmp.renameTo(local)) throw new Exception("copy rename failed");
        //noinspection ResultOfMethodCallIgnored
        local.setReadOnly();
        log("I", "module copied to " + local.getAbsolutePath());
        return local;
    }

    private void loadModuleFrom(File apk, String entry, File optDir,
                                XC_LoadPackage.LoadPackageParam lpparam)
            throws Throwable {
        //noinspection ResultOfMethodCallIgnored
        optDir.mkdirs();
        DexClassLoader cl = new DexClassLoader(
                apk.getAbsolutePath(), optDir.getAbsolutePath(), null,
                lpparam.classLoader);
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

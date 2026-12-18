package com.lspbox.manager;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.webkit.WebView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.RandomAccessFile;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.List;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final String RELEASES_URL =
            "https://github.com/zeronetizen/lspbox/releases/latest";
    private static final String DOWNLOAD_BASE =
            "https://github.com/zeronetizen/lspbox/releases/download/";

    private TextView status;
    private List<ModuleEntry> moduleEntries;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);

        TextView title = new TextView(this);
        title.setText("LSPBox Manager " + currentVersion());
        title.setTextSize(20);
        root.addView(title);

        status = new TextView(this);
        status.setText("模块管理");
        status.setTextSize(16);
        status.setPadding(0, 32, 0, 32);
        root.addView(status);

        Button update = new Button(this);
        update.setText("检查管理端更新");
        update.setOnClickListener(v -> checkUpdate(false));
        root.addView(update);

        Button bodyUpdate = new Button(this);
        bodyUpdate.setText("检查本体更新");
        bodyUpdate.setOnClickListener(v -> checkUpdate(true));
        root.addView(bodyUpdate);

        Button moduleUpdate = new Button(this);
        moduleUpdate.setText("检查模块更新");
        moduleUpdate.setOnClickListener(v -> checkModuleUpdates());
        root.addView(moduleUpdate);

        Button viewLog = new Button(this);
        viewLog.setText("查看日志");
        viewLog.setOnClickListener(v -> showLog());
        root.addView(viewLog);

        Button report = new Button(this);
        report.setText("上报日志到 GitHub Issue");
        report.setOnClickListener(v -> reportLog());
        root.addView(report);

        Button pickInstall = new Button(this);
        pickInstall.setText("从文件导入模块");
        pickInstall.setOnClickListener(v -> pickFile());
        root.addView(pickInstall);

        Button storagePerm = new Button(this);
        storagePerm.setText("授予存储权限");
        storagePerm.setOnClickListener(v -> requestStoragePermission());
        root.addView(storagePerm);

        Button catalog = new Button(this);
        catalog.setText("组件目录（可安装/更新）");
        catalog.setOnClickListener(v -> showCatalog());
        root.addView(catalog);

        Button modules = new Button(this);
        modules.setText("模块列表");
        modules.setOnClickListener(v -> showModules());
        root.addView(modules);

        Button stopTargets = new Button(this);
        stopTargets.setText("终止目标应用");
        stopTargets.setOnClickListener(v -> stopTargets());
        root.addView(stopTargets);

        Button clearConfirm = new Button(this);
        clearConfirm.setText("清除确认密钥");
        clearConfirm.setOnClickListener(v -> clearConfirmKey());
        root.addView(clearConfirm);

        EditText deletePattern = new EditText(this);
        deletePattern.setHint("删除目标应用文件（文件名包含）");
        root.addView(deletePattern);
        Button deleteFiles = new Button(this);
        deleteFiles.setText("下次启动删除匹配文件");
        deleteFiles.setOnClickListener(v -> {
            try {
                java.nio.file.Files.write(
                        new java.io.File("/sdcard/lspbox/"
                                + "delete-pattern.txt").toPath(),
                        deletePattern.getText().toString()
                                .trim().getBytes("UTF-8"));
                setStatus("已设置，重启目标应用生效");
            } catch (Exception e) {
                setStatus("设置失败: " + e);
            }
        });
        root.addView(deleteFiles);

        TextView threadLabel = new TextView(this);
        threadLabel.setText("下载线程数（1-32，改完点保存，下次下载生效；改线程数后旧断点会重下）");
        threadLabel.setPadding(0, 48, 0, 8);
        root.addView(threadLabel);

        EditText threadEdit = new EditText(this);
        threadEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        threadEdit.setText(String.valueOf(downloadThreads()));
        root.addView(threadEdit);

        Button saveThreads = new Button(this);
        saveThreads.setText("保存下载线程数");
        saveThreads.setOnClickListener(v -> {
            try {
                int n = Integer.parseInt(threadEdit.getText().toString().trim());
                n = Math.max(1, Math.min(32, n));
                getSharedPreferences("lspbox", MODE_PRIVATE).edit()
                        .putInt("download_threads", n).apply();
                threadEdit.setText(String.valueOf(n));
                setStatus("下载线程数已保存：" + n);
            } catch (Exception e) {
                setStatus("线程数填数字 1-32");
            }
        });
        root.addView(saveThreads);

        TextView logLinkLabel = new TextView(this);
        logLinkLabel.setText("日志链接（填好点保存，点上传把日志 POST 过去）");
        logLinkLabel.setPadding(0, 48, 0, 8);
        root.addView(logLinkLabel);

        EditText logLinkEdit = new EditText(this);
        logLinkEdit.setText(getSharedPreferences("lspbox", MODE_PRIVATE)
                .getString("log_link", ""));
        root.addView(logLinkEdit);

        Button saveLogLink = new Button(this);
        saveLogLink.setText("保存日志链接");
        saveLogLink.setOnClickListener(v -> {
            String link = logLinkEdit.getText().toString().trim();
            getSharedPreferences("lspbox", MODE_PRIVATE).edit()
                    .putString("log_link", link).apply();
            writeLogLinkFile(link);
            setStatus(link.isEmpty() ? "日志链接已清空"
                    : "日志链接已保存");
        });
        root.addView(saveLogLink);

        Button uploadLog = new Button(this);
        uploadLog.setText("上传日志到链接");
        uploadLog.setOnClickListener(v -> uploadLogToLink(
                logLinkEdit.getText().toString().trim()));
        root.addView(uploadLog);

        ScrollView homeScroll = new ScrollView(this);
        homeScroll.addView(root);
        setContentView(homeScroll);
        requestStoragePermission();
    }


    // Modules read the link from shared storage and post their
    // log lines directly, so no manual upload is needed.
    private void writeLogLinkFile(String link) {
        try {
            java.io.File dir = new java.io.File("/sdcard/lspbox");
            dir.mkdirs();
            java.nio.file.Files.write(
                    new java.io.File(dir, "log-link.txt").toPath(),
                    link.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private void uploadLogToLink(String link) {
        if (link.isEmpty()) {
            setStatus("先填日志链接");
            return;
        }
        getSharedPreferences("lspbox", MODE_PRIVATE).edit()
                .putString("log_link", link).apply();
        writeLogLinkFile(link);
        setStatus("正在上传日志...");
        new Thread(() -> {
            try {
                java.io.File logFile = new java.io.File(
                        "/sdcard/lspbox/log.txt");
                byte[] body = java.nio.file.Files.readAllBytes(
                        logFile.toPath());
                java.net.HttpURLConnection conn =
                        (java.net.HttpURLConnection)
                                new java.net.URL(link).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("Content-Type",
                        "text/plain; charset=utf-8");
                try (java.io.OutputStream out =
                        conn.getOutputStream()) {
                    out.write(body);
                }
                int code = conn.getResponseCode();
                runOnUiThread(() -> setStatus(
                        "日志上传完成 HTTP " + code
                                + "（" + body.length + " 字节）"));
            } catch (Exception e) {
                runOnUiThread(() -> setStatus(
                        "日志上传失败：" + e.getMessage()));
            }
        }).start();
    }

    // First install needs shared-storage access for /sdcard/lspbox
    // (config, modules, logs, downloads). Ask at startup; on newer
    // Android versions the all-files access settings page is the
    // only route.
    private void requestStoragePermission() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30
                    && !android.os.Environment
                            .isExternalStorageManager()) {
                setStatus("需要存储权限才能读写 /sdcard/lspbox，"
                        + "请在设置页授予全部文件访问");
                Intent intent = new Intent(
                        android.provider.Settings
                                .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                return;
            }
            if (checkSelfPermission(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != android.content.pm.PackageManager
                            .PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        android.Manifest.permission
                                .READ_EXTERNAL_STORAGE,
                        android.Manifest.permission
                                .WRITE_EXTERNAL_STORAGE}, 1);
            }
        } catch (Exception e) {
            setStatus("存储权限请求失败：" + e.getMessage()
                    + "，请到系统设置里手动授予");
        }
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/vnd.android.package-archive",
                "application/octet-stream"});
        try {
            startActivityForResult(intent, 1001);
        } catch (Exception e) {
            setStatus("打开文件选择失败：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 1001 || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        setStatus("正在复制所选文件…");
        new Thread(() -> {
            try {
                File dir = new File("/sdcard/lspbox/modules");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                String name = "imported-" + System.currentTimeMillis() + ".apk";
                try (android.database.Cursor c = getContentResolver().query(
                        uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(
                                android.provider.OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0 && c.getString(idx) != null) {
                            name = c.getString(idx);
                        }
                    }
                } catch (Exception ignored) {
                }
                File out = new File(dir, name);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    long done = 0;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        setStatus("正在复制：" + (done / 1024) + " KB");
                    }
                }
                moduleEntries = null;
                PackageInfo imported = getPackageManager()
                        .getPackageArchiveInfo(out.getAbsolutePath(), 0);
                String ver = imported == null ? "?" : imported.versionName;
                File[] olds = dir.listFiles((d, n) -> n.endsWith(".apk"));
                if (olds != null && imported != null) {
                    for (File old : olds) {
                        if (old.equals(out)) continue;
                        PackageInfo op = getPackageManager()
                                .getPackageArchiveInfo(old.getAbsolutePath(), 0);
                        if (op != null && imported.packageName.equals(op.packageName)) {
                            //noinspection ResultOfMethodCallIgnored
                            old.delete();
                        }
                    }
                }
                setStatus("模块已导入：" + out.getName() + " 版本 " + ver
                        + "。到模块列表勾启用、填作用域保存");
            } catch (Exception e) {
                setStatus("复制失败：" + e.getMessage());
            }
        }).start();
    }

    private static class ModuleEntry {
        String pkg;
        String label;
        String apkPath;
        String scope;
        String version;
        boolean enabled = true;
        CheckBox enabledBox;
        EditText scopeEdit;
    }

    private List<ModuleEntry> scanModules() {
        List<ModuleEntry> out = new ArrayList<>();
        for (PackageInfo pi : getPackageManager().getInstalledPackages(
                android.content.pm.PackageManager.GET_META_DATA)) {
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null || ai.metaData == null) continue;
            if (!ai.metaData.getBoolean("xposedmodule", false)) continue;
            if (pi.packageName.equals(getPackageName())) continue;
            ModuleEntry e = new ModuleEntry();
            e.pkg = pi.packageName;
            e.label = String.valueOf(ai.loadLabel(getPackageManager()));
            e.version = pi.versionName;
            e.apkPath = ai.sourceDir;
            Object scope = ai.metaData.get("xposedscope");
            e.scope = scope == null ? "" : String.valueOf(scope);
            out.add(e);
        }
        applySavedConfig(out);
        File modDir = new File("/sdcard/lspbox/modules");
        File[] files = modDir.listFiles((d, n) -> n.endsWith(".apk"));
        if (files != null) {
            for (File f : files) {
                PackageInfo pi = getPackageManager().getPackageArchiveInfo(
                        f.getAbsolutePath(),
                        android.content.pm.PackageManager.GET_META_DATA);
                if (pi == null || pi.applicationInfo == null) continue;
                ApplicationInfo ai = pi.applicationInfo;
                if (ai.metaData == null
                        || !ai.metaData.getBoolean("xposedmodule", false)) continue;
                out.removeIf(e -> e.pkg.equals(pi.packageName));
                ModuleEntry e = new ModuleEntry();
                e.pkg = pi.packageName;
                e.label = f.getName();
                e.version = pi.versionName;
                e.apkPath = f.getAbsolutePath();
                Object scope = ai.metaData.get("xposedscope");
                e.scope = scope == null ? "" : String.valueOf(scope);
                out.add(e);
            }
        }
        applySavedConfig(out);
        return out;
    }

    private void applySavedConfig(List<ModuleEntry> entries) {
        try {
            File f = new File("/sdcard/lspbox/config.json");
            if (!f.isFile()) return;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            JSONArray arr = new JSONObject(sb.toString()).optJSONArray("modules");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                for (ModuleEntry e : entries) {
                    if (e.apkPath.equals(m.optString("file"))) {
                        e.enabled = m.optBoolean("enabled", true);
                        JSONArray scope = m.optJSONArray("scope");
                        if (scope != null) {
                            StringBuilder ss = new StringBuilder();
                            for (int j = 0; j < scope.length(); j++) {
                                if (ss.length() > 0) ss.append(",");
                                ss.append(scope.optString(j));
                            }
                            e.scope = ss.toString();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void clearConfirmKey() {
        try {
            java.io.File f = new java.io.File(
                    "/sdcard/lspbox/vault-entries.json");
            String text = new String(
                    java.nio.file.Files.readAllBytes(
                            f.toPath()), "UTF-8");
            org.json.JSONObject root =
                    new org.json.JSONObject(text);
            int removed = 0;
            java.util.Iterator<String> keys = root.keys();
            java.util.List<String> drop =
                    new java.util.ArrayList<>();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k.contains("confirmation")) {
                    drop.add(k);
                }
            }
            for (String k : drop) {
                root.remove(k);
                removed++;
            }
            java.nio.file.Files.write(f.toPath(),
                    root.toString().getBytes("UTF-8"));
            setStatus("已清除确认密钥 " + removed + " 个");
        } catch (Exception e) {
            setStatus("清除失败: " + e);
        }
    }

    private void stopTargets() {
        java.util.Set<String> pkgs =
                new java.util.LinkedHashSet<>();
        try {
            java.io.File f =
                    new java.io.File("/sdcard/lspbox/config.json");
            String text = new String(
                    java.nio.file.Files.readAllBytes(
                            f.toPath()), "UTF-8");
            org.json.JSONArray modules =
                    new org.json.JSONObject(text)
                            .optJSONArray("modules");
            if (modules != null) {
                for (int i = 0; i < modules.length(); i++) {
                    org.json.JSONArray scope = modules
                            .getJSONObject(i)
                            .optJSONArray("scope");
                    if (scope != null) {
                        for (int j = 0; j < scope.length();
                                j++) {
                            String pkg = scope.optString(j);
                            if (pkg != null
                                    && !pkg.isEmpty()) {
                                pkgs.add(pkg.trim());
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        android.app.ActivityManager am =
                (android.app.ActivityManager)
                        getSystemService(ACTIVITY_SERVICE);
        int stopped = 0;
        for (String pkg : pkgs) {
            try {
                am.killBackgroundProcesses(pkg);
                stopped++;
            } catch (Throwable ignored) {
            }
        }
        status.setText(stopped == 0
                ? "没有作用域目标应用"
                : "已终止 " + stopped + " 个目标应用");
    }

    private void showModules() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        if (moduleEntries == null) moduleEntries = scanModules();
        List<ModuleEntry> entries = moduleEntries;
        if (entries.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("空间内没有已安装的模块。先把模块 APK 装进本体空间。");
            root.addView(tv);
        }
        for (ModuleEntry e : entries) {
            TextView tv = new TextView(this);
            tv.setText(e.label + " " + (e.version == null ? "" : e.version)
                    + " (" + e.pkg + ")");
            tv.setTextSize(16);
            root.addView(tv);
            e.enabledBox = new CheckBox(this);
            e.enabledBox.setText("启用");
            e.enabledBox.setChecked(e.enabled);
            e.enabledBox.setOnCheckedChangeListener(
                    (v, checked) -> e.enabled = checked);
            root.addView(e.enabledBox);
            e.scopeEdit = new EditText(this);
            e.scopeEdit.setHint("作用域包名，逗号分隔");
            if (e.scopeEdit.getText().length() > 0) {
                e.scope = e.scopeEdit.getText().toString();
            }
            e.scopeEdit.setText(e.scope);
            root.addView(e.scopeEdit);
            Button pickScope = new Button(this);
            pickScope.setText("勾选作用域应用");
            pickScope.setOnClickListener(v -> showScopePicker(e));
            root.addView(pickScope);
        }
        Button backModules = new Button(this);
        backModules.setText("返回");
        backModules.setOnClickListener(v -> recreate());
        root.addView(backModules);
        Button save = new Button(this);
        save.setText("保存配置");
        save.setOnClickListener(v -> saveConfig(entries));
        root.addView(save);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void showScopePicker(ModuleEntry entry) {
        java.util.Set<String> selected = new java.util.HashSet<>();
        for (String pkg : entry.scopeEdit.getText().toString().split(",")) {
            String t = pkg.trim();
            if (!t.isEmpty()) selected.add(t);
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        List<CheckBox> boxes = new ArrayList<>();
        for (PackageInfo pi : getPackageManager().getInstalledPackages(0)) {
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null) continue;
            CheckBox box = new CheckBox(this);
            box.setText(ai.loadLabel(getPackageManager())
                    + " (" + pi.packageName + ")");
            box.setTag(pi.packageName);
            box.setChecked(selected.contains(pi.packageName));
            boxes.add(box);
            root.addView(box);
        }
        Button backScope = new Button(this);
        backScope.setText("返回（不保存勾选）");
        backScope.setOnClickListener(v -> showModules());
        root.addView(backScope);
        Button done = new Button(this);
        done.setText("确定");
        done.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder();
            for (CheckBox box : boxes) {
                if (box.isChecked()) {
                    if (sb.length() > 0) sb.append(",");
                    sb.append(box.getTag());
                }
            }
            entry.scope = sb.toString();
            entry.scopeEdit.setText(entry.scope);
            showModules();
        });
        root.addView(done);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void saveConfig(List<ModuleEntry> entries) {
        try {
            JSONArray arr = new JSONArray();
            for (ModuleEntry e : entries) {
                JSONObject m = new JSONObject();
                m.put("file", e.apkPath);
                m.put("enabled", e.enabledBox.isChecked());
                JSONArray scope = new JSONArray();
                for (String pkg : e.scopeEdit.getText().toString().split(",")) {
                    String t = pkg.trim();
                    if (!t.isEmpty()) scope.put(t);
                }
                m.put("scope", scope);
                arr.put(m);
            }
            JSONObject config = new JSONObject();
            config.put("modules", arr);
            File dir = new File("/sdcard/lspbox");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            try (FileWriter w = new FileWriter(new File(dir, "config.json"))) {
                w.write(config.toString());
            }
            android.widget.Toast.makeText(this,
                    "配置已保存，重启目标应用生效",
                    android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception ex) {
            android.widget.Toast.makeText(this,
                    "保存失败：" + ex.getMessage(),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private String readLog() {
        File f = new File("/sdcard/lspbox/log.txt");
        if (!f.isFile()) return "暂无日志（" + f + " 不存在）";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append("\n");
        } catch (Exception e) {
            return "读日志失败：" + e.getMessage();
        }
        return sb.toString();
    }

    private void showLog() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        String log = readLog();

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        EditText searchEdit = new EditText(this);
        searchEdit.setHint("查找日志");
        searchEdit.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(searchEdit);
        root.addView(bar);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button backLog = new Button(this);
        backLog.setText("返回");
        backLog.setOnClickListener(v -> recreate());
        buttons.addView(backLog);
        Button copy = new Button(this);
        copy.setText("复制全部");
        buttons.addView(copy);
        Button clear = new Button(this);
        clear.setText("清空日志");
        buttons.addView(clear);
        Button refresh = new Button(this);
        refresh.setText("刷新");
        buttons.addView(refresh);
        root.addView(buttons);

        ScrollView scroll = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(log);
        tv.setTextSize(12);
        tv.setPadding(24, 24, 24, 24);
        tv.setTextIsSelectable(true);
        scroll.addView(tv);
        root.addView(scroll);

        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("lspbox-log", tv.getText()));
                copy.setText("已复制");
            }
        });
        clear.setOnClickListener(v -> {
            //noinspection ResultOfMethodCallIgnored
            new File("/sdcard/lspbox/log.txt").delete();
            //noinspection ResultOfMethodCallIgnored
            new File("/sdcard/lspbox/log.old.txt").delete();
            tv.setText("");
            clear.setText("已清空");
        });
        refresh.setOnClickListener(v -> showLog());
        searchEdit.addTextChangedListener(
                new LogSearchWatcher(tv, log));
        setContentView(root);
    }


    static class LogSearchWatcher implements android.text.TextWatcher {
        private final TextView tv;
        private final String log;

        LogSearchWatcher(TextView tv, String log) {
            this.tv = tv;
            this.log = log;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int a, int b,
                                      int c) {
        }

        @Override
        public void onTextChanged(CharSequence s, int a, int b, int c) {
        }

        @Override
        public void afterTextChanged(android.text.Editable e) {
            String needle = e.toString().trim().toLowerCase();
            if (needle.isEmpty()) {
                tv.setText(log);
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String line : log.split("\\n")) {
                if (line.toLowerCase().contains(needle)) {
                    sb.append(line).append("\n");
                }
            }
            tv.setText(sb.length() == 0 ? "没有匹配行" : sb.toString());
        }
    }

    private void reportLog() {
        try {
            String log = readLog();
            if (log.length() > 6000) log = log.substring(log.length() - 6000);
            String body = "LSPBox Manager " + currentVersion() + "\n\n```\n"
                    + log + "\n```";
            String url = "https://github.com/zeronetizen/lspbox/issues/new?title="
                    + URLEncoder.encode("日志上报", "UTF-8")
                    + "&body=" + URLEncoder.encode(body, "UTF-8");
            WebView web = new WebView(this);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setDomStorageEnabled(true);
            web.loadUrl(url);
            setContentView(web);
        } catch (Exception e) {
            setStatus("打开 Issue 页失败：" + e.getMessage());
        }
    }

    private String bodyVersion() {
        // The body reports its real installed version through shared
        // storage on start; the preference is only a legacy fallback.
        try {
            java.io.File f = new java.io.File(
                    "/sdcard/lspbox/body-version.txt");
            if (f.isFile()) {
                String v = new String(java.nio.file.Files.readAllBytes(
                        f.toPath()), StandardCharsets.UTF_8).trim();
                if (!v.isEmpty()) return v;
            }
        } catch (Exception ignored) {
        }
        return getSharedPreferences("lspbox", MODE_PRIVATE)
                .getString("body_version", "0.0.0");
    }

    private String currentVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    private void setStatus(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private void checkUpdate(boolean body) {
        setStatus("正在检查更新…");
        new Thread(() -> {
            try {
                String tag = latestTag();
                String latest = componentVersion(tag, body ? "body" : "manager");
                String current = body ? bodyVersion() : currentVersion();
                if (latest.isEmpty() || compareVersion(latest, current) <= 0) {
                    setStatus("已是最新版（当前 " + current
                            + (latest.isEmpty() ? "" : "，最新 " + latest) + "）");
                    return;
                }
                String asset = body ? "lspbox-gbox.apk" : "lspbox-manager.apk";
                String apkUrl = DOWNLOAD_BASE + "v" + tag + "/" + asset;
                setStatus("发现新版 " + latest + "，正在下载…");
                File apk = downloadWithFallback(apkUrl, (body ? "lspbox-gbox-" : "lspbox-manager-") + latest + ".apk");
                if (body) {
                    // The body is the host app itself: it cannot be
                    // installed from inside its own container (a session
                    // install here would clone it into the space). Leave
                    // the APK in the shared updates directory for the
                    // host to install over the current body. Do not mark
                    // the version as updated; the new body reports its
                    // own version on start.
                    // Ask the body process to hand this APK to the
                    // system installer on the host.
                    try (java.io.FileWriter w = new java.io.FileWriter(
                            "/sdcard/lspbox/install-request.txt")) {
                        w.write(apk.getName());
                    }
                    setStatus("本体 " + latest + " 已下载，正在通知本体调用系统安装，请留意系统安装确认弹窗。若无弹窗，文件在 "
                            + apk.getAbsolutePath());
                    return;
                }
                setStatus("下载完成，正在拉起安装…");
                install(apk);
            } catch (Exception e) {
                setStatus("检查更新失败：" + e.getMessage());
            }
        }).start();
    }


    // Modules shipped in our own releases, by package name:
    // {versions.json component, release asset file name}.
    private static final String[][] KNOWN_MODULES = {
            {"com.lspbox.okmodule", "okmodule", "lspbox-okmodule.apk"},
            {"com.lspbox.testmodule", "testmodule",
                    "lspbox-testmodule.apk"},
            {"com.lspbox.amodule", "amodule", "lspbox-amodule.apk"},
            {"com.lspbox.credmodule", "credmodule",
                    "lspbox-credmodule.apk"},
    };


    // Every component shipped in our releases:
    // {component, label, asset, package, kind}
    // kind: module = file in modules dir, app = session install in
    // space, body = host install request, manager = self update.
    private static final String[][] COMPONENTS = {
            {"body", "本体 (GBox)", "lspbox-gbox.apk",
                    "com.gbox.android", "body"},
            {"manager", "管理端", "lspbox-manager.apk",
                    "com.lspbox.manager", "manager"},
            {"okmodule", "OkHttp 模块", "lspbox-okmodule.apk",
                    "com.lspbox.okmodule", "module"},
            {"provider", "凭证提供方", "lspbox-provider.apk",
                    "com.lspbox.provider", "app"},
            {"credmodule", "凭证模块", "lspbox-credmodule.apk",
                    "com.lspbox.credmodule", "module"},
            {"testmodule", "测试模块", "lspbox-testmodule.apk",
                    "com.lspbox.testmodule", "module"},
            {"amodule", "A 模块", "lspbox-amodule.apk",
                    "com.lspbox.amodule", "module"},
            {"aapp", "A 应用", "lspbox-aapp.apk",
                    "com.lspbox.aapp", "app"},
    };

    private String installedVersion(String[] comp) {
        try {
            if (comp[4].equals("body")) return bodyVersion();
            if (comp[4].equals("manager")) return currentVersion();
            if (comp[4].equals("module")) {
                for (ModuleEntry e : scanModules()) {
                    if (e.pkg.equals(comp[3])) return e.version;
                }
                return null;
            }
            PackageInfo pi = getPackageManager()
                    .getPackageInfo(comp[3], 0);
            return pi.versionName;
        } catch (Exception e) {
            return null;
        }
    }

    private void showCatalog() {
        setStatus("正在读取组件目录…");
        new Thread(() -> {
            try {
                String tag = latestTag();
                java.util.Map<String, String> latest =
                        new java.util.HashMap<>();
                for (String[] comp : COMPONENTS) {
                    latest.put(comp[0], componentVersion(tag, comp[0]));
                }
                runOnUiThread(() -> renderCatalog(tag, latest));
            } catch (Exception e) {
                setStatus("读取组件目录失败：" + e.getMessage());
            }
        }).start();
    }

    private void renderCatalog(String tag,
                               java.util.Map<String, String> latest) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);
        TextView title = new TextView(this);
        title.setText("组件目录（Release v" + tag + "）");
        title.setTextSize(20);
        root.addView(title);
        TextView note = new TextView(this);
        note.setText("模块下载后放进模块目录，在模块列表里启用和勾作用域；"
                + "应用类组件直接安装到空间；本体走系统安装确认。");
        note.setPadding(0, 16, 0, 16);
        root.addView(note);
        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, 8, 0, 8);
        root.addView(status);
        for (String[] comp : COMPONENTS) {
            String installed = installedVersion(comp);
            String newest = latest.get(comp[0]);
            TextView label = new TextView(this);
            label.setText(comp[1] + "  已装 "
                    + (installed == null ? "未安装" : installed)
                    + "  最新 " + newest);
            label.setPadding(0, 24, 0, 8);
            root.addView(label);
            Button action = new Button(this);
            boolean upToDate = installed != null && newest != null
                    && compareVersion(newest, installed) <= 0;
            action.setText(upToDate ? "已是最新"
                    : installed == null ? "下载安装" : "更新到 " + newest);
            action.setEnabled(!upToDate);
            action.setOnClickListener(v ->
                    installComponent(tag, comp, newest));
            root.addView(action);
        }
        Button back = new Button(this);
        back.setText("返回");
        back.setOnClickListener(v -> recreate());
        root.addView(back);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void installComponent(String tag, String[] comp,
                                  String newest) {
        new Thread(() -> {
            try {
                setStatus("正在下载 " + comp[1] + " " + newest + "…");
                File apk = downloadWithFallback(DOWNLOAD_BASE + "v"
                        + tag + "/" + comp[2], comp[2]);
                if (comp[4].equals("module")) {
                    installModuleFile(apk, comp[3], comp[2]);
                    moduleEntries = null;
                    setStatus(comp[1] + " 已放入模块目录，"
                            + "去模块列表启用并勾作用域，重启目标应用生效");
                } else if (comp[4].equals("body")) {
                    try (java.io.FileWriter w = new java.io.FileWriter(
                            "/sdcard/lspbox/install-request.txt")) {
                        w.write(apk.getName());
                    }
                    setStatus("本体已下载，正在通知本体调用系统安装，"
                            + "请留意系统安装确认弹窗");
                } else {
                    setStatus("下载完成，正在拉起安装…");
                    install(apk);
                }
            } catch (Exception e) {
                setStatus("安装 " + comp[1] + " 失败：" + e.getMessage());
            }
        }).start();
    }

    private void checkModuleUpdates() {
        setStatus("正在检查模块更新…");
        new Thread(() -> {
            try {
                String tag = latestTag();
                List<ModuleEntry> entries = scanModules();
                StringBuilder report = new StringBuilder();
                for (String[] known : KNOWN_MODULES) {
                    ModuleEntry current = null;
                    for (ModuleEntry e : entries) {
                        if (e.pkg.equals(known[0])) current = e;
                    }
                    if (current == null) continue;
                    String latest = componentVersion(tag, known[1]);
                    if (latest.isEmpty()
                            || compareVersion(latest,
                                    current.version == null
                                            ? "0.0.0" : current.version)
                                    <= 0) {
                        report.append(known[1]).append(" 已是最新（")
                                .append(current.version).append("）\n");
                        continue;
                    }
                    setStatus("发现模块新版 " + known[1] + " " + latest
                            + "，正在下载…");
                    File apk = downloadWithFallback(DOWNLOAD_BASE + "v"
                            + tag + "/" + known[2], known[2]);
                    installModuleFile(apk, known[0], known[2]);
                    report.append(known[1]).append(" 已更新到 ")
                            .append(latest).append("\n");
                }
                moduleEntries = null;
                if (report.length() == 0) {
                    setStatus("没有可更新的已知模块");
                } else {
                    setStatus(report.toString().trim()
                            + "\n重启目标应用后生效");
                }
            } catch (Exception e) {
                setStatus("检查模块更新失败：" + e.getMessage());
            }
        }).start();
    }

    // Replace same-package module files in the modules directory with the
    // downloaded one and point config.json at the new path, preserving
    // enabled/scope settings.
    private void installModuleFile(File apk, String pkg, String fileName)
            throws Exception {
        File modDir = new File("/sdcard/lspbox/modules");
        //noinspection ResultOfMethodCallIgnored
        modDir.mkdirs();
        File dest = new File(modDir, fileName);
        List<String> oldPaths = new ArrayList<>();
        File[] files = modDir.listFiles((d, n) -> n.endsWith(".apk"));
        if (files != null) {
            for (File f : files) {
                PackageInfo pi = getPackageManager()
                        .getPackageArchiveInfo(f.getAbsolutePath(), 0);
                if (pi != null && pkg.equals(pi.packageName)) {
                    oldPaths.add(f.getAbsolutePath());
                    if (!f.equals(dest)) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        }
        java.nio.file.Files.copy(apk.toPath(), dest.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        File configFile = new File("/sdcard/lspbox/config.json");
        if (configFile.isFile() && !oldPaths.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(
                            new java.io.FileInputStream(configFile),
                            StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            JSONObject config = new JSONObject(sb.toString());
            JSONArray arr = config.optJSONArray("modules");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.optJSONObject(i);
                    if (m != null
                            && oldPaths.contains(m.optString("file"))) {
                        m.put("file", dest.getAbsolutePath());
                    }
                }
                try (java.io.FileWriter w =
                             new java.io.FileWriter(configFile)) {
                    w.write(config.toString());
                }
            }
        }
    }

    private String componentVersion(String tag, String component) {
        String[] prefixes = {"https://gh-proxy.com/", ""};
        for (String prefix : prefixes) {
            try {
                String text = fetchText(prefix + DOWNLOAD_BASE + "v" + tag
                        + "/versions.json");
                String v = new JSONObject(text).optString(component, "");
                if (!v.isEmpty()) return v;
            } catch (Exception ignored) {
            }
        }
        return tag;
    }

    private String latestTag() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(RELEASES_URL).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "lspbox-manager");
        int code = conn.getResponseCode();
        String location = conn.getHeaderField("Location");
        conn.disconnect();
        if ((code == 301 || code == 302) && location != null) {
            String tag = location.substring(location.lastIndexOf('/') + 1);
            return tag.startsWith("v") ? tag.substring(1) : tag;
        }
        throw new Exception("HTTP " + code);
    }

    private String findApkUrl(JSONArray assets, boolean body) {
        if (assets == null) {
            return null;
        }
        String fallback = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            String url = asset.optString("browser_download_url", "");
            if (name.endsWith(".apk") && !url.isEmpty()) {
                if (body ? name.contains("gbox") : name.contains("manager")) {
                    return url;
                }
                fallback = url;
            }
        }
        return fallback;
    }

    private String fetchText(String url) throws Exception {
        HttpURLConnection conn = open(url);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private File downloadWithFallback(String url, String fileName) throws Exception {
        String[] prefixes = {"https://gh-proxy.com/", ""};
        Exception last = null;
        for (String prefix : prefixes) {
            try {
                return download(prefix + url, fileName);
            } catch (Exception e) {
                last = e;
                setStatus("下载失败（" + (prefix.isEmpty() ? "直连" : "镜像")
                        + "）：" + e.getMessage() + "，换线路重试…");
            }
        }
        throw last;
    }

    private File download(String url, String fileName) throws Exception {
        File dir = new File("/sdcard/lspbox/updates");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File out = dir.isDirectory() ? new File(dir, fileName)
                : new File(getCacheDir(), fileName);
        long total = probeLength(url);
        if (total > 1024 * 1024) {
            downloadParallel(url, out, total, fileName);
        } else {
            downloadSingle(url, out, total, fileName);
        }
        return out;
    }

    private long probeLength(String url) {
        try {
            HttpURLConnection conn = open(url);
            long len = conn.getContentLengthLong();
            conn.disconnect();
            return len;
        } catch (Exception e) {
            return -1;
        }
    }

    private int downloadThreads() {
        int n = getSharedPreferences("lspbox", MODE_PRIVATE)
                .getInt("download_threads", 8);
        return Math.max(1, Math.min(32, n));
    }

    // Dynamic pieces: the file is split into many small pieces and each
    // worker pulls the next piece when it finishes one, so fast
    // connections take more pieces and the tail is at most one piece
    // instead of one whole static chunk. Resume state is per piece.
    private void downloadParallel(String url, File out, long total,
                                  String fileName) throws Exception {
        int threads = downloadThreads();
        long pieceSize = Math.max(256L * 1024,
                Math.min(2L * 1024 * 1024, total / (threads * 8L)));
        int pieces = (int) ((total + pieceSize - 1) / pieceSize);
        File part = new File(out.getAbsolutePath() + ".part");
        File stateFile = new File(out.getAbsolutePath() + ".state");
        long[] pieceDone = new long[pieces];
        boolean resume = part.isFile() && part.length() == total
                && stateFile.isFile();
        if (resume) {
            try {
                String[] parts = new String(java.nio.file.Files
                        .readAllBytes(stateFile.toPath()),
                        StandardCharsets.UTF_8).trim().split(",");
                if (parts.length != pieces + 3
                        || !"v2".equals(parts[0])
                        || Long.parseLong(parts[1]) != total
                        || Long.parseLong(parts[2]) != pieceSize) {
                    resume = false;
                } else {
                    for (int i = 0; i < pieces; i++) {
                        pieceDone[i] = Long.parseLong(parts[i + 3]);
                    }
                }
            } catch (Exception e) {
                resume = false;
            }
        }
        if (!resume) {
            try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                raf.setLength(total);
            }
            java.util.Arrays.fill(pieceDone, 0);
        } else {
            setStatus("断点续下 " + fileName + "…");
        }
        AtomicLong done = new AtomicLong(0);
        for (long d : pieceDone) done.addAndGet(d);
        java.util.concurrent.atomic.AtomicInteger nextPiece =
                new java.util.concurrent.atomic.AtomicInteger(0);
        Exception[] errors = new Exception[threads];
        Thread[] workers = new Thread[threads];
        Object stateLock = new Object();
        long[] lastStateWrite = {0};
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            workers[i] = new Thread(() -> {
                try {
                    int piece;
                    while ((piece = nextPiece.getAndIncrement()) < pieces) {
                        long pieceStart = piece * pieceSize;
                        long pieceEnd = Math.min(total - 1,
                                pieceStart + pieceSize - 1);
                        long pieceLen = pieceEnd - pieceStart + 1;
                        if (pieceDone[piece] >= pieceLen) continue;
                        final int pieceIdx = piece;
                        Exception lastError = null;
                        for (int attempt = 0; attempt < 3; attempt++) {
                            try {
                                downloadPiece(url, part,
                                        pieceStart + pieceDone[piece],
                                        pieceEnd, n -> {
                                            pieceDone[pieceIdx] += n;
                                            long d = done.addAndGet(n);
                                            setStatus("正在下载 " + fileName
                                                    + "：" + (d * 100 / total)
                                                    + "% (" + (d / 1024)
                                                    + "/" + (total / 1024)
                                                    + " KB)");
                                        });
                                lastError = null;
                                break;
                            } catch (Exception e) {
                                lastError = e;
                            }
                        }
                        synchronized (stateLock) {
                            writeDownloadState(stateFile, total, pieceSize,
                                    pieceDone);
                            lastStateWrite[0] =
                                    System.currentTimeMillis();
                        }
                        if (lastError != null) throw lastError;
                    }
                } catch (Exception e) {
                    errors[idx] = e;
                }
            });
            workers[i].start();
        }
        for (Thread t : workers) if (t != null) t.join();
        for (Exception e : errors) if (e != null) throw e;
        if (out.exists()) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
        }
        if (!part.renameTo(out)) throw new Exception("rename failed");
        //noinspection ResultOfMethodCallIgnored
        stateFile.delete();
    }

    private interface ProgressSink {
        void onBytes(long n);
    }

    private void downloadPiece(String url, File part, long start, long end,
                               ProgressSink sink) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(300000);
        conn.setRequestProperty("User-Agent", "lspbox-manager");
        conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
        int code = conn.getResponseCode();
        if (code != 206) throw new Exception("HTTP " + code);
        try (InputStream in = conn.getInputStream();
             RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
            raf.seek(start);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                raf.write(buf, 0, n);
                sink.onBytes(n);
            }
        } finally {
            conn.disconnect();
        }
    }

    private void writeDownloadState(File stateFile, long total,
                                    long pieceSize, long[] pieceDone) {
        StringBuilder sb = new StringBuilder("v2,")
                .append(total).append(",").append(pieceSize);
        for (long d : pieceDone) sb.append(",").append(d);
        try (FileWriter w = new FileWriter(stateFile)) {
            w.write(sb.toString());
        } catch (Exception ignored) {
        }
    }

    private void downloadSingle(String url, File out, long total,
                                String fileName) throws Exception {
        HttpURLConnection conn = open(url);
        try (InputStream in = conn.getInputStream();
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            long done = 0;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                if (total > 0) {
                    setStatus("正在下载 " + fileName + "："
                            + (done * 100 / total) + "% (" + (done / 1024)
                            + "/" + (total / 1024) + " KB)");
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(300000);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "lspbox-manager");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code);
        }
        return conn;
    }

    private void install(File apk) {
        new Thread(() -> {
            try {
                android.content.pm.PackageInstaller installer =
                        getPackageManager().getPackageInstaller();
                android.content.pm.PackageInstaller.SessionParams params =
                        new android.content.pm.PackageInstaller.SessionParams(
                                android.content.pm.PackageInstaller.SessionParams
                                        .MODE_FULL_INSTALL);
                int sessionId = installer.createSession(params);
                android.content.pm.PackageInstaller.Session session =
                        installer.openSession(sessionId);
                try (java.io.OutputStream out = session.openWrite(
                        "apk", 0, apk.length());
                     InputStream in = new java.io.FileInputStream(apk)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    session.fsync(out);
                }
                Intent intent = new Intent(this, MainActivity.class);
                android.app.PendingIntent pending = android.app.PendingIntent
                        .getActivity(this, sessionId, intent,
                                android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                        | android.app.PendingIntent.FLAG_MUTABLE);
                session.commit(pending.getIntentSender());
                session.close();
                setStatus("已提交安装会话；若弹出确认请点安装。"
                        + "若仍无反应，文件在 " + apk.getAbsolutePath());
            } catch (Exception e) {
                setStatus("会话安装失败：" + e.getMessage()
                        + "。文件在 " + apk.getAbsolutePath()
                        + "，请用本体空间的安装/克隆功能手动安装");
            }
        }).start();
    }

    static int compareVersion(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parsePart(pa[i]) : 0;
            int vb = i < pb.length ? parsePart(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parsePart(String s) {
        StringBuilder digits = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (Character.isDigit(c)) {
                digits.append(c);
            } else {
                break;
            }
        }
        return digits.length() == 0 ? 0 : Integer.parseInt(digits.toString());
    }
}

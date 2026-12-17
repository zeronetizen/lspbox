package com.lspbox.testmodule;

import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String msg = "testmodule loaded into pkg=" + lpparam.packageName
                + " process=" + lpparam.processName;
        Log.i("LSPBoxTest", msg);
        try {
            File dir = new File("/sdcard/lspbox");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            try (FileWriter w = new FileWriter(new File(dir, "module-test.log"), true)) {
                w.write(ts + " " + msg + "\n");
            }
        } catch (Throwable ignored) {
        }
    }
}

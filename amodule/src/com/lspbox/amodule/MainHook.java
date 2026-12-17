package com.lspbox.amodule;

import android.util.Log;
import android.widget.TextView;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"com.lspbox.aapp".equals(lpparam.packageName)) return;
        Log.i("LSPBoxA", "A module loaded into " + lpparam.packageName);
        XposedHelpers.findAndHookMethod(TextView.class, "setText",
                CharSequence.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if ("A app original text".equals(String.valueOf(param.args[0]))) {
                            param.args[0] = "Hooked by A module!";
                        }
                    }
                });
    }
}

package com.lspbox.okmodule;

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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Generic OkHttp interceptor module.
 * Rules file: /sdcard/lspbox/okhttp-rules.json
 * {"rules":[{"urlContains":"/path","set":{"field":"value"}}]}
 * For matching requests with a JSON body, sets the given top-level fields.
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "LSPBoxOk";
    private JSONArray rules;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        rules = readRules();
        if (rules == null || rules.length() == 0) {
            log("no rules, idle in " + lpparam.packageName);
            return;
        }
        try {
            Class<?> builderCls = XposedHelpers.findClass(
                    "okhttp3.OkHttpClient$Builder", lpparam.classLoader);
            XposedHelpers.findAndHookMethod(builderCls, "build",
                    new BuildHook(lpparam.classLoader, rules));
            log("okhttp builder hooked in " + lpparam.packageName);
        } catch (Throwable t) {
            log("no okhttp in " + lpparam.packageName + ": " + t);
        }
    }

    static void log(String msg) {
        Log.i(TAG, msg);
        try {
            File dir = new File("/sdcard/lspbox");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            try (FileWriter w = new FileWriter(new File(dir, "log.txt"), true)) {
                w.write(ts + " OK " + msg + "\n");
            }
        } catch (Throwable ignored) {
        }
    }

    private JSONArray readRules() {
        File f = new File("/sdcard/lspbox/okhttp-rules.json");
        if (!f.isFile()) return null;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return new JSONObject(sb.toString()).optJSONArray("rules");
        } catch (Throwable t) {
            log("read rules failed: " + t);
            return null;
        }
    }

    static class BuildHook extends XC_MethodHook {
        private final ClassLoader cl;
        private final JSONArray rules;

        BuildHook(ClassLoader cl, JSONArray rules) {
            this.cl = cl;
            this.rules = rules;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Class<?> interceptorCls = XposedHelpers.findClass(
                        "okhttp3.Interceptor", cl);
                Object interceptor = Proxy.newProxyInstance(cl,
                        new Class<?>[]{interceptorCls},
                        new InterceptHandler(cl, rules));
                Method add = param.thisObject.getClass().getMethod(
                        "addInterceptor", interceptorCls);
                add.invoke(param.thisObject, interceptor);
            } catch (Throwable t) {
                log("add interceptor failed: " + t);
            }
        }
    }

    static class InterceptHandler implements InvocationHandler {
        private final ClassLoader cl;
        private final JSONArray rules;

        InterceptHandler(ClassLoader cl, JSONArray rules) {
            this.cl = cl;
            this.rules = rules;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args)
                throws Throwable {
            Object chain = args[0];
            Object request = chain.getClass().getMethod("request").invoke(chain);
            Object newRequest = maybeRewrite(request);
            Method proceed = chain.getClass().getMethod("proceed",
                    XposedHelpers.findClass("okhttp3.Request", cl));
            return proceed.invoke(chain, newRequest);
        }

        private Object maybeRewrite(Object request) {
            try {
                Object url = request.getClass().getMethod("url").invoke(request);
                String urlStr = String.valueOf(url);
                JSONObject set = null;
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject rule = rules.optJSONObject(i);
                    if (rule == null) continue;
                    if (urlStr.contains(rule.optString("urlContains", "\0"))) {
                        set = rule.optJSONObject("set");
                        break;
                    }
                }
                if (set == null) return request;
                Object body = request.getClass().getMethod("body").invoke(request);
                if (body == null) return request;
                Class<?> bufferCls = XposedHelpers.findClass("okio.Buffer", cl);
                Object buffer = bufferCls.newInstance();
                body.getClass().getMethod("writeTo",
                        XposedHelpers.findClass("okio.BufferedSink", cl))
                        .invoke(body, buffer);
                String text = (String) bufferCls.getMethod("readUtf8")
                        .invoke(buffer);
                JSONObject json = new JSONObject(text);
                Iterator<String> keys = set.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    json.put(k, set.get(k));
                }
                Object mediaType = body.getClass().getMethod("contentType")
                        .invoke(body);
                Class<?> requestBodyCls = XposedHelpers.findClass(
                        "okhttp3.RequestBody", cl);
                Object newBody = requestBodyCls.getMethod("create",
                        XposedHelpers.findClass("okhttp3.MediaType", cl),
                        String.class).invoke(null, mediaType, json.toString());
                Object builder = request.getClass().getMethod("newBuilder")
                        .invoke(request);
                String httpMethod = (String) request.getClass()
                        .getMethod("method").invoke(request);
                builder.getClass().getMethod("method", String.class,
                        requestBodyCls).invoke(builder, httpMethod, newBody);
                Object rebuilt = builder.getClass().getMethod("build")
                        .invoke(builder);
                log("rewrote request " + urlStr);
                return rebuilt;
            } catch (Throwable t) {
                log("rewrite failed, pass through: " + t);
                return request;
            }
        }
    }
}

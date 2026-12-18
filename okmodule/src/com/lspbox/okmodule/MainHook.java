package com.lspbox.okmodule;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Generic OkHttp interceptor module.
 * Rules file: /sdcard/lspbox/okhttp-rules.json
 * {"rules":[{"urlContains":"/path","set":{"field":"value"}}]}
 * For matching requests with a JSON body, sets the given top-level fields.
 *
 * Member lookup is by signature, not name: R8-renamed apps keep OkHttp
 * class names but rename methods/fields to single letters, so name-based
 * lookup (build/addInterceptor/url/body/...) fails there. Signatures are
 * stable across renamed and unrenamed builds.
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "LSPBoxOk";
    private static volatile boolean installed;
    private JSONArray rules;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        rules = readRules();
        if (rules == null || rules.length() == 0) {
            log("no rules, idle in " + lpparam.packageName);
            return;
        }
        // At load-package time the given class loader may not see the
        // app dex yet (container stub loader). Try it and the thread
        // context loader now; if neither works, defer to
        // Application.attach, where the real app class loader exists.
        if (tryInstall(lpparam.classLoader, lpparam.packageName)) return;
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl != lpparam.classLoader
                && tryInstall(tccl, lpparam.packageName)) return;
        final String pkg = lpparam.packageName;
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach",
                    Context.class, new AttachHook(pkg, rules));
            log("okhttp not visible yet in " + pkg
                    + ", waiting for Application.attach");
        } catch (Throwable t) {
            log("no okhttp in " + pkg + ": " + t);
        }
    }

    boolean tryInstall(ClassLoader cl, String pkg) {
        if (installed) return true;
        if (cl == null) return false;
        try {
            Class<?> builderCls = XposedHelpers.findClass(
                    "okhttp3.OkHttpClient$Builder", cl);
            Method build = findMethod(builderCls, "okhttp3.OkHttpClient");
            if (build == null) {
                log("no builder build method in " + pkg);
                return false;
            }
            XposedBridge.hookMethod(build, new BuildHook(cl, rules));
            try {
                Class<?> clientCls = XposedHelpers.findClass(
                        "okhttp3.OkHttpClient", cl);
                Method newBuilder = findMethod(clientCls,
                        "okhttp3.OkHttpClient$Builder");
                if (newBuilder != null) {
                    XposedBridge.hookMethod(newBuilder,
                            new NewBuilderHook(cl, rules));
                }
            } catch (Throwable ignored) {
            }
            installed = true;
            log("okhttp builder hooked in " + pkg
                    + " via " + build.getName() + "()");
            return true;
        } catch (Throwable t) {
            log("install failed in " + pkg + ": " + t);
            return false;
        }
    }

    static class AttachHook extends XC_MethodHook {
        private final String pkg;
        private final JSONArray rules;

        AttachHook(String pkg, JSONArray rules) {
            this.pkg = pkg;
            this.rules = rules;
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (installed) return;
            try {
                Context ctx = (Context) param.args[0];
                MainHook self = new MainHook();
                self.rules = rules;
                if (!self.tryInstall(ctx.getClassLoader(), pkg)) {
                    log("no okhttp in " + pkg + " even after attach");
                }
            } catch (Throwable t) {
                log("attach retry failed in " + pkg + ": " + t);
            }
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
            addInterceptorOnce(cl, rules, param.thisObject, "build");
        }
    }


    private static final java.util.Set<Object> markedBuilders =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(
                            new java.util.WeakHashMap<>()));
    private static final java.util.concurrent.atomic.AtomicInteger
            addedCount = new java.util.concurrent.atomic.AtomicInteger();

    static void addInterceptorOnce(ClassLoader cl, JSONArray rules,
                                   Object builder, String via) {
        try {
            if (!markedBuilders.add(builder)) return;
            Class<?> interceptorCls = XposedHelpers.findClass(
                    "okhttp3.Interceptor", cl);
            Object interceptor = Proxy.newProxyInstance(cl,
                    new Class<?>[]{interceptorCls},
                    new InterceptHandler(cl, rules));
            // Add to both interceptor lists (application + network)
            // directly: the builder's add methods may be inlined away,
            // and a later app interceptor must not undo the rewrite.
            // The two ArrayList fields are interceptors and
            // networkInterceptors.
            int lists = 0;
            for (Field f : allFields(builder.getClass())) {
                if (f.getType() == java.util.ArrayList.class
                        && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    java.util.List<Object> list =
                            (java.util.List<Object>) f.get(builder);
                    if (list != null && !list.contains(interceptor)) {
                        list.add(interceptor);
                        lists++;
                    }
                }
            }
            if (lists == 0) {
                Method add = findMethod(builder.getClass(),
                        null, "okhttp3.Interceptor");
                if (add == null) {
                    log("no add-interceptor method on builder");
                    return;
                }
                add.setAccessible(true);
                add.invoke(builder, interceptor);
                lists = 1;
            }
            log("interceptor lists=" + lists);
            log("interceptor added via " + via + " (#"
                    + addedCount.incrementAndGet() + ")");
        } catch (Throwable t) {
            log("add interceptor failed: " + t);
            StackTraceElement[] st = t.getStackTrace();
            for (int i = 0; i < Math.min(4, st.length); i++) {
                log("  at " + st[i]);
            }
            log("  builder=" + builder.getClass().getName());
        }
    }

    static class NewBuilderHook extends XC_MethodHook {
        private final ClassLoader cl;
        private final JSONArray rules;

        NewBuilderHook(ClassLoader cl, JSONArray rules) {
            this.cl = cl;
            this.rules = rules;
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.getResult() != null) {
                addInterceptorOnce(cl, rules, param.getResult(),
                        "newBuilder");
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
            String name = method.getName();
            if ("equals".equals(name)) return proxy == args[0];
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) return "LSPBoxInterceptor";
            Object chain = args[0];
            Method requestM = findMethod(chain.getClass(),
                    "okhttp3.Request");
            Object request = requestM.invoke(chain);
            logSeen(request);
            Object newRequest = maybeRewrite(request);
            Method proceed = findMethod(chain.getClass(),
                    "okhttp3.Response", "okhttp3.Request");
            Object response = proceed.invoke(chain, newRequest);
            logResponse(request, response);
            return response;
        }


        private static final java.util.concurrent.atomic.AtomicInteger
                seenCount = new java.util.concurrent.atomic.AtomicInteger();

        private void logSeen(Object request) {
            if (Thread.currentThread().getName()
                    .equals("lspbox-log-poster")) return;
            if (seenCount.incrementAndGet() > 200) return;
            try {
                Object url = getFieldByType(request, "okhttp3.HttpUrl");
                String u = String.valueOf(url);
                int q = u.indexOf('?');
                if (q > 0) u = u.substring(0, q);
                Object method = getFieldByType(request,
                        "java.lang.String");
                log("seen " + method + " " + u);
            } catch (Throwable ignored) {
            }
        }


        private void logResponse(Object request, Object response) {
            if (Thread.currentThread().getName()
                    .equals("lspbox-log-poster")) return;
            if (seenCount.get() > 200) return;
            try {
                Object url = getFieldByType(request, "okhttp3.HttpUrl");
                String u = String.valueOf(url);
                int q = u.indexOf('?');
                if (q > 0) u = u.substring(0, q);
                Object code = null;
                for (Field f : allFields(response.getClass())) {
                    if (f.getType() == int.class
                            && !Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        code = f.get(response);
                        break;
                    }
                }
                log("resp " + code + " " + u);
                if (code instanceof Integer && (Integer) code >= 400) {
                    logErrorBody(response);
                }
            } catch (Throwable ignored) {
            }
        }


        private void logErrorBody(Object response) {
            try {
                Method peek = null;
                for (Method m : response.getClass()
                        .getDeclaredMethods()) {
                    if (m.getReturnType().getName()
                            .equals("okhttp3.ResponseBody")
                            && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0] == long.class) {
                        peek = m;
                        break;
                    }
                }
                if (peek == null) {
                    // peekBody inlined away: scan response object
                    // graph for buffered JSON bytes, non-consuming.
                    java.util.Set<Object> seen =
                            java.util.Collections.newSetFromMap(
                                    new java.util.IdentityHashMap<>());
                    java.util.List<String> found =
                            new java.util.ArrayList<>();
                    scanJsonBytes(response, 0, seen, found);
                    for (String f : found) {
                        log("resp body scan: " + f);
                    }
                    return;
                }
                peek.setAccessible(true);
                Object body = peek.invoke(response, 4096L);
                if (body == null) return;
                for (Method m : body.getClass().getDeclaredMethods()) {
                    if (m.getReturnType() == String.class
                            && m.getParameterTypes().length == 0) {
                        m.setAccessible(true);
                        String text = String.valueOf(m.invoke(body));
                        if (text.length() > 300) {
                            text = text.substring(0, 300);
                        }
                        log("resp body: " + text);
                        return;
                    }
                }
            } catch (Throwable t) {
                log("resp body read failed: " + t);
            }
        }

        private void scanJsonBytes(Object obj, int depth,
                java.util.Set<Object> seen,
                java.util.List<String> out) {
            if (obj == null || depth > 6 || !seen.add(obj)
                    || out.size() >= 8) {
                return;
            }
            if (obj instanceof byte[]) {
                String text = new String((byte[]) obj,
                        java.nio.charset.StandardCharsets.UTF_8);
                int i = text.indexOf('{');
                if (i >= 0 && text.indexOf('}') > i) {
                    int end = Math.min(text.length(), i + 300);
                    String cand = text.substring(i, end)
                            .replaceAll("[^\\x20-\\x7E]", ".");
                    if (!out.contains(cand)) out.add(cand);
                }
                return;
            }
            Class<?> c = obj.getClass();
            if (c.isPrimitive()
                    || c.getName().startsWith("java.lang")) {
                return;
            }
            for (Field f : allFields(c)) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v == null) continue;
                    if (v instanceof byte[]
                            || !v.getClass().getName()
                                    .startsWith("java.lang")) {
                        scanJsonBytes(v, depth + 1, seen, out);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private Object maybeRewrite(Object request) {
            try {
                Object url = getFieldByType(request, "okhttp3.HttpUrl");
                String urlStr = String.valueOf(url);
                JSONObject set = null;
                JSONObject headerSet = null;
                String matched = null;
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject rule = rules.optJSONObject(i);
                    if (rule == null) continue;
                    String needle = rule.optString("urlContains", "\0");
                    if (urlStr.contains(needle)) {
                        set = rule.optJSONObject("set");
                        headerSet = rule.optJSONObject("headers");
                        matched = needle;
                        break;
                    }
                }
                if (set == null && headerSet == null) return request;
                if (set == null) set = new JSONObject();
                Object body = getFieldByType(request,
                        "okhttp3.RequestBody");
                if (body == null) {
                    if (headerSet == null || set.length() > 0) {
                        log("matched " + matched + " but no body");
                        return request;
                    }
                    Object rebuiltH = rebuildRequest(request, null,
                            headerSet);
                    if (rebuiltH != null) {
                        log("rewrote headers only matching " + matched
                                + " url=" + urlStr);
                        return rebuiltH;
                    }
                    return request;
                }
                byte[] raw = readBodyBytes(body);
                if (raw == null) {
                    log("matched " + matched + " but body bytes not found"
                            + " in " + body.getClass().getName());
                    return request;
                }
                JSONObject json = new JSONObject(
                        new String(raw, StandardCharsets.UTF_8));
                StringBuilder keyList = new StringBuilder();
                Iterator<String> existing = json.keys();
                while (existing.hasNext()) {
                    if (keyList.length() > 0) keyList.append(",");
                    keyList.append(existing.next());
                }
                log("matched " + matched + " body keys: " + keyList);
                log("matched url: " + urlStr);
                Iterator<String> keys = set.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    json.put(k, set.get(k));
                }
                byte[] newRaw = json.toString()
                        .getBytes(StandardCharsets.UTF_8);
                Object mediaType = mediaTypeOf(body);
                log("body mediaType=" + mediaType
                        + " rawLen=" + raw.length
                        + " newLen=" + newRaw.length);
                Object newBody = newBody(mediaType, newRaw, body);
                log("newBody class="
                        + (newBody == null ? "null"
                                : newBody.getClass().getName()));
                if (newBody == null) {
                    log("matched " + matched + " but cannot build body");
                    return request;
                }
                Object rebuilt = rebuildRequest(request, newBody,
                        headerSet);
                if (rebuilt == null) {
                    log("matched " + matched + " but cannot rebuild");
                    return request;
                }
                log("rewrote request matching " + matched);
                String phoneVal = json.optString("phone", "");
                log("rewrote phone len=" + phoneVal.length()
                        + " head=" + (phoneVal.length() >= 3
                                ? phoneVal.substring(0, 3) : phoneVal)
                        + " region=" + json.optString("region", ""));
                String masked = phoneVal.length() > 5
                        ? phoneVal.substring(0, 3) + "****"
                                + phoneVal.substring(
                                        phoneVal.length() - 2)
                        : phoneVal;
                JSONObject shown = new JSONObject(json.toString());
                if (shown.has("phone")) shown.put("phone", masked);
                log("final url: " + urlStr);
                log("final body: " + shown);
                log("final headers: " + headerPairs(rebuilt));
                return rebuilt;
            } catch (Throwable t) {
                log("rewrite failed: " + t);
                return request;
            }
        }

        private String headerPairs(Object request) {
            try {
                Object headers = getFieldByType(request,
                        "okhttp3.Headers");
                if (headers == null) return "none";
                for (Field f : allFields(headers.getClass())) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(headers);
                    if (v instanceof String[]) {
                        String[] arr = (String[]) v;
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i + 1 < arr.length; i += 2) {
                            if (sb.length() > 0) sb.append(", ");
                            sb.append(arr[i]).append("=")
                                    .append(arr[i + 1]);
                        }
                        return sb.toString();
                    }
                    if (v instanceof java.util.List) {
                        return String.valueOf(v);
                    }
                }
            } catch (Throwable ignored) {
            }
            return "unknown";
        }

        private byte[] readBodyBytes(Object body) throws Exception {
            for (Field f : allFields(body.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(body);
                if (v instanceof byte[]) return (byte[]) v;
                if (v instanceof String
                        && ((String) v).trim().startsWith("{")) {
                    return ((String) v).getBytes(StandardCharsets.UTF_8);
                }
            }
            // One level in: e.g. a ByteString holder field.
            for (Field f : allFields(body.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(body);
                if (v == null || v instanceof String
                        || v.getClass().getName().startsWith("okhttp3.")) {
                    continue;
                }
                for (Field inner : allFields(v.getClass())) {
                    if (Modifier.isStatic(inner.getModifiers())) continue;
                    inner.setAccessible(true);
                    Object iv = inner.get(v);
                    if (iv instanceof byte[]) return (byte[]) iv;
                }
            }
            return null;
        }

        private Object mediaTypeOf(Object body) {
            try {
                Method m = findMethod(body.getClass(),
                        "okhttp3.MediaType");
                if (m != null) return m.invoke(body);
            } catch (Throwable ignored) {
            }
            try {
                return getFieldByType(body, "okhttp3.MediaType");
            } catch (Throwable ignored) {
                return null;
            }
        }

        private Object newBody(Object mediaType, byte[] raw, Object oldBody)
                throws Exception {
            // Companion factory: static method taking byte[] + MediaType
            // and returning a RequestBody.
            try {
                Class<?> companion = XposedHelpers.findClass(
                        "okhttp3.RequestBody$Companion", cl);
                for (Method m : companion.getDeclaredMethods()) {
                    if (!Modifier.isStatic(m.getModifiers())) continue;
                    if (!isRequestBodyType(m.getReturnType())) continue;
                    Object[] callArgs = argsFor(m.getParameterTypes(),
                            mediaType, raw);
                    if (callArgs == null) continue;
                    m.setAccessible(true);
                    Object made = m.invoke(null, callArgs);
                    if (made != null) return made;
                }
            } catch (Throwable ignored) {
            }
            // Anonymous toRequestBody implementation constructor.
            for (String name : new String[]{
                    "okhttp3.RequestBody$Companion$toRequestBody$3",
                    "okhttp3.RequestBody$Companion$toRequestBody$1",
                    "okhttp3.RequestBody$Companion$toRequestBody$2"}) {
                try {
                    Class<?> cls = XposedHelpers.findClass(name, cl);
                    for (Constructor<?> c : cls.getDeclaredConstructors()) {
                        Object[] callArgs = argsFor(c.getParameterTypes(),
                                mediaType, raw);
                        if (callArgs == null) continue;
                        c.setAccessible(true);
                        return c.newInstance(callArgs);
                    }
                } catch (Throwable ignored) {
                }
            }
            // Last resort: mutate the original body's byte[] field.
            for (Field f : allFields(oldBody.getClass())) {
                if (f.getType() == byte[].class
                        && !Modifier.isStatic(f.getModifiers())) {
                    if (setFieldForce(oldBody, f, raw)) return oldBody;
                }
            }
            return null;
        }

        private boolean isRequestBodyType(Class<?> t) {
            for (Class<?> c = t; c != null; c = c.getSuperclass()) {
                if (c.getName().equals("okhttp3.RequestBody")) return true;
            }
            return false;
        }

        private Object[] argsFor(Class<?>[] types, Object mediaType,
                                 byte[] raw) {
            boolean hasBytes = false;
            Object[] out = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                String tn = types[i].getName();
                if (types[i] == byte[].class) {
                    out[i] = raw;
                    hasBytes = true;
                } else if (tn.equals("okhttp3.MediaType")) {
                    out[i] = mediaType;
                } else if (types[i] == int.class
                        || types[i] == Integer.class) {
                    out[i] = raw.length;
                } else if (types[i] == long.class
                        || types[i] == Long.class) {
                    out[i] = (long) raw.length;
                } else if (types[i] == String.class) {
                    out[i] = new String(raw, StandardCharsets.UTF_8);
                } else {
                    return null;
                }
            }
            return hasBytes ? out : null;
        }

        private Object rebuildRequest(Object request, Object newBody,
                                      JSONObject headerSet)
                throws Exception {
            Method newBuilder = findMethod(request.getClass(),
                    "okhttp3.Request$Builder");
            if (newBuilder == null) {
                log("rebuild: no newBuilder method");
                return null;
            }
            Object builder = newBuilder.invoke(request);
            Field bodyField = fieldByType(builder.getClass(),
                    "okhttp3.RequestBody");
            if (bodyField == null) {
                log("rebuild: no body field on builder");
                return null;
            }
            bodyField.setAccessible(true);
            bodyField.set(builder, newBody);
            if (headerSet != null) {
                applyHeaders(builder, headerSet);
            }
            Method build = findMethod(builder.getClass(),
                    "okhttp3.Request");
            if (build != null) return build.invoke(builder);
            // R8 may inline/remove Builder.build(); the Request
            // constructor taking the builder is the remaining path.
            for (Constructor<?> c
                    : request.getClass().getDeclaredConstructors()) {
                Class<?>[] params = c.getParameterTypes();
                if (params.length == 1 && params[0].getName().equals(
                        "okhttp3.Request$Builder")) {
                    c.setAccessible(true);
                    return c.newInstance(builder);
                }
            }
            log("rebuild: no build method or builder constructor");
            return null;
        }
    }


        // Headers$Builder holds a flat name/value list; replace values
        // in place by name (case-insensitive), append when absent.
    private static void applyHeaders(Object builder, JSONObject headerSet)
                throws Exception {
            Object headersBuilder = getFieldByType(builder,
                    "okhttp3.Headers$Builder");
            if (headersBuilder == null) {
                log("headers: no headers builder field");
                return;
            }
            List<String> names = new ArrayList<>();
            java.util.List<Object> list = null;
            for (Field f : allFields(headersBuilder.getClass())) {
                if (java.util.List.class.isAssignableFrom(f.getType())
                        && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    list = (java.util.List<Object>) f.get(headersBuilder);
                    break;
                }
            }
            if (list == null) {
                log("headers: no header list field");
                return;
            }
            for (int i = 0; i + 1 < list.size(); i += 2) {
                names.add(list.get(i) + "=" + list.get(i + 1));
            }
            log("request headers: " + names);
            Iterator<String> keys = headerSet.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                String value = headerSet.optString(name, "");
                boolean replaced = false;
                for (int i = 0; i + 1 < list.size(); i += 2) {
                    if (name.equalsIgnoreCase(
                            String.valueOf(list.get(i)))) {
                        list.set(i + 1, value);
                        replaced = true;
                    }
                }
                if (!replaced) {
                    list.add(name);
                    list.add(value);
                }
                log("header set " + name + "=" + value);
            }
        }

    // ---- signature-based member lookup helpers ----

    static Method findMethod(Class<?> cls, String returnTypeName,
                             String... paramTypeNames) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (matches(m, returnTypeName, paramTypeNames)) {
                    m.setAccessible(true);
                    return m;
                }
            }
            for (Class<?> iface : c.getInterfaces()) {
                Method m = findMethod(iface, returnTypeName,
                        paramTypeNames);
                if (m != null) return m;
            }
        }
        return null;
    }

    private static boolean matches(Method m, String returnTypeName,
                                   String[] paramTypeNames) {
        if (returnTypeName != null
                && !m.getReturnType().getName().equals(returnTypeName)) {
            return false;
        }
        Class<?>[] params = m.getParameterTypes();
        if (params.length != paramTypeNames.length) return false;
        for (int i = 0; i < params.length; i++) {
            if (!params[i].getName().equals(paramTypeNames[i])) {
                return false;
            }
        }
        return true;
    }

    static List<Field> allFields(Class<?> cls) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) out.add(f);
        }
        return out;
    }

    static Field fieldByType(Class<?> cls, String typeName) {
        for (Field f : allFields(cls)) {
            if (f.getType().getName().equals(typeName)) return f;
        }
        return null;
    }

    static Object getFieldByType(Object obj, String typeName)
            throws Exception {
        Field f = fieldByType(obj.getClass(), typeName);
        if (f == null) return null;
        f.setAccessible(true);
        return f.get(obj);
    }

    static boolean setFieldForce(Object obj, Field f, Object value) {
        try {
            f.setAccessible(true);
            f.set(obj, value);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            long offset = (Long) unsafeCls
                    .getMethod("objectFieldOffset", Field.class)
                    .invoke(unsafe, f);
            unsafeCls.getMethod("putObject", Object.class, long.class,
                    Object.class).invoke(unsafe, obj, offset, value);
            return true;
        } catch (Throwable ignored) {
            return false;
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
            try (FileWriter w = new FileWriter(new File(dir, "log.txt"),
                    true)) {
                w.write(ts + " OK " + msg + "\n");
            }
        } catch (Throwable ignored) {
        }
        postLogLine("OK " + msg);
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
                    Thread t = new Thread(MainHook::logPosterLoop, "lspbox-log-poster");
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
}

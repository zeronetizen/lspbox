package org.lsposed.lspatch.metaloader;

import android.app.AppComponentFactory;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Body entry class. Reads the framework dex into {@link #dex} and
 * loads the native library for the current instruction set.
 *
 * On arm / arm64 the library loads with the app class loader, as
 * before. On x86_64 (for example a redroid host running the arm
 * body through translation) the library is the x86_64 build and
 * loads with the system class loader, so it runs as host code;
 * the native side then finds this class through the app class
 * loader (see scripts/native/patch-loader-app-loader.patch).
 * Loading it with the app loader instead fails with an
 * architecture mismatch, and a direct call to the loading method
 * is not accessible from app classes, so the call goes through
 * reflection in both branches.
 */
public class LSPAppComponentFactoryStub extends AppComponentFactory {
    private static final String TAG = "LSPatch-MetaLoader";
    private static final String STAGE_KEY = "lspbox.stage";
    public static byte[] dex;

    static {
        try {
            start();
        } catch (Throwable error) {
            Log.e(TAG, "stage failed", error);
            throw new ExceptionInInitializerError(error);
        }
    }

    private static void start() throws Exception {
        if (System.getProperty(STAGE_KEY) != null) {
            Log.i(TAG, "stage ready");
            return;
        }
        ClassLoader loader = LSPAppComponentFactoryStub.class.getClassLoader();
        dex = readAll(Objects.requireNonNull(
                loader.getResourceAsStream("assets/lspatch/loader.dex")));
        System.setProperty(STAGE_KEY, "1");

        Map<String, String> folders = new HashMap<>();
        folders.put("arm", "armeabi-v7a");
        folders.put("arm64", "arm64-v8a");
        folders.put("x86_64", "x86_64");
        String instructionSet = instructionSet();
        String folder = folders.get(instructionSet);
        if (folder == null) {
            throw new IllegalStateException("folder missing");
        }
        URL resource = Objects.requireNonNull(loader.getResource(
                "assets/lspatch/so/" + folder + "/liblspatch.so"));
        String libraryPath = resource.getPath();
        if (libraryPath.startsWith("file:")) {
            libraryPath = libraryPath.substring(5);
        }
        Log.i(TAG, "stage loading");
        Method loadMethod = Runtime.class.getDeclaredMethod(
                "nativeLoad", String.class, ClassLoader.class);
        loadMethod.setAccessible(true);
        Object result = loadMethod.invoke(
                Runtime.getRuntime(), libraryPath,
                "x86_64".equals(instructionSet) ? null : loader);
        if (result != null) {
            throw new UnsatisfiedLinkError(String.valueOf(result));
        }
        Log.i(TAG, "stage loaded");
    }

    private static String instructionSet() throws Exception {
        Class<?> runtimeClass = Class.forName("dalvik.system.VMRuntime");
        Method getRuntime = runtimeClass.getDeclaredMethod("getRuntime");
        getRuntime.setAccessible(true);
        Object runtime = getRuntime.invoke(null);
        Method readSet = runtimeClass.getDeclaredMethod("vmInstructionSet");
        readSet.setAccessible(true);
        return String.valueOf(readSet.invoke(runtime));
    }

    private static byte[] readAll(InputStream input) throws IOException {
        try (InputStream stream = input;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) >= 0) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }
}

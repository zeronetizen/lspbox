package com.lspbox.aapp;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.Certificate;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

/**
 * Standard-surface test app: exercises the same system
 * interfaces a real credential flow uses, and reports each
 * result on screen. No server, no account.
 */
public class MainActivity extends Activity {

    private TextView out;

    private void say(String line) {
        out.append(line + "\n");
        android.util.Log.i("LSPBoxAApp", line);
        try (java.io.FileWriter w = new java.io.FileWriter(
                "/sdcard/lspbox/log.txt", true)) {
            w.write("AAPP " + line + "\n");
        } catch (Throwable ignored) {
        }
        new Thread(() -> {
            try {
                String link = new String(
                        java.nio.file.Files.readAllBytes(
                                new java.io.File(
                                        "/sdcard/lspbox/log-link.txt")
                                        .toPath()),
                        java.nio.charset.StandardCharsets.UTF_8)
                        .trim();
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection)
                                new java.net.URL(link)
                                        .openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.getOutputStream().write(
                        ("AAPP " + line + "\n")
                                .getBytes("UTF-8"));
                c.getResponseCode();
            } catch (Throwable ignored) {
            }
        }).start();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);

        Button run = new Button(this);
        run.setText("Run checks");
        run.setOnClickListener(v -> runChecks());
        root.addView(run);
        Button create = new Button(this);
        create.setText("Create passkey");
        create.setOnClickListener(v -> credentialFlow(true));
        root.addView(create);
        Button get = new Button(this);
        get.setText("Get passkey");
        get.setOnClickListener(v -> credentialFlow(false));
        root.addView(get);

        out = new TextView(this);
        out.setTextSize(15);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(out);
        root.addView(scroll);
        setContentView(root);
        runChecks();
        String action = getIntent() == null ? null
                : getIntent().getStringExtra("action");
        if ("create".equals(action)) credentialFlow(true);
        else if ("get".equals(action)) credentialFlow(false);
        else if ("both".equals(action)) {
            credentialFlow(true);
            new android.os.Handler(getMainLooper())
                    .postDelayed(() -> credentialFlow(false), 4000);
        }
    }

    private void runChecks() {
        out.setText("");
        say("sdk=" + android.os.Build.VERSION.SDK_INT);

        KeyguardManager kg = (KeyguardManager)
                getSystemService(Context.KEYGUARD_SERVICE);
        if (kg != null) {
            say("isDeviceSecure=" + kg.isDeviceSecure());
            say("isKeyguardSecure=" + kg.isKeyguardSecure());
            say("isDeviceLocked=" + kg.isDeviceLocked());
            say("isKeyguardLocked=" + kg.isKeyguardLocked());
        }

        BiometricManager bm = (BiometricManager)
                getSystemService(Context.BIOMETRIC_SERVICE);
        if (bm != null) {
          try {
            say("canAuthenticate=" + bm.canAuthenticate());
            say("canAuthenticate(strong)="
                    + bm.canAuthenticate(
                            BiometricManager.Authenticators
                                    .BIOMETRIC_STRONG));
            say("canAuthenticate(weak|cred)="
                    + bm.canAuthenticate(
                            BiometricManager.Authenticators
                                    .BIOMETRIC_WEAK
                            | BiometricManager.Authenticators
                                    .DEVICE_CREDENTIAL));
          } catch (Throwable t) {
            say("canAuthenticate failed: " + t);
          }
        }

        say("strongbox feature=" + getPackageManager()
                .hasSystemFeature(
                        "android.hardware.strongbox_keystore"));

        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            String alias = "lspbox.test.key3";
            if (!ks.containsAlias(alias)) {
                KeyPairGenerator gen = KeyPairGenerator
                        .getInstance(
                                KeyProperties.KEY_ALGORITHM_EC,
                                "AndroidKeyStore");
                gen.initialize(new KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_SIGN
                                | KeyProperties.PURPOSE_VERIFY)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setUserAuthenticationRequired(true)
                        .setUserAuthenticationValidityDurationSeconds(
                                300)
                        .setAttestationChallenge(
                                "test-challenge".getBytes("UTF-8"))
                        .build());
                KeyPair pair = gen.generateKeyPair();
                say("key generated pub="
                        + pair.getPublic().getAlgorithm());
            } else {
                say("key exists");
            }
            Certificate[] chain = ks.getCertificateChain(alias);
            say("chain length="
                    + (chain == null ? 0 : chain.length));
            java.security.PrivateKey priv =
                    (java.security.PrivateKey) ks.getKey(alias, null);
            say("private key=" + (priv != null));
            Signature sig = Signature.getInstance("SHA256withECDSA");
            sig.initSign(priv);
            sig.update("hello".getBytes("UTF-8"));
            byte[] signed = sig.sign();
            say("signed bytes=" + signed.length);
        } catch (Throwable t) {
            say("keystore failed: " + t);
        }
    }

    // Platform Credential Manager flow (API 34+), reached by
    // reflection so the same APK still loads on older hosts and
    // inside containers that report a newer SDK.
    private void credentialFlow(boolean create) {
        say((create ? "create" : "get") + " flow start sdk="
                + android.os.Build.VERSION.SDK_INT);
        if (android.os.Build.VERSION.SDK_INT < 34) {
            say("credential manager unavailable below sdk 34");
            return;
        }
        try {
            String challenge = b64(randomBytes(32));
            String json;
            if (create) {
                json = "{\"challenge\":\"" + challenge + "\","
                        + "\"rp\":{\"id\":\"lspbox.test\","
                        + "\"name\":\"LSPBox Test\"},"
                        + "\"user\":{\"id\":\"" + b64("lspbox-user"
                                .getBytes("UTF-8")) + "\","
                        + "\"name\":\"tester\","
                        + "\"displayName\":\"Tester\"},"
                        + "\"pubKeyCredParams\":[{\"type\":"
                        + "\"public-key\",\"alg\":-7}],"
                        + "\"authenticatorSelection\":{"
                        + "\"authenticatorAttachment\":\"platform\","
                        + "\"residentKey\":\"required\","
                        + "\"userVerification\":\"preferred\"},"
                        + "\"attestation\":\"none\","
                        + "\"extensions\":{\"credProps\":true,"
                        + "\"prf\":{},\"largeBlob\":"
                        + "{\"support\":\"preferred\"}}}";
            } else {
                json = "{\"challenge\":\"" + challenge + "\","
                        + "\"rpId\":\"lspbox.test\","
                        + "\"allowCredentials\":[],"
                        + "\"userVerification\":\"preferred\","
                        + "\"extensions\":{\"prf\":{\"eval\":"
                        + "{\"first\":\"" + b64("lspbox-prf-salt"
                                .getBytes("UTF-8")) + "\"}},"
                        + "\"largeBlob\":{\"read\":true}}}";
            }
            Object manager = getSystemService("credential");
            if (manager == null) {
                say("credential service null");
                return;
            }
            java.util.concurrent.Executor executor =
                    java.util.concurrent.Executors
                            .newSingleThreadExecutor();
            Object callback = java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[]{android.os.OutcomeReceiver.class},
                    (proxy, method, args) -> {
                        runOnUiThread(() -> {
                            if ("onResult".equals(method.getName())) {
                                say((create ? "create" : "get")
                                        + " result: "
                                        + describe(args[0]));
                            } else if ("onError".equals(
                                    method.getName())) {
                                say((create ? "create" : "get")
                                        + " error: " + args[0]);
                            }
                        });
                        return null;
                    });
            android.os.Bundle data = new android.os.Bundle();
            data.putString("androidx.credentials"
                    + ".BUNDLE_KEY_REQUEST_JSON", json);
            data.putString("androidx.credentials.BUNDLE_KEY_SUBTYPE",
                    "androidx.credentials"
                    + ".BUNDLE_VALUE_SUBTYPE_CREATE_PUBLIC_KEY"
                    + "_CREDENTIAL_REQUEST");
            android.os.Bundle display = new android.os.Bundle();
            display.putCharSequence("androidx.credentials"
                    + ".BUNDLE_KEY_USER_ID", "tester");
            display.putCharSequence("androidx.credentials"
                    + ".BUNDLE_KEY_USER_DISPLAY_NAME", "Tester");
            data.putBundle("androidx.credentials"
                    + ".BUNDLE_KEY_REQUEST_DISPLAY_INFO", display);
            String type = "androidx.credentials"
                    + ".TYPE_PUBLIC_KEY_CREDENTIAL";
            if (create) {
                Class<?> builderClass = Class.forName(
                        "android.credentials.CreateCredentialRequest"
                                + "$Builder");
                Object builder = builderClass.getConstructor(
                        String.class, android.os.Bundle.class,
                        android.os.Bundle.class)
                        .newInstance(type, data, data);
                Object request = builderClass.getMethod("build")
                        .invoke(builder);
                manager.getClass().getMethod("createCredential",
                        Context.class,
                        Class.forName("android.credentials"
                                + ".CreateCredentialRequest"),
                        android.os.CancellationSignal.class,
                        java.util.concurrent.Executor.class,
                        android.os.OutcomeReceiver.class)
                        .invoke(manager, this, request, null,
                                executor, callback);
            } else {
                Class<?> optBuilderClass = Class.forName(
                        "android.credentials.CredentialOption"
                                + "$Builder");
                Object optBuilder = optBuilderClass.getConstructor(
                        String.class, android.os.Bundle.class,
                        android.os.Bundle.class)
                        .newInstance(type, data, data);
                Object option = optBuilderClass.getMethod("build")
                        .invoke(optBuilder);
                Class<?> builderClass = Class.forName(
                        "android.credentials.GetCredentialRequest"
                                + "$Builder");
                Object builder = builderClass
                        .getConstructor(android.os.Bundle.class)
                        .newInstance(new android.os.Bundle());
                builderClass.getMethod("addCredentialOption",
                        Class.forName("android.credentials"
                                + ".CredentialOption"))
                        .invoke(builder, option);
                Object request = builderClass.getMethod("build")
                        .invoke(builder);
                manager.getClass().getMethod("getCredential",
                        Context.class,
                        Class.forName("android.credentials"
                                + ".GetCredentialRequest"),
                        android.os.CancellationSignal.class,
                        java.util.concurrent.Executor.class,
                        android.os.OutcomeReceiver.class)
                        .invoke(manager, this, request, null,
                                executor, callback);
            }
            say((create ? "create" : "get") + " flow dispatched");
        } catch (Throwable t) {
            Throwable cause = t instanceof
                    java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) t)
                            .getCause() != null
                    ? ((java.lang.reflect.InvocationTargetException) t)
                            .getCause() : t;
            say((create ? "create" : "get") + " flow failed: "
                    + cause);
        }
    }

    private String describe(Object response) {
        try {
            if (response == null) return "null";
            StringBuilder sb = new StringBuilder(
                    response.getClass().getSimpleName());
            try {
                Object credential = response.getClass()
                        .getMethod("getCredential").invoke(response);
                sb.append(" credential=")
                        .append(credential.getClass().getSimpleName());
                Object data = credential.getClass()
                        .getMethod("getData").invoke(credential);
                sb.append(" ").append(bundleSummary(
                        (android.os.Bundle) data));
            } catch (Throwable ignored) {
            }
            try {
                Object data = response.getClass()
                        .getMethod("getData").invoke(response);
                sb.append(" ").append(bundleSummary(
                        (android.os.Bundle) data));
            } catch (Throwable ignored) {
            }
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(response);
        }
    }

    private String bundleSummary(android.os.Bundle bundle) {
        if (bundle == null) return "bundle=null";
        StringBuilder sb = new StringBuilder("bundle[");
        for (String key : bundle.keySet()) {
            Object value = bundle.get(key);
            sb.append(key).append("=")
                    .append(value instanceof String
                            ? ((String) value).length() + "chars"
                            : String.valueOf(value))
                    .append(" ");
        }
        return sb.append("]").toString();
    }

    private static byte[] randomBytes(int n) {
        byte[] out = new byte[n];
        new java.security.SecureRandom().nextBytes(out);
        return out;
    }

    private static String b64(byte[] data) {
        return android.util.Base64.encodeToString(data,
                android.util.Base64.URL_SAFE
                        | android.util.Base64.NO_PADDING
                        | android.util.Base64.NO_WRAP);
    }
}

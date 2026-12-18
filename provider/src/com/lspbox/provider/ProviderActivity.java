package com.lspbox.provider;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.credentials.CreateCredentialResponse;
import android.credentials.Credential;
import android.credentials.GetCredentialResponse;
import android.os.Bundle;
import android.service.credentials.CreateCredentialRequest;
import android.service.credentials.CredentialProviderService;
import android.service.credentials.GetCredentialRequest;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;

import org.json.JSONObject;

import java.security.MessageDigest;

/**
 * Confirmation screen shown when the system routes a create or get
 * request to this provider. One button completes the request with
 * the local core implementation.
 */
public class ProviderActivity extends Activity {

    static final String KEY_REQUEST_JSON =
            "androidx.credentials.BUNDLE_KEY_REQUEST_JSON";
    static final String KEY_REGISTRATION_JSON =
            "androidx.credentials.BUNDLE_KEY_REGISTRATION_RESPONSE_JSON";
    static final String KEY_AUTHENTICATION_JSON =
            "androidx.credentials.BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON";
    static final String TYPE_PUBLIC_KEY =
            "androidx.credentials.TYPE_PUBLIC_KEY_CREDENTIAL";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ProviderService.log("PROVIDER activity opened action="
                + getIntent().getAction() + " extras="
                + (getIntent().getExtras() == null ? "null"
                        : String.join(",", getIntent().getExtras().keySet())));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(64, 64, 64, 64);
        TextView title = new TextView(this);
        title.setText("LSPBox Provider");
        title.setTextSize(20);
        layout.addView(title);
        TextView detail = new TextView(this);
        detail.setText(describeRequest());
        layout.addView(detail);
        Button confirm = new Button(this);
        confirm.setText("Continue");
        confirm.setOnClickListener(v -> confirmThenComplete());
        layout.addView(confirm);
        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        layout.addView(cancel);
        setContentView(layout);
    }

    private static String preferredCredId(Intent intent) {
        String extra = intent.getStringExtra(
                ProviderService.EXTRA_CRED_ID);
        if (extra != null) return extra;
        android.net.Uri data = intent.getData();
        return data == null ? null : data.getLastPathSegment();
    }

    private void complete() {
        try {
            Intent intent = getIntent();
            CreateCredentialRequest createReq = intent.getParcelableExtra(
                    CredentialProviderService.EXTRA_CREATE_CREDENTIAL_REQUEST);
            GetCredentialRequest getReq = intent.getParcelableExtra(
                    CredentialProviderService.EXTRA_GET_CREDENTIAL_REQUEST);
            if (createReq != null) {
                String json = createReq.getData().getString(KEY_REQUEST_JSON);
                String origin = originOf(createReq.getCallingAppInfo()
                        .getPackageName(), createReq.getCallingAppInfo()
                        .getOrigin());
                String result = WebAuthnCore.createEntry(this,
                        new JSONObject(json), origin);
                Bundle data = new Bundle();
                data.putString(KEY_REGISTRATION_JSON, result);
                Intent out = new Intent();
                out.putExtra(CredentialProviderService
                                .EXTRA_CREATE_CREDENTIAL_RESPONSE,
                        new CreateCredentialResponse(data));
                ProviderService.log("PROVIDER create completed");
                setResult(RESULT_OK, out);
                finish();
                return;
            }
            if (getReq != null
                    && !getReq.getCredentialOptions().isEmpty()) {
                String json = null;
                for (android.credentials.CredentialOption
                        option : getReq.getCredentialOptions()) {
                    Bundle retrieval =
                            option.getCredentialRetrievalData();
                    if (retrieval != null) {
                        json = retrieval.getString(KEY_REQUEST_JSON);
                    }
                    if (json != null) break;
                }
                if (json == null) {
                    ProviderService.log("PROVIDER get json missing");
                    setResult(RESULT_CANCELED);
                    finish();
                    return;
                }
                String origin = originOf(getReq.getCallingAppInfo()
                        .getPackageName(), getReq.getCallingAppInfo()
                        .getOrigin());
                String result = WebAuthnCore.assertEntry(this,
                        new JSONObject(json), origin,
                        preferredCredId(intent));
                if (result == null) {
                    ProviderService.log("PROVIDER get no matching entry");
                    setResult(RESULT_CANCELED);
                    finish();
                    return;
                }
                Bundle data = new Bundle();
                data.putString(KEY_AUTHENTICATION_JSON, result);
                Intent out = new Intent();
                out.putExtra(CredentialProviderService
                                .EXTRA_GET_CREDENTIAL_RESPONSE,
                        new GetCredentialResponse(
                                new Credential(TYPE_PUBLIC_KEY, data)));
                ProviderService.log("PROVIDER get completed");
                setResult(RESULT_OK, out);
                finish();
                return;
            }
            ProviderService.log("PROVIDER activity no request extra");
            setResult(RESULT_CANCELED);
            finish();
        } catch (Exception e) {
            ProviderService.log("PROVIDER activity failed: " + e);
            setResult(RESULT_CANCELED);
            finish();
        }
    }


    private String describeRequest() {
        try {
            Intent intent = getIntent();
            CreateCredentialRequest createReq =
                    intent.getParcelableExtra(
                    CredentialProviderService
                            .EXTRA_CREATE_CREDENTIAL_REQUEST);
            if (createReq != null) {
                JSONObject json = new JSONObject(
                        createReq.getData().getString(KEY_REQUEST_JSON));
                JSONObject rp = json.optJSONObject("rp");
                JSONObject user = json.optJSONObject("user");
                return "Create passkey for "
                        + (rp == null ? "" : rp.optString("id"))
                        + (user == null ? "" : "\n"
                                + user.optString("name"));
            }
            GetCredentialRequest getReq = intent.getParcelableExtra(
                    CredentialProviderService
                            .EXTRA_GET_CREDENTIAL_REQUEST);
            if (getReq != null) {
                for (android.credentials.CredentialOption
                        option : getReq.getCredentialOptions()) {
                    Bundle data = option.getCredentialRetrievalData();
                    String text = data == null ? null
                            : data.getString(KEY_REQUEST_JSON);
                    if (text != null) {
                        return "Use passkey for "
                                + new JSONObject(text)
                                        .optString("rpId");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private void confirmThenComplete() {
        try {
            BiometricManager bm = getSystemService(
                    BiometricManager.class);
            int can = bm == null ? -1 : bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators
                                    .DEVICE_CREDENTIAL);
            android.app.KeyguardManager kg = getSystemService(
                    android.app.KeyguardManager.class);
            if (can == BiometricManager.BIOMETRIC_SUCCESS
                    && kg != null && kg.isDeviceSecure()) {
                BiometricPrompt prompt = new BiometricPrompt
                        .Builder(this)
                        .setTitle("LSPBox Provider")
                        .setSubtitle(describeRequest())
                        .setAllowedAuthenticators(
                                BiometricManager.Authenticators
                                        .BIOMETRIC_STRONG
                                        | BiometricManager.Authenticators
                                                .DEVICE_CREDENTIAL)
                        .build();
                prompt.authenticate(new CancellationSignal(),
                        getMainExecutor(),
                        new ConfirmCallback(this));
                return;
            }
        } catch (Throwable t) {
            ProviderService.log("PROVIDER confirm fallback: " + t);
        }
        complete();
    }


    private static class ConfirmCallback
            extends BiometricPrompt.AuthenticationCallback {
        private final ProviderActivity activity;

        ConfirmCallback(ProviderActivity activity) {
            this.activity = activity;
        }

        @Override
        public void onAuthenticationSucceeded(
                BiometricPrompt.AuthenticationResult result) {
            activity.complete();
        }

        @Override
        public void onAuthenticationError(
                int errorCode, CharSequence errString) {
            ProviderService.log(
                    "PROVIDER confirm error " + errorCode);
            activity.setResult(RESULT_CANCELED);
            activity.finish();
        }
    }

    private String originOf(String packageName, String origin) {
        if (origin != null && !origin.isEmpty()) return origin;
        try {
            Signature[] sigs = getPackageManager().getPackageInfo(
                    packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo.getApkContentsSigners();
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(sigs[0].toByteArray());
            return "android:apk-key-hash:" + WebAuthnCore.b64(hash);
        } catch (Exception e) {
            return "android:apk-key-hash:unknown";
        }
    }
}

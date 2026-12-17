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
            "android.credentials.TYPE_PUBLIC_KEY_CREDENTIAL";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ProviderService.log("PROVIDER activity opened action="
                + getIntent().getAction());
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(64, 64, 64, 64);
        TextView title = new TextView(this);
        title.setText("LSPBox Provider");
        title.setTextSize(20);
        layout.addView(title);
        Button confirm = new Button(this);
        confirm.setText("Continue");
        confirm.setOnClickListener(v -> complete());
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
                Bundle retrieval = getReq.getCredentialOptions().get(0)
                        .getCredentialRetrievalData();
                String json = retrieval.getString(KEY_REQUEST_JSON);
                String origin = originOf(getReq.getCallingAppInfo()
                        .getPackageName(), getReq.getCallingAppInfo()
                        .getOrigin());
                String result = WebAuthnCore.assertEntry(this,
                        new JSONObject(json), origin);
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

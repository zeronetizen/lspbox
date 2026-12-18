package com.lspbox.provider;

import android.credentials.ClearCredentialStateException;
import android.credentials.CreateCredentialException;
import android.credentials.GetCredentialException;
import android.app.PendingIntent;
import android.app.slice.Slice;
import android.app.slice.SliceSpec;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import android.service.credentials.BeginCreateCredentialRequest;
import android.service.credentials.BeginCreateCredentialResponse;
import android.service.credentials.BeginGetCredentialOption;
import android.service.credentials.BeginGetCredentialRequest;
import android.service.credentials.BeginGetCredentialResponse;
import android.service.credentials.ClearCredentialStateRequest;
import android.service.credentials.CreateEntry;
import android.service.credentials.CredentialEntry;
import android.service.credentials.CredentialProviderService;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class ProviderService extends CredentialProviderService {

    private static final String TAG = "LSPBoxProvider";
    static final String KEY_REQUEST_JSON =
            "androidx.credentials.BUNDLE_KEY_REQUEST_JSON";
    static final String EXTRA_CRED_ID = "lspbox.credId";

    @Override
    public void onCreate() {
        super.onCreate();
        log("PROVIDER service created entries="
                + WebAuthnCore.entryCount(this));
    }

    static boolean isPublicKeyType(String type) {
        return ProviderActivity.TYPE_PUBLIC_KEY.equals(type)
                || "android.credentials.TYPE_PUBLIC_KEY_CREDENTIAL"
                        .equals(type);
    }

    @Override
    public void onBeginGetCredential(
            BeginGetCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginGetCredentialResponse,
                    GetCredentialException> callback) {
        BeginGetCredentialResponse.Builder builder =
                new BeginGetCredentialResponse.Builder();
        int offered = 0;
        try {
            for (BeginGetCredentialOption option
                    : request.getBeginGetCredentialOptions()) {
                if (!isPublicKeyType(option.getType())) continue;
                Bundle data = option.getCandidateQueryData();
                String json = data == null ? null
                        : data.getString(KEY_REQUEST_JSON);
                if (json == null) continue;
                JSONArray matching = WebAuthnCore.matchingEntries(
                        this, new JSONObject(json));
                for (int i = 0; i < matching.length(); i++) {
                    JSONObject e = matching.getJSONObject(i);
                    String label = e.optString("displayName",
                            e.optString("userName", "Passkey"));
                    if (label.isEmpty()) label = "Passkey";
                    builder.addCredentialEntry(new CredentialEntry(
                            option,
                            entrySlice("get", label,
                                    e.optString("rpId"),
                                    e.optString("credId"),
                                    option.getId())));
                    offered++;
                }
            }
        } catch (Exception e) {
            log("PROVIDER begin get failed: " + e);
        }
        log("PROVIDER begin get offered=" + offered);
        callback.onResult(builder.build());
    }

    @Override
    public void onBeginCreateCredential(
            BeginCreateCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginCreateCredentialResponse,
                    CreateCredentialException> callback) {
        BeginCreateCredentialResponse.Builder builder =
                new BeginCreateCredentialResponse.Builder();
        log("PROVIDER begin create type=" + request.getType());
        if (isPublicKeyType(request.getType())) {
            builder.addCreateEntry(new CreateEntry(entrySlice(
                    "create", "LSPBox Provider", "Create passkey",
                    null, null)));
        }
        callback.onResult(builder.build());
    }

    @Override
    public void onClearCredentialState(
            ClearCredentialStateRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<Void, ClearCredentialStateException> callback) {
        log("PROVIDER clear state");
        callback.onResult(null);
    }

    private static java.util.List<String> hint(String value) {
        return java.util.Collections.singletonList(value);
    }

    // Slice shapes follow the androidx provider library format the
    // system selector parses; hand-rolled generic slices are
    // discarded as "no options available".
    private Slice entrySlice(String kind, String label, String sub,
                             String credId, String optionId) {
        Intent intent = new Intent(this, ProviderActivity.class);
        intent.setAction("com.lspbox.provider." + kind);
        // Carry the entry id in the data URI, not extras: the
        // system fills the request into the pending intent, and
        // pre-existing extras can block that fill-in on get.
        if (credId != null) {
            intent.setData(Uri.parse("lspbox://entry/" + credId));
        }
        int requestCode = (kind + ":" + credId).hashCode();
        PendingIntent pending = PendingIntent.getActivity(this,
                requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_MUTABLE);
        android.graphics.drawable.Icon icon =
                android.graphics.drawable.Icon.createWithResource(
                        this, android.R.drawable.ic_lock_idle_lock);
        if ("create".equals(kind)) {
            String prefix = "androidx.credentials.provider"
                    + ".createEntry.";
            Slice.Builder builder = new Slice.Builder(Uri.EMPTY,
                    new SliceSpec("CreateEntry", 1));
            builder.addText(label, null, hint(prefix
                    + "SLICE_HINT_USER_PROVIDER_ACCOUNT_NAME"));
            if (sub != null && !sub.isEmpty()) {
                builder.addText(sub, null,
                        hint(prefix + "SLICE_HINT_NOTE"));
            }
            builder.addIcon(icon, null,
                    hint(prefix + "SLICE_HINT_PROFILE_ICON"));
            builder.addAction(pending,
                    new Slice.Builder(builder)
                            .addHints(hint(prefix
                                    + "SLICE_HINT_PENDING_INTENT"))
                            .build(), null);
            builder.addText("false", null, hint(prefix
                    + "SLICE_HINT_AUTO_SELECT_ALLOWED"));
            return builder.build();
        }
        String prefix = "androidx.credentials.provider"
                + ".credentialEntry.";
        Slice.Builder builder = new Slice.Builder(Uri.EMPTY,
                new SliceSpec(ProviderActivity.TYPE_PUBLIC_KEY, 1));
        builder.addText("Passkey", null,
                hint(prefix + "SLICE_HINT_TYPE_DISPLAY_NAME"));
        builder.addText(label, null,
                hint(prefix + "SLICE_HINT_USER_NAME"));
        builder.addText(label, null, hint(prefix
                + "SLICE_HINT_CREDENTIAL_TYPE_DISPLAY_NAME"));
        builder.addText("false", null,
                hint(prefix + "SLICE_HINT_AUTO_ALLOWED"));
        if (optionId != null) {
            builder.addText(optionId, null,
                    hint(prefix + "SLICE_HINT_OPTION_ID"));
        }
        builder.addIcon(icon, null,
                hint(prefix + "SLICE_HINT_PROFILE_ICON"));
        if (credId != null) {
            builder.addText(credId, null,
                    hint(prefix + "SLICE_HINT_DEDUPLICATION_ID"));
        }
        if (sub != null && !sub.isEmpty()) {
            builder.addText(sub, null,
                    hint(prefix + "SLICE_HINT_AFFILIATED_DOMAIN"));
        }
        builder.addAction(pending,
                new Slice.Builder(builder)
                        .addHints(hint(prefix
                                + "SLICE_HINT_PENDING_INTENT"))
                        .build(), null);
        return builder.build();
    }

    static synchronized void log(String msg) {
        Log.i(TAG, msg);
        try {
            File dir = new File("/sdcard/lspbox");
            if (!dir.exists()) dir.mkdirs();
            FileWriter w = new FileWriter(new File(dir, "log.txt"), true);
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss",
                    Locale.US).format(new Date());
            w.write(ts + " " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }
}

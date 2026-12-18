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
                if (!ProviderActivity.TYPE_PUBLIC_KEY
                        .equals(option.getType())) continue;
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
                            ProviderActivity.TYPE_PUBLIC_KEY,
                            entrySlice("get", label,
                                    e.optString("rpId"),
                                    e.optString("credId"))));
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
        if (ProviderActivity.TYPE_PUBLIC_KEY.equals(request.getType())) {
            builder.addCreateEntry(new CreateEntry(entrySlice(
                    "create", "LSPBox Provider", "Create passkey", null)));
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

    private Slice entrySlice(String kind, String label, String sub,
                             String credId) {
        Intent intent = new Intent(this, ProviderActivity.class);
        intent.setAction("com.lspbox.provider." + kind);
        if (credId != null) intent.putExtra(EXTRA_CRED_ID, credId);
        int requestCode = (kind + ":" + credId).hashCode();
        PendingIntent pending = PendingIntent.getActivity(this,
                requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_MUTABLE);
        String uri = "content://com.lspbox.provider/" + kind
                + (credId == null ? "" : "/" + credId.hashCode());
        Slice.Builder builder = new Slice.Builder(Uri.parse(uri),
                new SliceSpec("androidx.credentials.provider", 1))
                .addAction(pending, new Slice.Builder(
                        Uri.parse(uri + "/action"),
                        new SliceSpec("androidx.credentials.provider", 1))
                        .addText(label, null, null).build(), null)
                .addText(label, null, null);
        if (sub != null && !sub.isEmpty()) builder.addText(sub, null, null);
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

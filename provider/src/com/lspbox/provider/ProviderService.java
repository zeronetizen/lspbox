package com.lspbox.provider;

import android.credentials.ClearCredentialStateException;
import android.credentials.CreateCredentialException;
import android.credentials.GetCredentialException;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import android.service.credentials.BeginCreateCredentialRequest;
import android.service.credentials.BeginCreateCredentialResponse;
import android.service.credentials.BeginGetCredentialRequest;
import android.service.credentials.BeginGetCredentialResponse;
import android.service.credentials.ClearCredentialStateRequest;
import android.service.credentials.CredentialProviderService;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Provider service entry point. First version only records that the
 * system reached this service and answers with empty entry lists,
 * so registration inside the container can be verified on its own.
 */
public class ProviderService extends CredentialProviderService {

    private static final String TAG = "LSPBoxProvider";

    @Override
    public void onCreate() {
        super.onCreate();
        log("PROVIDER service created");
    }

    @Override
    public void onBeginGetCredential(
            BeginGetCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginGetCredentialResponse,
                    GetCredentialException> callback) {
        log("PROVIDER begin get options="
                + request.getBeginGetCredentialOptions().size());
        callback.onResult(new BeginGetCredentialResponse());
    }

    @Override
    public void onBeginCreateCredential(
            BeginCreateCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginCreateCredentialResponse,
                    CreateCredentialException> callback) {
        log("PROVIDER begin create type=" + request.getType());
        callback.onResult(new BeginCreateCredentialResponse());
    }

    @Override
    public void onClearCredentialState(
            ClearCredentialStateRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<Void, ClearCredentialStateException> callback) {
        log("PROVIDER clear state");
        callback.onResult(null);
    }

    static synchronized void log(String msg) {
        Log.i(TAG, msg);
        try {
            File dir = new File("/sdcard/lspbox");
            if (!dir.exists()) dir.mkdirs();
            FileWriter w = new FileWriter(
                    new File(dir, "log.txt"), true);
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss",
                    Locale.US).format(new Date());
            w.write(ts + " " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }
}

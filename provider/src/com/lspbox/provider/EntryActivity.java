package com.lspbox.provider;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Launcher screen. Shows provider status and runs a short nearby
 * radio scan check: whether this environment can see broadcast
 * advertisements at all, and whether the cross-device service
 * identifier appears among them. Counts and service identifiers
 * go to the shared log; device addresses stay in memory only.
 */
public class EntryActivity extends Activity {

    private static final UUID CROSS_DEVICE_SERVICE = UUID.fromString(
            "0000fff9-0000-1000-8000-00805f9b34fb");
    private static final long SCAN_MS = 30000;
    private static final int REQ_PERMISSIONS = 1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> seenAddresses = new HashSet<>();
    private BluetoothLeScanner scanner;
    private boolean scanning;
    private int resultCount;
    private int crossDeviceCount;
    private static EntryActivity current;
    private TextView status;
    private Button scanButton;

    private final ScanCallback callback = new ScanHandler();

    private static class ScanButtonListener
            implements android.view.View.OnClickListener {
        @Override
        public void onClick(android.view.View v) {
            if (current.scanning) {
                current.stopScan("manual");
            } else {
                current.requestThenScan();
            }
        }
    }

    private static class ScanTimeout implements Runnable {
        @Override
        public void run() {
            if (current.scanning) current.stopScan("timeout");
        }
    }

    private static class ScanHandler extends ScanCallback {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            current.resultCount++;
            String address = result.getDevice() == null
                    ? "" : result.getDevice().getAddress();
            boolean firstSeen = current.seenAddresses.add(address);
            boolean crossDevice = false;
            StringBuilder services = new StringBuilder();
            ScanRecord record = result.getScanRecord();
            if (record != null && record.getServiceUuids() != null) {
                List<ParcelUuid> uuids = record.getServiceUuids();
                for (ParcelUuid parcel : uuids) {
                    if (CROSS_DEVICE_SERVICE.equals(parcel.getUuid())) {
                        crossDevice = true;
                    }
                    if (services.length() > 0) services.append(',');
                    services.append(parcel.getUuid().toString());
                }
            }
            if (crossDevice) current.crossDeviceCount++;
            if (firstSeen || crossDevice) {
                ProviderService.log("PROVIDER radio result rssi="
                        + result.getRssi()
                        + " crossDeviceService=" + crossDevice
                        + " services=" + services
                        + " total=" + current.resultCount
                        + " distinct=" + current.seenAddresses.size());
            }
            current.showStatus("Scanning... results=" + current.resultCount
                    + " distinct=" + current.seenAddresses.size()
                    + " crossDeviceService=" + current.crossDeviceCount);
        }

        @Override
        public void onScanFailed(int errorCode) {
            current.scanning = false;
            ProviderService.log("PROVIDER radio scan failed code="
                    + errorCode);
            current.showStatus("Scan failed, code=" + errorCode
                    + ". See shared log.");
            current.scanButton.setText("Start radio scan check");
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(64, 64, 64, 64);
        TextView title = new TextView(this);
        title.setText("LSPBox Provider");
        title.setTextSize(20);
        layout.addView(title);
        status = new TextView(this);
        status.setTextIsSelectable(true);
        layout.addView(status);
        scanButton = new Button(this);
        scanButton.setText("Start radio scan check");
        scanButton.setOnClickListener(new ScanButtonListener());
        layout.addView(scanButton);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
        ProviderService.log("PROVIDER entry opened sdk="
                + Build.VERSION.SDK_INT
                + " release=" + Build.VERSION.RELEASE);
        showStatus(environmentSummary());
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (scanning) stopScan("pause");
    }

    private String environmentSummary() {
        BluetoothAdapter adapter = adapter();
        boolean locationOn = false;
        try {
            LocationManager locations = (LocationManager)
                    getSystemService(Context.LOCATION_SERVICE);
            locationOn = locations != null
                    && locations.isLocationEnabled();
        } catch (Throwable ignored) {
        }
        ProviderService.log("PROVIDER radio environment sdk="
                + Build.VERSION.SDK_INT
                + " adapter=" + (adapter != null)
                + " adapterEnabled=" + (adapter != null
                        && adapter.isEnabled())
                + " locationOn=" + locationOn
                + " granted=" + grantedSummary());
        return "SDK " + Build.VERSION.SDK_INT
                + " (" + Build.VERSION.RELEASE + ")\n"
                + "Radio adapter: " + (adapter == null
                        ? "absent" : "present, enabled="
                                + adapter.isEnabled()) + "\n"
                + "Location services on: " + locationOn + "\n"
                + "Permissions granted: " + grantedSummary() + "\n\n"
                + "The scan check runs for 30 seconds. Results and "
                + "the cross-device service count appear here and "
                + "in the shared log.";
    }

    private BluetoothAdapter adapter() {
        try {
            BluetoothManager manager = (BluetoothManager)
                    getSystemService(Context.BLUETOOTH_SERVICE);
            return manager == null ? null : manager.getAdapter();
        } catch (Throwable t) {
            ProviderService.log("PROVIDER radio adapter error: " + t);
            return null;
        }
    }

    private String[] wantedPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{
                    "android.permission.BLUETOOTH_SCAN",
                    "android.permission.ACCESS_FINE_LOCATION"};
        }
        return new String[]{"android.permission.ACCESS_FINE_LOCATION"};
    }

    private String grantedSummary() {
        StringBuilder out = new StringBuilder();
        for (String permission : wantedPermissions()) {
            if (out.length() > 0) out.append(',');
            out.append(permission.substring(
                    permission.lastIndexOf('.') + 1))
                    .append('=')
                    .append(checkSelfPermission(permission)
                            == PackageManager.PERMISSION_GRANTED);
        }
        return out.toString();
    }

    private void requestThenScan() {
        ProviderService.log("PROVIDER radio scan requested granted="
                + grantedSummary());
        boolean allGranted = true;
        for (String permission : wantedPermissions()) {
            if (checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                allGranted = false;
            }
        }
        if (allGranted) {
            startScan();
        } else {
            requestPermissions(wantedPermissions(), REQ_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(
                requestCode, permissions, grantResults);
        ProviderService.log("PROVIDER radio permissions result granted="
                + grantedSummary());
        // Start anyway: the scan outcome itself is the check, and
        // a failure code in the log distinguishes a permission
        // block from an environment with no radio visibility.
        startScan();
    }

    private void startScan() {
        BluetoothAdapter adapter = adapter();
        if (adapter == null) {
            ProviderService.log("PROVIDER radio scan no adapter");
            showStatus("No radio adapter visible in this "
                    + "environment.");
            return;
        }
        if (!adapter.isEnabled()) {
            ProviderService.log("PROVIDER radio scan adapter disabled");
            showStatus("Radio adapter present but disabled.");
            return;
        }
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                ProviderService.log("PROVIDER radio scan no scanner");
                showStatus("Adapter present, scanner unavailable.");
                return;
            }
            seenAddresses.clear();
            resultCount = 0;
            crossDeviceCount = 0;
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, callback);
            scanning = true;
            scanButton.setText("Stop radio scan check");
            ProviderService.log("PROVIDER radio scan started");
            showStatus("Scanning for 30 seconds...");
            handler.postDelayed(new ScanTimeout(), SCAN_MS);
        } catch (Throwable t) {
            scanning = false;
            ProviderService.log("PROVIDER radio scan start error: " + t);
            showStatus("Scan could not start: " + t);
        }
    }

    private void stopScan(String reason) {
        try {
            if (scanner != null) scanner.stopScan(callback);
        } catch (Throwable t) {
            ProviderService.log("PROVIDER radio scan stop error: " + t);
        }
        scanning = false;
        handler.removeCallbacksAndMessages(null);
        scanButton.setText("Start radio scan check");
        ProviderService.log("PROVIDER radio scan stopped reason="
                + reason
                + " results=" + resultCount
                + " distinct=" + seenAddresses.size()
                + " crossDeviceService=" + crossDeviceCount);
        showStatus("Scan finished (" + reason + ").\n"
                + "Results: " + resultCount + "\n"
                + "Distinct devices: " + seenAddresses.size() + "\n"
                + "Cross-device service seen: " + crossDeviceCount
                + "\n\nFull detail is in the shared log "
                + "(PROVIDER radio lines).");
    }

    private void showStatus(String text) {
        status.setText(text);
    }
}

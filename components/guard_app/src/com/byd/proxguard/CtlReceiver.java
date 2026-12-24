package com.byd.proxguard;

import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.ParcelUuid;
import android.util.Log;

import java.util.ArrayList;
import java.util.UUID;
import java.util.List;

/**
 * Step-0 probe control receiver (adb-driven):
 *   am broadcast -a com.byd.proxguard.CTL --es cmd scan_pending_start [--es mode low_power|balanced|low_latency] [--ei delay 0]
 *   am broadcast -a com.byd.proxguard.CTL --es cmd scan_pending_stop
 *   am broadcast -a com.byd.proxguard.CTL --es cmd scan_cb_start [--es mode ...]
 *   am broadcast -a com.byd.proxguard.CTL --es cmd scan_cb_stop
 */
public class CtlReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxGuard";
    static final String ACTION_SCAN_RESULT = "com.byd.proxguard.SCAN_RESULT";
    private static final int REQ_SCAN = 1001;
    /** old guard SERVICE_UUID (adv 16-byte UUID 9ecadc24.. reversed -> 42594420-4155-544f-e0a9-e50e24dcca9e) */
    static final String SERVICE_UUID = "42594420-4155-544f-e0a9-e50e24dcca9e";
    private static ScanCallback sCb;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String cmd = intent.getStringExtra("cmd");
        Log.i(TAG, "CTL cmd=" + cmd);
        try {
            if ("scan_pending_start".equals(cmd)) startPending(context, intent);
            else if ("scan_pending_stop".equals(cmd)) stopPending(context);
            else if ("scan_cb_start".equals(cmd)) startCb(context, intent);
            else if ("scan_cb_stop".equals(cmd)) stopCb(context);
            else if ("fgs_start".equals(cmd)) {
                Intent si = new Intent(context, GuardFgsService.class);
                context.startForegroundService(si);
                Log.i(TAG, "fgs_start requested");
            }
            else if ("fgs_stop".equals(cmd)) {
                context.stopService(new Intent(context, GuardFgsService.class));
                Log.i(TAG, "fgs_stop requested");
            }
            else Log.i(TAG, "CTL unknown cmd=" + cmd);
        } catch (Throwable t) {
            Log.e(TAG, "CTL ex " + t, t);
        }
    }

    private static int modeOf(Intent i) {
        String m = i.getStringExtra("mode");
        if ("low_power".equals(m)) return ScanSettings.SCAN_MODE_LOW_POWER;
        if ("balanced".equals(m)) return ScanSettings.SCAN_MODE_BALANCED;
        return ScanSettings.SCAN_MODE_LOW_LATENCY;
    }

    private static List<ScanFilter> filtersOf(Intent in) {
        String f = in.getStringExtra("filter");
        if (f == null || "none".equals(f)) return null;
        List<ScanFilter> list = new ArrayList<ScanFilter>();
        try {
            if (f.contains("mfr")) {
                String mac = in.getStringExtra("mac");
                if (mac != null) {
                    String[] p = mac.split(":");
                    if (p.length == 6) {
                        int id = Integer.parseInt(p[0], 16) | (Integer.parseInt(p[1], 16) << 8);
                        byte[] data = new byte[]{
                                (byte) Integer.parseInt(p[2], 16), (byte) Integer.parseInt(p[3], 16),
                                (byte) Integer.parseInt(p[4], 16), (byte) Integer.parseInt(p[5], 16)};
                        list.add(new ScanFilter.Builder().setManufacturerData(id, data, null).build());
                    }
                }
            }
            if (f.contains("uuid")) {
                list.add(new ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(SERVICE_UUID)).build());
            }
            if (f.contains("addr")) {
                String mac = in.getStringExtra("mac");
                if (mac != null && mac.length() >= 17) {
                    list.add(new ScanFilter.Builder().setDeviceAddress(mac).build());
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "filtersOf ex " + t, t);
        }
        return list.isEmpty() ? null : list;
    }

    private static PendingIntent pendingIntentOf(Context ctx) {
        Intent i = new Intent(ctx, ScanResultReceiver.class);
        i.setAction(ACTION_SCAN_RESULT);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE; // system fills scan results
        return PendingIntent.getBroadcast(ctx, REQ_SCAN, i, flags);
    }

    private void startPending(Context ctx, Intent in) {
        BluetoothAdapter adp = BluetoothAdapter.getDefaultAdapter();
        if (adp == null || !adp.isEnabled()) { Log.w(TAG, "scan_pending: bluetooth off/null"); return; }
        BluetoothLeScanner sc = adp.getBluetoothLeScanner();
        if (sc == null) { Log.w(TAG, "scan_pending: scanner null"); return; }
        int mode = modeOf(in);
        int delay = in.getIntExtra("delay", 0);
        ScanSettings.Builder b = new ScanSettings.Builder().setScanMode(mode).setReportDelay(delay);
        PendingIntent pi = pendingIntentOf(ctx);
        List<ScanFilter> fl = filtersOf(in);
        sc.startScan(fl, b.build(), pi);
        Log.i(TAG, "scan_pending started mode=" + mode + " delay=" + delay + " filters=" + (fl == null ? "null" : fl.size()));
    }

    private void stopPending(Context ctx) {
        BluetoothAdapter adp = BluetoothAdapter.getDefaultAdapter();
        if (adp == null || !adp.isEnabled()) { Log.w(TAG, "scan_pending_stop: bluetooth off/null"); return; }
        BluetoothLeScanner sc = adp.getBluetoothLeScanner();
        if (sc != null) sc.stopScan(pendingIntentOf(ctx));
        Log.i(TAG, "scan_pending stopped");
    }

    private void startCb(Context ctx, Intent in) {
        BluetoothAdapter adp = BluetoothAdapter.getDefaultAdapter();
        if (adp == null || !adp.isEnabled()) { Log.w(TAG, "scan_cb: bluetooth off/null"); return; }
        BluetoothLeScanner sc = adp.getBluetoothLeScanner();
        if (sc == null) { Log.w(TAG, "scan_cb: scanner null"); return; }
        int mode = modeOf(in);
        if (sCb != null) { try { sc.stopScan(sCb); } catch (Throwable t) { } sCb = null; }
        sCb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult r) {
                ScanResultReceiver.logResult("CB", r);
            }
            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                if (results != null) for (ScanResult r : results) ScanResultReceiver.logResult("CB.batch", r);
            }
            @Override
            public void onScanFailed(int errorCode) {
                Log.w(TAG, "CB scan failed code=" + errorCode);
            }
        };
        ScanSettings s = new ScanSettings.Builder().setScanMode(mode)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).build();
        List<ScanFilter> fl = filtersOf(in);
        sc.startScan(fl, s, sCb);
        Log.i(TAG, "scan_cb started mode=" + mode + " filters=" + (fl == null ? "null" : fl.size()));
    }

    private void stopCb(Context ctx) {
        BluetoothAdapter adp = BluetoothAdapter.getDefaultAdapter();
        if (adp == null || !adp.isEnabled()) return;
        BluetoothLeScanner sc = adp.getBluetoothLeScanner();
        if (sc != null && sCb != null) sc.stopScan(sCb);
        sCb = null;
        Log.i(TAG, "scan_cb stopped");
    }
}

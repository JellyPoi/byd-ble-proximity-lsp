package com.byd.proxguard;

import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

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
        sc.startScan(null, b.build(), pi);
        Log.i(TAG, "scan_pending started mode=" + mode + " delay=" + delay);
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
        sc.startScan(null, s, sCb);
        Log.i(TAG, "scan_cb started mode=" + mode);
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

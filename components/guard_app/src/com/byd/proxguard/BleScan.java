package com.byd.proxguard;

import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.ParcelUuid;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * BLE scanning for the guard app (docs/14 s4.1/s5):
 *  - PI: PendingIntent + service-UUID filter, SCAN_MODE_LOW_POWER (T-D1/T-D1-IDLE PASS on 3T/LOS22.2)
 * Never calls setLegacy(true).
 */
public final class BleScan {
    public static final String SERVICE_UUID = "42594420-4155-544f-e0a9-e50e24dcca9e";
    static final String ACTION_SCAN_RESULT = "com.byd.proxguard.SCAN_RESULT";
    private static final int REQ_SCAN = 1001;

    public interface Listener {
        void onBatch(List<ScanResult> list, String src);
        void onScanError(int code, String src);
    }

    private final Context mCtx;
    private final Listener mListener;
    private boolean mPiScanning = false;

    public BleScan(Context ctx, Listener l) {
        mCtx = ctx.getApplicationContext();
        mListener = l;
    }

    public boolean isPiScanning() {
        return mPiScanning;
    }

    public static List<ScanFilter> buildFilters() {
        List<ScanFilter> list = new ArrayList<ScanFilter>();
        list.add(new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(UUID.fromString(SERVICE_UUID)))
                .build());
        return list;
    }

    public static PendingIntent pendingIntent(Context ctx) {
        Intent i = new Intent(ctx, ScanResultReceiver.class);
        i.setAction(ACTION_SCAN_RESULT);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE; // system fills scan results
        return PendingIntent.getBroadcast(ctx, REQ_SCAN, i, flags);
    }

    private BluetoothLeScanner scanner() {
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null || !ad.isEnabled()) return null;
        return ad.getBluetoothLeScanner();
    }

    /** start (or keep) PendingIntent scan; returns false on any failure */
    public synchronized boolean startPi() {
        if (mPiScanning) return true;
        try {
            BluetoothLeScanner sc = scanner();
            if (sc == null) return false;
            ScanSettings s = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                    .setReportDelay(0)
                    .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                    .build();
            sc.startScan(buildFilters(), s, pendingIntent(mCtx));
            mPiScanning = true;
            return true;
        } catch (Throwable t) {
            GuardLog.w("PI scan start exception: " + t);
            return false;
        }
    }

    public synchronized void stopPi() {
        if (!mPiScanning) return;
        try {
            BluetoothLeScanner sc = scanner();
            if (sc != null) sc.stopScan(pendingIntent(mCtx));
        } catch (Throwable t) {
            GuardLog.w("PI scan stop exception: " + t);
        }
        mPiScanning = false;
    }
}

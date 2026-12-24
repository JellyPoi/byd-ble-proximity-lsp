package com.byd.proxguard;

import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;

/** Receives PendingIntent scan results (batch list + error code) and logs each ScanResult. */
public class ScanResultReceiver extends BroadcastReceiver {
    private static final String TAG = CtlReceiver.TAG;
    private static final String EXTRA_ERROR = "android.bluetooth.le.extra.ERROR_CODE";
    private static final String EXTRA_LIST = "android.bluetooth.le.extra.LIST_SCAN_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        try {
            int err = intent.getIntExtra(EXTRA_ERROR, 0);
            if (err != 0) {
                Log.w(TAG, "PI errorCode=" + err);
                return;
            }
            ArrayList<ScanResult> list = intent.getParcelableArrayListExtra(EXTRA_LIST);
            if (list == null) {
                Log.w(TAG, "PI list=null");
                return;
            }
            for (ScanResult r : list) logResult("PI", r);
        } catch (Throwable t) {
            Log.e(TAG, "PI ex " + t, t);
        }
    }

    static void logResult(String src, ScanResult r) {
        try {
            if (r == null) return;
            long now = SystemClock.elapsedRealtimeNanos();
            long latMs = r.getTimestampNanos() > 0 ? (now - r.getTimestampNanos()) / 1000000L : -1L;
            String addr = mask(r.getDevice() != null ? r.getDevice().getAddress() : null);
            String name = null;
            try { name = r.getDevice() != null ? r.getDevice().getName() : null; } catch (Throwable t) { }
            byte[] rec = r.getScanRecord() != null ? r.getScanRecord().getBytes() : null;
            Log.i(TAG, src + " rssi=" + r.getRssi() + " addr=" + addr + " name=" + (name == null ? "null" : name)
                    + " latMs=" + latMs + " rec=" + hex(rec, 40));
        } catch (Throwable t) {
            Log.e(TAG, "logResult ex " + t, t);
        }
    }

    static String mask(String addr) {
        if (addr == null || addr.length() < 5) return String.valueOf(addr);
        return "**:**:**:" + addr.substring(addr.length() - 5);
    }

    static String hex(byte[] b, int n) {
        if (b == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length && i < n; i++) sb.append(String.format("%02x", b[i]));
        if (b.length > n) sb.append("..");
        return sb.toString();
    }
}

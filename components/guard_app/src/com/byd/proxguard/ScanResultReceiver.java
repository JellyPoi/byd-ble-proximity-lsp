package com.byd.proxguard;

import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.ArrayList;

/** Receives PendingIntent scan results (batch list + error code) and forwards them to GuardEngine. */
public class ScanResultReceiver extends BroadcastReceiver {
    private static final String EXTRA_ERROR = "android.bluetooth.le.extra.ERROR_CODE";
    private static final String EXTRA_LIST = "android.bluetooth.le.extra.LIST_SCAN_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        try {
            int err = intent.getIntExtra(EXTRA_ERROR, 0);
            GuardEngine eng = GuardEngine.get(context);
            if (err != 0) {
                GuardLog.w("PI errorCode=" + err);
                return;
            }
            ArrayList<ScanResult> list = intent.getParcelableArrayListExtra(EXTRA_LIST);
            if (list == null || list.isEmpty()) return;
            eng.onBatchFromReceiver(list, "PI");
        } catch (Throwable t) {
            GuardLog.e("ScanResultReceiver ex " + t);
        }
    }
}

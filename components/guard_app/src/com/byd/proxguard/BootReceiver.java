package com.byd.proxguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restores the user-enabled guard after reboot (engine init + boot gate >= 40 s; never launches the App itself). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        GuardEngine.get(context);
    }
}

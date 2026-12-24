package com.byd.proxguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives module events (action com.byd.proxguard.EV, extra ev) and hands them to GuardEngine. */
public class EventReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        GuardEngine.get(context).onEventIntent(intent);
    }
}

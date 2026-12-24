package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/** Step-0 FGS variant (c): short foreground service so scan isn't downgraded/suspended. */
public class GuardFgsService extends Service {
    private static final String TAG = CtlReceiver.TAG;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel("proxg", "ProxGuard", NotificationManager.IMPORTANCE_LOW));
                Notification n = new Notification.Builder(this, "proxg")
                        .setContentTitle("ProxGuard probe")
                        .setContentText("scan probe FGS")
                        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                        .build();
                startForeground(1, n);
            }
            Log.i(TAG, "FGS started");
        } catch (Throwable t) {
            Log.e(TAG, "FGS start ex " + t, t);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "FGS destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

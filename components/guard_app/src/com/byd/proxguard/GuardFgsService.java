package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Short foreground service for the optional FGS speed window (default OFF; <= 2 min per window). */
public class GuardFgsService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel("proxg", "ProxGuard", NotificationManager.IMPORTANCE_LOW));
                Notification n = new Notification.Builder(this, "proxg")
                        .setContentTitle("ProxGuard")
                        .setContentText("附近解锁提速窗口（<=2 分钟）")
                        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                        .setOngoing(true)
                        .build();
                startForeground(1, n);
            }
            GuardLog.i("FGS started");
        } catch (Throwable t) {
            GuardLog.e("FGS start ex " + t);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        GuardLog.i("FGS destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

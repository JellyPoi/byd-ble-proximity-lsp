package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * v0.7.6 (docs/14 v0.7.6): persistent foreground service while the guard is enabled.
 *
 * Purpose: keep the G process alive / uid active in the background so the ArmGate step-counter
 * sensor keeps "sensor access" (21:12 failure: G background without FGS -> has sensor access:false ->
 * no motion -> never re-armed). Started when the user toggles "启用守候" in the UI (Android 15 allows
 * FGS start from a visible activity); stopped when the guard is disabled. connectedDevice type
 * (prerequisite BLUETOOTH_SCAN/CONNECT granted) + ongoing notification (low importance).
 *
 * Power note: FGS + TYPE_STEP_COUNTER (hardware step counter, on-change only) is cheap; the main
 * power cost remains BLE scanning (PI LOW_POWER), not this service.
 */
public class GuardKeepService extends Service {
    private static final String CHANNEL = "proxg_keep";
    private static final int NOTIF_ID = 2;

    /** Request start; returns false if the system rejected the background FGS start (Android 12+/15). */
    public static boolean start(Context ctx) {
        try {
            ctx.startForegroundService(new Intent(ctx, GuardKeepService.class));
            return true;
        } catch (Throwable t) {
            GuardLog.w("keep FGS start rejected: " + t);
            return false;
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, GuardKeepService.class));
        } catch (Throwable t) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            // If the system restarted this service in a fresh process, make sure the engine exists.
            GuardEngine.get(getApplicationContext());
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                GuardLog.w("keep FGS: NotificationManager null -> stopSelf");
                stopSelf();
                return START_NOT_STICKY;
            }
            NotificationChannel ch = new NotificationChannel(CHANNEL, "BYD Beacon 守候", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setContentTitle("BYD Beacon 守候中")
                    .setContentText("靠近解锁守候运行中（后台）")
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setOngoing(true)
                    .setShowWhen(false)
                    .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            GuardLog.i("keep FGS started (persistent, connectedDevice, notif=" + NOTIF_ID + ")");
        } catch (Throwable t) {
            GuardLog.e("keep FGS start ex " + t);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        GuardLog.i("keep FGS destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

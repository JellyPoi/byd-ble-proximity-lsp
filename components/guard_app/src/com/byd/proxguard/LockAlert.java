package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * v0.19.0 (reviewer 07:00): "上锁未确认" alert notification.
 *  - channel proxguard_alert (IMPORTANCE_DEFAULT), notification id 3 (separate from keep-alive FGS id 2)
 *  - title "ProxGuard：上锁未确认" + detail text; tap opens ProxGuard (MainActivity)
 *  - cleared on the next successful lock / unlock / manual lock (or when a new alert replaces it)
 */
public final class LockAlert {
    private LockAlert() { }

    public static final String CHANNEL = "proxguard_alert";
    public static final int NOTIF_ID = 3;
    public static final String TITLE = "ProxGuard：上锁未确认";

    private static volatile boolean sPosted = false;

    private static NotificationManager nm(Context ctx) {
        try {
            return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void notifyUnconfirmed(Context ctx, String text) {
        try {
            NotificationManager nm = nm(ctx);
            if (nm == null) {
                GuardLog.w("LOCK alert: NotificationManager null");
                return;
            }
            NotificationChannel ch = new NotificationChannel(CHANNEL, "ProxGuard 警报",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(true);
            ch.setDescription("上锁未确认等重要警报");
            nm.createNotificationChannel(ch);
            Intent in = new Intent(ctx, MainActivity.class);
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_ID, in, flags);
            Notification n = new Notification.Builder(ctx, CHANNEL)
                    .setContentTitle(TITLE)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true)
                    .build();
            nm.notify(NOTIF_ID, n);
            sPosted = true;
            GuardLog.i("LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + "): " + text);
        } catch (Throwable t) {
            GuardLog.w("LOCK alert post failed: " + t);
        }
    }

    public static void clear(Context ctx) {
        try {
            NotificationManager nm = nm(ctx);
            if (nm != null) nm.cancel(NOTIF_ID);
            if (sPosted) {
                sPosted = false;
                GuardLog.i("LOCK alert cleared (id=" + NOTIF_ID + ")");
            }
        } catch (Throwable t) {
        }
    }
}

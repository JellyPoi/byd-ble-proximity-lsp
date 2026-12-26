package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * v0.19.0/v0.20.0: lock-related alert notifications (shared channel/id=3).
 *  - channel proxguard_alert (IMPORTANCE_DEFAULT), notification id 3 (separate from keep-alive FGS id 2)
 *  - tap opens ProxGuard (MainActivity); auto-cancel
 *  - v0.19.0: "上锁未确认" (lock unconfirmed / verify failed)
 *  - v0.20.0: "ProxGuard：已上锁，有车门未关" (lock ok but 9002 response door states & 0x3F != 0)
 *  - cleared on next successful lock / unlock / manual lock (or replaced by a new alert with the same id)
 */
public final class LockAlert {
    private LockAlert() { }

    public static final String CHANNEL = "proxguard_alert";
    public static final int NOTIF_ID = 3;
    public static final String TITLE = "ProxGuard：上锁未确认";
    public static final String TITLE_DOOR_OPEN = "ProxGuard：已上锁，有车门未关";
    public static final String TITLE_STILL_POWERED = "ProxGuard：已上锁，车辆仍在上电";

    private static volatile boolean sPosted = false;

    private static NotificationManager nm(Context ctx) {
        try {
            return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void post(Context ctx, String title, String text, String logPrefix) {
        try {
            NotificationManager nm = nm(ctx);
            if (nm == null) {
                GuardLog.w("LOCK alert: NotificationManager null");
                return;
            }
            NotificationChannel ch = new NotificationChannel(CHANNEL, "ProxGuard 警报",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(true);
            ch.setDescription("上锁未确认/车门未关等重要警报");
            nm.createNotificationChannel(ch);
            Intent in = new Intent(ctx, MainActivity.class);
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_ID, in, flags);
            Notification n = new Notification.Builder(ctx, CHANNEL)
                    .setContentTitle(title)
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
            GuardLog.i(logPrefix + text);
        } catch (Throwable t) {
            GuardLog.w("LOCK alert post failed: " + t);
        }
    }

    public static void notifyUnconfirmed(Context ctx, String text) {
        post(ctx, TITLE, text, "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + "): ");
    }

    /** v0.20.0 B: lock succeeded but door states bitmask (& 0x3F) is non-zero. */
    public static void notifyDoorOpen(Context ctx, int doorStates) {
        String bits = String.format(java.util.Locale.US, "%02X", doorStates & 0x3F);
        String text = "已上锁，但检测到有车门未关（doorStates=0x" + bits + "），请检查车门";
        post(ctx, TITLE_DOOR_OPEN, text,
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ") title=" + TITLE_DOOR_OPEN + " text=");
    }

    /**
     * v0.21.0 D5: lock succeeded but the car is still powered / READY -> remind the user to power
     * off manually (G never sends power-off; CLOSEAIR is cloud-only and the user declined it).
     */
    public static void notifyStillPowered(Context ctx) {
        String text = "已上锁，但检测到车辆仍未熄火/仍在上电，请手动下电";
        post(ctx, TITLE_STILL_POWERED, text,
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ") title=" + TITLE_STILL_POWERED + " text=");
    }

    /** Combined lock warnings (door open bitmask from 9002 result + still-powered from car snapshot). */
    public static void notifyLockedWarnings(Context ctx, int doorStates, boolean stillPowered) {
        boolean door = LockRules.doorOpenWarning(doorStates);
        if (!door && !stillPowered) return;
        if (stillPowered && !door) {
            notifyStillPowered(ctx);
            return;
        }
        if (door && !stillPowered) {
            notifyDoorOpen(ctx, doorStates);
            return;
        }
        String bits = String.format(java.util.Locale.US, "%02X", doorStates & 0x3F);
        String text = "已上锁，但检测到有车门未关（doorStates=0x" + bits + "），且车辆仍未熄火/仍在上电，请检查车门并手动下电";
        post(ctx, TITLE_STILL_POWERED, text,
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ") title=" + TITLE_STILL_POWERED + " text=");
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

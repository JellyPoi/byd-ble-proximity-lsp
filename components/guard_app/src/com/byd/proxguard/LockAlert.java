package com.byd.proxguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

/**
 * v0.19.0/v0.20.0: lock-related alert notifications (shared channel/id=3).
 *  - v0.21.4: ALL lock alerts (unconfirmed / cannot auto-lock / door open / still powered / combined)
 *    use the NEW high-importance channel {@link AlertRules#CHANNEL} ("proxguard_alert_v2"):
 *    IMPORTANCE_HIGH + default notification sound + vibration (pattern) + VISIBILITY_PUBLIC + badge.
 *    Why a new id: Android ignores importance changes after a channel has been created; the old
 *    "proxguard_alert" channel stayed IMPORTANCE_DEFAULT, so the three leave-without-lock alerts
 *    (05:34:19 / 05:52:04 / 07:07:16) never produced a heads-up banner even though
 *    POST_NOTIFICATIONS was granted (builder PRIORITY_HIGH has no effect on Android 8.0+).
 *    The legacy channel is deleted right after the new one is created (no duplicate entry in
 *    system settings).
 *  - notification id 3 (separate from keep-alive FGS id 2); tap opens BYD Beacon (MainActivity);
 *    auto-cancel; one per LEFT event (dedupe in GuardEngine.mLeftAlertAt); clear() unchanged.
 */
public final class LockAlert {
    private LockAlert() { }

    public static final String CHANNEL = AlertRules.CHANNEL;
    public static final String LEGACY_CHANNEL = AlertRules.LEGACY_CHANNEL;
    public static final int NOTIF_ID = AlertRules.NOTIF_ID;
    public static final String TITLE = AlertRules.TITLE;
    public static final String TITLE_DOOR_OPEN = AlertRules.TITLE_DOOR_OPEN;
    public static final String TITLE_STILL_POWERED = AlertRules.TITLE_STILL_POWERED;
    public static final int IMPORTANCE = NotificationManager.IMPORTANCE_HIGH;

    private static volatile boolean sPosted = false;

    private static NotificationManager nm(Context ctx) {
        try {
            return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    /** v0.21.4: create/refresh the HIGH channel (sound + vibration + public lockscreen + badge) and delete the legacy one. */
    private static void ensureChannel(NotificationManager nm) {
        NotificationChannel ch = new NotificationChannel(CHANNEL, AlertRules.CHANNEL_NAME, IMPORTANCE);
        ch.setShowBadge(true);
        ch.setDescription(AlertRules.CHANNEL_DESC);
        ch.enableVibration(true);
        ch.setVibrationPattern(AlertRules.VIBRATION_PATTERN);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        try {
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        } catch (Throwable t) {
            // fall back to the channel default sound if the ringtone URI cannot be resolved
        }
        nm.createNotificationChannel(ch);
        try {
            nm.deleteNotificationChannel(LEGACY_CHANNEL);
        } catch (Throwable t) {
            // legacy channel may not exist on fresh installs
        }
    }

    private static void post(Context ctx, String title, String text, String logPrefix) {
        try {
            NotificationManager nm = nm(ctx);
            if (nm == null) {
                GuardLog.w("LOCK alert: NotificationManager null");
                return;
            }
            ensureChannel(nm);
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
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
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
        post(ctx, TITLE, text,
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ", importance=high): ");
    }

    /** v0.20.0 B: lock succeeded but door states bitmask (& 0x3F) is non-zero. */
    public static void notifyDoorOpen(Context ctx, int doorStates) {
        post(ctx, TITLE_DOOR_OPEN, AlertRules.doorOpenText(doorStates),
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ", importance=high) title="
                        + TITLE_DOOR_OPEN + " text=");
    }

    /**
     * v0.21.0 D5: lock succeeded but the car is still powered / READY -> remind the user to power
     * off manually (G never sends power-off; CLOSEAIR is cloud-only and the user declined it).
     * v0.21.4: also on the high-importance channel (user 08:37: door-open / still-powered too).
     */
    public static void notifyStillPowered(Context ctx) {
        post(ctx, TITLE_STILL_POWERED, AlertRules.TEXT_STILL_POWERED,
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ", importance=high) title="
                        + TITLE_STILL_POWERED + " text=");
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
        post(ctx, TITLE_STILL_POWERED, AlertRules.doorAndPoweredText(doorStates),
                "LOCK alert posted (id=" + NOTIF_ID + ", channel=" + CHANNEL + ", importance=high) title="
                        + TITLE_STILL_POWERED + " text=");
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

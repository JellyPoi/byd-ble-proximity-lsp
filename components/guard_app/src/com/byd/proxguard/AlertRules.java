package com.byd.proxguard;

import java.util.Calendar;
import java.util.Locale;

/**
 * v0.21.4: lock-alert channel / copy constants + first-screen "unconfirmed lock" trace text.
 * Pure Java so host tests can assert the channel id, titles and texts.
 *
 * Why a NEW channel id: Android ignores importance changes after a channel has been created.
 * The old "proxguard_alert" channel stayed IMPORTANCE_DEFAULT, so the three leave-without-lock
 * alerts (05:34:19 / 05:52:04 / 07:07:16) never produced a heads-up banner even though
 * POST_NOTIFICATIONS was granted (the builder's PRIORITY_HIGH has no effect on Android 8.0+).
 * v0.21.4 creates "proxguard_alert_v2" at IMPORTANCE_HIGH (default sound + vibration + public
 * lockscreen + badge) and deletes the legacy channel; user 08:37: ALL lock alerts (unconfirmed /
 * cannot auto-lock / door open / still powered / combined) go through the high channel.
 */
public final class AlertRules {
    private AlertRules() { }

    public static final String CHANNEL = "proxguard_alert_v2";
    public static final String LEGACY_CHANNEL = "proxguard_alert";
    public static final String CHANNEL_NAME = "BYD Beacon 警报";
    public static final String CHANNEL_DESC = "上锁未确认/车门未关/仍在上电等重要警报";
    public static final int NOTIF_ID = 3;
    public static final long[] VIBRATION_PATTERN = {0L, 300L, 150L, 300L};

    public static final String TITLE = "BYD Beacon：上锁未确认";
    public static final String TITLE_DOOR_OPEN = "BYD Beacon：已上锁，有车门未关";
    public static final String TITLE_STILL_POWERED = "BYD Beacon：已上锁，车辆仍在上电";

    public static final String TEXT_UNREACHABLE = "已离开车辆，但蓝牙未连接，无法自动上锁，请手动确认车锁";
    public static final String TEXT_STILL_POWERED = "已上锁，但检测到车辆仍未熄火/仍在上电，请手动下电";

    public static final String TRACE_PREFIX = "上次离开未确认上锁（";
    public static final String TRACE_SUFFIX = "）——请查看车锁状态；下次成功上锁或解锁后自动清除";

    public static String doorOpenText(int doorStates) {
        String bits = String.format(Locale.US, "%02X", doorStates & 0x3F);
        return "已上锁，但检测到有车门未关（doorStates=0x" + bits + "），请检查车门";
    }

    public static String doorAndPoweredText(int doorStates) {
        String bits = String.format(Locale.US, "%02X", doorStates & 0x3F);
        return "已上锁，但检测到有车门未关（doorStates=0x" + bits + "），且车辆仍未熄火/仍在上电，请检查车门并手动下电";
    }

    /** v0.21.4: first-screen persistent trace after an unconfirmed/blocked left lock; null when none. */
    public static String traceText(long wallMs) {
        if (wallMs <= 0) return null;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(wallMs);
        String t = String.format(Locale.US, "%02d-%02d %02d:%02d",
                c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        return TRACE_PREFIX + t + TRACE_SUFFIX;
    }

    /**
     * v0.21.6 B-002: alerts/trace clear only on a real transition INTO lock=1 (prev != 1).
     * Duplicate lock=1 callbacks while an unconfirmed alert is pending must not swallow it;
     * prev == 0 (first packet, unknown history) keeps the old conservative behaviour.
     */
    public static boolean lockClearAlertDue(int lock, int prev) {
        return lock == 1 && prev != 1;
    }
}

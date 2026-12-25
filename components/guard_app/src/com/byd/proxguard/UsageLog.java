package com.byd.proxguard;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Usage log (docs/14 s4.7, v0.7.4): files/usage/usage-yyyyMMdd.log, daily rollover, keep 10 days.
 *
 * Lifecycle follows the master switch (GuardEngine.doSetEnabled / constructor restore):
 * enabled=true -> start recording (USAGE start + mirrored events + 5 s SNAP lines);
 * enabled=false -> stop (writes "USAGE stop" and nothing more).
 *
 * Pure observation: every IO error is swallowed, the FSM is never blocked or changed.
 */
public final class UsageLog {
    private static final Object LOCK = new Object();
    private static volatile boolean sOn = false;
    private static File sDir;
    private static String sDay = "";

    private UsageLog() { }

    public static void init(Context ctx) {
        synchronized (LOCK) {
            sDir = new File(ctx.getFilesDir(), "usage");
        }
    }

    public static boolean isEnabled() {
        return sOn;
    }

    public static void setEnabled(boolean on) {
        synchronized (LOCK) {
            if (sDir == null) return;
            if (on == sOn) return;
            sOn = on;
            writeLocked("I", on
                    ? "USAGE start (snap " + (Thresholds.USAGE_SNAP_MS / 1000) + "s, keep "
                            + UsageFormat.USAGE_KEEP_DAYS + " days)"
                    : "USAGE stop");
        }
    }

    /** Mirror of a GuardLog event line (only while recording). */
    public static void event(String lvl, String msg) {
        if (!sOn) return;
        synchronized (LOCK) {
            writeLocked(lvl, msg);
        }
    }

    /** 5 s snapshot line from the FSM thread (only while recording). */
    public static void snapshot(String msg) {
        if (!sOn) return;
        synchronized (LOCK) {
            writeLocked("S", msg);
        }
    }

    private static void writeLocked(String lvl, String msg) {
        try {
            if (sDir == null) return;
            if (!sDir.exists() && !sDir.mkdirs() && !sDir.exists()) return;
            long wall = System.currentTimeMillis();
            String day = UsageFormat.dayKey(wall);
            if (!day.equals(sDay)) {
                sDay = day;
                pruneLocked(wall);
            }
            File f = new File(sDir, UsageFormat.fileName(wall));
            String one = msg == null ? "" : msg;
            if (one.indexOf('\n') >= 0 || one.indexOf('\r') >= 0) {
                one = one.replace("\r", "").replace("\n", " | "); // keep one dated record per line
            }
            byte[] b = (UsageFormat.line(wall, lvl, one) + "\n").getBytes("UTF-8");
            FileOutputStream fo = new FileOutputStream(f, true);
            try {
                fo.write(b);
            } finally {
                fo.close();
            }
        } catch (Throwable t) {
            // observational only
        }
    }

    private static void pruneLocked(long wall) {
        try {
            String[] names = sDir.list();
            if (names == null) return;
            List<String> del = UsageFormat.toDelete(names, wall, UsageFormat.USAGE_KEEP_DAYS);
            for (String n : del) {
                try {
                    new File(sDir, n).delete();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static String dirPath() {
        return sDir != null ? sDir.getAbsolutePath() : "-";
    }
}

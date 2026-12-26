package com.byd.proxguard;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * Guard log: in-memory ring (last 200 lines), files/guard.log with segmented rotation,
 * mirrored to logcat (tag ProxGuard). v0.21.0 D10:
 *   - levels DETAIL / DAILY(default) / COMPACT (GuardLog.v is DETAIL-only; GuardLog.i/w/e are daily+);
 *   - files/guard.log rotates to guard-YYYYMMDD-HHmmss.log when > 512 KB, keeps the newest 7 shards
 *     (v0.20 deleted the whole guard.log at 256 KB -> "日志抓不到");
 *   - full events + 5 s snapshots are ALWAYS mirrored to usage-yyyyMMdd.log (UsageLog, 7 days, unfiltered).
 */
public final class GuardLog {
    public static final String TAG = "ProxGuard";
    private static final int MAX = 200;
    private static final long MAX_FILE = 512 * 1024L;
    private static final int MAX_SHARDS = 7;
    private static final ArrayDeque<String> RING = new ArrayDeque<String>();
    private static final Object LOCK = new Object();
    private static File sFile;
    private static int sLevel = LogRules.DEFAULT_LEVEL;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private GuardLog() { }

    public static void setLevel(int level) {
        sLevel = LogRules.clampLevel(level);
    }

    public static int getLevel() {
        return sLevel;
    }

    public static void init(Context ctx) {
        try {
            sFile = new File(ctx.getFilesDir(), "guard.log");
            synchronized (LOCK) {
                rotateIfNeededLocked();
            }
            if (sFile.exists()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(sFile), "UTF-8"));
                ArrayList<String> lines = new ArrayList<String>();
                String l;
                while ((l = br.readLine()) != null) lines.add(l);
                br.close();
                synchronized (LOCK) {
                    RING.clear();
                    int from = Math.max(0, lines.size() - MAX);
                    for (int i = from; i < lines.size(); i++) RING.addLast(lines.get(i));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "log init " + t);
        }
    }

    public static void i(String msg) {
        write("I", msg, false);
    }

    public static void w(String msg) {
        write("W", msg, false);
    }

    public static void e(String msg) {
        write("E", msg, false);
    }

    /** DETAIL-only verbose line (RSSI/PI per-sample, heartbeat, ...). Still mirrored to full usage log. */
    public static void v(String msg) {
        write("I", msg, true);
    }

    private static void write(String lvl, String msg, boolean verbose) {
        String line;
        char sev = (lvl == null || lvl.length() == 0) ? 'I' : lvl.charAt(0);
        // Full usage log always gets every event line regardless of the guard.log level filter.
        UsageLog.event(lvl, msg);
        if (!LogRules.keep(sLevel, sev, msg, verbose)) return;
        synchronized (LOCK) {
            line = FMT.format(new Date()) + " " + lvl + " " + msg;
            RING.addLast(line);
            while (RING.size() > MAX) RING.removeFirst();
            if (sFile != null) {
                try {
                    rotateIfNeededLocked();
                    FileOutputStream fo = new FileOutputStream(sFile, true);
                    fo.write((line + "\n").getBytes("UTF-8"));
                    fo.close();
                } catch (Throwable t) {
                    // ignore file errors
                }
            }
        }
        int prio = "E".equals(lvl) ? Log.ERROR : ("W".equals(lvl) ? Log.WARN : Log.INFO);
        try {
            Log.println(prio, TAG, msg);
        } catch (Throwable t) {
        }
    }

    /** Segment rotation: guard.log -> guard-YYYYMMDD-HHmmss.log, keep newest MAX_SHARDS shards. */
    private static void rotateIfNeededLocked() {
        try {
            if (sFile == null || !sFile.exists() || sFile.length() <= MAX_FILE) return;
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File shard = new File(sFile.getParentFile(), "guard-" + stamp + ".log");
            int n = 1;
            while (shard.exists()) {
                shard = new File(sFile.getParentFile(), "guard-" + stamp + "-" + n + ".log");
                n++;
            }
            if (!sFile.renameTo(shard)) {
                sFile.delete();
            }
            pruneShardsLocked();
        } catch (Throwable t) {
            // ignore
        }
    }

    private static void pruneShardsLocked() {
        try {
            File dir = sFile.getParentFile();
            if (dir == null) return;
            File[] fs = dir.listFiles();
            if (fs == null) return;
            ArrayList<File> shards = new ArrayList<File>();
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith("guard-") && n.endsWith(".log")) shards.add(f);
            }
            if (shards.size() <= MAX_SHARDS) return;
            Collections.sort(shards, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            int del = shards.size() - MAX_SHARDS;
            for (int i = 0; i < del; i++) shards.get(i).delete();
        } catch (Throwable t) {
            // ignore
        }
    }

    public static String recent() {
        StringBuilder sb = new StringBuilder();
        synchronized (LOCK) {
            for (String l : RING) sb.append(l).append('\n');
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (LOCK) {
            RING.clear();
            if (sFile != null) {
                try {
                    sFile.delete();
                } catch (Throwable t) {
                }
            }
        }
    }
}

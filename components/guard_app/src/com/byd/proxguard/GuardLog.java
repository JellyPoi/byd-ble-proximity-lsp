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
import java.util.Date;
import java.util.Locale;

/** Ring log (last 200 lines) mirrored to logcat (tag ProxGuard) and to files/guard.log. */
public final class GuardLog {
    public static final String TAG = "ProxGuard";
    private static final int MAX = 200;
    private static final long MAX_FILE = 256 * 1024L;
    private static final ArrayDeque<String> RING = new ArrayDeque<String>();
    private static final Object LOCK = new Object();
    private static File sFile;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private GuardLog() { }

    public static void init(Context ctx) {
        try {
            sFile = new File(ctx.getFilesDir(), "guard.log");
            if (sFile.exists()) {
                if (sFile.length() > MAX_FILE) sFile.delete();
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
        write("I", msg);
    }

    public static void w(String msg) {
        write("W", msg);
    }

    public static void e(String msg) {
        write("E", msg);
    }

    private static void write(String lvl, String msg) {
        String line;
        synchronized (LOCK) {
            line = FMT.format(new Date()) + " " + lvl + " " + msg;
            RING.addLast(line);
            while (RING.size() > MAX) RING.removeFirst();
            if (sFile != null) {
                try {
                    if (sFile.length() > MAX_FILE) sFile.delete();
                    FileOutputStream fo = new FileOutputStream(sFile, true);
                    fo.write((line + "\n").getBytes("UTF-8"));
                    fo.close();
                } catch (Throwable t) {
                    // ignore file errors
                }
            }
        }
        // v0.7.4: mirror every event into the usage log while the master switch is on (docs/14 s4.7)
        UsageLog.event(lvl, msg);
        int prio = "E".equals(lvl) ? Log.ERROR : ("W".equals(lvl) ? Log.WARN : Log.INFO);
        try {
            Log.println(prio, TAG, msg);
        } catch (Throwable t) {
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

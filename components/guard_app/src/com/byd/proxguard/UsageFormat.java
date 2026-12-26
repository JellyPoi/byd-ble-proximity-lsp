package com.byd.proxguard;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java formatting / daily-rollover helpers for the usage log (docs/14 s4.7, v0.7.4).
 * Host-testable. File layout: files/usage/usage-yyyyMMdd.log; line:
 * "yyyy-MM-dd HH:mm:ss.SSS <lvl> <msg>"; keep USAGE_KEEP_DAYS days.
 */
public final class UsageFormat {
    public static final int USAGE_KEEP_DAYS = 7; // v0.21.0 D10: 5-7 days full log (was 10)
    private static final String PREFIX = "usage-";
    private static final String SUFFIX = ".log";

    private UsageFormat() { }

    public static String dayKey(long wallMs) {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(wallMs));
    }

    public static String fileName(long wallMs) {
        return PREFIX + dayKey(wallMs) + SUFFIX;
    }

    public static String line(long wallMs, String lvl, String msg) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(wallMs))
                + " " + lvl + " " + msg;
    }

    /** "usage-20261225.log" -> "20261225"; null when not a usage file. */
    public static String dayKeyOf(String name) {
        if (name == null || !name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) return null;
        String k = name.substring(PREFIX.length(), name.length() - SUFFIX.length());
        if (k.length() != 8) return null;
        for (int i = 0; i < 8; i++) {
            char c = k.charAt(i);
            if (c < '0' || c > '9') return null;
        }
        return k;
    }

    /** Names of usage files older than keepDays (cutoff = local midnight of today - (keepDays-1) days). */
    public static List<String> toDelete(String[] names, long nowWallMs, int keepDays) {
        List<String> out = new ArrayList<String>();
        if (names == null || names.length == 0) return out;
        if (keepDays < 1) keepDays = 1;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowWallMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_YEAR, -(keepDays - 1));
        String cutoff = new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
        for (String n : names) {
            String k = dayKeyOf(n);
            if (k != null && k.compareTo(cutoff) < 0) out.add(n);
        }
        return out;
    }
}

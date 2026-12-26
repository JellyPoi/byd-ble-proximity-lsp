package com.byd.proxguard;

/**
 * v0.21.0 D10: log level filter (纯 Java, host-testable).
 * Levels: DETAIL(详细) / DAILY(标准, default; UI label "标准") / COMPACT(精简).
 * v0.21.0 UI round (R-4): user-facing names are 标准(默认/推荐) / 详细 / 精简; behavior is unchanged
 * (v = DETAIL only; i/w/e = 标准及以上; COMPACT = W/E + key event prefixes; usage is never filtered).
 * Full events + 5 s snapshots always stay in usage-yyyyMMdd.log (kept 7 days, usage is NOT filtered);
 * the level only filters guard.log / logcat / UI ring.
 */
public final class LogRules {
    public static final int LEVEL_DETAIL = 0;
    public static final int LEVEL_DAILY = 1;
    public static final int LEVEL_COMPACT = 2;
    public static final int DEFAULT_LEVEL = LEVEL_DAILY;

    private static final String[] COMPACT_KEYS = {
            "-> ", "FK ", "LEFT", "UNLOCK", "LOCK", "guard ", "manual ", "alert",
            "CDM trigger", "CDM appeared ignored", "CONNECT", "AUTH_OK", "boot gate",
            "STATUS", "anchors", "config", "engine init", "USAGE "
    };

    private LogRules() { }

    public static String levelName(int level) {
        switch (level) {
            case LEVEL_DETAIL: return "详细";
            case LEVEL_COMPACT: return "精简";
            default: return "标准";
        }
    }

    public static int clampLevel(int level) {
        if (level < LEVEL_DETAIL) return LEVEL_DETAIL;
        if (level > LEVEL_COMPACT) return LEVEL_COMPACT;
        return level;
    }

    /**
     * @param level current configured level
     * @param sev   severity 'I'/'W'/'E'
     * @param msg   log message (single line)
     * @param verbose true for per-sample / heartbeat lines (GuardLog.v)
     */
    public static boolean keep(int level, char sev, String msg, boolean verbose) {
        int lv = clampLevel(level);
        if (verbose) return lv == LEVEL_DETAIL;
        if (lv <= LEVEL_DAILY) return true;
        if (sev == 'W' || sev == 'E') return true;
        if (msg == null) return false;
        for (String k : COMPACT_KEYS) {
            if (msg.startsWith(k) || msg.indexOf(k) >= 0) return true;
        }
        return false;
    }
}

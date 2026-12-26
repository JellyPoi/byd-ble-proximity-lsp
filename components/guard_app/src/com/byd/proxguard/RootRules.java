package com.byd.proxguard;

/**
 * v0.21.0 UI round (R-2): root auto-detection rules (pure Java, host-testable).
 * The user does not choose "use root or not": the app probes su once (with timeout), caches the
 * result, and silently degrades (skip both su call sites, info log root=false) when root is absent.
 */
public final class RootRules {
    public static final int UNKNOWN = -1;
    public static final int NO = 0;
    public static final int YES = 1;

    /** Max time for the `su -c id` probe (review R-2: <= 2 s). */
    public static final long PROBE_TIMEOUT_MS = 2000L;

    private RootRules() { }

    /**
     * Parse the output of `id`: root only when uid=0 appears as a whole uid field
     * ("uid=0(root) gid=0(root)" or "uid=0"). "uid=2000(shell)" / "uid=10" are NOT root.
     */
    public static boolean isRootId(String out) {
        if (out == null) return false;
        String s = out.trim();
        if (s.length() == 0) return false;
        int i = 0;
        while (true) {
            int p = s.indexOf("uid=0", i);
            if (p < 0) return false;
            int e = p + 5;
            if (e >= s.length()) return true;
            char c = s.charAt(e);
            if (c == '(' || c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\0') return true;
            i = p + 5;
        }
    }

    /** Only a positive detection allows the two su call sites (fallback start / pidof diagnostics). */
    public static boolean useRoot(int detectedState) {
        return detectedState == YES;
    }

    /** R-8: automatic foreground/init probes are rate-limited (explicit "re-detect" is always allowed). */
    public static final long PROBE_COOLDOWN_MS = 30000L;

    /**
     * R-8 (review confirm #2): decide whether an AUTOMATIC probe (onResume / init) may run.
     *  - last result NO (no su / denied / timeout): never auto-retry (avoids repeated root prompts;
     *    only the explicit "重新检测" button or enabling the guard probes again);
     *  - last result YES: re-probe at most once per 30 s;
     *  - UNKNOWN (never probed): allow.
     */
    public static boolean autoProbeAllowed(long now, long lastProbeAt, int lastState) {
        if (lastState == NO) return false;
        if (lastState == YES) {
            if (lastProbeAt <= 0) return true;
            return now - lastProbeAt >= PROBE_COOLDOWN_MS;
        }
        return true;
    }

    /** Next state from a probe result (kept trivial so the UI/engine agree on semantics). */
    public static int fromProbe(boolean suBinaryExists, boolean timedOut, int exitCode, String out) {
        if (!suBinaryExists) return NO;
        if (timedOut) return NO;
        if (exitCode == 0 && isRootId(out)) return YES;
        return NO;
    }
}

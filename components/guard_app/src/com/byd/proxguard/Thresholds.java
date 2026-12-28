package com.byd.proxguard;

/**
 * Anchored thresholds (docs/14 s4.0). Pure Java (host-testable).
 * Only UNLOCK_FIRE and LOCK_FIRE are configurable anchors; everything else is derived.
 */
public final class Thresholds {
    public static final int DEFAULT_UNLOCK_FIRE = -75;
    public static final int DEFAULT_LOCK_FIRE = -85;

    public static final int MIN_RSSI = -100;
    public static final int MAX_RSSI = -30;

    // offsets / relative constants
    public static final int OFFSET_UNLOCK_PREP = 10;      // UNLOCK_PREP = U - 10
    public static final int OFFSET_PULL_ABS = 17;         // UNLOCK_DROP = PULL_ABS = U - 17
    public static final int OFFSET_LOCK_PREP = 7;         // LOCK_PREP = L + 7
    public static final int STRONG_MARGIN = 3;            // NEAR_FAST = U + 3
    public static final int OFFSET_BREAK_STRONG = 0;      // BREAK_STRONG = U + 0
    public static final int OUTLIER_DB = 12;
    public static final int OUTLIER_RECOVER_DB = 6;
    public static final int HYST_DB = 5;
    // v0.7.3 approach confirmation (PULL gate, plan A)
    public static final int RISE_DB = 3;                    // confirm (a): x >= prevAccepted + RISE_DB
    public static final long PULL_CANDIDATE_TTL_MS = 60000L; // candidate valid 60 s, then back to normal

    // time constants (ms)
    public static final long ABORT_SUPPRESS_MS = 30000L;
    public static final long HB_DEAD_MS = 6000L;
    public static final long LOCK_FRESH_MS = 10000L;
    public static final long MANUAL_LOCK_MIN_AFTER_UNLOCK_MS = 5000L;
    public static final long PI_NO_SAMPLE_GAP = 60000L;
    public static final long SILENCE_REARM_MS = 100000L;
    public static final long BACKOFF_START_MS = 30000L;
    public static final long BACKOFF_MAX_MS = 300000L;
    public static final long PI_DEDUP_MS = 2000L;
    public static final long PI_FRESH_MS = 30000L;
    public static final long CONNECT_WAIT_MS = 60000L;   // starts at session ready (valid HELLO/HB); cold start time NOT included
    public static final long PI_SESSION_END_MS = 120000L;
    public static final long PULL_GAP_MS = 30000L;
    /** v0.21.0: approach re-launch gap (connect-fail backoff must not block door-side unlock; only avoid tight relaunch loops). */
    public static final long APPROACH_RELAUNCH_GAP_MS = 3000L;
    public static final long NEAR_COOLDOWN_MS = 10000L;
    public static final long COOLDOWN_MS = 60000L;
    public static final long LOCK_MIN_AFTER_UNLOCK_MS = 10000L;
    public static final long WATCH_LEFT_MAX_MS = 180000L;
    public static final long LINK_STALE_LOG_MS = 5000L;
    public static final long LINK_STALE_MS = 10000L;
    // v0.21.5: RSSI-stale kick (official rssi monitor watchdog). Active linked session with success=true and no
    // link sample for > 5 s -> one RSSI_START (rate-limited by PING_KEEPALIVE_MS = 5 s). Must equal RssiWatchdog.STALE_MS.
    public static final long LINK_KICK_STALE_MS = 5000L;
    public static final long RELINK_RETRY_MS = 2000L;
    public static final int RELINK_MAX_ATTEMPTS = 8;
    public static final long RELINK_GIVEUP_COOLDOWN_MS = 20000L;
    /** v0.21.6 F2b: WATCH_LEFT without-link relink terminal (power rule): N batches -> alert + scan off. */
    public static final int RELINK_MAX_BATCHES = 4;
    // v0.7.5: CONNECT timeouts are event-driven -> see ConnectRules (NO_PROGRESS_MS / CHAN_AUTH_WAIT_MS / ...)
    public static final long UNLOCK_TIMEOUT_MS = 1500L;
    // v0.19.0 final lock strategy (reviewer 07:00, user 06:55): max 2 x 9002 (each waits up to 3 s;
    // after attempt 1 timeout resend after 1 s - only 9002, no LOCKSTATE), then one VERIFY_LOCK LOCKSTATE
    // query (3 s) -> lock=2 ok / lock=1 unconfirmed notify / timeout-or-unknown unconfirmed notify.
    // No 18 s window / no loop. A late result=1 is still accepted while the lock flow is active.
    public static final long LOCK_TIMEOUT_MS = 3000L;
    public static final long LOCK_RETRY_INTERVAL_MS = 1000L; // between attempt 1 timeout and attempt 2 (only 9002)
    public static final int LOCK_MAX_ATTEMPTS = 2;
    public static final long LOCKSTATE_TIMEOUT_MS = 3000L;
    public static final long PING_KEEPALIVE_MS = 5000L;
    // v0.7.2 unlock budget: cold start am start -> valid HELLO 11.6-21.9 s (median 17.2 s, n=3); ANR 1/4 @ +22.9 s
    public static final long SESSION_WAIT_MS = 35000L;   // am start -> valid HELLO upper bound; pidof runs at +35 s
    public static final int AM_START_MAX_ATTEMPTS = 5;   // 0 / +3 / +8 / +15 / +25 s (first + 4 retries)
    public static final int MAX_AM_ROUNDS = 2;           // pidof empty (not started / ANR-killed) -> one more full round
    public static final long UNLOCK_FAIL_COOLDOWN_MS = 30000L;
    public static final long CONNECT_FAIL_COOLDOWN_MS = 30000L;
    public static final long SCAN_FAIL_COOLDOWN_MS = 15000L;
    // v0.7.4 usage log: 5 s snapshot line while the master switch is enabled (docs/14 s4.7)
    public static final long USAGE_SNAP_MS = 5000L;

    public final int unlockFire;
    public final int lockFire;
    public final int unlockPrep;
    public final int unlockDrop;
    public final int pullAbs;
    public final int connectGate;
    public final int lockPrep;
    public final int nearFast;
    public final int breakStrong;

    private Thresholds(int u, int l) {
        unlockFire = u;
        lockFire = l;
        unlockPrep = u - OFFSET_UNLOCK_PREP;
        unlockDrop = u - OFFSET_PULL_ABS;
        pullAbs = unlockDrop;
        connectGate = unlockPrep;
        lockPrep = l + OFFSET_LOCK_PREP;
        nearFast = u + STRONG_MARGIN;
        breakStrong = u + OFFSET_BREAK_STRONG;
    }

    /** validAnchors (guard_v3 Thresholds.java): LOCK_FIRE in [UNLOCK_FIRE-17, UNLOCK_FIRE-7] and both in [-100,-30] */
    public static boolean validAnchors(int u, int l) {
        if (u < MIN_RSSI || u > MAX_RSSI || l < MIN_RSSI || l > MAX_RSSI) return false;
        if (l < u - OFFSET_PULL_ABS) return false;
        if (l > u - OFFSET_LOCK_PREP) return false;
        return true;
    }

    /** build derived thresholds; invalid anchors fall back to defaults (legacy corrupted prefs only) */
    public static Thresholds of(int u, int l) {
        if (!validAnchors(u, l)) return new Thresholds(DEFAULT_UNLOCK_FIRE, DEFAULT_LOCK_FIRE);
        return new Thresholds(u, l);
    }

    /**
     * v0.21.0 D11: anchor hard validation. Returns null when valid, else a Chinese explanation
     * with the exact valid range (UI must reject instead of silently falling back to defaults;
     * 22:22:06 (-70/-76) was silently reset to defaults (-75/-85) in v0.20.0).
     */
    public static String anchorError(int u, int l) {
        if (u < MIN_RSSI || u > MAX_RSSI || l < MIN_RSSI || l > MAX_RSSI) {
            return "锚点无效：U/L 必须在 [" + MIN_RSSI + ", " + MAX_RSSI + "] 内（当前 U=" + u + " L=" + l
                    + "）；未应用，保留原值";
        }
        if (l > u - OFFSET_LOCK_PREP) {
            return "锚点无效：上锁阈值 L 必须 ≤ 解锁阈值 U-" + OFFSET_LOCK_PREP + "（U=" + u + " 时 L 最高 "
                    + (u - OFFSET_LOCK_PREP) + "，当前 L=" + l + "）；未应用，保留原值";
        }
        if (l < u - OFFSET_PULL_ABS) {
            return "锚点无效：上锁阈值 L 必须 ≥ 解锁阈值 U-" + OFFSET_PULL_ABS + "（U=" + u + " 时 L 最低 "
                    + (u - OFFSET_PULL_ABS) + "，当前 L=" + l + "）；未应用，保留原值";
        }
        return null;
    }

    /** Valid LOCK_FIRE range for a given UNLOCK_FIRE, e.g. "U=-70 → L∈[-87,-77]". */
    public static String validLockRangeText(int u) {
        int lo = Math.max(MIN_RSSI, u - OFFSET_PULL_ABS);
        int hi = Math.min(MAX_RSSI, u - OFFSET_LOCK_PREP);
        return "U=" + u + " → L∈[" + lo + ", " + hi + "]";
    }

    /** Human-readable derived values for UI preview / logs. */
    public static String derivedText(Thresholds t) {
        return "UNLOCK_PREP=" + t.unlockPrep + " UNLOCK_DROP=" + t.unlockDrop
                + " PULL_ABS=" + t.pullAbs + " CONNECT_GATE=" + t.connectGate
                + " LOCK_PREP=" + t.lockPrep + " NEAR_FAST=" + t.nearFast
                + " BREAK_STRONG=" + t.breakStrong;
    }

    public static Thresholds defaults() {
        return new Thresholds(DEFAULT_UNLOCK_FIRE, DEFAULT_LOCK_FIRE);
    }

    public boolean isDefault() {
        return unlockFire == DEFAULT_UNLOCK_FIRE && lockFire == DEFAULT_LOCK_FIRE;
    }

    public static int median(int[] v, int n) {
        if (n <= 0) return 0;
        if (n == 1) return v[0];
        int[] a = new int[n];
        System.arraycopy(v, 0, a, 0, n);
        java.util.Arrays.sort(a);
        if ((n & 1) == 1) return a[n / 2];
        return (a[n / 2 - 1] + a[n / 2]) / 2;
    }
}

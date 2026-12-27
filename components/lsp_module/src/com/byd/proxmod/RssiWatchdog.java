package com.byd.proxmod;

/**
 * v0.21.5: pure watchdog rules for the official RSSI monitor (com.byd.ble.rssi.c, vc590).
 *
 * Why this exists: the official detector keeps a plain AtomicBoolean isMonitoring() that is only flipped by
 * startMonitoring()/stopMonitoring() (startMonitoring() CAS false->true, returns early with "Already monitoring"
 * when true). If the sampling loop stops producing onRssiRead callbacks without anyone calling stopMonitoring(),
 * isMonitoring() stays true and calling startMonitoring() again cannot revive it.
 *
 * Module side: startRssiMonitor() sees monitoring=true and no onRssiRead for >STALE_MS -> stopMonitoring() +
 * startMonitoring() restart (rate-limited: at most one restart per RESTART_MIN_INTERVAL_MS).
 * Guard side: while an active linked session has success=true but no link RSSI for >STALE_MS, send one
 * RSSI_START kick (rate-limited: at most one per KICK_MIN_INTERVAL_MS, shared with the HB rssiMon=false retry).
 *
 * Pure Java, host-testable (no Android imports).
 */
public final class RssiWatchdog {
    /** no onRssiRead for more than this -> stale (aligned with guard Thresholds.LINK_STALE_LOG_MS = 5 s). */
    public static final long STALE_MS = 5000L;
    /** module: minimum spacing between two watchdog restarts (stopMonitoring + startMonitoring). */
    public static final long RESTART_MIN_INTERVAL_MS = 5000L;
    /** guard: minimum spacing between two RSSI_START kicks (aligned with Thresholds.PING_KEEPALIVE_MS = 5 s). */
    public static final long KICK_MIN_INTERVAL_MS = 5000L;

    private RssiWatchdog() { }

    /**
     * Module restart decision: restart only when monitoring is (still) true, no RSSI event has been seen for
     * more than STALE_MS, and no restart happened within the last RESTART_MIN_INTERVAL_MS.
     * Callers pass Long.MAX_VALUE for "never restarted" and "started, never sampled".
     */
    public static boolean needRestart(boolean monitoring, long msSinceLastRssi, long msSinceLastRestart) {
        if (!monitoring) return false;
        return msSinceLastRssi > STALE_MS && msSinceLastRestart > RESTART_MIN_INTERVAL_MS;
    }

    /**
     * Guard kick decision: only an active, linked, established session (WATCH_LEFT / NEAR / LAUNCHED +
     * mSessAlive + mSuccess), never when the link is already marked lost, only after the link RSSI is stale
     * (>STALE_MS since the last link sample), and never more than once per KICK_MIN_INTERVAL_MS.
     * rssiMon=true / mLastLinkAt&gt;0 are checked by the caller (onHb only; tickWatch's stale branch implies them).
     */
    public static boolean kickDue(boolean activeState, boolean linkLost, boolean sessAlive, boolean success,
                                  long msSinceLastLink, long msSinceLastAsk) {
        if (!activeState || linkLost || !sessAlive || !success) return false;
        if (msSinceLastLink <= STALE_MS) return false;
        return msSinceLastAsk > KICK_MIN_INTERVAL_MS;
    }
}

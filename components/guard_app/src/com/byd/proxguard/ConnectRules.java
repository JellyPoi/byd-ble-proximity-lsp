package com.byd.proxguard;

/**
 * Event-driven CONNECT rules (docs/14 s4.3/s4.6 v0.7.5). Pure Java, host-testable.
 *
 * CONNECT is no longer retried on a blind 12 s timer: module events drive progress
 * (CONN / CONN_FAIL / SCAN_FAIL / AUTH_OK / CHAN_READY / CONN_REQ); only a period with NO
 * progress triggers a retry, and an explicit CONN_FAIL decides immediately.
 *
 * Timeouts calibrated from the 2026-12-25 car logs (docs/15 s5.10):
 *   - direct connect -> onChannelReady: 10.16 s on the slowest attempt (20:51:21.663 -> 31.826)
 *   - official requestConnect -> onChannelReady: 2.4 s (03:07 baseline) .. 7.1 s (20:51:48 -> 55.7)
 *   - onChannelReady -> AUTH_OK/state=5: 3.27 s (both 03:07 and 20:51:55.718 -> 58.984)
 *   - official App self-connect flow: requestConnect -> state=5 = 10.36 s (20:51)
 *   - warm am start (existing/frozen process): 39-62 ms (18:27); cold start 9-20 s is a different path
 */
public final class ConnectRules {
    public static final long NO_PROGRESS_MS = 15000L;          // CONNECT sent / last progress (non-CHAN) -> retry
    public static final long CHAN_AUTH_WAIT_MS = 8000L;        // CHAN_READY seen -> wait AUTH (measured 3.27 s)
    public static final long TIMEOUT_RETRY_DELAY_MS = 2000L;   // delay after a no-progress timeout before next CONNECT
    public static final long CONN_FAIL_RETRY_DELAY_MS = 3000L; // delay after an explicit CONN_FAIL
    public static final int MAX_ATTEMPTS = 3;
    public static final long APP_CONNECT_GRACE_MS = 10000L;    // defer G CONNECT while official App connects itself
    public static final long HOOKS_WAIT_MS = 12000L;           // wait READY / HELLO hooks=installed before CONNECT (cap)
    public static final long HOOKS_PING_MS = 2000L;            // PING cadence while waiting for hooks
    public static final long WAKE_SILENCE_MS = 3000L;          // HB is 1 Hz -> 3 s silence = frozen/unresponsive
    public static final long WAKE_MIN_INTERVAL_MS = 8000L;     // wake/rebind throttle
    /** v0.7.7: bindService accepted but neither onServiceConnected nor any module event within this window -> stale binding. */
    public static final long BIND_CONNECT_TIMEOUT_MS = 15000L;
    /** v0.7.7: LAUNCHED with no session for this long (since last valid event) -> fall back to NEAR (re-gate + rebind). */
    public static final long LAUNCHED_LOST_RECOVER_MS = 10000L;
    /** v0.7.7: LAUNCHED + authed but no unlock within this hold window -> release (disconnect + unbind) + backoff. */
    public static final long LAUNCHED_HOLD_MS = 120000L;

    public static final int ACT_NONE = 0, ACT_RETRY = 1, ACT_FAIL = 2;

    /**
     * v0.7.8 (reviewer 00:50): unified release decision for an authed session in ARMED / NEAR / LAUNCHED.
     * LINK_STALE takes priority over HOLD. The link reference never predates the auth (onAuthOk resets
     * mLastLinkAt, RSSI events only move it forward), so Math.max guards against a stale value from a
     * previous session.
     */
    public static final int REL_NONE = 0, REL_LINK_STALE = 1, REL_HOLD = 2;

    public static int authedRelease(long lastLinkAt, long authAt, long now) {
        long ref = Math.max(lastLinkAt, authAt);
        if (ref > 0 && now - ref >= Thresholds.LINK_STALE_MS) return REL_LINK_STALE;
        if (authAt > 0 && now - authAt >= LAUNCHED_HOLD_MS) return REL_HOLD;
        return REL_NONE;
    }

    private ConnectRules() { }

    /** events that prove a connect attempt is making progress (reset the no-progress timer). */
    public static boolean isProgressEvent(String ev) {
        return "CHAN_READY".equals(ev) || "CONN".equals(ev) || "CONN_FAIL".equals(ev)
                || "SCAN_FAIL".equals(ev) || "AUTH_OK".equals(ev) || "CONN_REQ".equals(ev);
    }

    /** wait window after the last progress: shorter once the channel is ready and only AUTH is missing. */
    public static long waitWindowMs(boolean chanReady) {
        return chanReady ? CHAN_AUTH_WAIT_MS : NO_PROGRESS_MS;
    }

    /** attempt decision after a no-progress timeout (attempts = number of CONNECT already sent). */
    public static int onTimeout(int attempts) {
        return attempts < MAX_ATTEMPTS ? ACT_RETRY : ACT_FAIL;
    }

    /** attempt decision after an explicit CONN_FAIL from the module. */
    public static int onConnFail(int attempts) {
        return attempts < MAX_ATTEMPTS ? ACT_RETRY : ACT_FAIL;
    }

    public static long retryDelayMs(boolean explicitConnFail) {
        return explicitConnFail ? CONN_FAIL_RETRY_DELAY_MS : TIMEOUT_RETRY_DELAY_MS;
    }

    /** module HELLO hooks field: "installed" = READY (v0.9.2+); "" = still installing. */
    public static boolean hooksInstalled(String hooks) {
        return hooks != null && "installed".equals(hooks.trim());
    }

    /** v0.21.6 F4: minimum gap between accepted no-nonce HELLO handshake triggers. */
    public static final long HELLO_NO_NONCE_MIN_INTERVAL_MS = 30000L;

    /**
     * v0.21.6 F4: a HELLO without nonce may only trigger rotate+PING when the session
     * is genuinely dead (no session event within HB_DEAD_MS) and the throttle elapsed; otherwise the
     * module restart loop keeps re-rotating the nonce and wiping mLastSeq.
     */
    public static boolean helloNoNonceAllowed(boolean sessAlive, long sinceLastSessEvMs, long sinceLastRotateMs) {
        if (sessAlive) return false;
        if (sinceLastSessEvMs < Thresholds.HB_DEAD_MS) return false;
        return sinceLastRotateMs >= HELLO_NO_NONCE_MIN_INTERVAL_MS;
    }
}

package com.byd.proxguard;

/**
 * PULL confirmation gate (docs/14 s4.2 v0.7.3 plan A). Pure Java, host-testable.
 *
 * Gate 1 candidate : armed && no session && accepted sample >= PULL_ABS -> candidate (NO am start; TTL 60 s)
 * Gate 2 confirm   : one of
 *                      a) sample >= PULL_ABS && sample >= prevAccepted + RISE_DB(3 dB)
 *                      b) sample >= CONNECT_GATE (= UNLOCK_PREP)
 *                    (window just cleared / no previous sample -> only (b) is possible; wait for next frame otherwise)
 * Gate 3 escape    : sample >= BREAK_STRONG -> immediate PULL (caller already cleared backoff via breakStrong)
 * Session alive    : v0.7.4 ACT_SESSION -> no PULL / no am start, caller goes NEAR(session alive) directly
 *                    (docs/14 s4.2: session alive -> no PULL, NEAR opens the CONNECT gate; was dead code because
 *                    the old sessionAlive early-return swallowed it)
 *
 * The confirmation only decides "may PULL". Clearing backoff still happens only on BREAK_STRONG /
 * LEFT confirmed / unlock success: a confirmed sample while backoff is still active does NOT pull
 * (SC-41), unless it is also >= BREAK_STRONG (gate 3).
 */
public final class PullGate {
    public static final int ACT_NONE = 0;       // nothing (< PULL_ABS, or candidate expired)
    public static final int ACT_CANDIDATE = 1;  // candidate entered/refreshed (no am start)
    public static final int ACT_CONFIRM = 2;    // confirmed -> may PULL (caller checks backoff/gap)
    public static final int ACT_ESCAPE = 3;     // >= BREAK_STRONG -> immediate PULL allowed
    public static final int ACT_SESSION = 4;    // session alive && >= PULL_ABS -> NEAR(session alive), no PULL

    private boolean candidate = false;
    private long candidateAt = 0;

    public boolean isCandidate() {
        return candidate;
    }

    public long candidateAt() {
        return candidateAt;
    }

    public void clear() {
        candidate = false;
        candidateAt = 0;
    }

    /**
     * @param rssi         newly accepted PI sample
     * @param prev         previous accepted sample before this one; -127 when none (window cleared / shift reset)
     * @param now          elapsedRealtime ms
     * @param armed        unlockArmed
     * @param sessionAlive valid HELLO/HB session present (no PULL needed)
     */
    public int onSample(int rssi, int prev, long now, boolean armed, boolean sessionAlive, Thresholds th) {
        if (!armed) {
            candidate = false;
            return ACT_NONE;
        }
        if (sessionAlive) {
            candidate = false;
            return rssi >= th.pullAbs ? ACT_SESSION : ACT_NONE;
        }
        if (candidate && now - candidateAt > Thresholds.PULL_CANDIDATE_TTL_MS) {
            candidate = false;
        }
        if (rssi >= th.breakStrong) {
            candidate = false;
            return ACT_ESCAPE;
        }
        boolean hasPrev = prev > -127;
        boolean confirmRise = hasPrev && rssi >= th.pullAbs && rssi >= prev + Thresholds.RISE_DB;
        boolean confirmGate = rssi >= th.connectGate;
        if (confirmRise || confirmGate) {
            candidate = false;
            return ACT_CONFIRM;
        }
        if (rssi >= th.pullAbs) {
            candidate = true;
            candidateAt = now;
            return ACT_CANDIDATE;
        }
        return ACT_NONE;
    }

    public static String name(int act) {
        switch (act) {
            case ACT_CANDIDATE: return "CANDIDATE";
            case ACT_CONFIRM: return "CONFIRM";
            case ACT_ESCAPE: return "ESCAPE";
            case ACT_SESSION: return "SESSION";
            default: return "NONE";
        }
    }
}

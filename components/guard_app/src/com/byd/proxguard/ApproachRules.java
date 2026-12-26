package com.byd.proxguard;

/**
 * v0.21.0 D4: approach trajectory (far -> near) gate. Pure Java, host-testable.
 *
 * Because (why):
 *   - 21:18 single PI -74 (prev=-127) confirmed immediately in v0.20.0 (PullGate line 67-71);
 *   - 22:54 single PI -63 >= BREAK_STRONG escaped straight to NEAR;
 *   - Official 9.19 BLE-key RKE uses region hysteresis/memory (must come from LOCK_AREA to UNLOCK_AREA);
 *   - user: "上锁不代表要解锁"; single sample is not a trajectory.
 * Rule:
 *   - farSeen is set by a sample <= LOCK_FIRE (LOCK_FIRE anchor), by link lost/absent, or by LEFT_OBSERVED;
 *   - PI confirms only after >= CONFIRM_SAMPLES consecutive accepted samples >= CONNECT_GATE (= UNLOCK_PREP = U-10);
 *   - a single sample (even >= BREAK_STRONG) NEVER confirms; BREAK_STRONG only clears backoff/cooldown in engine;
 *   - LINK path still needs its own multi-frame streaks (fast 2 / normal 3) plus farSeen here.
 * All thresholds are taken from Thresholds (derived from UNLOCK_FIRE / LOCK_FIRE), none hard-coded.
 */
public final class ApproachRules {
    public static final int CONFIRM_SAMPLES = 2;

    public static final int ACT_NONE = 0;
    public static final int ACT_CANDIDATE = 1;
    public static final int ACT_CONFIRM = 2;
    public static final int ACT_BLOCKED_NO_FAR = 3;

    private boolean farSeen = false;
    private int strongStreak = 0;
    private int lastRssi = -127;

    /** Reset on every new IN_USE entry / engine start; LEFT_OBSERVED re-marks far explicitly. */
    public void reset() {
        farSeen = false;
        strongStreak = 0;
        lastRssi = -127;
    }

    /** Mark that a far/absent observation happened (leave evidence, link lost, weak PI/LINK sample). */
    public void noteFar() {
        farSeen = true;
    }

    public boolean isFarSeen() {
        return farSeen;
    }

    public int strongStreak() {
        return strongStreak;
    }

    public int lastRssi() {
        return lastRssi;
    }

    /** Feed a LINK RSSI sample: weak sample (<= LOCK_FIRE) counts as far observation. */
    public void onLinkSample(int rssi, Thresholds th) {
        if (rssi <= th.lockFire) farSeen = true;
    }

    /**
     * Feed one accepted PI sample (new, not cluster-merge). Returns ACT_CONFIRM only when
     * farSeen && strongStreak >= 2 && rssi >= CONNECT_GATE.
     */
    public int onPiSample(int rssi, Thresholds th) {
        lastRssi = rssi;
        if (rssi <= th.lockFire) farSeen = true;
        if (rssi >= th.connectGate) strongStreak++;
        else strongStreak = 0;
        if (rssi >= th.connectGate && strongStreak >= CONFIRM_SAMPLES) {
            return farSeen ? ACT_CONFIRM : ACT_BLOCKED_NO_FAR;
        }
        if (rssi >= th.pullAbs) return ACT_CANDIDATE;
        return ACT_NONE;
    }
}

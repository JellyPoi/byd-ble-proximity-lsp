package com.byd.proxguard;

/**
 * v0.21.0 D3: leave evidence rules. Pure Java, host-testable. Does NOT use power state.
 *
 * Evidence accepted (direct observation only):
 *   (a) non-G link disconnect + motion fresh (<= 120 s)          -> disconnectLeft
 *   (b) weak link (3 frames <= LOCK_FIRE & med <= LOCK_FIRE) + drop from the SAME link
 *       dropRef >= dropDb(U,L) + dwell >= 5 s + quiet 20 s (from max(unlock ack, last auth))
 *       + STEP-type motion that happened AFTER the unlock ack and is fresh (<= 120 s)
 *                                                                  -> weakLeftAllowed
 *       v0.21.2 (07:03 drive): dropRef = max(session baseline, IN_USE peak linkMed), NOT the first
 *       sample alone. CDM can wake early so AUTH lands mid-approach at a weak RSSI (07:03: AUTH at
 *       -87, in-car median peaked -55); with dropDb 9 the old rule needed med <= -96 but the link
 *       died at -92 -> leave was never judged while the link was alive (relink 302 -> unlocked).
 *       Why: the lock command can only be sent while the link is alive (05:50: weak from 05:50:42,
 *       link lost 05:51:23; a 60 s quiet window expired only at 05:51:28 -> too late, lock pending ->
 *       far GATT relink 302). 20 s quiet + 5 s dwell + steps-after-ack judges at ~05:50:49 while the
 *       link still has ~34 s left, and still rejects in-car pocket occlusion (no steps after unlock).
 *   (c) absence (>= PI_NO_SAMPLE_GAP without PI samples, no link) + motion fresh,
 *       only with presence memory (FK IN_USE persisted)          -> absenceLeft
 *
 * Not leave: continuous in-car presence (strong link), lock 1->2 callback, driving auto-lock,
 * old 3-min timeout, silence, no-sample alone.
 *
 * Why (observation basis):
 *   - 23:22 in car (powered, AUTH, LINK -85..-90, motion, weak 55+): the link just re-authed at -85,
 *     same-link baseline -85 -> drop only ~2-5 dB < dropDb (10 for U=-70/L=-78) -> NOT LEFT;
 *   - 21:58/22:03: LINK -62..-70 for 3 min inside the car; real walk-away later drops >= 20 dB;
 *   - MOD reference: exit=enter-10, quiet 60 s after unlock, gap 30 s.
 * Threshold note (red line: derive from UNLOCK_FIRE/LOCK_FIRE):
 *   dropDb = max(8, |U - L| + 2). Anchors allow L in [U-17, U-7], so dropDb is 10..19 dB.
 */
public final class LeftRules {
    /**
     * Quiet window after unlock/auth for weak-based leave (in-car pocket occlusion can reach ~-84).
     * v0.21.0 close-out (R-1/R-2): 60 s -> 20 s. 20 s (> DISCONNECT_GRACE_MS=15 s) makes the shared
     * quiet check meaningful on the disconnect path too, and still fits the real walk-away window
     * (05:50 unlock 05:50:28.5 + 20 s = 05:50:48.5 -> LEFT ~05:50:49, 34 s before the link died).
     */
    public static final long QUIET_AFTER_USE_MS = 20000L;
    /** Weak evidence must persist at least this long before it counts as leaving (kept 5 s + step guard). */
    public static final long WEAK_MIN_DWELL_MS = 5000L;
    /** If LEFT_OBSERVED has no live link, wait this long for relink before posting the fallback alert. */
    public static final long RELINK_ALERT_DELAY_MS = 15000L;
    /** Fallback alert cooldown. */
    public static final long ALERT_COOLDOWN_MS = 60000L;
    /**
     * v0.21.0 review 03:45 (二.3): IN_USE link loss gets a reconnect grace before any LEFT decision;
     * relink success (AUTH_OK) cancels it and keeps IN_USE (no noteFar). 5-15 s window -> 15 s normal,
     * 30 s after an engine restart (relink failure >= 30 s).
     */
    public static final long DISCONNECT_GRACE_MS = 15000L;
    public static final long RESTART_GRACE_MS = 30000L;
    /**
     * (c) absence + motion is only a slow fallback: 5 min, non-restart only, no link/session.
     * Reason: HyperOS suspends screen-off PI scanning, so 60 s without samples is normal and NOT leave evidence
     * (20:03-style room motion must not turn 60 s silence into LEFT).
     */
    public static final long ABSENCE_MIN_MS = 300000L;
    /** (a) bounded supplemental lock after a failed LEFT lock flow: one retry, >= 60 s cooldown. */
    public static final long LOCK_RETRY_COOLDOWN_MS = 60000L;
    /** (b) after a lock flow finished, a new LEFT cycle needs >= 5 min since last LEFT. */
    public static final long NEW_LEFT_CYCLE_MS = 300000L;

    private LeftRules() { }

    /** Minimum drop from the same-link drop reference (derived from the U/L span). */
    public static int dropDb(Thresholds th) {
        int span = Math.abs(th.unlockFire - th.lockFire);
        return Math.max(8, span + 2);
    }

    /**
     * v0.21.2 (07:03 drive): running peak of linkMed while IN_USE in the current auth session.
     * Callers feed only samples that arrived while FK == IN_USE; -127 (no sample) is ignored.
     */
    public static int nextPeakMed(int peakMed, int med) {
        if (med <= -127) return peakMed;
        return Math.max(peakMed, med);
    }

    /**
     * v0.21.2: drop reference for weak-based leave = max(session baseline (first LINK sample after
     * AUTH), IN_USE peak linkMed). Why: CDM can wake early so AUTH lands mid-approach at a weak RSSI
     * (07:03: baseline -87, in-car median peaked -55); dropping dropDb from -87 requires med <= -96,
     * which never happens (link died at -92) -> leave was never judged while the link was alive.
     */
    public static int dropRef(int baseline, int peakMed) {
        return Math.max(baseline, peakMed);
    }

    public static long quietUntil(long lastUnlockAckAt, long lastAuthAt) {
        long ref = Math.max(lastUnlockAckAt, lastAuthAt);
        return ref > 0 ? ref + QUIET_AFTER_USE_MS : 0L;
    }

    /**
     * Step-type motion that happened AFTER the unlock reference time and is still fresh.
     * Prevents false leave right after unlock when approach steps are still within 120 s but the
     * user is sitting in the car with the phone occluded (weak pocket signal, drop from baseline).
     */
    public static boolean stepsMotionAfterAck(long lastStepsAt, long ackRef, long now) {
        if (lastStepsAt <= 0 || ackRef <= 0) return false;
        return lastStepsAt >= ackRef && now - lastStepsAt <= CdmRules.MOTION_GATE_MS;
    }

    /**
     * (b) weak + same-link drop + dwell + quiet + steps-after-ack (R-1: sig-motion no longer counts;
     * generic motionFresh is not enough for the weak path because approach steps stay fresh 120 s).
     */
    public static boolean weakLeftAllowed(int weakStreak, int linkMed, int dropRef,
                                          long weakSinceAt, long now, boolean stepsMotionAfterAck,
                                          long quietUntil, Thresholds th) {
        if (weakStreak < 3 || linkMed > th.lockFire) return false;
        if (dropRef <= -127 || linkMed <= -127) return false;
        if (dropRef - linkMed < dropDb(th)) return false;
        if (weakSinceAt <= 0 || now - weakSinceAt < WEAK_MIN_DWELL_MS) return false;
        if (now < quietUntil) return false;
        return stepsMotionAfterAck;
    }

    /**
     * (a) IN_USE link loss with reconnect grace (review 03:45):
     *   - relink success (relinked=true) cancels LEFT (AUTH keeps IN_USE, no noteFar);
     *   - before grace expiry no LEFT;
     *   - after grace: speedBlocks vetoes; pre-loss weak trend alone is enough; otherwise
     *     step-type motion is required (sig-motion from a driving car must NOT count as leaving;
     *     "行驶中蓝牙断" -> no LEFT).
     */
    public static boolean disconnectLeft(boolean linkLost, boolean relinked, long lostForMs, long graceMs,
                                         boolean motionFresh, boolean motionSteps, boolean weakBefore,
                                         boolean speedBlocks, long quietUntil, long now) {
        if (!linkLost || relinked) return false;
        if (lostForMs < graceMs) return false;
        if (now < quietUntil) return false; // R-2: same quiet definition as the weak path (elevator right after unlock)
        if (speedBlocks) return false;
        if (weakBefore) return true;
        return motionFresh && motionSteps;
    }

    /**
     * (c) long absence + STEPS motion (review 03:59: sig-motion must not count, otherwise a non-restart
     * IN_USE disconnect with a killed BYD process + 5 min no samples in a moving car would judge LEFT),
     * only with presence memory (FK IN_USE), non-restart only and >= 5 min.
     * Restart link loss is G-side (process restart) and must not be judged by (c) at all.
     */
    public static boolean absenceLeft(boolean inUse, boolean connected, long gapMs,
                                      boolean motionStepsFresh, boolean hadPresence, boolean restart) {
        if (restart) return false;
        return inUse && !connected && hadPresence && gapMs >= ABSENCE_MIN_MS && motionStepsFresh;
    }

    /** (a) bounded supplemental lock: after a failed LEFT lock flow, when link recovers and LOCKSTATE=1. */
    public static boolean retryLeftLockAllowed(boolean leftObserved, boolean pending, boolean used,
                                               boolean linkLive, int lock, long lastLeftAt, long now) {
        if (!leftObserved || !pending || used || !linkLive || lock != 1) return false;
        if (lastLeftAt <= 0) return false;
        return now - lastLeftAt >= LOCK_RETRY_COOLDOWN_MS;
    }

    /** (b) a second LEFT cycle while FK is still LEFT_OBSERVED is allowed only after >= 5 min, no flow active. */
    public static boolean newLeftCycleAllowed(boolean alreadyLeft, long lastLeftAt, long now, boolean flowActive) {
        if (!alreadyLeft) return true;
        if (flowActive) return false;
        if (lastLeftAt <= 0) return true;
        return now - lastLeftAt >= NEW_LEFT_CYCLE_MS;
    }
}

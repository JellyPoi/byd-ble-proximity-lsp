package com.byd.proxguard;

/**
 * v0.21.0 D3: leave evidence rules. Pure Java, host-testable. Does NOT use power state.
 *
 * Evidence accepted (direct observation only):
 *   (a) non-G link disconnect + motion fresh (<= 120 s)          -> disconnectLeft
 *   (b) weak link ABSOLUTE line: 3 frames <= LOCK_FIRE & med <= LOCK_FIRE + dwell >= 5 s
 *       + quiet 20 s (from max(unlock ack, last auth)) + STEP-type motion that happened AFTER
 *       the unlock ack and is fresh (<= 120 s)                  -> weakLeftAllowed
 *       Why: the lock command can only be sent while the link is alive (05:50: weak from 05:50:42,
 *       link lost 05:51:23; a 60 s quiet window expired only at 05:51:28 -> too late, lock pending ->
 *       far GATT relink 302). 20 s quiet + 5 s dwell + steps-after-ack judges at ~05:50:49 while the
 *       link still has ~34 s left.
 *       v0.21.3 (B, DEBT-1 closed): the relative "drop from baseline" line (dropDb / mLinkBaseline /
 *       mInUsePeakMed / dropRef) was REMOVED. It had been added for a single 23:22 scene that a later
 *       log re-read showed was NOT in-car (user outside the car, phone in hand, never unlocked ->
 *       FK never IN_USE); it did not decide 05:50/05:33 (quiet did) and caused the 07:03 failure
 *       (baseline pinned at AUTH first sample -87, 9 dB drop unreachable). The MOD package
 *       (com.alamri.proximity) has no baseline / relative drop: it uses near/far anchor thresholds
 *       (default -75/-88), a 3-frame median filter, multi-frame dwell (NEAR_DWELL 1.5 s /
 *       FAR_DWELL 3 s), COOLDOWN 10 s / TTL and visitedNear / DepartureStore.
 *       P1 accepted by user 06:22: in-car pocket occlusion can now judge LEFT (inner handle opens).
 *   (c) absence (>= PI_NO_SAMPLE_GAP without PI samples, no link) + motion fresh,
 *       only with presence memory (FK IN_USE persisted)          -> absenceLeft
 *
 * Not leave: strong in-car link, lock 1->2 callback, driving auto-lock, old 3-min timeout, silence,
 * no-sample alone; FK != IN_USE (e.g. a far weak link that never unlocked) never enters this rule.
 *
 * Why (observation basis):
 *   - 21:58/22:03: LINK -62..-70 for 3 min inside the car (above LOCK_FIRE -78 -> no weak streak);
 *     real walk-away later drops to <= LOCK_FIRE and stays there;
 *   - 05:33 / 05:50 / 07:06 drives: weak range -78..-92 for 20+ s while the link is still alive;
 *   - MOD package (com.alamri.proximity / ProximityPolicy etc.) comparison: near/far anchor
 *     thresholds (default -75/-88), 3-frame median filter window[3], multi-frame dwell
 *     (NEAR_DWELL 1.5 s / FAR_DWELL 3 s), COOLDOWN 10 s, COMMAND_TTL 12 s, STALE 15 s,
 *     ABSENCE_ARM 60 s, visitedNear -> autoLock, DepartureStore persistence; no baseline /
 *     relative drop, no quiet-after-unlock, no speed gate, no power-gear gate.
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

    public static long quietUntil(long lastUnlockAckAt, long lastAuthAt) {
        long ref = Math.max(lastUnlockAckAt, lastAuthAt);
        return ref > 0 ? ref + QUIET_AFTER_USE_MS : 0L;
    }

    /**
     * Step-type motion that happened AFTER the unlock reference time and is still fresh.
     * Prevents false leave right after unlock when approach steps are still within 120 s but the
     * user is sitting in the car with the phone occluded (pocket weak signal).
     * v0.21.3 (B): kept — it blocks the most common "unlock at the door then sit down, no new steps"
     * pocket-occlusion case and does not affect the 05:33/05:50/07:06 drives (all have steps after ack).
     */
    public static boolean stepsMotionAfterAck(long lastStepsAt, long ackRef, long now) {
        if (lastStepsAt <= 0 || ackRef <= 0) return false;
        return lastStepsAt >= ackRef && now - lastStepsAt <= CdmRules.MOTION_GATE_MS;
    }

    /**
     * (b) weak absolute line + dwell + quiet + steps-after-ack (R-1: sig-motion no longer counts;
     * generic motionFresh is not enough for the weak path because approach steps stay fresh 120 s).
     * v0.21.3 (B): no baseline/drop parameter — only 3 frames <= LOCK_FIRE & med <= LOCK_FIRE.
     */
    public static boolean weakLeftAllowed(int weakStreak, int linkMed,
                                          long weakSinceAt, long now, boolean stepsMotionAfterAck,
                                          long quietUntil, Thresholds th) {
        if (weakStreak < 3 || linkMed > th.lockFire) return false;
        if (linkMed <= -127) return false;
        if (weakSinceAt <= 0 || now - weakSinceAt < WEAK_MIN_DWELL_MS) return false;
        if (now < quietUntil) return false;
        return stepsMotionAfterAck;
    }

    /**
     * v0.21.3 (B): our own speed gate for the LEFT-initiated lock flow (NOT from the MOD package,
     * which has no speed gate: speed > 2 km/h does not lock). Only blocks the G-side 9002 send of
     * the LEFT flow; the manual lock button is never blocked; unknown speed (speedVeto=false)
     * always passes. When blocked: FK stays LEFT_OBSERVED, the pending alert is retained, no 9002.
     */
    public static boolean leftLockSpeedAllowed(boolean leftFlow, boolean speedVeto) {
        return !(leftFlow && speedVeto);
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

    /**
     * v0.21.6 F1: absence evidence is re-evaluated on EVERY tick while the PI gap persists (the old code
     * gated it behind the one-shot PI_NO_SAMPLE_GAP log flag, so a user who stood still > 5 min and only
     * then walked away could never be judged LEFT while no link existed). The log line stays one-shot.
     */
    public static boolean absenceEvalDue(long gapMs) {
        return gapMs >= ABSENCE_MIN_MS;
    }

    /**
     * v0.21.6 F2b: relink in WATCH_LEFT without a link must terminate (power rule): after
     * Thresholds.RELINK_MAX_BATCHES batches of RELINK_MAX_ATTEMPTS real sends, stop relinking and
     * scanning; motion / CDM appeared can wake one fresh batch (relinkWakeOnMotion).
     */
    public static boolean relinkTerminalReached(int batches) {
        return batches >= Thresholds.RELINK_MAX_BATCHES;
    }

    /** v0.21.6 F2b: exhausted relink terminal state wakes exactly one fresh batch when motion arrives. */
    public static boolean relinkWakeOnMotion(boolean batchesExhausted) {
        return batchesExhausted;
    }

    /**
     * v0.21.6 F2c: startLockFlow silently returned while another lock flow was busy; the drop must be
     * visible in logs (busy reason comes from the caller-side log line).
     */
    public static boolean lockFlowBusy(boolean flowActive, int purpose, boolean cmdPending, long retryAt) {
        return flowActive || purpose != 0 || cmdPending || retryAt > 0;
    }

}

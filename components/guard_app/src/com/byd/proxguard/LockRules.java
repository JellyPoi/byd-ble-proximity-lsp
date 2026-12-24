package com.byd.proxguard;

/**
 * Lock-state linkage rules (docs/14 s8.1) as pure functions so they can be host-tested.
 */
public final class LockRules {
    /** "not our own 9002 within +/-10 s" window */
    public static final long OWN_9002_WINDOW_MS = 10000L;

    private LockRules() { }

    /**
     * manual_lock (docs/14 s8.1): all four conditions must hold:
     *  1) positionOk: state in NEAR/LAUNCHED/WATCH_LEFT, or latest PI sample >= UNLOCK_PREP (fresh)
     *  2) lastKnownLock == 1 && newLock == 2   (lock=-1 never reaches here; it never updates lastKnownLock)
     *  3) now - lastUnlockAckAt >= 5 s  OR  lock=1 has been seen after the last 9001 ack (or no ack at all)
     *  4) not our own 9002 within +/-10 s
     * 20-30 s auto relock (car changes lock 1->2 on its own, no 9002 of ours) has the same path; no separate branch.
     */
    public static boolean isManualLock(boolean positionOk, int lastKnownLock, int newLock,
                                       long now, long lastUnlockAckAt, boolean seenLock1AfterAck,
                                       long lastLockCmdAt) {
        if (!positionOk) return false;
        if (newLock != 2) return false;
        if (lastKnownLock != 1) return false;
        boolean cond3 = lastUnlockAckAt <= 0
                || (now - lastUnlockAckAt) >= Thresholds.MANUAL_LOCK_MIN_AFTER_UNLOCK_MS
                || seenLock1AfterAck;
        if (!cond3) return false;
        boolean ownRecent = lastLockCmdAt > 0 && Math.abs(now - lastLockCmdAt) <= OWN_9002_WINDOW_MS;
        return !ownRecent;
    }

    /** UNLOCK pre-check: skip 9001 when lastLock is fresh (<=10 s) and already unlocked (lock=1) */
    public static boolean skipAlreadyUnlocked(boolean lockFresh, int lastKnownLock) {
        return lockFresh && lastKnownLock == 1;
    }

    /** am start backoff: 30/60/120/240 s, capped at 300 s (docs/14 s4.6) */
    public static long backoffIntervalMs(int levelBefore) {
        if (levelBefore <= 0) return Thresholds.BACKOFF_START_MS;
        if (levelBefore == 1) return Thresholds.BACKOFF_START_MS * 2;
        if (levelBefore == 2) return Thresholds.BACKOFF_START_MS * 4;
        if (levelBefore == 3) return Thresholds.BACKOFF_START_MS * 8;
        return Thresholds.BACKOFF_MAX_MS;
    }

    public static int nextBackoffLevel(int levelBefore) {
        return Math.min(levelBefore + 1, 4);
    }

    /** am start retry delay after attempt n (1-based): 2 s, 4 s, 8 s */
    public static long amStartRetryDelayMs(int attemptsSoFar) {
        if (attemptsSoFar <= 0) return 0L;
        if (attemptsSoFar >= 3) return 8000L;
        return 2000L << (attemptsSoFar - 1);
    }
}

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

    // ---- v0.18.0: lock retry / late result / cancel rules (pure, host-testable) ----

    /**
     * A CMD_RESULT for 9002 with result=1 counts as success if we are still in the lock flow or already
     * sent at least one 9002 (late result after timeout must not be dropped as "no pending 9002").
     */
    public static boolean lockResultIsSuccess(boolean pending, boolean flowActive, int attempts, int result) {
        return result == 1 && (pending || flowActive || attempts > 0);
    }

    // ---- v0.20.0: command failure reason (module failReason extra) + door-open reminder rules ----

    public static final String FR_OK = "ok", FR_CONFLICT = "conflict", FR_OPT_FAIL = "opt_fail",
            FR_GEAR_NOT_OFF = "gear_not_off", FR_FAIL = "fail";

    /** Normalize module failReason (old module without extra falls back to numeric result codes). */
    public static String normalizeFailReason(String reported, int result) {
        if (reported != null && reported.length() > 0) return reported;
        if (result == 1) return FR_OK;
        if (result == 66) return FR_CONFLICT;
        if (result == 65) return FR_OPT_FAIL;
        return FR_FAIL;
    }

    /** 9002 failReason gear_not_off / conflict: skip the 2nd 9002 and go straight to VERIFY_LOCK. */
    public static boolean lockSkipSecondAttempt(String failReason) {
        return FR_GEAR_NOT_OFF.equals(failReason) || FR_CONFLICT.equals(failReason);
    }

    /** v0.20.0 B: parseDoorStates byte (& 0x3F) non-zero means some door not closed; -1 = unknown -> no reminder. */
    public static boolean doorOpenWarning(int doorStates) {
        return doorStates >= 0 && (doorStates & 0x3F) != 0;
    }

    /** Notification text for an unconfirmed lock (VERIFY_LOCK outcome). */
    public static String lockUnconfirmedText(String failReason, boolean stillUnlocked) {
        String prefix = null;
        if (FR_GEAR_NOT_OFF.equals(failReason)) prefix = "上锁失败：电源挡位未关闭";
        else if (FR_CONFLICT.equals(failReason)) prefix = "上锁失败：蓝牙控制冲突";
        if (stillUnlocked) return prefix != null ? prefix : "上锁未确认：车锁仍未锁上";
        if (prefix != null) return prefix + "（未收到回执，请手动确认）";
        return "上锁未确认（未收到回执，请手动确认）";
    }

    /** 9001 failure label; only opt_fail keeps the existing one-shot retry. */
    public static String unlockFailText(String failReason, int result) {
        if (FR_CONFLICT.equals(failReason)) return "解锁失败：蓝牙控制冲突";
        if (FR_GEAR_NOT_OFF.equals(failReason)) return "解锁失败：电源挡位未关闭";
        return "解锁失败(result=" + result + ")";
    }

    public static boolean unlockRetryAllowed(String failReason, int retryCount) {
        return FR_OPT_FAIL.equals(failReason) && retryCount < 1;
    }

    /** v0.19.0: 9002 attempts are capped at LOCK_MAX_ATTEMPTS (2). */
    public static boolean lockAttemptsExhausted(int attempts) {
        return attempts >= Thresholds.LOCK_MAX_ATTEMPTS;
    }

    public static long nextLockRetryAt(long now) {
        return now + Thresholds.LOCK_RETRY_INTERVAL_MS;
    }

    /** v0.19.0 VERIFY_LOCK outcome after both 9002 attempts got no ack. */
    public static final int VERIFY_LOCKED = 0, VERIFY_UNLOCKED = 1, VERIFY_UNKNOWN = 2;

    public static int lockVerifyOutcome(int lock) {
        if (lock == 2) return VERIFY_LOCKED;
        if (lock == 1) return VERIFY_UNLOCKED;
        return VERIFY_UNKNOWN;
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

    /**
     * am start schedule from t0 (first attempt), docs/14 v0.7.2:
     * attempt 1..5 at 0 / +3 / +8 / +15 / +25 s (first + 4 retries); pidof check at +35 s (SESSION_WAIT_MS).
     * A 6th "attempt" maps to SESSION_WAIT_MS (pidof / end of wait).
     */
    public static long amStartOffsetMs(int attempt1Based) {
        switch (attempt1Based) {
            case 1: return 0L;
            case 2: return 3000L;
            case 3: return 8000L;
            case 4: return 15000L;
            case 5: return 25000L;
            default: return Thresholds.SESSION_WAIT_MS;
        }
    }

    /** v0.21.6 F3: every background launch must respect the backoff window (until=0 = no gate). */
    public static boolean launchAllowedByBackoff(long now, long backoffUntil) {
        return now >= backoffUntil;
    }

    /** v0.21.6 F5: an already-bound early return did not launch anything and must not consume an attempt. */
    public static boolean amStartCountsAttempt(boolean alreadyBound) {
        return !alreadyBound;
    }
}

package com.byd.proxguard;

/**
 * v0.21.0 D4: pre-unlock guard decision. Pure Java, host-testable.
 *
 * NOT used: power state of the car (user 02:47: "不把上电作为判定条件" — the car may stay
 * powered/locked after a previous lock, so a powered snapshot must NOT block a real approach).
 * Used: fact state (not IN_USE), far->near trajectory, fresh lock/car snapshot, lock==2
 * (lock==1 -> already unlocked -> enter IN_USE without 9001), optional speed gate
 * (speed > 2 km/h veto; unknown passes), command cooldown, one unlock per approach.
 */
public final class UnlockRules {
    public static final int ACT_UNLOCK = 0;
    public static final int ACT_VETO_NOT_APPROACH = 1;
    public static final int ACT_VETO_NO_TRAJECTORY = 2;
    public static final int ACT_WAIT_SNAPSHOT = 3;
    public static final int ACT_ALREADY_UNLOCKED = 4;
    public static final int ACT_VETO_LOCK_UNKNOWN = 5;
    public static final int ACT_VETO_SPEED = 6;
    public static final int ACT_WAIT_COOLDOWN = 7;
    public static final int ACT_ALREADY_ISSUED = 8;

    // v0.21.0 blocking fix (06:25 drive): AUTH + LOCK(auto) happen ~40 ms apart; if the user reaches the door
    // LATER than 10 s after AUTH, the lock snapshot is stale forever and WAIT_SNAPSHOT returned silently.
    // Refresh by an explicit LOCKSTATE query (rate-limited, capped per approach) until the response updates
    // the snapshot (onLockEvent -> next decide: lock==2 -> unlock, lock==1 -> IN_USE).
    public static final long SNAP_QUERY_INTERVAL_MS = 1800L;
    public static final int SNAP_QUERY_MAX = 4;

    /** ACT_WAIT_SNAPSHOT / ACT_VETO_LOCK_UNKNOWN are the actions that need a LOCKSTATE refresh query. */
    public static boolean isSnapshotAction(int act) {
        return act == ACT_WAIT_SNAPSHOT || act == ACT_VETO_LOCK_UNKNOWN;
    }

    /** Rate limit: at most one query per 1.8 s and SNAP_QUERY_MAX queries per approach/session. */
    public static boolean snapshotQueryAllowed(long now, long lastQueryAt, int queriesSent) {
        if (queriesSent >= SNAP_QUERY_MAX) return false;
        if (lastQueryAt <= 0) return true;
        return now - lastQueryAt >= SNAP_QUERY_INTERVAL_MS;
    }

    // v0.21.0 06:25 fix secondary: LAUNCHED 120 s hold must not release while near samples were seen and only
    // blocked by a missing/stale snapshot (extend up to 2 x 60 s when the last snapshot-block was <= 15 s ago).
    public static final long HOLD_EXTEND_MS = 60000L;
    public static final int HOLD_MAX_EXTENDS = 2;
    public static final long HOLD_BLOCK_RECENT_MS = 15000L;

    public static boolean holdExtendAllowed(long now, long lastBlockedAt, int extendsUsed) {
        if (extendsUsed >= HOLD_MAX_EXTENDS) return false;
        if (lastBlockedAt <= 0) return false;
        return now - lastBlockedAt <= HOLD_BLOCK_RECENT_MS;
    }

    private UnlockRules() { }

    public static int decide(boolean approachAllowed, boolean farSeen, boolean lockSnapshotFresh,
                             int lock, boolean speedBlocks, boolean cooldownActive,
                             boolean alreadyIssued) {
        if (!approachAllowed) return ACT_VETO_NOT_APPROACH;
        if (!farSeen) return ACT_VETO_NO_TRAJECTORY;
        // v0.21.0 06:25: once an unlock was issued in this approach, never re-query/unlock (no snapshot refresh loop)
        if (alreadyIssued) return ACT_ALREADY_ISSUED;
        if (!lockSnapshotFresh) return ACT_WAIT_SNAPSHOT;
        if (lock == 1) return ACT_ALREADY_UNLOCKED;
        if (lock != 2) return ACT_VETO_LOCK_UNKNOWN;
        if (speedBlocks) return ACT_VETO_SPEED;
        if (cooldownActive) return ACT_WAIT_COOLDOWN;
        return ACT_UNLOCK;
    }

    public static String reason(int act) {
        switch (act) {
            case ACT_UNLOCK: return "ok";
            case ACT_VETO_NOT_APPROACH: return "fact state not approachable (IN_USE)";
            case ACT_VETO_NO_TRAJECTORY: return "no far->near trajectory";
            case ACT_WAIT_SNAPSHOT: return "waiting fresh lock/car snapshot (LOCKQ/LOCKSTATE)";
            case ACT_ALREADY_UNLOCKED: return "already unlocked (lock=1) -> IN_USE, no 9001";
            case ACT_VETO_LOCK_UNKNOWN: return "lock state unknown (not 2)";
            case ACT_VETO_SPEED: return "speed > 2 km/h";
            case ACT_WAIT_COOLDOWN: return "unlock command cooldown";
            case ACT_ALREADY_ISSUED: return "unlock already issued in this approach";
            default: return "act=" + act;
        }
    }
}

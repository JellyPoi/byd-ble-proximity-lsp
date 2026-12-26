package com.byd.proxguard;

/**
 * v0.21.0 D1: fact ledger (事实账本), persisted across engine/process restarts.
 *
 * Evidence model (docs/14 v0.9.0):
 *   UNKNOWN        no reliable fact yet (fresh install / enable / old prefs without rt_fk)
 *   IN_USE         user is using the car (unlock ack, or lock=1 observed during an approach/session)
 *   LEFT_OBSERVED  real leave evidence was observed (weak+drop+motion / link lost+motion / absence+motion)
 *
 * Only facts change the fact state:
 *   - unlock ack or lock=1 during approach -> IN_USE
 *   - real leave evidence                  -> LEFT_OBSERVED
 * Timeouts (old 3 min WATCH_LEFT), silence (100 s no sample), no-sample gaps, lock events
 * (auto relock, driving auto lock, physical key) NEVER change FK nor re-arm an unlock.
 * "armed" for approach is derived: canApproach(fk) = fk != IN_USE.
 */
public final class FactRules {
    public static final int FK_UNKNOWN = 0;
    public static final int FK_IN_USE = 1;
    public static final int FK_LEFT_OBSERVED = 2;

    private FactRules() { }

    public static String name(int fk) {
        switch (fk) {
            case FK_IN_USE: return "IN_USE";
            case FK_LEFT_OBSERVED: return "LEFT_OBSERVED";
            default: return "UNKNOWN";
        }
    }

    /** Old prefs have rt_armed but no rt_fk -> migration default is UNKNOWN (reviewer D1). */
    public static int restore(int stored, boolean present) {
        if (!present) return FK_UNKNOWN;
        if (stored == FK_IN_USE || stored == FK_LEFT_OBSERVED) return stored;
        return FK_UNKNOWN;
    }

    /** Approach/unlock flow is only allowed when we are not in use. */
    public static boolean canApproach(int fk) {
        return fk != FK_IN_USE;
    }

    /** Derived "armed" flag (logs/UI compatibility only; never stores an independent fact). */
    public static boolean armedDerived(int fk) {
        return canApproach(fk);
    }

    /**
     * v0.21.0 03:22 C: IDLE (and other non-approach states) must never keep armed=true.
     * armed is only meaningful inside an active approach state (ARMED / NEAR / LAUNCHED).
     */
    public static boolean armedInState(int fk, boolean activeApproachState) {
        return activeApproachState && canApproach(fk);
    }

    public static int onEnable() {
        return FK_UNKNOWN;
    }

    public static int onUnlockAck(int fk) {
        return FK_IN_USE;
    }

    public static int onLeftObserved(int fk) {
        return FK_LEFT_OBSERVED;
    }

    /** Lock callbacks (auto relock / driving lock / key) are facts about the lock, not about leaving. */
    public static boolean lockEventChangesFact() {
        return false;
    }
}

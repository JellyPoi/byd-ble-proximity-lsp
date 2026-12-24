package com.byd.proxguard;

/** Host-side unit tests for pure logic (Thresholds / LockRules). Run: see test/run.sh */
public final class GuardLogicTest {
    private static int pass = 0, fail = 0;

    private static void check(String name, boolean cond) {
        if (cond) { pass++; }
        else { fail++; System.out.println("FAIL: " + name); }
    }

    private static void eq(String name, long got, long want) {
        check(name + " (got " + got + ", want " + want + ")", got == want);
    }

    public static void main(String[] args) {
        // ---- thresholds: defaults (docs/14 s4.0) ----
        Thresholds t = Thresholds.defaults();
        eq("UNLOCK_FIRE", t.unlockFire, -75);
        eq("LOCK_FIRE", t.lockFire, -85);
        eq("UNLOCK_PREP", t.unlockPrep, -85);
        eq("UNLOCK_DROP", t.unlockDrop, -92);
        eq("PULL_ABS", t.pullAbs, -92);
        eq("CONNECT_GATE", t.connectGate, -85);
        eq("LOCK_PREP", t.lockPrep, -78);
        eq("NEAR_FAST", t.nearFast, -72);
        eq("BREAK_STRONG", t.breakStrong, -75);

        // ---- validAnchors ----
        check("valid default", Thresholds.validAnchors(-75, -85));
        check("valid lower boundary L=U-17", Thresholds.validAnchors(-75, -92));
        check("invalid L=U-18", !Thresholds.validAnchors(-75, -93));
        check("valid upper boundary L=U-7", Thresholds.validAnchors(-75, -82));
        check("invalid L=U-6", !Thresholds.validAnchors(-75, -81));
        check("invalid L below MIN_RSSI", !Thresholds.validAnchors(-90, -100 + -10));
        check("invalid U out of range", !Thresholds.validAnchors(-29, -40));
        check("invalid L out of range", !Thresholds.validAnchors(-75, -29));
        check("invalid U > MAX", !Thresholds.validAnchors(-30 + -1, -50));

        // ---- SC-31 anchor derivation: U=-70, L=-85 ----
        Thresholds t2 = Thresholds.of(-70, -85);
        eq("U=-70 BREAK_STRONG", t2.breakStrong, -70);
        eq("U=-70 NEAR_FAST", t2.nearFast, -67);
        eq("U=-70 PULL_ABS", t2.pullAbs, -87);
        eq("U=-70 CONNECT_GATE", t2.connectGate, -80);
        eq("U=-70 LOCK_PREP", t2.lockPrep, -78);
        check("U=-70 valid", t2.unlockFire == -70);

        // invalid anchors fall back to defaults
        Thresholds t3 = Thresholds.of(-75, -70);
        eq("invalid -> default U", t3.unlockFire, -75);
        eq("invalid -> default L", t3.lockFire, -85);

        // ---- median ----
        eq("median 1", Thresholds.median(new int[]{-80}, 1), -80);
        eq("median 2", Thresholds.median(new int[]{-70, -80}, 2), -75);
        eq("median 3", Thresholds.median(new int[]{-90, -70, -80}, 3), -80);
        eq("median 3b", Thresholds.median(new int[]{-85, -85, -70}, 3), -85);

        // ---- manual_lock (docs/14 s8.1, four conditions) ----
        final long T = 100000L;
        // 1) normal manual lock 10 s after ack, prev=1 -> 2, not our 9002
        check("manual_lock ok", LockRules.isManualLock(true, 1, 2, T, T - 10000L, false, T - 60000L));
        // 2) transient lock=2 0.6 s after 9001 ack must NOT trigger
        check("transient lock=2 @0.6s no trigger", !LockRules.isManualLock(true, 1, 2, T, T - 600L, false, T - 60000L));
        // 3) 0.6 s after ack but lock=1 already seen after ack -> trigger (cond3 OR)
        check("seen lock=1 after ack -> trigger", LockRules.isManualLock(true, 1, 2, T, T - 600L, true, T - 60000L));
        // 4) prev=2 -> 2 again: no trigger
        check("prev=2 new=2 no trigger", !LockRules.isManualLock(true, 2, 2, T, T - 10000L, true, T - 60000L));
        // 5) new=1 never manual_lock
        check("new=1 no trigger", !LockRules.isManualLock(true, 2, 1, T, T - 10000L, true, T - 60000L));
        // 6) unknown lock=-1 never triggers
        check("new=-1 no trigger", !LockRules.isManualLock(true, 1, -1, T, T - 10000L, true, T - 60000L));
        // 7) own 9002 within 10 s -> no trigger
        check("own 9002 5s ago no trigger", !LockRules.isManualLock(true, 1, 2, T, T - 10000L, true, T - 5000L));
        check("own 9002 10s ago (boundary) no trigger", !LockRules.isManualLock(true, 1, 2, T, T - 10000L, true, T - 10000L));
        check("own 9002 10.1s ago -> trigger", LockRules.isManualLock(true, 1, 2, T, T - 10000L, true, T - 10100L));
        // 8) no ack ever -> cond3 satisfied
        check("no ack ever -> trigger", LockRules.isManualLock(true, 1, 2, T, 0L, false, 0L));
        // 9) position not ok -> no trigger
        check("position not ok", !LockRules.isManualLock(false, 1, 2, T, T - 10000L, true, T - 60000L));
        // 10) ack age 5 s boundary -> trigger
        check("ack age 5s boundary -> trigger", LockRules.isManualLock(true, 1, 2, T, T - 5000L, false, T - 60000L));
        // 11) auto relock at 25 s (no 9002 of ours) -> same path (trigger)
        check("auto relock 25s -> manual_lock path", LockRules.isManualLock(true, 1, 2, T, T - 25000L, true, T - 120000L));

        // ---- skip:already_unlocked ----
        check("skip fresh+lock=1", LockRules.skipAlreadyUnlocked(true, 1));
        check("not skip stale lock=1", !LockRules.skipAlreadyUnlocked(false, 1));
        check("not skip fresh lock=2", !LockRules.skipAlreadyUnlocked(true, 2));
        check("not skip fresh unknown", !LockRules.skipAlreadyUnlocked(true, 0));

        // ---- backoff 30/60/120/240 capped 300 ----
        eq("backoff L0", LockRules.backoffIntervalMs(0), 30000);
        eq("backoff L1", LockRules.backoffIntervalMs(1), 60000);
        eq("backoff L2", LockRules.backoffIntervalMs(2), 120000);
        eq("backoff L3", LockRules.backoffIntervalMs(3), 240000);
        eq("backoff L4 cap", LockRules.backoffIntervalMs(4), 300000);
        eq("backoff L9 cap", LockRules.backoffIntervalMs(9), 300000);
        eq("next level 0->1", LockRules.nextBackoffLevel(0), 1);
        eq("next level cap 4", LockRules.nextBackoffLevel(4), 4);

        // ---- am start retries 2/4/8 ----
        eq("retry after 1", LockRules.amStartRetryDelayMs(1), 2000);
        eq("retry after 2", LockRules.amStartRetryDelayMs(2), 4000);
        eq("retry after 3", LockRules.amStartRetryDelayMs(3), 8000);
        eq("retry after 4 (give up wait)", LockRules.amStartRetryDelayMs(4), 8000);

        System.out.println("GuardLogicTest: PASS " + pass + " FAIL " + fail);
        if (fail > 0) System.exit(1);
    }
}

package com.byd.proxguard;

import com.byd.proxmod.RssiWatchdog;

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

    private static void eqs(String name, String got, String want) {
        check(name + " (got " + got + ", want " + want + ")", got == null ? want == null : got.equals(want));
    }

    private static CarCondition carSpeed(long at, float kmh) {
        CarCondition c = new CarCondition();
        c.speedKmh = kmh;
        c.at = at;
        return c;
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

        // ---- v0.7.2 unlock budget: am start schedule 0/+3/+8/+15/+25 s, pidof at +35 s, 2 rounds ----
        eq("amStart att1", LockRules.amStartOffsetMs(1), 0);
        eq("amStart att2", LockRules.amStartOffsetMs(2), 3000);
        eq("amStart att3", LockRules.amStartOffsetMs(3), 8000);
        eq("amStart att4", LockRules.amStartOffsetMs(4), 15000);
        eq("amStart att5", LockRules.amStartOffsetMs(5), 25000);
        eq("amStart att6 -> pidof", LockRules.amStartOffsetMs(6), 35000);
        eq("amStart att7 -> pidof", LockRules.amStartOffsetMs(7), 35000);
        eq("last attempt + 10s == pidof time", LockRules.amStartOffsetMs(5) + 10000L, Thresholds.SESSION_WAIT_MS);
        eq("SESSION_WAIT_MS", Thresholds.SESSION_WAIT_MS, 35000);
        eq("AM_START_MAX_ATTEMPTS", Thresholds.AM_START_MAX_ATTEMPTS, 5);
        eq("MAX_AM_ROUNDS", Thresholds.MAX_AM_ROUNDS, 2);
        eq("CONNECT_WAIT_MS (from session ready)", Thresholds.CONNECT_WAIT_MS, 60000);
        check("session wait == 35 s", Thresholds.SESSION_WAIT_MS == 35000L);

        // ---- PiGate: outlier gate plan A (docs/14 s4.2 v0.7.1) ----
        // no history (<3): never outlier
        PiGate g = new PiGate();
        eq("pi first", g.feed(-90), PiGate.ACT_ACCEPT);
        eq("pi second", g.feed(-92), PiGate.ACT_ACCEPT);
        eq("pi third", g.feed(-88), PiGate.ACT_ACCEPT);
        eq("pi size3", g.size(), 3);
        eq("pi med3", g.median(), -90);

        // slow walk (<=10 dB/step) unchanged: all accepted, no hold
        PiGate slow = new PiGate();
        int[] walk = {-95, -90, -85, -80, -75, -70, -65, -60};
        for (int i = 0; i < walk.length; i++) {
            int a = slow.feed(walk[i]);
            check("slow walk step " + i + " accepted (act=" + a + ")", a == PiGate.ACT_ACCEPT);
            check("slow walk step " + i + " not hold", !slow.isHold());
        }

        // plan A case 1: -90 x3 -> -70 (rejected) -> -76 (level shift, may trigger)
        PiGate s1 = new PiGate();
        s1.feed(-90); s1.feed(-90); s1.feed(-90);
        eq("A1 -70 rejected", s1.feed(-70), PiGate.ACT_DROP);
        check("A1 hold", s1.isHold());
        eq("A1 lastRejected", s1.lastRejected(), -70);
        eq("A1 old window kept med", s1.median(), -90);
        eq("A1 -76 level shift (trigger)", s1.feed(-76), PiGate.ACT_SHIFT);
        check("A1 hold cleared", !s1.isHold());
        eq("A1 window reset to -76", s1.median(), -76);
        eq("A1 window size 1", s1.size(), 1);
        eq("A1 next -74 accepted", s1.feed(-74), PiGate.ACT_ACCEPT);
        eq("A1 med after -74", s1.median(), -75);

        // plan A case 2: -90 x3 -> -70 -> -65 (level shift)
        PiGate s2 = new PiGate();
        s2.feed(-90); s2.feed(-90); s2.feed(-90);
        eq("A2 -70 rejected", s2.feed(-70), PiGate.ACT_DROP);
        eq("A2 -65 level shift", s2.feed(-65), PiGate.ACT_SHIFT);
        eq("A2 med -65", s2.median(), -65);
        eq("A2 size 1", s2.size(), 1);

        // single outlier -58 -> -80 (recover: window only, NO trigger; recovery gate widened to 12)
        PiGate s3 = new PiGate();
        s3.feed(-85); s3.feed(-85); s3.feed(-85);
        eq("R -58 rejected", s3.feed(-58), PiGate.ACT_DROP);
        eq("R -80 recovery (no trigger)", s3.feed(-80), PiGate.ACT_RECOVER);
        check("R hold cleared", !s3.isHold());
        eq("R window size 3", s3.size(), 3);
        eq("R med still -85", s3.median(), -85);

        // recovery gate now +/-12 (was +/-6): -80 vs old med -90 is 10 dB -> recovery allowed
        PiGate s3b = new PiGate();
        s3b.feed(-90); s3b.feed(-90); s3b.feed(-90);
        eq("R2 -70 rejected", s3b.feed(-70), PiGate.ACT_DROP);
        eq("R2 -80 recover (10dB <= 12)", s3b.feed(-80), PiGate.ACT_RECOVER);
        check("R2 hold cleared", !s3b.isHold());

        // reverse outlier while holding: no shift, lastRejected updated, window unchanged
        PiGate s4 = new PiGate();
        s4.feed(-90); s4.feed(-90); s4.feed(-90);
        eq("V -70 rejected", s4.feed(-70), PiGate.ACT_DROP);
        eq("V reverse -105 rejected", s4.feed(-105), PiGate.ACT_DROP);
        check("V still hold", s4.isHold());
        eq("V lastRejected updated to -105", s4.lastRejected(), -105);
        eq("V window unchanged med", s4.median(), -90);
        eq("V window size 3", s4.size(), 3);
        // now -70 is opposite to lastRejected(-105) -> still dropped (lastRejected becomes -70)
        eq("V -70 vs lastRejected -105 dropped", s4.feed(-70), PiGate.ACT_DROP);
        eq("V lastRejected now -70", s4.lastRejected(), -70);

        // reverse outlier as the first drop: window [-90x3], -105 first rejected -> -70 reverse -> drop
        PiGate s4b = new PiGate();
        s4b.feed(-90); s4b.feed(-90); s4b.feed(-90);
        eq("V2 -105 rejected", s4b.feed(-105), PiGate.ACT_DROP);
        eq("V2 lastRejected -105", s4b.lastRejected(), -105);
        eq("V2 -70 opposite side dropped", s4b.feed(-70), PiGate.ACT_DROP);
        eq("V2 med unchanged", s4b.median(), -90);

        // cluster merge replaceLast
        PiGate s5 = new PiGate();
        s5.feed(-90);
        s5.replaceLast(-80);
        eq("merge replaceLast med", s5.median(), -80);

        // clear resets everything
        s5.clear();
        eq("clear size", s5.size(), 0);
        check("clear hold", !s5.isHold());

        // ---- PiGate.prevSample (v0.7.3) ----
        PiGate pv = new PiGate();
        eq("prev none (empty)", pv.prevSample(), -127);
        pv.feed(-90);
        eq("prev none (1 sample)", pv.prevSample(), -127);
        pv.feed(-88);
        eq("prev -90", pv.prevSample(), -90);
        pv.feed(-86);
        eq("prev -88", pv.prevSample(), -88);
        PiGate pv2 = new PiGate();
        pv2.feed(-90); pv2.feed(-90); pv2.feed(-90);
        pv2.feed(-70); // drop (hold)
        pv2.feed(-65); // level shift -> window reset to [-65]
        eq("prev none after level-shift", pv2.prevSample(), -127);

        // ---- PullGate: PULL confirmation plan A (docs/14 s4.2 v0.7.3) ----
        Thresholds th = Thresholds.defaults(); // PULL -92, GATE -85, BREAK -75, RISE 3
        // SC-37 single weak sample: candidate only, no pull; lower sample no confirm; TTL 60 s
        PullGate g37 = new PullGate();
        eq("SC37 -88 candidate", g37.onSample(-88, -127, 1000L, true, false, th), PullGate.ACT_CANDIDATE);
        check("SC37 is candidate", g37.isCandidate());
        eq("SC37 -93 none", g37.onSample(-93, -88, 11000L, true, false, th), PullGate.ACT_NONE);
        check("SC37 still candidate within ttl", g37.isCandidate());
        eq("SC37 expiry -> none", g37.onSample(-93, -88, 1000L + 60001L, true, false, th), PullGate.ACT_NONE);
        check("SC37 cleared after ttl", !g37.isCandidate());
        // candidate refresh on each qualifying sample
        PullGate gttl = new PullGate();
        eq("ttl 1st candidate", gttl.onSample(-90, -127, 0L, true, false, th), PullGate.ACT_CANDIDATE);
        eq("ttl refresh at 30s", gttl.onSample(-90, -90, 30000L, true, false, th), PullGate.ACT_CANDIDATE);
        eq("ttl 50s since refresh below PULL", gttl.onSample(-95, -90, 80000L, true, false, th), PullGate.ACT_NONE);
        check("ttl still candidate at 50s", gttl.isCandidate());
        eq("ttl expired at 60s+1ms", gttl.onSample(-95, -90, 30000L + 60001L, true, false, th), PullGate.ACT_NONE);
        check("ttl cleared", !gttl.isCandidate());

        // SC-38 rise confirm: -90 -> -86 (rise 4 dB >= 3; -86 < GATE -85 so only (a))
        PullGate g38 = new PullGate();
        eq("SC38 -90 candidate", g38.onSample(-90, -127, 0L, true, false, th), PullGate.ACT_CANDIDATE);
        eq("SC38 -86 confirm", g38.onSample(-86, -90, 9500L, true, false, th), PullGate.ACT_CONFIRM);
        check("SC38 candidate cleared", !g38.isCandidate());
        // rise 2 dB and < GATE -> not confirmed, candidate only
        PullGate g38b = new PullGate();
        eq("rise2 -90 candidate", g38b.onSample(-90, -127, 0L, true, false, th), PullGate.ACT_CANDIDATE);
        eq("rise2 -88 candidate only", g38b.onSample(-88, -90, 9500L, true, false, th), PullGate.ACT_CANDIDATE);
        // boundary: -87 == -90 + 3
        PullGate g38c = new PullGate();
        eq("rise3 boundary confirm", g38c.onSample(-87, -90, 9500L, true, false, th), PullGate.ACT_CONFIRM);
        // a sample below PULL_ABS enters nothing; a following rising sample (>= PULL_ABS, >= prev+3) still confirms
        PullGate g38d = new PullGate();
        eq("below PULL -100 -> none", g38d.onSample(-100, -127, 0L, true, false, th), PullGate.ACT_NONE);
        check("below PULL not candidate", !g38d.isCandidate());
        eq("rise -100 -> -90 confirm", g38d.onSample(-90, -100, 9500L, true, false, th), PullGate.ACT_CONFIRM);

        // SC-39 single sample >= CONNECT_GATE confirms without prev
        PullGate g39 = new PullGate();
        eq("SC39 -85 single confirm", g39.onSample(-85, -127, 0L, true, false, th), PullGate.ACT_CONFIRM);
        PullGate g39b = new PullGate();
        eq("SC39 -84 single confirm", g39b.onSample(-84, -127, 0L, true, false, th), PullGate.ACT_CONFIRM);
        PullGate g39c = new PullGate();
        eq("no prev -86 candidate only (only b allowed)", g39c.onSample(-86, -127, 0L, true, false, th), PullGate.ACT_CANDIDATE);

        // SC-40 >= BREAK_STRONG single -> ESCAPE (caller clears backoff)
        PullGate g40 = new PullGate();
        eq("SC40 -75 escape", g40.onSample(-75, -127, 0L, true, false, th), PullGate.ACT_ESCAPE);
        PullGate g40b = new PullGate();
        eq("SC40 -74 escape", g40b.onSample(-74, -90, 0L, true, false, th), PullGate.ACT_ESCAPE);
        // -76: not escape (escape needs >= BREAK_STRONG -75); since -76 >= GATE -85 it confirms through gate 2b
        PullGate g40c = new PullGate();
        eq("escape boundary -76 -> confirm via gate", g40c.onSample(-76, -127, 0L, true, false, th), PullGate.ACT_CONFIRM);

        // unarmed / session alive -> v0.7.4 session-alive branch (docs/14 s4.2: no PULL, NEAR(session alive))
        PullGate gu = new PullGate();
        gu.onSample(-88, -127, 0L, true, false, th);
        eq("unarmed none", gu.onSample(-70, -88, 1000L, false, false, th), PullGate.ACT_NONE);
        check("unarmed cleared", !gu.isCandidate());
        PullGate gs = new PullGate();
        gs.onSample(-88, -127, 0L, true, false, th);
        eq("session alive -84 -> ACT_SESSION", gs.onSample(-84, -88, 1000L, true, true, th), PullGate.ACT_SESSION);
        check("session alive cleared", !gs.isCandidate());
        // session alive but below PULL_ABS -> NONE (no NEAR)
        PullGate gsLow = new PullGate();
        eq("session alive -95 -> none", gsLow.onSample(-95, -127, 0L, true, true, th), PullGate.ACT_NONE);
        // boundary: exactly PULL_ABS (-92) with session alive -> ACT_SESSION
        PullGate gsB = new PullGate();
        eq("session alive -92 boundary -> ACT_SESSION", gsB.onSample(-92, -127, 0L, true, true, th), PullGate.ACT_SESSION);
        // unarmed takes precedence over session alive
        PullGate gsU = new PullGate();
        eq("unarmed+session alive -> none", gsU.onSample(-84, -127, 0L, false, true, th), PullGate.ACT_NONE);
        check("ACT_SESSION name", "SESSION".equals(PullGate.name(PullGate.ACT_SESSION)));
        eq("ACT_SESSION const", PullGate.ACT_SESSION, 4);
        // anchors follow for ACT_SESSION: U=-70 -> PULL_ABS -87; -86 -> SESSION, -88 -> NONE
        Thresholds ts = Thresholds.of(-70, -85);
        PullGate gsA = new PullGate();
        eq("anchor session -86 -> ACT_SESSION", gsA.onSample(-86, -127, 0L, true, true, ts), PullGate.ACT_SESSION);
        PullGate gsA2 = new PullGate();
        eq("anchor session -88 -> none", gsA2.onSample(-88, -127, 0L, true, true, ts), PullGate.ACT_NONE);

        // anchors follow (U=-70, L=-85 -> PULL -87, GATE -80, BREAK -70)
        Thresholds tk = Thresholds.of(-70, -85);
        PullGate ga = new PullGate();
        eq("anchor -80 single confirm", ga.onSample(-80, -127, 0L, true, false, tk), PullGate.ACT_CONFIRM);
        PullGate ga2 = new PullGate();
        eq("anchor -82 candidate", ga2.onSample(-82, -127, 0L, true, false, tk), PullGate.ACT_CANDIDATE);
        eq("anchor -70 escape", ga2.onSample(-70, -82, 1000L, true, false, tk), PullGate.ACT_ESCAPE);
        eq("RISE_DB", Thresholds.RISE_DB, 3);
        eq("PULL_CANDIDATE_TTL_MS", Thresholds.PULL_CANDIDATE_TTL_MS, 60000);

        // ---- v0.7.4 usage log constants + UsageFormat (docs/14 s4.7) ----
        eq("USAGE_SNAP_MS", Thresholds.USAGE_SNAP_MS, 5000);
        eq("USAGE_KEEP_DAYS", UsageFormat.USAGE_KEEP_DAYS, 7);
        java.util.Calendar uc = java.util.Calendar.getInstance();
        uc.set(2026, java.util.Calendar.DECEMBER, 25, 21, 30, 15);
        uc.set(java.util.Calendar.MILLISECOND, 123);
        long uw = uc.getTimeInMillis();
        check("usage dayKey 20261225 (got " + UsageFormat.dayKey(uw) + ")", "20261225".equals(UsageFormat.dayKey(uw)));
        check("usage fileName", "usage-20261225.log".equals(UsageFormat.fileName(uw)));
        check("usage line format (got " + UsageFormat.line(uw, "I", "hello") + ")",
                "2026-12-25 21:30:15.123 I hello".equals(UsageFormat.line(uw, "I", "hello")));
        check("usage dayKeyOf ok", "20261225".equals(UsageFormat.dayKeyOf("usage-20261225.log")));
        check("usage dayKeyOf reject guard.log", UsageFormat.dayKeyOf("guard.log") == null);
        check("usage dayKeyOf reject bad", UsageFormat.dayKeyOf("usage-2026x225.log") == null);
        check("usage dayKeyOf reject short", UsageFormat.dayKeyOf("usage-2026125.log") == null);
        String[] unames = {"usage-20261214.log", "usage-20261215.log", "usage-20261216.log",
                "usage-20261225.log", "guard.log", "usage-bad.log"};
        java.util.List<String> udel = UsageFormat.toDelete(unames, uw, UsageFormat.USAGE_KEEP_DAYS);
        check("usage prune size 3 (got " + udel.size() + ")", udel.size() == 3);
        check("usage prune 1214", udel.contains("usage-20261214.log"));
        check("usage prune 1215", udel.contains("usage-20261215.log"));
        check("usage prune 1216", udel.contains("usage-20261216.log"));
        check("usage prune keeps cutoff 1219+", !udel.contains("usage-20261225.log"));
        check("usage prune keeps today", !udel.contains("usage-20261225.log"));
        check("usage prune empty input", UsageFormat.toDelete(null, uw, 7).isEmpty());

        // ---- v0.7.5 ConnectRules: event-driven CONNECT + frozen-App wake (docs/14 v0.7.5) ----
        eq("CONNECT NO_PROGRESS_MS", ConnectRules.NO_PROGRESS_MS, 15000);
        eq("CONNECT CHAN_AUTH_WAIT_MS", ConnectRules.CHAN_AUTH_WAIT_MS, 8000);
        eq("CONNECT TIMEOUT_RETRY_DELAY_MS", ConnectRules.TIMEOUT_RETRY_DELAY_MS, 2000);
        eq("CONNECT CONN_FAIL_RETRY_DELAY_MS", ConnectRules.CONN_FAIL_RETRY_DELAY_MS, 3000);
        eq("CONNECT MAX_ATTEMPTS", ConnectRules.MAX_ATTEMPTS, 3);
        eq("CONNECT APP_CONNECT_GRACE_MS", ConnectRules.APP_CONNECT_GRACE_MS, 10000);
        eq("CONNECT HOOKS_WAIT_MS", ConnectRules.HOOKS_WAIT_MS, 12000);
        eq("CONNECT HOOKS_PING_MS", ConnectRules.HOOKS_PING_MS, 2000);
        eq("WAKE_SILENCE_MS", ConnectRules.WAKE_SILENCE_MS, 3000);
        eq("WAKE_MIN_INTERVAL_MS", ConnectRules.WAKE_MIN_INTERVAL_MS, 8000);
        eq("BIND_CONNECT_TIMEOUT_MS", ConnectRules.BIND_CONNECT_TIMEOUT_MS, 15000);
        eq("LAUNCHED_LOST_RECOVER_MS", ConnectRules.LAUNCHED_LOST_RECOVER_MS, 10000);
        eq("LAUNCHED_HOLD_MS", ConnectRules.LAUNCHED_HOLD_MS, 120000);
        eq("waitWindow normal", ConnectRules.waitWindowMs(false), 15000);
        eq("waitWindow chanReady", ConnectRules.waitWindowMs(true), 8000);
        check("progress CHAN_READY", ConnectRules.isProgressEvent("CHAN_READY"));
        check("progress CONN", ConnectRules.isProgressEvent("CONN"));
        check("progress CONN_FAIL", ConnectRules.isProgressEvent("CONN_FAIL"));
        check("progress SCAN_FAIL", ConnectRules.isProgressEvent("SCAN_FAIL"));
        check("progress AUTH_OK", ConnectRules.isProgressEvent("AUTH_OK"));
        check("progress CONN_REQ", ConnectRules.isProgressEvent("CONN_REQ"));
        check("not progress HELLO", !ConnectRules.isProgressEvent("HELLO"));
        check("not progress HB", !ConnectRules.isProgressEvent("HB"));
        check("not progress LOCK", !ConnectRules.isProgressEvent("LOCK"));
        eq("timeout attempts1 retry", ConnectRules.onTimeout(1), ConnectRules.ACT_RETRY);
        eq("timeout attempts2 retry", ConnectRules.onTimeout(2), ConnectRules.ACT_RETRY);
        eq("timeout attempts3 fail", ConnectRules.onTimeout(3), ConnectRules.ACT_FAIL);
        eq("timeout attempts4 fail", ConnectRules.onTimeout(4), ConnectRules.ACT_FAIL);
        eq("connfail attempts1 retry", ConnectRules.onConnFail(1), ConnectRules.ACT_RETRY);
        eq("connfail attempts3 fail", ConnectRules.onConnFail(3), ConnectRules.ACT_FAIL);
        eq("retry delay timeout", ConnectRules.retryDelayMs(false), 2000);
        eq("retry delay connfail", ConnectRules.retryDelayMs(true), 3000);
        check("hooks installed", ConnectRules.hooksInstalled("installed"));
        check("hooks installed trimmed", ConnectRules.hooksInstalled(" installed "));
        check("hooks empty not installed", !ConnectRules.hooksInstalled(""));
        check("hooks null not installed", !ConnectRules.hooksInstalled(null));

        // ---- v0.7.8 ConnectRules.authedRelease: unified release for ARMED / NEAR / LAUNCHED ----
        final long A = 1000000L;
        eq("authedRelease no auth", ConnectRules.authedRelease(0L, 0L, A), ConnectRules.REL_NONE);
        eq("authedRelease fresh auth/link", ConnectRules.authedRelease(A, A, A + 1000L), ConnectRules.REL_NONE);
        eq("authedRelease link stale boundary-1 (9999ms)", ConnectRules.authedRelease(A, A, A + 9999L), ConnectRules.REL_NONE);
        eq("authedRelease link stale at 10000ms", ConnectRules.authedRelease(A, A, A + 10000L), ConnectRules.REL_LINK_STALE);
        eq("authedRelease link refreshed keeps holding", ConnectRules.authedRelease(A + 9000L, A, A + 11000L), ConnectRules.REL_NONE);
        eq("authedRelease link refreshed hits hold at 120s", ConnectRules.authedRelease(A + 119000L, A, A + 120000L), ConnectRules.REL_HOLD);
        eq("authedRelease hold boundary-1 (119999ms)", ConnectRules.authedRelease(A + 119000L, A, A + 119999L), ConnectRules.REL_NONE);
        eq("authedRelease both stale+hold -> link stale first", ConnectRules.authedRelease(A, A, A + 130000L), ConnectRules.REL_LINK_STALE);
        eq("authedRelease link older than auth uses auth", ConnectRules.authedRelease(A - 60000L, A, A + 5000L), ConnectRules.REL_NONE);
        eq("authedRelease link 0 falls back to auth stale", ConnectRules.authedRelease(0L, A, A + 10000L), ConnectRules.REL_LINK_STALE);
        eq("authedRelease link 0 + auth < stale -> none", ConnectRules.authedRelease(0L, A, A + 9999L), ConnectRules.REL_NONE);

        // ---- v0.16/v0.17 CdmRules: CDM onDeviceAppeared trigger / jitter / catch-up / motion gate / backoff pause / scan recovery ----
        final long M = A - 1000L; // recent motion 1 s before A
        check("cdm mac match (case-insensitive)", CdmRules.macMatches("TEST-MAC-01234567", "test-mac-01234567"));
        check("cdm mac mismatch", !CdmRules.macMatches("TEST-MAC-01234567", "TEST-MAC-01234568"));
        check("cdm mac auto empty", !CdmRules.macMatches("", "TEST-MAC-01234567"));
        check("cdm mac event short", !CdmRules.macMatches("TEST-MAC-01234567", "AA:BB"));
        // appearedAction(enabled, bootReady, btOn, macOk, interactive, authed, stateArmed, stateCooldown, paused,
        //                now, lastTriggerAt, backoffUntil, suppressUntil, lastMotionAt)
        eq("cdm armed screen-off + recent motion -> trigger",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_TRIGGER);
        eq("cdm screen on -> none",
                CdmRules.appearedAction(true, true, true, true, true, false, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm disabled -> none",
                CdmRules.appearedAction(false, true, true, true, false, false, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm bt off -> none",
                CdmRules.appearedAction(true, true, false, true, false, false, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm boot not ready -> none",
                CdmRules.appearedAction(true, false, true, true, false, false, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm already authed -> none",
                CdmRules.appearedAction(true, true, true, true, false, true, true, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm idle/watch/near not armed -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, false, false, false, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm cooldown -> pending",
                CdmRules.appearedAction(true, true, true, true, false, false, false, true, false, A, 0L, 0L, 0L, M), CdmRules.ACT_PENDING);
        eq("cdm backoff active -> pending",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, A + 1L, 0L, M), CdmRules.ACT_PENDING);
        eq("cdm suppress window -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, 0L, A + 1L, M), CdmRules.ACT_NONE);
        eq("cdm dedup <3000ms -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, A - 2999L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm dedup at 3000ms -> trigger",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, A - 3000L, 0L, 0L, M), CdmRules.ACT_TRIGGER);
        eq("cdm suppress wins over cooldown pending",
                CdmRules.appearedAction(true, true, true, true, false, false, false, true, false, A, 0L, 0L, A + 1L, M), CdmRules.ACT_NONE);
        // v0.17.0 B: motion gate
        eq("cdm no motion ever -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, 0L, 0L, 0L), CdmRules.ACT_NONE);
        eq("cdm motion stale boundary (120001ms) -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, 0L, 0L, A - 120001L), CdmRules.ACT_NONE);
        eq("cdm motion fresh boundary (120000ms) -> trigger",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, false, A, 0L, 0L, 0L, A - 120000L), CdmRules.ACT_TRIGGER);
        check("cdm motionFresh 120000 true", CdmRules.motionFresh(A - 120000L, A));
        check("cdm motionFresh 120001 false", !CdmRules.motionFresh(A - 120001L, A));
        check("cdm motionFresh zero false", !CdmRules.motionFresh(0L, A));
        // v0.17.0 A: paused after consecutive CDM failures
        eq("cdm paused -> none",
                CdmRules.appearedAction(true, true, true, true, false, false, true, false, true, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm paused wins over cooldown pending",
                CdmRules.appearedAction(true, true, true, true, false, false, false, true, true, A, 0L, 0L, 0L, M), CdmRules.ACT_NONE);
        eq("cdm MAX_CONSECUTIVE_FAIL", CdmRules.MAX_CONSECUTIVE_FAIL, 2);
        eq("cdm MOTION_GATE_MS", CdmRules.MOTION_GATE_MS, 120000L);
        // retryDue(pending, enabled, interactive, macUsable, stateArmed, paused, now, backoffUntil, lastAppearedAt, lastMotionAt)
        check("cdm retry due at backoff expiry",
                CdmRules.retryDue(true, true, false, true, true, false, A + 30000L, A + 30000L, A, A + 29000L));
        check("cdm retry blocked during backoff",
                !CdmRules.retryDue(true, true, false, true, true, false, A + 29999L, A + 30000L, A, A + 29000L));
        check("cdm retry ttl edge ok",
                CdmRules.retryDue(true, true, false, true, true, false, A + 120000L, 0L, A, A + 119000L));
        check("cdm retry ttl expired",
                !CdmRules.retryDue(true, true, false, true, true, false, A + 120001L, 0L, A, A + 119001L));
        check("cdm retry not pending",
                !CdmRules.retryDue(false, true, false, true, true, false, A, 0L, A, M));
        check("cdm retry screen on",
                !CdmRules.retryDue(true, true, true, true, true, false, A, 0L, A, M));
        check("cdm retry not armed",
                !CdmRules.retryDue(true, true, false, true, false, false, A, 0L, A, M));
        check("cdm retry disabled",
                !CdmRules.retryDue(true, false, false, true, true, false, A, 0L, A, M));
        check("cdm retry paused",
                !CdmRules.retryDue(true, true, false, true, true, true, A, 0L, A, M));
        check("cdm retry motion stale",
                !CdmRules.retryDue(true, true, false, true, true, false, A, 0L, A, A - 120001L));
        check("cdm retry motion zero",
                !CdmRules.retryDue(true, true, false, true, true, false, A, 0L, A, 0L));
        check("cdm pending expired edge", !CdmRules.pendingExpired(true, A + 120000L, A));
        check("cdm pending expired", CdmRules.pendingExpired(true, A + 120001L, A));
        eq("cdm connect rssi placeholder", CdmRules.CONNECT_RSSI, -86);
        // v0.17.0 optional scan recovery (MOD ScanRecoveryPolicy)
        final long S = 500000L;
        eq("scan recovery SCAN_RECOVERY_AGE_MS", CdmRules.SCAN_RECOVERY_AGE_MS, 300000L);
        check("scan recovery due at 300000ms",
                CdmRules.scanRecoveryDue(true, true, true, false, true, S, S + 300000L));
        check("scan recovery not due 299999ms",
                !CdmRules.scanRecoveryDue(true, true, true, false, true, S, S + 299999L));
        check("scan recovery screen off",
                !CdmRules.scanRecoveryDue(true, true, true, false, false, S, S + 300000L));
        check("scan recovery connected",
                !CdmRules.scanRecoveryDue(true, true, true, true, true, S, S + 300000L));
        check("scan recovery not armed",
                !CdmRules.scanRecoveryDue(true, true, false, false, true, S, S + 300000L));
        check("scan recovery disabled",
                !CdmRules.scanRecoveryDue(false, true, true, false, true, S, S + 300000L));
        check("scan recovery not scanning",
                !CdmRules.scanRecoveryDue(true, false, true, false, true, S, S + 300000L));
        check("scan recovery no start ts",
                !CdmRules.scanRecoveryDue(true, true, true, false, true, 0L, S + 300000L));

        // ---- v0.18.0 CdmRules.motionCatchUpDue (motion becomes fresh after an appeared was ignored) ----
        // motionCatchUpDue(enabled, bootReady, btOn, macUsable, interactive, authed, stateArmed, paused,
        //                  now, lastTriggerAt, backoffUntil, suppressUntil, lastAppearedAt)
        check("motion catch-up due (appeared 28s ago, ignored for no motion)",
                CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A + 28000L, 0L, 0L, 0L, A));
        check("motion catch-up ttl edge ok",
                CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A + 120000L, 0L, 0L, 0L, A));
        check("motion catch-up ttl expired",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A + 120001L, 0L, 0L, 0L, A));
        check("motion catch-up screen on",
                !CdmRules.motionCatchUpDue(true, true, true, true, true, false, true, false, A, 0L, 0L, 0L, A - 1000L));
        check("motion catch-up disabled",
                !CdmRules.motionCatchUpDue(false, true, true, true, false, false, true, false, A, 0L, 0L, 0L, A - 1000L));
        check("motion catch-up authed",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, true, true, false, A, 0L, 0L, 0L, A - 1000L));
        check("motion catch-up not armed",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, false, false, A, 0L, 0L, 0L, A - 1000L));
        check("motion catch-up paused",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, true, A, 0L, 0L, 0L, A - 1000L));
        check("motion catch-up backoff active",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A, 0L, A + 1L, 0L, A - 1000L));
        check("motion catch-up no appeared ever",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A, 0L, 0L, 0L, 0L));
        check("motion catch-up appeared during suppress not eligible",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A, 0L, 0L, A + 30000L, A + 5000L));
        check("motion catch-up appeared after suppress eligible",
                CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A + 40000L, 0L, 0L, A + 30000L, A + 31000L));
        check("motion catch-up dedup 3s",
                !CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A, A - 2999L, 0L, 0L, A - 1000L));
        check("motion catch-up dedup at 3s",
                CdmRules.motionCatchUpDue(true, true, true, true, false, false, true, false, A, A - 3000L, 0L, 0L, A - 1000L));

        // ---- v0.18.0/v0.19.0 lock strategy (reviewer 07:00): max 2 x 9002 (3 s timeout, 1 s gap) + VERIFY_LOCK query ----
        eq("LOCK_TIMEOUT_MS 3000", Thresholds.LOCK_TIMEOUT_MS, 3000L);
        eq("LOCK_RETRY_INTERVAL_MS 1000", Thresholds.LOCK_RETRY_INTERVAL_MS, 1000L);
        eq("LOCK_MAX_ATTEMPTS 2", Thresholds.LOCK_MAX_ATTEMPTS, 2);
        eq("LOCKSTATE_TIMEOUT_MS 3000", Thresholds.LOCKSTATE_TIMEOUT_MS, 3000L);
        check("lock attempts not exhausted at 0", !LockRules.lockAttemptsExhausted(0));
        check("lock attempts not exhausted at 1", !LockRules.lockAttemptsExhausted(1));
        check("lock attempts exhausted at 2", LockRules.lockAttemptsExhausted(2));
        check("lock attempts exhausted at 3", LockRules.lockAttemptsExhausted(3));
        eq("lock next retry at +1000", LockRules.nextLockRetryAt(A), A + 1000L);
        check("lock late result=1 pending -> success", LockRules.lockResultIsSuccess(true, true, 1, 1));
        check("lock late result=1 flow active no pending -> success", LockRules.lockResultIsSuccess(false, true, 1, 1));
        check("lock late result=1 attempts>0 legacy -> success", LockRules.lockResultIsSuccess(false, false, 2, 1));
        check("lock late result=1 during verify (attempts=2) -> success", LockRules.lockResultIsSuccess(false, true, 2, 1));
        check("lock result=1 no flow no attempts -> not success", !LockRules.lockResultIsSuccess(false, false, 0, 1));
        check("lock result=2 is not success", !LockRules.lockResultIsSuccess(true, true, 1, 2));
        eq("lock verify lock=2 -> LOCKED", LockRules.lockVerifyOutcome(2), LockRules.VERIFY_LOCKED);
        eq("lock verify lock=1 -> UNLOCKED", LockRules.lockVerifyOutcome(1), LockRules.VERIFY_UNLOCKED);
        eq("lock verify lock=0 -> UNKNOWN", LockRules.lockVerifyOutcome(0), LockRules.VERIFY_UNKNOWN);
        eq("lock verify lock=-1 (timeout) -> UNKNOWN", LockRules.lockVerifyOutcome(-1), LockRules.VERIFY_UNKNOWN);
        eq("lock verify lock=3 -> UNKNOWN", LockRules.lockVerifyOutcome(3), LockRules.VERIFY_UNKNOWN);

        // ---- v0.20.0: command failReason / lock skip / doorStates / unlock fallback / notification texts ----
        eqs("fr normalize null result=1", LockRules.normalizeFailReason(null, 1), LockRules.FR_OK);
        eqs("fr normalize null result=66", LockRules.normalizeFailReason(null, 66), LockRules.FR_CONFLICT);
        eqs("fr normalize null result=65", LockRules.normalizeFailReason(null, 65), LockRules.FR_OPT_FAIL);
        eqs("fr normalize null result=9", LockRules.normalizeFailReason(null, 9), LockRules.FR_FAIL);
        eqs("fr normalize reported kept", LockRules.normalizeFailReason("gear_not_off", 9), LockRules.FR_GEAR_NOT_OFF);
        check("lock skip second on gear_not_off", LockRules.lockSkipSecondAttempt("gear_not_off"));
        check("lock skip second on conflict", LockRules.lockSkipSecondAttempt("conflict"));
        check("lock does not skip on opt_fail", !LockRules.lockSkipSecondAttempt("opt_fail"));
        check("lock does not skip on fail", !LockRules.lockSkipSecondAttempt("fail"));
        check("lock does not skip on timeout/null", !LockRules.lockSkipSecondAttempt(null));
        check("door states -1 unknown -> no warning", !LockRules.doorOpenWarning(-1));
        check("door states 0 -> no warning", !LockRules.doorOpenWarning(0));
        check("door states 0x40 only high bits -> no warning (&0x3F=0)", !LockRules.doorOpenWarning(0x40));
        check("door states 1 -> warning", LockRules.doorOpenWarning(1));
        check("door states 0x3F -> warning", LockRules.doorOpenWarning(0x3F));
        check("door states 0x41 -> warning (&0x3F=1)", LockRules.doorOpenWarning(0x41));
        check("lock ok + doorStates!=0 still success", LockRules.lockResultIsSuccess(true, true, 1, 1));
        eqs("lock unconfirmed default still unlocked", LockRules.lockUnconfirmedText(null, true), "上锁未确认：车锁仍未锁上");
        eqs("lock unconfirmed gear still unlocked", LockRules.lockUnconfirmedText("gear_not_off", true), "上锁失败：电源挡位未关闭");
        eqs("lock unconfirmed conflict still unlocked", LockRules.lockUnconfirmedText("conflict", true), "上锁失败：蓝牙控制冲突");
        eqs("lock unconfirmed default timeout", LockRules.lockUnconfirmedText(null, false), "上锁未确认（未收到回执，请手动确认）");
        eqs("lock unconfirmed gear timeout", LockRules.lockUnconfirmedText("gear_not_off", false), "上锁失败：电源挡位未关闭（未收到回执，请手动确认）");
        eqs("lock unconfirmed conflict timeout", LockRules.lockUnconfirmedText("conflict", false), "上锁失败：蓝牙控制冲突（未收到回执，请手动确认）");
        eqs("unlock fail text conflict", LockRules.unlockFailText("conflict", 66), "解锁失败：蓝牙控制冲突");
        eqs("unlock fail text gear", LockRules.unlockFailText("gear_not_off", 99), "解锁失败：电源挡位未关闭");
        eqs("unlock fail text opt_fail", LockRules.unlockFailText("opt_fail", 65), "解锁失败(result=65)");
        check("unlock retry opt_fail retry0 allowed", LockRules.unlockRetryAllowed("opt_fail", 0));
        check("unlock retry opt_fail retry1 not allowed", !LockRules.unlockRetryAllowed("opt_fail", 1));
        check("unlock retry conflict not allowed", !LockRules.unlockRetryAllowed("conflict", 0));
        check("unlock retry gear not allowed", !LockRules.unlockRetryAllowed("gear_not_off", 0));
        check("unlock retry fail not allowed", !LockRules.unlockRetryAllowed("fail", 0));

        // ================= v0.21.0 (D1-D5/D8/D10/D11) =================
        // ---- D1 FactRules ----
        eq("FK_UNKNOWN", FactRules.FK_UNKNOWN, 0);
        eq("FK_IN_USE", FactRules.FK_IN_USE, 1);
        eq("FK_LEFT_OBSERVED", FactRules.FK_LEFT_OBSERVED, 2);
        eqs("FK name unknown", FactRules.name(FactRules.FK_UNKNOWN), "UNKNOWN");
        eqs("FK name in use", FactRules.name(FactRules.FK_IN_USE), "IN_USE");
        eqs("FK name left", FactRules.name(FactRules.FK_LEFT_OBSERVED), "LEFT_OBSERVED");
        eq("old prefs without rt_fk -> UNKNOWN", FactRules.restore(0, false), FactRules.FK_UNKNOWN);
        eq("restore IN_USE", FactRules.restore(FactRules.FK_IN_USE, true), FactRules.FK_IN_USE);
        eq("restore LEFT", FactRules.restore(FactRules.FK_LEFT_OBSERVED, true), FactRules.FK_LEFT_OBSERVED);
        eq("restore invalid -> UNKNOWN", FactRules.restore(9, true), FactRules.FK_UNKNOWN);
        check("IN_USE cannot approach", !FactRules.canApproach(FactRules.FK_IN_USE));
        check("UNKNOWN can approach (guarded)", FactRules.canApproach(FactRules.FK_UNKNOWN));
        check("LEFT can approach", FactRules.canApproach(FactRules.FK_LEFT_OBSERVED));
        check("armed derived == canApproach", FactRules.armedDerived(FactRules.FK_IN_USE) == FactRules.canApproach(FactRules.FK_IN_USE));
        check("03:22 C IDLE never armed (LEFT fk, not active)", !FactRules.armedInState(FactRules.FK_LEFT_OBSERVED, false));
        check("03:22 C IDLE never armed (UNKNOWN fk, not active)", !FactRules.armedInState(FactRules.FK_UNKNOWN, false));
        check("03:22 C ARMED state + LEFT fk -> armed", FactRules.armedInState(FactRules.FK_LEFT_OBSERVED, true));
        check("03:22 C ARMED state + IN_USE fk -> not armed", !FactRules.armedInState(FactRules.FK_IN_USE, true));
        eq("unlock ack -> IN_USE", FactRules.onUnlockAck(FactRules.FK_LEFT_OBSERVED), FactRules.FK_IN_USE);
        eq("left observed -> LEFT", FactRules.onLeftObserved(FactRules.FK_IN_USE), FactRules.FK_LEFT_OBSERVED);
        eq("enable -> UNKNOWN", FactRules.onEnable(), FactRules.FK_UNKNOWN);
        check("lock event never changes fact", !FactRules.lockEventChangesFact());

        // ---- D4 ApproachRules (anchors U=-72 / L=-80: GATE=-82, PULL=-89) ----
        Thresholds ta = Thresholds.of(-72, -80);
        eq("ta CONNECT_GATE", ta.connectGate, -82);
        ApproachRules ar = new ApproachRules();
        check("approach starts no far", !ar.isFarSeen());
        eq("2118 single -74 no confirm (candidate only)", ar.onPiSample(-74, ta), ApproachRules.ACT_CANDIDATE);
        eq("2118 second -74 blocked no far", ar.onPiSample(-74, ta), ApproachRules.ACT_BLOCKED_NO_FAR);
        check("far not seen", !ar.isFarSeen());
        eq("weak -85 marks far (candidate band, not confirm)", ar.onPiSample(-85, ta), ApproachRules.ACT_CANDIDATE);
        check("far seen after weak", ar.isFarSeen());
        eq("after far one strong candidate", ar.onPiSample(-78, ta), ApproachRules.ACT_CANDIDATE);
        eq("after far two strong confirm", ar.onPiSample(-76, ta), ApproachRules.ACT_CONFIRM);
        // strong then drop below gate resets streak (still candidate if >= PULL_ABS, never confirm)
        ApproachRules ar2 = new ApproachRules();
        ar2.noteFar();
        eq("ar2 strong 1", ar2.onPiSample(-80, ta), ApproachRules.ACT_CANDIDATE);
        check("ar2 below gate not confirm", ar2.onPiSample(-83, ta) != ApproachRules.ACT_CONFIRM);
        eq("ar2 strong again 1", ar2.onPiSample(-80, ta), ApproachRules.ACT_CANDIDATE);
        eq("ar2 strong 2 confirm", ar2.onPiSample(-79, ta), ApproachRules.ACT_CONFIRM);
        ApproachRules ar3 = new ApproachRules();
        ar3.onLinkSample(-85, ta);
        check("link weak sample marks far", ar3.isFarSeen());
        ApproachRules ar4 = new ApproachRules();
        ar4.onLinkSample(-75, ta);
        check("link strong sample does not mark far", !ar4.isFarSeen());
        ar4.reset();
        check("approach reset clears far", !ar4.isFarSeen());

        // ---- D3 LeftRules (v0.21.3 B: weak = absolute line only; dropDb/baseline/dropRef removed) ----
        Thresholds tb = Thresholds.of(-70, -78);
        long now0 = 5000000L;
        // R-1: weak path requires step-type motion AFTER unlock ack; quiet 20 s; dwell 5 s kept.
        eq("QUIET_AFTER_USE_MS is 20s", LeftRules.QUIET_AFTER_USE_MS, 20000L);
        eq("WEAK_MIN_DWELL_MS is 5s", LeftRules.WEAK_MIN_DWELL_MS, 5000L);
        check("weak left (abs line): med -85 <= LOCK_FIRE -80, weak3, stepsAfterAck, dwell, quiet -> true",
                LeftRules.weakLeftAllowed(3, -85, now0 - 8000, now0, true, now0 - 20000, ta));
        check("weak left: med above LOCK_FIRE (-79 > -80) -> false",
                !LeftRules.weakLeftAllowed(3, -79, now0 - 8000, now0, true, now0 - 20000, ta));
        check("weak left: tb LOCK_FIRE -78 -> med -79 counts as weak (absolute line uses LOCK_FIRE)",
                LeftRules.weakLeftAllowed(3, -79, now0 - 8000, now0, true, now0 - 20000, tb));
        check("weak left: weak streak 2 -> false",
                !LeftRules.weakLeftAllowed(2, -85, now0 - 8000, now0, true, now0 - 20000, ta));
        check("weak left: no steps-after-ack (sig-motion / approach steps only) -> false",
                !LeftRules.weakLeftAllowed(3, -85, now0 - 8000, now0, false, now0 - 20000, ta));
        check("weak left: dwell < 5s -> false",
                !LeftRules.weakLeftAllowed(3, -85, now0 - 4000, now0, true, now0 - 20000, ta));
        check("weak left: inside quiet window -> false",
                !LeftRules.weakLeftAllowed(3, -85, now0 - 8000, now0, true, now0 + 1000, ta));
        check("weak left: med -127 placeholder -> false",
                !LeftRules.weakLeftAllowed(3, -127, now0 - 8000, now0, true, now0 - 20000, ta));
        eq("quietUntil uses max(unlock, auth)+20s",
                LeftRules.quietUntil(now0 - 100000, now0 - 30000), now0 - 30000 + 20000L);
        // steps-after-ack helper
        long ackRef = 1000000L;
        check("steps after ack fresh -> true", LeftRules.stepsMotionAfterAck(ackRef + 8500, ackRef, ackRef + 20500));
        check("steps before ack (approach) -> false", !LeftRules.stepsMotionAfterAck(ackRef - 500, ackRef, ackRef + 20500));
        check("steps after ack but stale >120s -> false", !LeftRules.stepsMotionAfterAck(ackRef + 1000, ackRef, ackRef + 125000));
        check("steps with no ack ref -> false", !LeftRules.stepsMotionAfterAck(ackRef + 1000, 0, ackRef + 20500));
        // ---- review 03:45: disconnect grace, steps vs sig motion, absence >=5min/non-restart ----
        check("disconnect relink ok -> not LEFT", !LeftRules.disconnectLeft(true, true, 30000, 15000, true, true, false, false, 0, now0));
        check("disconnect within grace -> not LEFT", !LeftRules.disconnectLeft(true, false, 10000, 15000, true, true, true, false, 0, now0));
        check("disconnect after grace weakBefore -> LEFT", LeftRules.disconnectLeft(true, false, 15000, 15000, false, false, true, false, 0, now0));
        check("disconnect after grace steps motion -> LEFT", LeftRules.disconnectLeft(true, false, 15000, 15000, true, true, false, false, 0, now0));
        check("disconnect after grace sig-motion only (driving) -> NOT LEFT", !LeftRules.disconnectLeft(true, false, 15000, 15000, true, false, false, false, 0, now0));
        check("disconnect speedBlocks -> NOT LEFT", !LeftRules.disconnectLeft(true, false, 15000, 15000, true, true, true, true, 0, now0));
        // R-2: shared quiet on the disconnect path (elevator right after unlock)
        check("R-2 disconnect after grace but inside quiet -> NOT LEFT",
                !LeftRules.disconnectLeft(true, false, 15000, 15000, false, false, true, false, now0 + 5000, now0));
        check("R-2 disconnect after grace and quiet passed -> LEFT",
                LeftRules.disconnectLeft(true, false, 15000, 15000, false, false, true, false, now0 - 5000, now0));
        check("restart grace 30s: 20s not LEFT", !LeftRules.disconnectLeft(true, false, 20000, LeftRules.RESTART_GRACE_MS, true, true, false, false, 0, now0));
        check("restart grace 30s: 30s steps motion -> LEFT", LeftRules.disconnectLeft(true, false, 30000, LeftRules.RESTART_GRACE_MS, true, true, false, false, 0, now0));
        check("absence 60s -> NOT LEFT", !LeftRules.absenceLeft(true, false, 61000, true, true, false));
        check("absence 300s + steps motion + presence -> LEFT", LeftRules.absenceLeft(true, false, 300000, true, true, false));
        check("absence 300s + sig-motion only -> NOT LEFT (review 03:59)", !LeftRules.absenceLeft(true, false, 300000, false, true, false));
        check("absence 300s restart -> NOT LEFT", !LeftRules.absenceLeft(true, false, 300000, true, true, true));
        check("absence without presence -> not left", !LeftRules.absenceLeft(true, false, 300000, true, false, false));
        check("absence connected -> not left", !LeftRules.absenceLeft(true, true, 300000, true, true, false));
        // review 03:59: speed veto requires a fresh snapshot (<=10s)
        CarCondition sc = new CarCondition();
        sc.speedKmh = 5f; sc.at = now0;
        check("speed veto fresh snapshot true", sc.speedVeto(now0 + 5000, 10000L));
        check("speed veto stale snapshot false", !sc.speedVeto(now0 + 11000, 10000L));
        // CDM failure backoff schedule & paused probe (home white-launch mitigation)
        eq("CDM backoff f1", CdmRules.backoffMs(1), 30000);
        eq("CDM backoff f2", CdmRules.backoffMs(2), 60000);
        eq("CDM backoff f3", CdmRules.backoffMs(3), 120000);
        eq("CDM backoff f4", CdmRules.backoffMs(4), 240000);
        eq("CDM backoff f5", CdmRules.backoffMs(5), 300000);
        eq("CDM backoff f6 cap 10min", CdmRules.backoffMs(6), 600000);
        eq("CDM backoff cap", CdmRules.backoffMs(99), CdmRules.BACKOFF_MAX_MS);
        check("paused probe not due <3min", !CdmRules.pausedProbeDue(true, now0 - 179000, now0 - 1000, now0));
        check("paused probe due >=3min and backoff passed", CdmRules.pausedProbeDue(true, now0 - 180000, now0 - 1000, now0));
        check("paused probe blocked by backoff", !CdmRules.pausedProbeDue(true, now0 - 200000, now0 + 5000, now0));
        check("not paused probe false", !CdmRules.pausedProbeDue(false, now0 - 200000, 0, now0));
        // bounded lock retry (a) & new LEFT cycle (b)
        check("retry lock allowed", LeftRules.retryLeftLockAllowed(true, true, false, true, 1, now0 - 61000, now0));
        check("retry lock cooldown <60s", !LeftRules.retryLeftLockAllowed(true, true, false, true, 1, now0 - 59000, now0));
        check("retry lock used", !LeftRules.retryLeftLockAllowed(true, true, true, true, 1, now0 - 61000, now0));
        check("retry lock lock!=1", !LeftRules.retryLeftLockAllowed(true, true, false, true, 2, now0 - 61000, now0));
        check("retry lock no link", !LeftRules.retryLeftLockAllowed(true, true, false, false, 1, now0 - 61000, now0));
        check("new LEFT cycle blocked <5min", !LeftRules.newLeftCycleAllowed(true, now0 - 299000, now0, false));
        check("new LEFT cycle allowed >=5min", LeftRules.newLeftCycleAllowed(true, now0 - 300000, now0, false));
        check("new LEFT cycle blocked while flow active", !LeftRules.newLeftCycleAllowed(true, now0 - 400000, now0, true));
        check("new LEFT cycle first time", LeftRules.newLeftCycleAllowed(false, 0, now0, false));
        // review 03:45 (二.6): UNKNOWN + in-car manual lock -> FK unchanged + approach reset -> no unlock
        ApproachRules man = new ApproachRules();
        man.reset();
        eq("manual lock UNKNOWN + approach reset -> veto no trajectory",
                UnlockRules.decide(FactRules.canApproach(FactRules.FK_UNKNOWN), man.isFarSeen(), true, 2, false, false, false),
                UnlockRules.ACT_VETO_NO_TRAJECTORY);

        // ---- D4 UnlockRules ----
        eq("unlock ok", UnlockRules.decide(true, true, true, 2, false, false, false), UnlockRules.ACT_UNLOCK);
        eq("unlock veto IN_USE", UnlockRules.decide(false, true, true, 2, false, false, false), UnlockRules.ACT_VETO_NOT_APPROACH);
        eq("unlock veto no trajectory", UnlockRules.decide(true, false, true, 2, false, false, false), UnlockRules.ACT_VETO_NO_TRAJECTORY);
        eq("unlock wait snapshot", UnlockRules.decide(true, true, false, 2, false, false, false), UnlockRules.ACT_WAIT_SNAPSHOT);
        eq("unlock lock=1 -> already unlocked", UnlockRules.decide(true, true, true, 1, false, false, false), UnlockRules.ACT_ALREADY_UNLOCKED);
        eq("unlock lock unknown veto", UnlockRules.decide(true, true, true, 0, false, false, false), UnlockRules.ACT_VETO_LOCK_UNKNOWN);
        eq("unlock speed veto", UnlockRules.decide(true, true, true, 2, true, false, false), UnlockRules.ACT_VETO_SPEED);
        eq("unlock cooldown wait", UnlockRules.decide(true, true, true, 2, false, true, false), UnlockRules.ACT_WAIT_COOLDOWN);
        eq("unlock already issued", UnlockRules.decide(true, true, true, 2, false, false, true), UnlockRules.ACT_ALREADY_ISSUED);
        check("reason text non-empty", UnlockRules.reason(UnlockRules.ACT_VETO_SPEED).length() > 0);

        // ---- D8 CarCondition ----
        CarCondition cc = new CarCondition();
        check("car empty not powered", !cc.powered() && !cc.powerWarning() && !cc.speedBlocks());
        cc.powerGear = 3; cc.readyLight = 1; cc.carStatus = 2; cc.at = now0;
        check("powerGear=3 powered", cc.powered());
        check("powerGear=3 powerWarning", cc.powerWarning());
        check("car fresh", cc.fresh(now0 + 1000, 5000));
        check("car stale", !cc.fresh(now0 + 6000, 5000));
        cc.powerGear = 1; cc.readyLight = 0; cc.carStatus = 0;
        check("powerGear=1 not powered/no warning", !cc.powered() && !cc.powerWarning());
        cc.powerGear = -1; cc.readyLight = 1;
        check("unknown powerGear + readyLight>0 -> warning", cc.powerWarning());
        check("speed unknown passes", !CarCondition.speedBlocks(-1f));
        check("speed 2.0 passes", !CarCondition.speedBlocks(2.0f));
        check("speed 2.1 blocks", CarCondition.speedBlocks(2.1f));

        // ---- D10 LogRules ----
        check("detail keeps verbose", LogRules.keep(LogRules.LEVEL_DETAIL, 'I', "RSSI -80", true));
        check("daily drops verbose", !LogRules.keep(LogRules.LEVEL_DAILY, 'I', "RSSI -80", true));
        check("daily keeps i", LogRules.keep(LogRules.LEVEL_DAILY, 'I', "anything", false));
        check("compact drops plain i", !LogRules.keep(LogRules.LEVEL_COMPACT, 'I', "some plain info", false));
        check("compact keeps W", LogRules.keep(LogRules.LEVEL_COMPACT, 'W', "plain warning", false));
        check("compact keeps state arrow", LogRules.keep(LogRules.LEVEL_COMPACT, 'I', "-> ARMED (motion)", false));
        check("compact keeps UNLOCK", LogRules.keep(LogRules.LEVEL_COMPACT, 'I', "UNLOCK send (fast)", false));
        check("compact keeps LOCK alert", LogRules.keep(LogRules.LEVEL_COMPACT, 'I', "LOCK alert posted", false));
        eqs("level name daily -> 标准", LogRules.levelName(LogRules.LEVEL_DAILY), "标准");
        eqs("level name detail", LogRules.levelName(LogRules.LEVEL_DETAIL), "详细");
        eqs("level name compact", LogRules.levelName(LogRules.LEVEL_COMPACT), "精简");
        eq("clamp level", LogRules.clampLevel(99), LogRules.LEVEL_COMPACT);
        eq("default level is 标准/DAILY", LogRules.DEFAULT_LEVEL, LogRules.LEVEL_DAILY);

        // ---- D10 DiagRules ----
        String tMac = "c5" + ":7d" + ":0d" + ":eb" + ":d6" + ":f2";
        String tIp = "192" + ".168" + ".31" + ".202";
        String tIp2 = "10" + ".0" + ".0" + ".5";
        String macLine = "CDM onDeviceAppeared mac=" + tMac + " id=1";
        String red = DiagRules.redactMacs(macLine);
        check("redact mac hides full mac", !red.contains(tMac));
        check("redact mac keeps tail", red.endsWith("D6:F2 id=1") || red.contains("d6:f2"));
        eqs("redact ip", DiagRules.redactIps("host " + tIp + ":40417"), "host x.x.x.x:40417");
        eqs("sanitize both", DiagRules.sanitize(tIp2 + " " + tMac),
                "x.x.x.x " + DiagRules.maskMac(tMac));

        // ---- D11 anchor hard validation ----
        check("anchor (-70/-76) rejected (L > U-7)", Thresholds.anchorError(-70, -76) != null);
        check("anchor (-70/-78) valid", Thresholds.anchorError(-70, -78) == null);
        check("anchor (-70/-87) valid lower bound", Thresholds.anchorError(-70, -87) == null);
        check("anchor (-70/-88) rejected (L < U-17)", Thresholds.anchorError(-70, -88) != null);
        check("anchor (-105/-115) rejected range", Thresholds.anchorError(-105, -115) != null);
        check("valid range text U=-70 includes [-87, -77]", Thresholds.validLockRangeText(-70).contains("[-87, -77]"));
        check("derived text has CONNECT_GATE", Thresholds.derivedText(Thresholds.defaults()).contains("CONNECT_GATE=-85"));
        eq("usage keep days 7", UsageFormat.USAGE_KEEP_DAYS, 7);

        // ---- v0.21.0 replay of five 2026-12-26 evening scenes (pure model) ----
        // 21:18: unlocked at 21:02:38 -> FK IN_USE; silence/motion/timeout never re-arm;
        // single PI -74 cannot confirm (ApproachRules) and FK IN_USE vetoes.
        int fk2118 = FactRules.onUnlockAck(FactRules.FK_LEFT_OBSERVED);
        ApproachRules a2118 = new ApproachRules();
        int act2118 = a2118.onPiSample(-74, ta);
        check("replay 21:18 single -74 not confirm", act2118 != ApproachRules.ACT_CONFIRM);
        eq("replay 21:18 unlock vetoed by IN_USE",
                UnlockRules.decide(FactRules.canApproach(fk2118), a2118.isFarSeen(), true, 2, false, false, false),
                UnlockRules.ACT_VETO_NOT_APPROACH);
        // 21:58/22:03: unlock 22:00:23 -> IN_USE; 3 min timeout no longer changes FK;
        // real leave later: weak -85, same-link baseline -62, motion fresh -> LEFT -> lock flow.
        int fk2158 = FactRules.onUnlockAck(FactRules.FK_LEFT_OBSERVED);
        long unlock2200 = 86400L;
        long quiet = LeftRules.quietUntil(unlock2200, unlock2200);
        check("replay 21:58 in-car strong 3min not LEFT",
                !LeftRules.weakLeftAllowed(0, -68, 0, unlock2200 + 178000, false, quiet, ta));
        check("replay 21:58 leave weak abs + steps-after-ack -> LEFT",
                LeftRules.weakLeftAllowed(3, -85, unlock2200 + 190000, unlock2200 + 198000,
                        LeftRules.stepsMotionAfterAck(unlock2200 + 195000, unlock2200, unlock2200 + 198000), quiet, ta));
        eq("replay 21:58 FK still IN_USE after timeout", fk2158, FactRules.FK_IN_USE);
        eq("replay 21:58 LEFT observed -> LEFT_OBSERVED",
                FactRules.onLeftObserved(FactRules.FK_IN_USE), FactRules.FK_LEFT_OBSERVED);
        // 22:54: engine restarted with persisted FK IN_USE; silence re-arm removed; single -63 never confirms.
        int fk2254 = FactRules.restore(FactRules.FK_IN_USE, true);
        ApproachRules a2254 = new ApproachRules();
        int act2254 = a2254.onPiSample(-63, tb);
        check("replay 22:54 single -63 not confirm", act2254 != ApproachRules.ACT_CONFIRM);
        eq("replay 22:54 unlock vetoed by restored IN_USE",
                UnlockRules.decide(FactRules.canApproach(fk2254), a2254.isFarSeen(), true, 2, false, false, false),
                UnlockRules.ACT_VETO_NOT_APPROACH);
        // v0.21.3 re-read (guard_1226_1227.log): 23:21:39 previous session WATCH_LEFT 3-min timeout disconnect;
        // 23:22:32 CDM trigger (ARMED, no PI sample) -> 23:22:34 AUTH_OK -> RSSI -82..-91 ~2 min ->
        // 23:24:35 LAUNCHED release (hold 120s without unlock); never unlocked, LOCK stayed 2; the user was
        // OUTSIDE the car (eating, phone in hand), not in-car stable weak. So FK never became IN_USE and the
        // weak leave rule (only evaluated while FK == IN_USE) never applied -> "in-car stable weak" withdrawn,
        // DEBT-1 design basis gone.
        long t2322 = 90000L;
        int fk2322 = FactRules.restore(FactRules.FK_LEFT_OBSERVED, true);
        check("23:22 re-read: never unlocked -> FK not IN_USE (weak leave rule not applicable)",
                fk2322 != FactRules.FK_IN_USE && FactRules.canApproach(fk2322));
        eq("replay 23:22 lock=1 -> ALREADY_UNLOCKED (no 9001)",
                UnlockRules.decide(true, true, true, 1, false, false, false), UnlockRules.ACT_ALREADY_UNLOCKED);
        // ---- 03:22 addendum A/C: ARMED no-sample power idle (never changes fact/left) ----
        check("armed scan idle window 60-120 s", PowerRules.ARMED_NO_SAMPLE_IDLE_MS >= 60000L
                && PowerRules.ARMED_NO_SAMPLE_IDLE_MS <= 120000L);
        check("armed scan idle: 60s not yet -> false",
                !PowerRules.armedScanIdle(true, false, false, true, 60000L));
        check("armed scan idle: 90s scanning no session -> true",
                PowerRules.armedScanIdle(true, false, false, true, 90000L));
        check("armed scan idle: session alive -> false",
                !PowerRules.armedScanIdle(true, false, true, true, 100000L));
        check("armed scan idle: link active -> false",
                !PowerRules.armedScanIdle(true, true, false, true, 100000L));
        check("armed scan idle: not scanning -> false",
                !PowerRules.armedScanIdle(true, false, false, false, 100000L));
        check("armed scan idle: not ARMED -> false",
                !PowerRules.armedScanIdle(false, false, false, true, 100000L));
        // 03:22 C: fact/rules never let IDLE + single sample approve an unlock (armed only in ARMED/NEAR/LAUNCHED
        // states; Data C regression: 1046 snapshots scan=0/sess=0/no link with old armed=1 -> single -70 cannot confirm)
        ApproachRules aIdle = new ApproachRules();
        check("03:22 C single -70 from idle cannot confirm",
                aIdle.onPiSample(-70, tb) != ApproachRules.ACT_CONFIRM);
        check("03:22 C second -70 without far is BLOCKED",
                aIdle.onPiSample(-70, tb) == ApproachRules.ACT_BLOCKED_NO_FAR);
        // 03:22 B: CDM appeared is wake hint only; without eligible fact/trajectory no unlock
        eq("03:22 B CDM/unknown path still needs trajectory + lock=2",
                UnlockRules.decide(true, false, true, 2, false, false, false), UnlockRules.ACT_VETO_NO_TRAJECTORY);

        // 23:30: manual App lock (external 9002) doesn't alter fact; later real leave (link lost + motion) -> LEFT.
        check("replay 23:30 external lock doesn't change FK", !FactRules.lockEventChangesFact());
        check("replay 23:30 later leave link lost + motion -> LEFT",
                LeftRules.disconnectLeft(true, false, 20000, LeftRules.DISCONNECT_GRACE_MS, true, true, true, false, 0, t2322 + 305000));
        // D4 unknown bootstrap: no trajectory blocks; far + 2 strong confirms; power state not a gate.
        ApproachRules aUnk = new ApproachRules();
        check("replay UNKNOWN no trajectory veto",
                UnlockRules.decide(true, aUnk.isFarSeen(), true, 2, false, false, false) == UnlockRules.ACT_VETO_NO_TRAJECTORY);
        aUnk.onPiSample(-85, tb);
        aUnk.onPiSample(-78, tb);
        check("replay UNKNOWN far+2 strong confirms", aUnk.onPiSample(-76, tb) == ApproachRules.ACT_CONFIRM);
        eq("replay car powered+locked+trajectory still allowed (no power gate)",
                UnlockRules.decide(true, aUnk.isFarSeen(), true, 2, CarCondition.speedBlocks(-1f), false, false),
                UnlockRules.ACT_UNLOCK);

        // ---- v0.21.0 UI round (R-1/R-2/R-3/R-4/R-5): pure copy + root probe rules ----
        check("root id uid=0(root) -> root", RootRules.isRootId("uid=0(root) gid=0(root) groups=0(root) context=u:r:su:s0"));
        check("root id bare uid=0 -> root", RootRules.isRootId("uid=0"));
        check("root id uid=2000 -> not root", !RootRules.isRootId("uid=2000(shell) gid=2000(shell)"));
        check("root id uid=10 -> not root", !RootRules.isRootId("uid=10(foo)"));
        check("root id null/empty -> not root", !RootRules.isRootId(null) && !RootRules.isRootId("  "));
        eq("root probe no su binary", RootRules.fromProbe(false, false, 0, "uid=0(root)"), RootRules.NO);
        eq("root probe timeout", RootRules.fromProbe(true, true, 0, "uid=0(root)"), RootRules.NO);
        eq("root probe exit 0 uid=0", RootRules.fromProbe(true, false, 0, "uid=0(root) gid=0(root)"), RootRules.YES);
        eq("root probe exit 1", RootRules.fromProbe(true, false, 1, "uid=0(root)"), RootRules.NO);

        eqs("ui status disabled", UiText.friendlyStatus(false, false, UiText.UI_ST_IDLE, FactRules.FK_UNKNOWN, false), "未启用");
        eqs("ui status idle armed unknown -> 待命中",
                UiText.friendlyStatus(true, false, UiText.UI_ST_ARMED, FactRules.FK_UNKNOWN, false), "已启用 · 待命中");
        eqs("ui status in use -> 用车中",
                UiText.friendlyStatus(true, false, UiText.UI_ST_WATCH_LEFT, FactRules.FK_IN_USE, false), "已启用 · 用车中");
        eqs("ui status in use relink -> 正在重连",
                UiText.friendlyStatus(true, false, UiText.UI_ST_WATCH_LEFT, FactRules.FK_IN_USE, true), "已启用 · 用车中（正在重连）");
        eqs("ui status near -> 连接中",
                UiText.friendlyStatus(true, false, UiText.UI_ST_NEAR, FactRules.FK_LEFT_OBSERVED, false), "已启用 · 连接中");
        eqs("ui status idle left -> 已离开",
                UiText.friendlyStatus(true, false, UiText.UI_ST_IDLE, FactRules.FK_LEFT_OBSERVED, false), "已启用 · 已离开");
        eqs("ui status unsupported", UiText.friendlyStatus(true, true, UiText.UI_ST_ARMED, FactRules.FK_UNKNOWN, false),
                "已启用 · 当前设备不受支持");
        check("ui status has no internal keys", !UiText.friendlyStatus(true, false, UiText.UI_ST_WATCH_LEFT, FactRules.FK_IN_USE, false)
                .contains("fk=") && !UiText.friendlyStatus(true, false, UiText.UI_ST_NEAR, 0, false).contains("st="));

        eqs("root env yes", UiText.rootEnv(RootRules.YES, false), "运行环境：已检测到 root（冷启动 BYD App 可用）");
        check("root env no contains guidance", UiText.rootEnv(RootRules.NO, false).contains("未检测到 root")
                && UiText.rootEnv(RootRules.NO, false).contains("不要划掉/清理后台"));
        check("root env detecting", UiText.rootEnv(RootRules.UNKNOWN, true).contains("正在检测 root"));
        check("root env unknown", UiText.rootEnv(RootRules.UNKNOWN, false).contains("尚未检测"));

        eqs("cdm none", UiText.cdmState(UiText.CDM_NONE, null), "未关联");
        eqs("cdm ok name", UiText.cdmState(UiText.CDM_OK, "BYD Car"), "已关联（BYD Car）");
        eqs("cdm ok no name", UiText.cdmState(UiText.CDM_OK, " "), "已关联");
        eqs("cdm os", UiText.cdmState(UiText.CDM_OS, null), "需 Android 12 及以上系统");
        eqs("cdm unavailable", UiText.cdmState(UiText.CDM_UNAVAILABLE, null), "系统不支持设备关联");
        eqs("cdm full prefix", UiText.cdmFull(UiText.CDM_NONE, null), "车辆关联：未关联");
        eqs("perm line done", UiText.permLine(5, 5), "① 系统权限（5 项）：已完成 ✓");
        check("perm line incomplete", UiText.permLine(3, 5).contains("未完成（已授权 3/5）"));
        check("keepalive ok line", UiText.keepAliveLine(true, true).contains("可检测项通过 ✓"));
        check("keepalive battery missing", UiText.keepAliveLine(false, true).contains("省电策略未设为「无限制」")
                && !UiText.keepAliveLine(false, true).contains("通知权限未开启"));
        check("keepalive notif missing", UiText.keepAliveLine(true, false).contains("通知权限未开启"));
        check("keepalive both missing", UiText.keepAliveLine(false, false).contains("省电策略未设为「无限制」")
                && UiText.keepAliveLine(false, false).contains("通知权限未开启"));
        check("checklist title complete", UiText.checklistTitle(3, 3).contains("已完成"));
        check("checklist title pending", UiText.checklistTitle(1, 3).contains("还有 2 项未完成"));

        eqs("log title standard", UiText.logLevelTitle(LogRules.LEVEL_DAILY), "标准（推荐）");
        eqs("log title detail", UiText.logLevelTitle(LogRules.LEVEL_DETAIL), "详细");
        eqs("log title compact", UiText.logLevelTitle(LogRules.LEVEL_COMPACT), "精简");
        String d0 = UiText.logLevelDesc(LogRules.LEVEL_DETAIL);
        String d1 = UiText.logLevelDesc(LogRules.LEVEL_DAILY);
        String d2 = UiText.logLevelDesc(LogRules.LEVEL_COMPACT);
        check("log descs distinct", !d0.equals(d1) && !d1.equals(d2) && !d0.equals(d2));
        check("log detailed desc mentions samples", d0.contains("RSSI") && d0.contains("切回标准"));
        check("log toasts distinct", !UiText.logLevelToast(0).equals(UiText.logLevelToast(1))
                && !UiText.logLevelToast(1).equals(UiText.logLevelToast(2)));
        // R-7: short inline anchor errors (main UI; no derived values / math symbols / raw keys)
        String shortErr = UiText.anchorErrorShort(-70, -76);
        eqs("anchor short err (-70,-76)", shortErr,
                "上锁阈值应比解锁阈值低 7～17：当前解锁 -70，上锁应在 -87 到 -77 之间（未应用）");
        check("anchor short err (-70,-78) null", UiText.anchorErrorShort(-70, -78) == null);
        check("anchor short err (-70,-87) null", UiText.anchorErrorShort(-70, -87) == null);
        check("anchor short err (-70,-88)", UiText.anchorErrorShort(-70, -88) != null
                && UiText.anchorErrorShort(-70, -88).contains("应在 -87 到 -77 之间"));
        eqs("anchor short err out of range", UiText.anchorErrorShort(-105, -115), "两个值都需在 -100 到 -30 之间（未应用）");
        check("anchor short err no math symbols", shortErr != null && !shortErr.contains("∈") && !shortErr.contains("U-17")
                && !shortErr.contains("UNLOCK_FIRE") && !shortErr.contains("LOCK_FIRE"));
        String aerr = Thresholds.anchorError(-70, -76);
        check("anchor error user wording (no raw keys)", aerr != null && !aerr.contains("LOCK_FIRE")
                && !aerr.contains("UNLOCK_FIRE") && aerr.contains("上锁阈值 L"));

        // ---- R-8: root auto-probe cooldown, permission/keepalive hints, threshold direction, CDM unsupported note ----
        check("auto probe unknown allowed", RootRules.autoProbeAllowed(500000L, 0L, RootRules.UNKNOWN));
        check("auto probe NO never auto-retries", !RootRules.autoProbeAllowed(500000L, 1000L, RootRules.NO)
                && !RootRules.autoProbeAllowed(500000L, 0L, RootRules.NO));
        check("auto probe YES first time allowed", RootRules.autoProbeAllowed(500000L, 0L, RootRules.YES));
        check("auto probe YES within 30s skipped", !RootRules.autoProbeAllowed(500000L, 500000L - 29999L, RootRules.YES));
        check("auto probe YES at 30s allowed", RootRules.autoProbeAllowed(500000L, 500000L - 30000L, RootRules.YES));
        check("auto probe cooldown is 30s", RootRules.PROBE_COOLDOWN_MS == 30000L);
        check("keepalive hint mentions app settings + unrestricted",
                UiText.KEEP_ALIVE_HINT.contains("「应用设置」") && UiText.KEEP_ALIVE_HINT.contains("省电策略设为「无限制」")
                        && UiText.KEEP_ALIVE_HINT.contains("自启动"));
        check("keepalive line uses app settings for manual items", UiText.keepAliveLine(true, true).contains("「应用设置」"));
        check("cdm unsupported note allows enable but warns", UiText.CDM_UNSUPPORTED_NOTE.contains("仍可启用")
                && UiText.CDM_UNSUPPORTED_NOTE.contains("可能无法触发"));
        check("threshold hint unlock direction correct", UiText.HINT_UNLOCK.contains("越负") && UiText.HINT_UNLOCK.contains("越灵敏")
                && UiText.HINT_UNLOCK.contains("离车更远就解锁") && UiText.HINT_UNLOCK.contains("越接近 0"));
        check("threshold hint lock direction correct", UiText.HINT_LOCK.contains("越接近 0") && UiText.HINT_LOCK.contains("越早锁")
                && UiText.HINT_LOCK.contains("越负") && UiText.HINT_LOCK.contains("越晚锁"));
        check("threshold hint diff range 7-17", UiText.HINT_DIFF.contains("7～17") && UiText.HINT_DIFF.contains("差 15 也可以"));
        check("old wrong hint sentence removed", !UiText.HINT_UNLOCK.contains("数值越接近 0，触发越早/越灵敏"));

        // ---- R-8: root auto-probe cooldown, permission/keepalive hints, threshold direction, CDM unsupported note ----
        check("auto probe unknown allowed", RootRules.autoProbeAllowed(500000L, 0L, RootRules.UNKNOWN));
        check("auto probe NO never auto-retries", !RootRules.autoProbeAllowed(500000L, 1000L, RootRules.NO)
                && !RootRules.autoProbeAllowed(500000L, 0L, RootRules.NO));
        check("auto probe YES first time allowed", RootRules.autoProbeAllowed(500000L, 0L, RootRules.YES));
        check("auto probe YES within 30s skipped", !RootRules.autoProbeAllowed(500000L, 500000L - 29999L, RootRules.YES));
        check("auto probe YES at 30s allowed", RootRules.autoProbeAllowed(500000L, 500000L - 30000L, RootRules.YES));
        check("auto probe cooldown is 30s", RootRules.PROBE_COOLDOWN_MS == 30000L);
        check("keepalive hint mentions app settings + unrestricted",
                UiText.KEEP_ALIVE_HINT.contains("「应用设置」") && UiText.KEEP_ALIVE_HINT.contains("省电策略设为「无限制」")
                        && UiText.KEEP_ALIVE_HINT.contains("自启动"));
        check("keepalive line uses app settings for manual items", UiText.keepAliveLine(true, true).contains("「应用设置」"));
        check("cdm unsupported note allows enable but warns", UiText.CDM_UNSUPPORTED_NOTE.contains("仍可启用")
                && UiText.CDM_UNSUPPORTED_NOTE.contains("可能无法触发"));
        check("threshold hint unlock direction correct", UiText.HINT_UNLOCK.contains("越负") && UiText.HINT_UNLOCK.contains("越灵敏")
                && UiText.HINT_UNLOCK.contains("离车更远就解锁") && UiText.HINT_UNLOCK.contains("越接近 0"));
        check("threshold hint lock direction correct", UiText.HINT_LOCK.contains("越接近 0") && UiText.HINT_LOCK.contains("越早锁")
                && UiText.HINT_LOCK.contains("越负") && UiText.HINT_LOCK.contains("越晚锁"));
        check("threshold hint diff range 7-17", UiText.HINT_DIFF.contains("7～17") && UiText.HINT_DIFF.contains("差 15 也可以"));
        check("old wrong hint sentence removed", !UiText.HINT_UNLOCK.contains("数值越接近 0，触发越早/越灵敏"));

        // ---- v0.21.0 close-out (06:05): R-1/R-2 walk-away replay cases + R-5 unified root flow ----
        // 05:50 drive: unlock ack 05:50:28.47, baseline -73, weak from +13.5 s (-78 -> -84/-86),
        // steps +8.5 s after ack, link lost at +54.9 s. quiet 20 s -> judge at ~+20.0-20.5 s (05:50:49),
        // ~34 s BEFORE the link died -> 9002 can still be sent on the live link.
        long ack0550 = 1000000L;
        long quiet0550 = LeftRules.quietUntil(ack0550, ack0550);
        long steps0550 = ack0550 + 8500L;
        long weakSince0550 = ack0550 + 13500L;
        long tBeforeQuiet = ack0550 + 19800L; // 05:50:48.27 (quiet ends 05:50:48.47)
        long tJudge0550 = ack0550 + 20500L;   // 05:50:48.97 (weakStreak>=3, dwell 7 s)
        // v0.21.3 (B): absolute line only; judge time still gated by quiet 20 s (05:50:48.97)
        check("replay 05:50 before quiet (48.27) -> not yet LEFT",
                !LeftRules.weakLeftAllowed(3, -86, weakSince0550, tBeforeQuiet,
                        LeftRules.stepsMotionAfterAck(steps0550, ack0550, tBeforeQuiet), quiet0550, tb));
        check("replay 05:50 at 05:50:49 -> LEFT while link alive (34 s left)",
                LeftRules.weakLeftAllowed(3, -86, weakSince0550, tJudge0550,
                        LeftRules.stepsMotionAfterAck(steps0550, ack0550, tJudge0550), quiet0550, tb));
        check("replay 05:50 at 05:50:49 link still alive (lost +54.9s > +20.5s)", 54900L > 20500L);
        // 05:33 drive: unlock ack 05:33:06.56, weak from +13.5 s, steps +12.5 s after ack, link lost +40.2 s.
        // quiet 20 s -> judge ~+20.0 s (05:33:26.6), ~20 s before link loss.
        long ack0533 = 2000000L;
        long quiet0533 = LeftRules.quietUntil(ack0533, ack0533);
        long steps0533 = ack0533 + 12500L;
        long weakSince0533 = ack0533 + 13500L;
        long tBeforeQuiet0533 = ack0533 + 19800L;
        long tJudge0533 = ack0533 + 20600L; // 05:33:27.1
        // v0.21.3 (B): absolute line only; judge time still gated by quiet 20 s (05:33:27)
        check("replay 05:33 before quiet -> not yet LEFT",
                !LeftRules.weakLeftAllowed(3, -85, weakSince0533, tBeforeQuiet0533,
                        LeftRules.stepsMotionAfterAck(steps0533, ack0533, tBeforeQuiet0533), quiet0533, tb));
        check("replay 05:33 at 05:33:27 -> LEFT while link alive (20 s left)",
                LeftRules.weakLeftAllowed(3, -85, weakSince0533, tJudge0533,
                        LeftRules.stepsMotionAfterAck(steps0533, ack0533, tJudge0533), quiet0533, tb));
        // in-car after unlock: approach steps are still fresh but BEFORE the ack; pocket occlusion weak at -85
        // with drop 13 dB must NOT count as leave (no steps after unlock).
        long ackCar = 3000000L;
        check("R-1 in-car pocket occlusion after unlock (approach steps before ack) -> NOT LEFT",
                !LeftRules.weakLeftAllowed(5, -85, ackCar + 16000L, ackCar + 40000L,
                        LeftRules.stepsMotionAfterAck(ackCar - 5000L, ackCar, ackCar + 40000L),
                        LeftRules.quietUntil(ackCar, ackCar), tb));
        // R-5 root unified flow: any non-zero su exit = root unavailable (hint only)
        eq("R-5 su 0 -> YES", RootRules.fromSuCommand(0), RootRules.YES);
        eq("R-5 su 127 -> NO", RootRules.fromSuCommand(127), RootRules.NO);
        eq("R-5 su -3 timeout -> NO", RootRules.fromSuCommand(-3), RootRules.NO);
        eq("R-5 su -1 exec -> NO", RootRules.fromSuCommand(-1), RootRules.NO);
        eq("R-5 su 1 -> NO", RootRules.fromSuCommand(1), RootRules.NO);
        check("R-5 rootUnavailable 0 false", !RootRules.rootUnavailable(0));
        check("R-5 rootUnavailable non-zero true", RootRules.rootUnavailable(127) && RootRules.rootUnavailable(-3)
                && RootRules.rootUnavailable(-1) && RootRules.rootUnavailable(1));
        check("R-5 pidof root channel unavailable 127/-3/-1", RootRules.pidofRootUnavailable(127)
                && RootRules.pidofRootUnavailable(-3) && RootRules.pidofRootUnavailable(-1));
        check("R-5 pidof exit 1 = process not running (root fine), NOT no-root",
                !RootRules.pidofRootUnavailable(1) && !RootRules.pidofRootUnavailable(0));

        // ---- v0.21.0 blocking fix (06:25 drive): unlock snapshot refresh + stale CDM retrigger + hold extend ----
        // ① 06:25 replay: AUTH 06:25:51.805, LOCK(auto) 06:25:51.845, user arrives 06:26:17 (-61) / 06:26:19 (-59):
        //    snapshot is 27+ s stale -> WAIT_SNAPSHOT (was silent dead-wait) -> LOCKSTATE query #1 -> lock=2 reply
        //    refreshes snapshot -> next decide ACT_UNLOCK (9001); lock=1 reply -> ALREADY_UNLOCKED (IN_USE, no 9001).
        long auth0625 = 0L;
        long lockAuto0625 = 45L; // +45 ms
        long arrive0625 = 27500L; // 06:26:19.3 - 06:25:51.8
        boolean freshAtArrive = (arrive0625 - lockAuto0625) <= Thresholds.LOCK_FRESH_MS;
        check("06:25 snapshot at arrival is stale", !freshAtArrive);
        eq("06:25 stale snapshot -> WAIT_SNAPSHOT",
                UnlockRules.decide(true, true, freshAtArrive, 2, false, false, false), UnlockRules.ACT_WAIT_SNAPSHOT);
        check("06:25 snapshot action triggers query", UnlockRules.isSnapshotAction(UnlockRules.ACT_WAIT_SNAPSHOT));
        check("06:25 first LOCKSTATE query allowed", UnlockRules.snapshotQueryAllowed(arrive0625, 0L, 0));
        long snapReplyAt = arrive0625 + 150L; // +150 ms reply
        boolean freshAfterReply = (snapReplyAt - snapReplyAt) <= Thresholds.LOCK_FRESH_MS; // mLastLockAt = reply time
        eq("06:25 reply lock=2 + fresh -> UNLOCK (9001)",
                UnlockRules.decide(true, true, freshAfterReply, 2, false, false, false), UnlockRules.ACT_UNLOCK);
        eq("06:25 reply lock=1 + fresh -> ALREADY_UNLOCKED (IN_USE, no 9001)",
                UnlockRules.decide(true, true, freshAfterReply, 1, false, false, false), UnlockRules.ACT_ALREADY_UNLOCKED);
        // ② 05:33 / 05:50 fast paths: AUTH->near within 10 s (snapshotAge 4475 ms / 2052 ms) -> direct UNLOCK, no query
        eq("05:33 fast path snapshot fresh -> UNLOCK", UnlockRules.decide(true, true, 4475L <= Thresholds.LOCK_FRESH_MS, 2,
                false, false, false), UnlockRules.ACT_UNLOCK);
        eq("05:50 fast path snapshot fresh -> UNLOCK", UnlockRules.decide(true, true, 2052L <= Thresholds.LOCK_FRESH_MS, 2,
                false, false, false), UnlockRules.ACT_UNLOCK);
        check("fast path action is not a snapshot query", !UnlockRules.isSnapshotAction(UnlockRules.ACT_UNLOCK));
        // ③ query rate limit + cap (no infinite retry): 1.8 s interval, max 4 per approach/session
        long q0 = 100000L;
        check("query #1 allowed", UnlockRules.snapshotQueryAllowed(q0, 0L, 0));
        check("query within 1.8s blocked", !UnlockRules.snapshotQueryAllowed(q0 + 1799L, q0, 1));
        check("query at 1.8s allowed", UnlockRules.snapshotQueryAllowed(q0 + 1800L, q0, 1));
        eq("interval is 1800ms", UnlockRules.SNAP_QUERY_INTERVAL_MS, 1800L);
        eq("max queries 4", UnlockRules.SNAP_QUERY_MAX, 4);
        check("query cap reached -> blocked even after long wait", !UnlockRules.snapshotQueryAllowed(q0 + 999999L, q0, 4));
        check("query allowed at count 3", UnlockRules.snapshotQueryAllowed(q0 + 2000L, q0, 3));
        // already-issued wins over stale snapshot (no snapshot query loop after 9001 was sent)
        eq("already issued + stale snapshot -> ALREADY_ISSUED",
                UnlockRules.decide(true, true, false, 2, false, false, true), UnlockRules.ACT_ALREADY_ISSUED);
        // lock unknown with fresh snapshot -> ACT_VETO_LOCK_UNKNOWN also queries a snapshot
        eq("lock unknown -> snapshot action",
                UnlockRules.decide(true, true, true, 0, false, false, false), UnlockRules.ACT_VETO_LOCK_UNKNOWN);
        check("VETO_LOCK_UNKNOWN is snapshot action", UnlockRules.isSnapshotAction(UnlockRules.ACT_VETO_LOCK_UNKNOWN));
        // ④ hold extension rules (LAUNCHED 120 s not released while snapshot-blocked; max 2 x 60 s)
        check("hold extend allowed when blocked 5s ago", UnlockRules.holdExtendAllowed(1000000L, 995000L, 0));
        check("hold extend blocked when last block 20s ago", !UnlockRules.holdExtendAllowed(1000000L, 980000L, 0));
        check("hold extend blocked when no block recorded", !UnlockRules.holdExtendAllowed(1000000L, 0L, 0));
        check("hold extend blocked after 2 extends", !UnlockRules.holdExtendAllowed(1000000L, 999000L, 2));
        eq("hold extend 60s", UnlockRules.HOLD_EXTEND_MS, 60000L);
        // ⑤ stale CDM still present + motion after release/backoff -> one cooldown-gated retrigger
        long appearedAt = 100000L;
        long tStale = appearedAt + 157000L; // 06:28:23 vs appeared 06:25:46 = 157 s (> 120 s TTL)
        long motionAt = tStale - 5000L;
        check("stale CDM present + motion after release -> retrigger allowed",
                CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, tStale));
        check("fresh appeared (<=120s) not stale path",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, appearedAt + 100000L));
        check("stale CDM not present -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, false, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, tStale));
        check("stale CDM no motion -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, tStale - 200000L, appearedAt, tStale - 1000L, 0L, 0L, tStale));
        check("stale CDM backoff active -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale + 5000L, 0L, 0L, tStale));
        check("stale CDM in cooldown (<90s) -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, tStale - 89000L, tStale));
        check("stale CDM cooldown elapsed (>=90s) -> retrigger",
                CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, tStale - 90000L, tStale));
        check("stale CDM appeared before suppress window -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, appearedAt + 10000L, 0L, tStale));
        check("stale CDM not armed / paused / interactive -> no retrigger",
                !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, false, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, tStale)
                        && !CdmRules.staleMotionTriggerDue(true, true, true, true, false, false, true, true, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, tStale)
                        && !CdmRules.staleMotionTriggerDue(true, true, true, true, true, false, true, false, true, true,
                        appearedAt, motionAt, appearedAt, tStale - 1000L, 0L, 0L, tStale));

        // ---- v0.21.3 (B, DEBT-1 closed): weak leave = absolute line only + dwell + quiet + steps-after-ack ----
        // Live anchors during the 07:03-07:07 drive: U=-70 L=-77 -> LOCK_FIRE -77.
        Thresholds tvc = Thresholds.of(-70, -77);
        // 07:06 scene (mi13_guard_0706.log): AUTH 07:03:39.698, UNLOCK ack 07:03:49.577 -> IN_USE,
        // weak samples 07:06:17.359 (-78) .. 07:06:22.516 (-85 med), steps 07:06:14.651, link lost 07:06:45.302.
        // No baseline/drop: 3 frames <= LOCK_FIRE + med <= LOCK_FIRE + dwell 5 s + quiet 20 s + steps-after-ack
        // -> LEFT at 07:06:22.516 (dwell 5.16 s), 22.8 s before the link died -> 9002 can still be sent.
        long ack0706 = 100000L;
        long quiet0706 = LeftRules.quietUntil(ack0706, ack0706);
        long steps0706 = ack0706 + 145074L;   // 07:06:14.651 steps+10
        long w1 = ack0706 + 147782L;          // 07:06:17.359 rssi -78 med -74 (weak 1 -> weakSince)
        long w3 = ack0706 + 149852L;          // 07:06:19.429 rssi -77 med -78 (weak 3, dwell 2.07 s)
        long w4 = ack0706 + 150878L;          // 07:06:20.455 rssi -85 med -79 (weak 4, dwell 3.10 s)
        long w5 = ack0706 + 151915L;          // 07:06:21.492 rssi -88 med -85 (weak 5, dwell 4.13 s)
        long w6 = ack0706 + 152939L;          // 07:06:22.516 rssi -85 med -85 (weak 6, dwell 5.16 s) -> LEFT
        long lost0706 = ack0706 + 175725L;    // 07:06:45.302 link lost
        eq("07:06 judge-to-link-loss margin 22 s", (lost0706 - w6) / 1000L, 22L);
        check("07:06 before dwell end (19.429, med -78, 2.1 s) -> not yet",
                !LeftRules.weakLeftAllowed(3, -78, w1, w3,
                        LeftRules.stepsMotionAfterAck(steps0706, ack0706, w3), quiet0706, tvc));
        check("07:06 at 20.455 (med -79, 3.1 s) -> not yet",
                !LeftRules.weakLeftAllowed(4, -79, w1, w4,
                        LeftRules.stepsMotionAfterAck(steps0706, ack0706, w4), quiet0706, tvc));
        check("07:06 at 21.492 (med -85, 4.1 s) -> not yet",
                !LeftRules.weakLeftAllowed(5, -85, w1, w5,
                        LeftRules.stepsMotionAfterAck(steps0706, ack0706, w5), quiet0706, tvc));
        check("07:06 at 22.516 (med -85, dwell 5.2 s, quiet passed, steps 7.9 s after ack) -> LEFT",
                LeftRules.weakLeftAllowed(6, -85, w1, w6,
                        LeftRules.stepsMotionAfterAck(steps0706, ack0706, w6), quiet0706, tvc));
        check("07:06 dwell 5157 ms / steps age 7865 ms / quiet passed",
                w6 - w1 == 5157L && w6 - steps0706 == 7865L && w6 > quiet0706 && (w6 - ack0706) == 152939L);
        check("07:06 LEFT fires while link still alive (>= 22 s margin)", lost0706 - w6 >= 22000L);
        check("07:06 steps before ack only -> NOT LEFT (steps-after-ack guard)",
                !LeftRules.weakLeftAllowed(6, -85, w1, w6,
                        LeftRules.stepsMotionAfterAck(ack0706 - 5000L, ack0706, w6), quiet0706, tvc));
        // in-car 1-2 min on the same drive (07:03:49-07:06:14, med -44..-70, all > LOCK_FIRE -77):
        // no weak streak of 3 -> NOT LEFT even with a steps motion after ack inside 120 s
        check("07:03 in-car 1-2 min (med -68 > LOCK_FIRE -77) -> not LEFT",
                !LeftRules.weakLeftAllowed(1, -68, ack0706 + 60000L, ack0706 + 80000L,
                        LeftRules.stepsMotionAfterAck(ack0706 + 3000L, ack0706, ack0706 + 80000L), quiet0706, tvc));
        // accepted P1 (06:22): in-car pocket occlusion after unlock WITH steps after ack now judges LEFT
        check("v0.21.3 accepted P1: pocket weak (med -85) + steps-after-ack + dwell/quiet -> LEFT",
                LeftRules.weakLeftAllowed(3, -85, ack0706 + 30000L, ack0706 + 45000L,
                        LeftRules.stepsMotionAfterAck(ack0706 + 3000L, ack0706, ack0706 + 45000L), quiet0706, tvc));
        // 21:58 in-car: -62..-70 (med -68); live anchors LOCK_FIRE -77 -> never a weak frame -> NOT LEFT
        check("21:58 in-car not LEFT (med -68 > LOCK_FIRE -77, no weak streak)",
                !LeftRules.weakLeftAllowed(0, -68, 1000L, 40000L, true, 20000L, tvc));
        // 23:22 re-read: CDM far weak (-82..-91) + never unlocked -> FK not IN_USE -> weak leave rule
        // (evaluated only while FK == IN_USE) is not applied at all.
        int fk2322b = FactRules.restore(FactRules.FK_LEFT_OBSERVED, true);
        check("23:22 re-read: FK not IN_USE -> weak leave rule not applicable", fk2322b != FactRules.FK_IN_USE);
        // speed gate for LEFT lock flow (v0.21.3 B; our own rule, NOT from the MOD package: speed > 2 km/h does not lock; unknown passes)
        check("speed gate: LEFT flow + unknown speed -> allowed (send 9002)",
                LeftRules.leftLockSpeedAllowed(true, new CarCondition().speedVeto(now0, Thresholds.LOCK_FRESH_MS)));
        check("speed gate: LEFT flow + fresh speed 10 km/h -> skip 9002",
                !LeftRules.leftLockSpeedAllowed(true, carSpeed(now0, 10f).speedVeto(now0 + 2000L, Thresholds.LOCK_FRESH_MS)));
        check("speed gate: LEFT flow + stale speed 10 km/h -> allowed",
                LeftRules.leftLockSpeedAllowed(true, carSpeed(now0, 10f).speedVeto(now0 + Thresholds.LOCK_FRESH_MS + 1L, Thresholds.LOCK_FRESH_MS)));
        check("speed gate: manual lock flow + speed 10 km/h -> allowed (never blocked)",
                LeftRules.leftLockSpeedAllowed(false, carSpeed(now0, 10f).speedVeto(now0 + 1000L, Thresholds.LOCK_FRESH_MS)));
        check("speed gate: 2 km/h == limit -> not blocked", !carSpeed(now0, 2f).speedVeto(now0 + 1000L, Thresholds.LOCK_FRESH_MS));
        check("speed gate: 2.01 km/h > limit -> blocked", carSpeed(now0, 2.01f).speedVeto(now0 + 1000L, Thresholds.LOCK_FRESH_MS));

        // ---- v0.21.4: lock alert channel v2 (IMPORTANCE_HIGH) + first-screen unconfirmed-lock trace ----
        eqs("alert channel v2 id", AlertRules.CHANNEL, "proxguard_alert_v2");
        eqs("alert legacy channel id", AlertRules.LEGACY_CHANNEL, "proxguard_alert");
        check("alert channel is a NEW id (importance cannot change on an existing channel)",
                !AlertRules.CHANNEL.equals(AlertRules.LEGACY_CHANNEL));
        eq("alert notif id still 3", AlertRules.NOTIF_ID, 3);
        eqs("alert channel name", AlertRules.CHANNEL_NAME, "BYD Beacon 警报");
        check("alert channel desc mentions unconfirmed / door open",
                AlertRules.CHANNEL_DESC.contains("上锁未确认") && AlertRules.CHANNEL_DESC.contains("车门未关"));
        check("alert vibration pattern enabled with pattern starting at 0",
                AlertRules.VIBRATION_PATTERN != null && AlertRules.VIBRATION_PATTERN.length >= 2
                        && AlertRules.VIBRATION_PATTERN[0] == 0L && AlertRules.VIBRATION_PATTERN[1] > 0L);
        eqs("alert title unconfirmed", AlertRules.TITLE, "BYD Beacon：上锁未确认");
        eqs("alert title door open", AlertRules.TITLE_DOOR_OPEN, "BYD Beacon：已上锁，有车门未关");
        eqs("alert title still powered", AlertRules.TITLE_STILL_POWERED, "BYD Beacon：已上锁，车辆仍在上电");
        check("all 3 alert titles distinct + BYD Beacon prefix",
                !AlertRules.TITLE.equals(AlertRules.TITLE_DOOR_OPEN)
                        && !AlertRules.TITLE.equals(AlertRules.TITLE_STILL_POWERED)
                        && !AlertRules.TITLE_DOOR_OPEN.equals(AlertRules.TITLE_STILL_POWERED)
                        && AlertRules.TITLE.startsWith("BYD Beacon：") && AlertRules.TITLE_DOOR_OPEN.startsWith("BYD Beacon：")
                        && AlertRules.TITLE_STILL_POWERED.startsWith("BYD Beacon："));
        check("unreachable text says cannot auto-lock + check manually",
                AlertRules.TEXT_UNREACHABLE.contains("无法自动上锁") && AlertRules.TEXT_UNREACHABLE.contains("手动确认"));
        check("still-powered text says still powered + power off manually",
                AlertRules.TEXT_STILL_POWERED.contains("仍在上电") && AlertRules.TEXT_STILL_POWERED.contains("手动下电"));
        check("door-open text carries doorStates bits", AlertRules.doorOpenText(0x05).contains("0x05")
                && AlertRules.doorOpenText(0x05).contains("车门未关"));
        check("door+powered text has both parts",
                AlertRules.doorAndPoweredText(0x03).contains("0x03") && AlertRules.doorAndPoweredText(0x03).contains("手动下电"));
        check("trace text null when no unconfirmed alert", AlertRules.traceText(0L) == null);
        long tw = 1799000000000L;
        java.util.Calendar tc = java.util.Calendar.getInstance();
        tc.setTimeInMillis(tw);
        String wantTime = String.format(java.util.Locale.US, "%02d-%02d %02d:%02d",
                tc.get(java.util.Calendar.MONTH) + 1, tc.get(java.util.Calendar.DAY_OF_MONTH),
                tc.get(java.util.Calendar.HOUR_OF_DAY), tc.get(java.util.Calendar.MINUTE));
        String tr = AlertRules.traceText(tw);
        check("trace text = 上次离开未确认上锁（MM-dd HH:mm）...自动清除",
                tr != null && tr.startsWith("上次离开未确认上锁（") && tr.contains(wantTime)
                        && tr.endsWith("自动清除"));

        // ---- v0.21.5: official RSSI monitor watchdog (isMonitoring stuck true + no samples) + guard RSSI_START kick ----
        eq("watchdog stale threshold 5 s", RssiWatchdog.STALE_MS, 5000L);
        eq("watchdog restart min interval 5 s", RssiWatchdog.RESTART_MIN_INTERVAL_MS, 5000L);
        eq("watchdog kick min interval 5 s", RssiWatchdog.KICK_MIN_INTERVAL_MS, 5000L);
        eq("guard LINK_KICK_STALE_MS aligned with watchdog", Thresholds.LINK_KICK_STALE_MS, RssiWatchdog.STALE_MS);
        eq("guard kick interval aligned with PING_KEEPALIVE_MS", RssiWatchdog.KICK_MIN_INTERVAL_MS, Thresholds.PING_KEEPALIVE_MS);
        // needRestart(monitoring, msSinceLastRssi, msSinceLastRestart)
        check("watchdog: monitoring=false -> never restart",
                !RssiWatchdog.needRestart(false, 60000L, Long.MAX_VALUE)
                        && !RssiWatchdog.needRestart(false, 5001L, 5001L));
        check("watchdog: monitoring=true, exactly 5 s without RSSI -> not yet",
                !RssiWatchdog.needRestart(true, 5000L, Long.MAX_VALUE));
        check("watchdog: monitoring=true, >5 s without RSSI, never restarted -> restart",
                RssiWatchdog.needRestart(true, 5001L, Long.MAX_VALUE));
        check("watchdog: restarted 5.0 s ago + stale -> rate-limited (not yet)",
                !RssiWatchdog.needRestart(true, 60000L, 5000L));
        check("watchdog: restarted 5.001 s ago + stale -> restart",
                RssiWatchdog.needRestart(true, 60000L, 5001L));
        check("watchdog: stale but restart 1 s ago -> not yet",
                !RssiWatchdog.needRestart(true, 60000L, 1000L));
        // kickDue(activeState, linkLost, sessAlive, success, msSinceLastLink, msSinceLastAsk)
        check("kick gating: IDLE/ARMED/COOLDOWN (not active state) -> no kick",
                !RssiWatchdog.kickDue(false, false, true, true, 60000L, 60000L));
        check("kick gating: link lost -> no kick",
                !RssiWatchdog.kickDue(true, true, true, true, 60000L, 60000L));
        check("kick gating: no session alive -> no kick",
                !RssiWatchdog.kickDue(true, false, false, true, 60000L, 60000L));
        check("kick gating: success=false -> no kick",
                !RssiWatchdog.kickDue(true, false, true, false, 60000L, 60000L));
        check("kick gating: stale exactly 5 s -> not yet",
                !RssiWatchdog.kickDue(true, false, true, true, 5000L, 60000L));
        check("kick gating: stale 5.001 s -> kick",
                RssiWatchdog.kickDue(true, false, true, true, 5001L, 60000L));
        check("kick gating: last ask 5.0 s ago -> rate-limited",
                !RssiWatchdog.kickDue(true, false, true, true, 60000L, 5000L));
        check("kick gating: last ask 5.001 s ago -> kick",
                RssiWatchdog.kickDue(true, false, true, true, 60000L, 5001L));
        // 23:22 timeline replay (2026-12-27; mi13_guard_1227_evening.log + mi13_module_1226_1227big.log):
        // AUTH_OK 23:22:40.614 (guard resets mLastLinkAt + mLastRssiStartAskAt, sends RSSI_START; module logs
        // wasMonitoring=true, no RSSI returning) -> tick 23:22:46.118 LINK_STALE (5.504 s) -> kick #1 -> HB 1 Hz
        // with rssiMon=true must stay rate-limited -> 23:22:51.130 link lost (10.516 s) -> no kick while lost ->
        // next synthetic AUTH_OK 23:22:53.648 resets the ask clock for the next cycle.
        long tStale2322 = 5504L, tLost2322 = 10516L, tAuth2 = 13034L;
        check("23:22 kick #1 at LINK_STALE 5.504 s after AUTH_OK",
                RssiWatchdog.kickDue(true, false, true, true, tStale2322, tStale2322));
        long ask2322 = tStale2322;
        boolean hbSpam = false;
        for (long hb = 6000L; hb <= 10000L; hb += 1000L) {
            if (RssiWatchdog.kickDue(true, false, true, true, hb, hb - ask2322)) hbSpam = true;
        }
        check("23:22 HB 1 Hz (rssiMon=true) within 5 s after kick -> no re-kick", !hbSpam);
        check("23:22 link lost (10.516 s) -> no kick",
                !RssiWatchdog.kickDue(true, true, true, true, tLost2322, tLost2322 - ask2322));
        check("23:22 callback at 10.0 s (ask age 4.496 s) -> rate-limited, not kicked",
                !RssiWatchdog.kickDue(true, false, true, true, 10000L, 10000L - ask2322));
        check("23:22 next cycle: ask reset at AUTH_OK -> next stale kick allowed",
                RssiWatchdog.kickDue(true, false, true, true, tAuth2 + 5504L, (tAuth2 + 5504L) - tAuth2));
        check("23:22 watchdog: noRssiFor 5.504 s, never restarted -> module restarts",
                RssiWatchdog.needRestart(true, tStale2322, Long.MAX_VALUE));
        check("23:22 watchdog: 3 s after restart -> not yet",
                !RssiWatchdog.needRestart(true, 3000L, 3000L));
        check("23:22 watchdog: 5.5 s after restart -> may restart again",
                RssiWatchdog.needRestart(true, 5500L, 5500L));
        // rate-limit sim: 30 s continuous stale with ticks every 100 ms -> 1 kick per >5 s, never a burst
        long askSim = 0L, lastKick = -1L;
        int kicksSim = 0;
        boolean gapOk = true;
        for (long tt = 1000L; tt <= 30000L; tt += 100L) {
            if (RssiWatchdog.kickDue(true, false, true, true, tt, tt - askSim)) {
                if (lastKick >= 0 && tt - lastKick <= 5000L) gapOk = false;
                lastKick = tt;
                askSim = tt;
                kicksSim++;
            }
        }
        check("kick rate limit: 30 s stale -> 5 kicks, all gaps >5 s (no spam)", kicksSim == 5 && gapOk);

        // ---- v0.21.6 fix batch (F1-F5 / B-001 / B-002) ----
        // F1: absence evaluation decoupled from the one-shot PI_NO_SAMPLE_GAP log gate
        check("v0216 F1 absenceEvalDue 299999 false", !LeftRules.absenceEvalDue(299999L));
        check("v0216 F1 absenceEvalDue 300000 true", LeftRules.absenceEvalDue(300000L));
        check("v0216 F1 absenceEvalDue 7min true", LeftRules.absenceEvalDue(420000L));
        check("v0216 F1 absenceLeft 5min full conditions true",
                LeftRules.absenceLeft(true, false, 300000L, true, true, false));
        check("v0216 F1 absenceLeft 299999 false",
                !LeftRules.absenceLeft(true, false, 299999L, true, true, false));
        check("v0216 F1 absenceLeft restart never",
                !LeftRules.absenceLeft(true, false, 400000L, true, true, true));
        // F2b: relink batch terminal state (power rule: WATCH_LEFT without link must end)
        eq("v0216 F2b RELINK_MAX_BATCHES", Thresholds.RELINK_MAX_BATCHES, 4);
        check("v0216 F2b terminal 0 false", !LeftRules.relinkTerminalReached(0));
        check("v0216 F2b terminal 3 false", !LeftRules.relinkTerminalReached(3));
        check("v0216 F2b terminal 4 true", LeftRules.relinkTerminalReached(4));
        check("v0216 F2b terminal 9 true", LeftRules.relinkTerminalReached(9));
        check("v0216 F2b wake exhausted", LeftRules.relinkWakeOnMotion(true));
        check("v0216 F2b wake not exhausted false", !LeftRules.relinkWakeOnMotion(false));
        // F2c: lock-flow busy detector (silent drops must be logged)
        check("v0216 F2c busy none false", !LeftRules.lockFlowBusy(false, 0, false, 0L));
        check("v0216 F2c busy active", LeftRules.lockFlowBusy(true, 0, false, 0L));
        check("v0216 F2c busy purpose2", LeftRules.lockFlowBusy(false, 2, false, 0L));
        check("v0216 F2c busy pending", LeftRules.lockFlowBusy(false, 0, true, 0L));
        check("v0216 F2c busy retryAt", LeftRules.lockFlowBusy(false, 0, false, 123L));
        // F2a: disconnect grace needs a real mLinkLostAt stamp (lostFor=0 must NEVER fire)
        check("v0216 F2a lostFor0 no fire",
                !LeftRules.disconnectLeft(true, false, 0L, 15000L, true, true, true, false, 0L, 100000L));
        check("v0216 F2a lostFor>grace weak fires",
                LeftRules.disconnectLeft(true, false, 15001L, 15000L, false, false, true, false, 0L, 100000L));
        check("v0216 F2a lostFor>grace no evidence false",
                !LeftRules.disconnectLeft(true, false, 15001L, 15000L, false, false, false, false, 0L, 100000L));
        check("v0216 F2a quiet blocks",
                !LeftRules.disconnectLeft(true, false, 15001L, 15000L, true, true, true, false, 100000L, 50000L));
        // F3: every background launch respects the backoff window
        check("v0216 F3 held before until", !LockRules.launchAllowedByBackoff(1000L, 1001L));
        check("v0216 F3 allowed at until", LockRules.launchAllowedByBackoff(1000L, 1000L));
        check("v0216 F3 no gate when until=0", LockRules.launchAllowedByBackoff(0L, 0L));
        // F4: no-nonce HELLO gate (session genuinely dead + 30 s throttle)
        eq("v0216 F4 throttle const", ConnectRules.HELLO_NO_NONCE_MIN_INTERVAL_MS, 30000L);
        check("v0216 F4 session alive rejects", !ConnectRules.helloNoNonceAllowed(true, 10000L, Long.MAX_VALUE));
        check("v0216 F4 dead+first accepts", ConnectRules.helloNoNonceAllowed(false, 10000L, Long.MAX_VALUE));
        check("v0216 F4 throttle 29.999s rejects", !ConnectRules.helloNoNonceAllowed(false, 10000L, 29999L));
        check("v0216 F4 throttle 30s accepts", ConnectRules.helloNoNonceAllowed(false, 10000L, 30000L));
        check("v0216 F4 recent session event rejects", !ConnectRules.helloNoNonceAllowed(false, 5999L, Long.MAX_VALUE));
        // F5: already-bound early return must not burn the attempt budget
        check("v0216 F5 bound not counted", !LockRules.amStartCountsAttempt(true));
        check("v0216 F5 real launch counted", LockRules.amStartCountsAttempt(false));
        // B-002: duplicate lock=1 callbacks must not swallow a pending alert
        check("v0216 B2 dup 1/1 no clear", !AlertRules.lockClearAlertDue(1, 1));
        check("v0216 B2 real 2->1 clear", AlertRules.lockClearAlertDue(1, 2));
        check("v0216 B2 first 0->1 clear (conservative)", AlertRules.lockClearAlertDue(1, 0));
        check("v0216 B2 1->2 no clear", !AlertRules.lockClearAlertDue(2, 1));
        // B-001: first-screen hook version line
        eqs("v0216 B1 blank hooked", UiText.hookVerLine("0.21.6", ""), "模块版本：尚未连接");
        eqs("v0216 B1 match", UiText.hookVerLine("0.21.6", "0.21.6"), "模块版本：0.21.6（官方 App 内已生效）");
        String b1m = UiText.hookVerLine("0.21.6", "0.21.5");
        check("v0216 B1 mismatch mentions both versions",
                b1m.contains("模块版本不一致") && b1m.contains("0.21.5") && b1m.contains("0.21.6"));
        check("v0216 B1 mismatch has action hint", b1m.contains("结束 BYD App 进程"));
        eqs("v0216 B1 null-safe", UiText.hookVerLine(null, null), "模块版本：尚未连接");
        check("v0216 B1 trim match", UiText.hookVerLine("0.21.6", " 0.21.6 ").contains("已生效"));
        check("v0216 B1 verMismatch equal false", !UiText.verMismatch("0.21.6", "0.21.6"));
        check("v0216 B1 verMismatch differ true", UiText.verMismatch("0.21.6", "0.21.5"));
        check("v0216 B1 verMismatch blank false", !UiText.verMismatch("", "0.21.5"));
        check("v0216 B1 verMismatch null false", !UiText.verMismatch(null, null));

        System.out.println("GuardLogicTest: PASS " + pass + " FAIL " + fail);
        if (fail > 0) System.exit(1);
    }
}

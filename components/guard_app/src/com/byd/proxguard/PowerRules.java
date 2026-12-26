package com.byd.proxguard;

/**
 * v0.21.0 (03:22 addendum A): power-only rules. They NEVER change fact state (FactRules.FK) and
 * NEVER mean "left".
 *
 * ARMED + no link/session + 60-120 s with zero PI samples -> stop scan -> IDLE (90 s chosen).
 * Reason: 2026-12-27 00:40-00:51 and 00:55-01:05 two motion->ARMED periods scanned ~10 min with
 * zero samples; v0.20 waited for ArmGate still (10 min). Motion wakes ARMED again next time.
 */
public final class PowerRules {
    public static final long ARMED_NO_SAMPLE_IDLE_MS = 90000L;

    private PowerRules() { }

    public static boolean armedScanIdle(boolean armedState, boolean linkActive, boolean sessAlive,
                                        boolean scanning, long gapMs) {
        return armedState && !linkActive && !sessAlive && scanning && gapMs >= ARMED_NO_SAMPLE_IDLE_MS;
    }
}

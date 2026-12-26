package com.byd.proxguard;

/**
 * v0.16/v0.17: CompanionDeviceManager presence -> direct-CONNECT trigger rules. Pure Java, host-testable.
 *
 * Context (docs/15 §5.22-5.24): on HyperOS (Xiaomi 13) MiuiScanManager stops third-party BLE scans while
 * the screen is off, but the system's CompanionDeviceManager still delivers onDeviceAppeared/Disappeared
 * for the associated car in screen-off / Dozing. CDM carries NO RSSI, so it is only a presence hint:
 *  - v0.16: appeared -> NEAR(cdm) -> background launch -> known-MAC direct CONNECT (newDirectConnect).
 *  - v0.17.0 (reviewer 06:14, option C):
 *      B) motion gate: only trigger when there was steps/sig-motion within MOTION_GATE_MS (120 s).
 *         Only used to trigger LESS (never used for "user left" decisions).
 *      A) CDM-origin failures use escalating backoff 30/60/120/240/300 s (existing LockRules) instead of
 *         a flat 30 s cooldown; after MAX_CONSECUTIVE_FAIL consecutive failures CDM triggers pause until
 *         a new motion or an unlock/LEFT resets the counter.
 *
 * Observed jitter (2026-12-26 05:36-05:49): appeared lasts ~10 s then disappeared, re-appearing after
 * 8-80 s; one continuous 127 s span. Therefore disappeared is NEVER treated as "user left".
 */
public final class CdmRules {
    private CdmRules() { }

    /** duplicate appeared events within this window are ignored (event storm guard). */
    public static final long DEDUP_MS = 3000L;
    /** after LEFT done / manual_lock, ignore CDM triggers for this long (walk-away BLE range overlap). */
    public static final long SUPPRESS_AFTER_LEAVE_MS = 30000L;
    /** a pending catch-up retry is only valid while the last appeared is this recent. */
    public static final long PRESENT_TTL_MS = 120000L;
    /** v0.17.0 B: CDM triggers require steps/sig-motion within this window (trigger-less only). */
    public static final long MOTION_GATE_MS = 120000L;
    /** v0.17.0 A: consecutive CDM-origin failures before CDM triggers pause until next motion/unlock. */
    public static final int MAX_CONSECUTIVE_FAIL = 2;
    /** v0.17.0 optional (MOD ScanRecoveryPolicy): motion re-registers PI scan when registration age >= 5 min. */
    public static final long SCAN_RECOVERY_AGE_MS = 300000L;
    /** placeholder RSSI passed to CONNECT (module -> newDirectConnect(mac, true, rssi)); not used for unlock. */
    public static final int CONNECT_RSSI = -86;

    // ---- v0.21.0 review 03:45 (三.1): home white-launch mitigation ----
    /** While paused (>=2 consecutive failures), a motion may trigger at most one probe, >= 3 min after last attempt. */
    public static final long PAUSED_PROBE_MS = 180000L;
    /** CDM failure backoff cap 10 min (30/60/120/240/300/600 s). Never cleared by motion or IDLE. */
    public static final long BACKOFF_MAX_MS = 600000L;

    /**
     * v0.21.0 06:25 drive: CDM can stay "appeared" for minutes without a disappear event (06:25:46 appeared,
     * 06:28:56 disappeared). After an unlock attempt is released + 30 s launch backoff expires, motion at the
     * door could not trigger because lastAppeared was older than PRESENT_TTL_MS (120 s). Allow ONE retrigger
     * from ARMED with CDM still present + fresh motion, gated by this cooldown.
     */
    public static final long STALE_PRESENT_RETRIG_COOLDOWN_MS = 90000L;

    public static boolean staleMotionTriggerDue(boolean enabled, boolean bootReady, boolean btOn, boolean macUsable,
                                                boolean interactive, boolean authed, boolean stateArmed, boolean paused,
                                                boolean cdmPresent, boolean approachAllowed, long lastAppearedAt,
                                                long lastMotionAt, long lastTriggerAt, long backoffUntil,
                                                long suppressUntil, long lastStaleRetrigAt, long now) {
        if (!enabled || !bootReady || !btOn || !macUsable || interactive || authed || !stateArmed || paused) return false;
        if (!cdmPresent || !approachAllowed) return false;
        if (lastAppearedAt <= 0) return false;
        if (now - lastAppearedAt <= PRESENT_TTL_MS) return false; // fresh appeared -> normal appeared/catch-up paths
        if (now < backoffUntil || now < suppressUntil) return false;
        if (suppressUntil > 0 && lastAppearedAt <= suppressUntil) return false;
        if (!motionFresh(lastMotionAt, now)) return false;
        if (lastTriggerAt > 0 && now - lastTriggerAt < DEDUP_MS) return false;
        if (lastStaleRetrigAt > 0 && now - lastStaleRetrigAt < STALE_PRESENT_RETRIG_COOLDOWN_MS) return false;
        return true;
    }

    /** CDM failure backoff by failure count: 30/60/120/240/300/600 s (cap 10 min). */
    public static long backoffMs(int failCount) {
        if (failCount <= 1) return 30000L;
        if (failCount == 2) return 60000L;
        if (failCount == 3) return 120000L;
        if (failCount == 4) return 240000L;
        if (failCount == 5) return 300000L;
        return BACKOFF_MAX_MS;
    }

    /** A paused CDM flow allows one motion-triggered probe only >=3 min since last attempt and after backoff. */
    public static boolean pausedProbeDue(boolean paused, long lastAttemptAt, long nextTryAt, long now) {
        if (!paused || lastAttemptAt <= 0) return false;
        if (now < nextTryAt) return false;
        return now - lastAttemptAt >= PAUSED_PROBE_MS;
    }

    public static final int ACT_NONE = 0, ACT_TRIGGER = 1, ACT_PENDING = 2;

    /** autoMac (from HELLO) must be usable and equal to the CDM event MAC (case-insensitive). */
    public static boolean macMatches(String autoMac, String eventMac) {
        if (!macUsable(autoMac) || eventMac == null || eventMac.length() < 17) return false;
        return autoMac.equalsIgnoreCase(eventMac.trim());
    }

    public static boolean macUsable(String autoMac) {
        return autoMac != null && autoMac.length() >= 17;
    }

    public static boolean motionFresh(long lastMotionAt, long now) {
        return lastMotionAt > 0 && now - lastMotionAt <= MOTION_GATE_MS;
    }

    /**
     * Decision for onDeviceAppeared.
     *  - screen on: NONE (PI scan path handles discovery; zero behavior change when interactive)
     *  - only ARMED (or COOLDOWN, remembered as pending) may start a CDM flow; IDLE/NEAR/LAUNCHED/WATCH_LEFT: NONE
     *  - suppress window after left/manual_lock: NONE
     *  - paused (too many consecutive CDM failures, until next motion): NONE
     *  - no steps/sig-motion within MOTION_GATE_MS: NONE (v0.17.0 B: home/static false triggers)
     *  - backoff / cooldown active: PENDING (one catch-up retry after it expires)
     *  - dedup: NONE
     */
    public static int appearedAction(boolean enabled, boolean bootReady, boolean btOn, boolean macOk,
                                     boolean interactive, boolean authed,
                                     boolean stateArmed, boolean stateCooldown, boolean paused,
                                     long now, long lastTriggerAt, long backoffUntil, long suppressUntil,
                                     long lastMotionAt) {
        if (!enabled || !bootReady || !btOn || !macOk || interactive || authed) return ACT_NONE;
        if (!stateArmed && !stateCooldown) return ACT_NONE;
        if (now < suppressUntil) return ACT_NONE;
        if (paused) return ACT_NONE;
        if (!motionFresh(lastMotionAt, now)) return ACT_NONE;
        if (stateCooldown || now < backoffUntil) return ACT_PENDING;
        if (lastTriggerAt > 0 && now - lastTriggerAt < DEDUP_MS) return ACT_NONE;
        return ACT_TRIGGER;
    }

    /**
     * Catch-up retry after a PENDING appeared: only from ARMED, screen off, not paused, recent motion,
     * backoff expired and the last appeared still within PRESENT_TTL_MS.
     */
    public static boolean retryDue(boolean pending, boolean enabled, boolean interactive, boolean macUsable,
                                   boolean stateArmed, boolean paused, long now, long backoffUntil,
                                   long lastAppearedAt, long lastMotionAt) {
        if (!pending || !enabled || interactive || !macUsable || !stateArmed || paused) return false;
        if (!motionFresh(lastMotionAt, now)) return false;
        if (now < backoffUntil) return false;
        return lastAppearedAt > 0 && now - lastAppearedAt <= PRESENT_TTL_MS;
    }

    public static boolean pendingExpired(boolean pending, long now, long lastAppearedAt) {
        return pending && (lastAppearedAt <= 0 || now - lastAppearedAt > PRESENT_TTL_MS);
    }

    /**
     * v0.18.0 (reviewer 06:36, 30 s delay root cause): onArmMotion catch-up. CDM does not resend
     * onDeviceAppeared when motion becomes fresh 1.5 s later (06:27:50 ignored, 06:27:52 steps+10), so the
     * next trigger had to wait ~40 s for the next appeared/disappeared cycle. If the last matching
     * appeared is still recent (PRESENT_TTL_MS) and the appeared happened after the last suppress window
     * (i.e. not before/while walking away after LEFT), a fresh motion may trigger immediately.
     */
    public static boolean motionCatchUpDue(boolean enabled, boolean bootReady, boolean btOn, boolean macUsable,
                                          boolean interactive, boolean authed, boolean stateArmed, boolean paused,
                                          long now, long lastTriggerAt, long backoffUntil, long suppressUntil,
                                          long lastAppearedAt) {
        if (!enabled || !bootReady || !btOn || !macUsable || interactive || authed) return false;
        if (!stateArmed || paused) return false;
        if (now < backoffUntil) return false;
        if (lastTriggerAt > 0 && now - lastTriggerAt < DEDUP_MS) return false;
        if (lastAppearedAt <= 0) return false;
        if (suppressUntil > 0 && lastAppearedAt <= suppressUntil) return false;
        return now - lastAppearedAt <= PRESENT_TTL_MS;
    }

    /**
     * v0.17.0 optional (MOD ScanRecoveryPolicy): on motion, if the PI scan registration is old (>= 5 min)
     * and we are ARMED & not connected & screen on, re-register once to undo HyperOS scan downgrade.
     */
    public static boolean scanRecoveryDue(boolean enabled, boolean scanning, boolean armed, boolean connected,
                                          boolean interactive, long scanStartedAt, long now) {
        if (!enabled || !scanning || !armed || connected || !interactive) return false;
        if (scanStartedAt <= 0) return false;
        return now - scanStartedAt >= SCAN_RECOVERY_AGE_MS;
    }
}

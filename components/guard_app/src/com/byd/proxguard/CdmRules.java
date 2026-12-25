package com.byd.proxguard;

/**
 * v0.16: CompanionDeviceManager presence -> direct-CONNECT trigger rules. Pure Java, host-testable.
 *
 * Context (docs/15 §5.22): on HyperOS (Xiaomi 13) MiuiScanManager stops third-party BLE scans while the
 * screen is off, but the system's CompanionDeviceManager still delivers onDeviceAppeared/Disappeared for
 * the associated car (mId=1) in screen-off / Dozing. CDM carries NO RSSI, so it is used ONLY as a
 * presence hint that opens the NEAR flow and leads to a known-MAC direct CONNECT (newDirectConnect).
 * Unlock and leave decisions stay 100% LINK-RSSI driven (existing code); 0 PI samples are needed.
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
    /** placeholder RSSI passed to CONNECT (module -> newDirectConnect(mac, true, rssi)); not used for unlock. */
    public static final int CONNECT_RSSI = -86;

    public static final int ACT_NONE = 0, ACT_TRIGGER = 1, ACT_PENDING = 2;

    /** autoMac (from HELLO) must be usable and equal to the CDM event MAC (case-insensitive). */
    public static boolean macMatches(String autoMac, String eventMac) {
        if (!macUsable(autoMac) || eventMac == null || eventMac.length() < 17) return false;
        return autoMac.equalsIgnoreCase(eventMac.trim());
    }

    public static boolean macUsable(String autoMac) {
        return autoMac != null && autoMac.length() >= 17;
    }

    /**
     * Decision for onDeviceAppeared.
     *  - screen on: NONE (PI scan path handles discovery; zero behavior change when interactive)
     *  - only ARMED (or COOLDOWN, remembered as pending) may start a CDM flow; IDLE/NEAR/LAUNCHED/WATCH_LEFT: NONE
     *  - backoff / cooldown active: PENDING (one catch-up retry after it expires)
     *  - suppress window after left/manual_lock: NONE
     *  - dedup: NONE
     */
    public static int appearedAction(boolean enabled, boolean bootReady, boolean btOn, boolean macOk,
                                     boolean interactive, boolean authed,
                                     boolean stateArmed, boolean stateCooldown,
                                     long now, long lastTriggerAt, long backoffUntil, long suppressUntil) {
        if (!enabled || !bootReady || !btOn || !macOk || interactive || authed) return ACT_NONE;
        if (!stateArmed && !stateCooldown) return ACT_NONE;
        if (now < suppressUntil) return ACT_NONE;
        if (stateCooldown || now < backoffUntil) return ACT_PENDING;
        if (lastTriggerAt > 0 && now - lastTriggerAt < DEDUP_MS) return ACT_NONE;
        return ACT_TRIGGER;
    }

    /**
     * Catch-up retry after a PENDING appeared: only from ARMED, screen off, backoff expired and the last
     * appeared still within PRESENT_TTL_MS.
     */
    public static boolean retryDue(boolean pending, boolean enabled, boolean interactive, boolean macUsable,
                                   boolean stateArmed, long now, long backoffUntil, long lastAppearedAt) {
        if (!pending || !enabled || interactive || !macUsable || !stateArmed) return false;
        if (now < backoffUntil) return false;
        return lastAppearedAt > 0 && now - lastAppearedAt <= PRESENT_TTL_MS;
    }

    public static boolean pendingExpired(boolean pending, long now, long lastAppearedAt) {
        return pending && (lastAppearedAt <= 0 || now - lastAppearedAt > PRESENT_TTL_MS);
    }
}

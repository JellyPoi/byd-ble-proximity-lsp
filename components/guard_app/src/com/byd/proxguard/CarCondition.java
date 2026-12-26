package com.byd.proxguard;

/**
 * v0.21.0 D8: car-condition snapshot received from the module (LOCK cb / LOCKQ / CMD_RESULT extras).
 * Module has sent these extras since v0.8 (BydProxModule.emitLockEvent); v0.20 G discarded them.
 *
 * Observed semantics (module log 2026-12-26, reviewer): powerGear=3 -> powered (上电),
 * powerGear=1 -> power off (下电). readyLight/carStatus meanings are not fully confirmed;
 * they are logged raw and NEVER gate unlock (user 02:47: car may stay powered+locked).
 *
 * Gate uses ONLY speedKmh when available (our rule: speed <= 2 km/h passes, > 2 km/h blocks; unknown
 * passes; the MOD package com.alamri.proximity has no speed gate).
 * Current module does not expose speed -> engine leaves speedKmh = -1 (unknown) and logs it.
 */
public final class CarCondition {
    public static final float SPEED_LIMIT_KMH = 2.0f;

    public int powerGear = -1;
    public int readyLight = -1;
    public int carStatus = -1;
    public float speedKmh = -1f;
    public String desc = "";
    public long at = 0L;

    public void clear() {
        powerGear = -1;
        readyLight = -1;
        carStatus = -1;
        speedKmh = -1f;
        desc = "";
        at = 0L;
    }

    public boolean hasAny() {
        return powerGear >= 0 || readyLight >= 0 || carStatus >= 0 || speedKmh >= 0f;
    }

    /** True only for the confirmed value powerGear == 3 (上电). Unknown/other -> false. */
    public boolean powered() {
        return powerGear == 3;
    }

    /** Reminder after a successful lock: still powered / READY (never used for unlock veto). */
    public boolean powerWarning() {
        return powerGear == 3 || (powerGear < 0 && readyLight > 0);
    }

    /** Speed gate (unknown -1 passes; > 2 km/h blocks unlock). */
    public boolean speedBlocks() {
        return speedBlocks(speedKmh);
    }

    /** v0.21.0 review 03:59: a speed veto must only use a fresh snapshot (<=10 s old). */
    public boolean speedVeto(long now, long maxAgeMs) {
        return fresh(now, maxAgeMs) && speedBlocks();
    }

    public static boolean speedBlocks(float kmh) {
        return kmh >= 0f && kmh > SPEED_LIMIT_KMH;
    }

    public boolean fresh(long now, long maxAgeMs) {
        return at > 0 && now - at <= maxAgeMs;
    }

    public String summary() {
        return "car{powerGear=" + powerGear + ",readyLight=" + readyLight
                + ",carStatus=" + carStatus + ",speed=" + (speedKmh < 0f ? "?" : String.valueOf(speedKmh)) + "}";
    }
}

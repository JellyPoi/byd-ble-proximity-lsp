package com.byd.proxguard;

/**
 * PI outlier gate + sliding window (docs/14 s4.2, v0.7.1 plan A). Pure Java, host-testable.
 *
 * - no history with < 3 accepted samples: never outlier
 * - |x - piMed| > OUTLIER_DB(12) with >= 3 history -> drop, remember lastRejected = x, enter hold
 * - while holding, for a new frame x (old window median stays fixed):
 *     a) |x - oldMed| <= OUTLIER_DB(12)                -> recover: clear hold, add to window only (no trigger)
 *     b) still > 12 && x and lastRejected on same side of oldMed
 *                                                       -> level shift: clear window -> x, clear hold, frame may trigger
 *     c) otherwise (opposite side)                      -> drop, lastRejected = x (no shift)
 * OUTLIER_RECOVER_DB(6) is kept as an old-口径 constant only; it no longer gates recovery.
 */
public final class PiGate {
    public static final int ACT_DROP = 0;     // dropped (first outlier or reverse-side while holding)
    public static final int ACT_ACCEPT = 1;   // normal accepted sample -> may trigger
    public static final int ACT_RECOVER = 2;  // recovery frame -> window only, must NOT trigger
    public static final int ACT_SHIFT = 3;    // level shift -> window reset to x, may trigger

    private final int[] win = new int[3];
    private int n = 0;
    private boolean hold = false;
    private int lastRejected = 0;

    public int size() {
        return n;
    }

    public boolean isHold() {
        return hold;
    }

    public int lastRejected() {
        return lastRejected;
    }

    public void clear() {
        n = 0;
        hold = false;
        lastRejected = 0;
    }

    /** median of the accepted window (min(3,n)); 0 when empty */
    public int median() {
        if (n <= 0) return 0;
        return Thresholds.median(win, n);
    }

    /** same-cluster merge: replace the latest accepted sample with the cluster max (no state change) */
    public void replaceLast(int x) {
        if (n > 0) win[n - 1] = x;
    }

    /** accepted sample before the latest one (-127 if none: window just cleared / level-shift reset) */
    public int prevSample() {
        if (n >= 2) return win[n - 2];
        return -127;
    }

    private void add(int x) {
        if (n < 3) {
            win[n++] = x;
            return;
        }
        win[0] = win[1];
        win[1] = win[2];
        win[2] = x;
    }

    /** feed one candidate sample (already car-matched and outside the 2 s cluster window) */
    public int feed(int x) {
        if (!hold) {
            if (n >= 3) {
                int med = median();
                if (Math.abs(x - med) > Thresholds.OUTLIER_DB) {
                    hold = true;
                    lastRejected = x;
                    return ACT_DROP;
                }
            }
            add(x);
            return ACT_ACCEPT;
        }
        // holding: window is fixed at the pre-outlier state, oldMed = its median
        int oldMed = median();
        if (n > 0 && Math.abs(x - oldMed) <= Thresholds.OUTLIER_DB) {
            hold = false;
            add(x);
            return ACT_RECOVER;
        }
        int sideX = Integer.compare(x, oldMed);
        int sideLast = Integer.compare(lastRejected, oldMed);
        if (sideX == sideLast && sideX != 0) {
            n = 0;
            add(x);
            hold = false;
            return ACT_SHIFT;
        }
        lastRejected = x;
        return ACT_DROP;
    }
}

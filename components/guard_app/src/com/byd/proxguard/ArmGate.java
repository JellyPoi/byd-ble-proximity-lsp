package com.byd.proxguard;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.os.Handler;
import android.os.SystemClock;

/**
 * ArmGate (docs/14 s4.5): TYPE_SIGNIFICANT_MOTION (trigger sensor) + TYPE_STEP_COUNTER
 * (>= 3 steps delta) = motion; 60 s tick: still for 10 min = onStill.
 * Defaults kept until SC-30 (Doze) is measured on the device.
 */
public final class ArmGate extends TriggerEventListener implements SensorEventListener {
    public static final long STILL_TIMEOUT_MS = 600000L;
    public static final long TICK_MS = 60000L;
    public static final int STEP_DELTA_MOTION = 3;

    public interface Callback {
        void onMotion(String why);
        void onStill();
    }

    private final Context mCtx;
    private final Callback mCb;
    private final Handler mH;
    private SensorManager mSm;
    private Sensor mSig;
    private Sensor mStep;
    private long mLastMotionAt = 0;
    private long mLastStillAt = 0;
    private float mStepBase = -1;
    private boolean mRunning = false;

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (!mRunning) return;
            long now = SystemClock.elapsedRealtime();
            if (now - mLastMotionAt >= STILL_TIMEOUT_MS && now - mLastStillAt >= STILL_TIMEOUT_MS) {
                mLastStillAt = now;
                try {
                    mCb.onStill();
                } catch (Throwable t) {
                }
            }
            mH.postDelayed(this, TICK_MS);
        }
    };

    public ArmGate(Context ctx, Handler h, Callback cb) {
        mCtx = ctx.getApplicationContext();
        mH = h;
        mCb = cb;
    }

    public synchronized void start() {
        if (mRunning) return;
        mRunning = true;
        mLastMotionAt = SystemClock.elapsedRealtime();
        mLastStillAt = 0;
        mStepBase = -1;
        try {
            mSm = (SensorManager) mCtx.getSystemService(Context.SENSOR_SERVICE);
            if (mSm != null) {
                mSig = mSm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
                if (mSig != null) {
                    boolean r = mSm.requestTriggerSensor(this, mSig);
                    GuardLog.i("ArmGate sig-motion sensor " + (r ? "armed" : "request failed"));
                } else {
                    GuardLog.w("ArmGate: no TYPE_SIGNIFICANT_MOTION sensor");
                }
                mStep = mSm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
                if (mStep != null) {
                    boolean ok = mSm.registerListener(this, mStep, SensorManager.SENSOR_DELAY_NORMAL, (int) TICK_MS, mH);
                    GuardLog.i("ArmGate step-counter registered=" + ok
                            + (ok ? "" : " (missing ACTIVITY_RECOGNITION?)"));
                } else {
                    GuardLog.w("ArmGate: no TYPE_STEP_COUNTER sensor");
                }
            }
        } catch (Throwable t) {
            GuardLog.w("ArmGate start ex " + t);
        }
        mH.postDelayed(mTick, TICK_MS);
        GuardLog.i("ArmGate started (still=" + (STILL_TIMEOUT_MS / 60000) + "min tick=" + (TICK_MS / 1000) + "s)");
    }

    public synchronized void stop() {
        if (!mRunning) return;
        mRunning = false;
        try {
            if (mSm != null && mSig != null) mSm.cancelTriggerSensor(this, mSig);
            if (mSm != null && mStep != null) mSm.unregisterListener(this, mStep);
        } catch (Throwable t) {
        }
        mH.removeCallbacks(mTick);
        GuardLog.i("ArmGate stopped");
    }

    @Override
    public void onTrigger(TriggerEvent event) {
        handleMotion("sig-motion");
        try {
            if (mSm != null && mSig != null) mSm.requestTriggerSensor(this, mSig);
        } catch (Throwable t) {
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        try {
            if (event == null || event.sensor == null) return;
            if (event.sensor.getType() == Sensor.TYPE_STEP_COUNTER) {
                float v = event.values[0];
                if (mStepBase < 0) {
                    mStepBase = v;
                    return;
                }
                float d = v - mStepBase;
                if (d >= STEP_DELTA_MOTION) {
                    mStepBase = v;
                    handleMotion("steps+" + ((int) d));
                }
            }
        } catch (Throwable t) {
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private void handleMotion(String why) {
        long now = SystemClock.elapsedRealtime();
        mLastMotionAt = now;
        mLastStillAt = 0;
        try {
            mCb.onMotion(why);
        } catch (Throwable t) {
        }
    }
}

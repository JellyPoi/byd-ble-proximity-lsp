package com.byd.proxguard;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.SparseArray;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Guard app G: FSM + IPC per docs/14 v0.7 (anchored thresholds, PI coarse / LINK fine,
 * loiter/ArmGate/unlockArmed, cooldown & backoff with door-side BREAK_STRONG,
 * lock-state linkage s8.1 incl. four-condition manual_lock).
 * All state mutation happens on one HandlerThread ("guard-fsm").
 */
public final class GuardEngine {
    public static final int ST_IDLE = 0, ST_ARMED = 1, ST_NEAR = 2, ST_LAUNCHED = 3, ST_WATCH_LEFT = 4, ST_COOLDOWN = 5;
    public static final String[] ST_NAMES = {"IDLE", "ARMED", "NEAR", "LAUNCHED", "WATCH_LEFT", "COOLDOWN"};

    private static final String ACTION_CMD = "com.byd.proxmod.CMD";
    private static final String PKG_APP = "com.byd.aeri.caranywhere";
    // v0.7.6 red line (user 22:59): NEVER bring the official App to the foreground.
    // Background launch = bind to an exported BYD service (BleICCEService: FGS-declared, onBind harmless,
    // no onStartCommand -> no notification); fallback = root am start-foreground-service to the same service.
    private static final String BG_SVC_CLS = "com.byd.aeri.nfc.uwb.icce.BleICCEService";
    private static final String BG_SVC = PKG_APP + "/" + BG_SVC_CLS;

    private static volatile GuardEngine sInst = null;
    private static final SecureRandom RND = new SecureRandom();

    public static GuardEngine get(Context ctx) {
        if (sInst == null) {
            synchronized (GuardEngine.class) {
                if (sInst == null) sInst = new GuardEngine(ctx.getApplicationContext());
            }
        }
        return sInst;
    }

    public void post(Runnable r) {
        mH.post(r);
    }

    // ---------------- fields ----------------
    private final Context mCtx;
    private final HandlerThread mThread;
    private final Handler mH;
    private final SharedPreferences mSp;
    private Thresholds mTh;
    private boolean mEnabled = false;
    private boolean mAnchorPreheat = false;
    private boolean mFgsWindowOnPull = false;
    private boolean mPiNearFallback = true;
    private BleScan mScan;
    private ArmGate mGate;
    private BroadcastReceiver mBtReceiver;
    private volatile String mStatusText = "";

    // ---- runtime state (fsm thread only, except persisted) ----
    private int mState = ST_IDLE;
    private boolean mUnlockArmed = true;
    private long mLastIssueAt = 0;            // last UNLOCK sent (NEAR_COOLDOWN 10 s)
    private long mLastUnlockAckAt = 0;        // last CMD_RESULT(9001,result=1) ok
    private boolean mSeenLock1AfterAck = false;
    private int mLastKnownLock = 0;           // 0 unknown, 1 UNLOCK, 2 LOCKED
    private long mLastLockAt = 0;
    private long mLastLockCmdAt = 0;          // last LOCK(9002) command we sent
    private int mBackoffLevel = 0;
    private long mBackoffUntil = 0;
    private long mLastAmStartAt = 0;
    private long mCooldownUntil = 0;
    private String mCooldownReason = "";
    private boolean mUnlockFailBreakLogged = false; // v0.7.4: log once per unlock-fail cooldown when strong sample is kept out
    private long mLastSnapAt = 0;                  // v0.7.4: usage log 5 s snapshot throttle
    private String mLastError = "";
    private boolean mRootOk = false;
    private boolean mRootChecked = false;
    private String mAutoMac = "";
    private byte[] mAutoMacBytes = null;
    private boolean mMotionActive = false;
    private long mBootOkAt = 0;
    private long mLastPreheatAt = 0;

    // PI samples
    private final PiGate mPiGate = new PiGate();
    private final PullGate mPullGate = new PullGate();
    private long mLastPiAt = 0;
    private long mLastPiRawAt = 0;
    private int mLastPiRssi = -127;
    private long mScanStartedAt = 0;
    private boolean mGapLogged = false;
    private int mPiWeakStreak = 0;
    private int mPiNearStreak = 0;
    private long mLastNearIgnoredLogAt = 0;
    private int mScanFailCount = 0;
    private long mScanRetryAt = 0;

    // LINK samples
    private final ArrayList<Integer> mLinkWin = new ArrayList<Integer>();
    private long mLastLinkAt = 0;
    private long mLastRssiTs = -1;
    private int mLastLinkRssi = -127;
    private int mFastStreak = 0, mNormalStreak = 0, mWeakStreak = 0;
    private boolean mLinkStaleLogged = false;
    private boolean mLinkLost = false;

    // session / module state
    private long mLastSessAt = 0;
    private boolean mSessAlive = false;
    private boolean mAuthOk = false;
    private long mAuthOkAt = 0;
    private long mLastCmdAt = 0;
    private boolean mConn = false, mReady = false, mSuccess = false, mRssiMon = false;
    private float mAvg = 0f;
    private int mSampleN = 0;
    private boolean mUnsupported = false;
    private String mModVer = "";
    private int mAppVc = -1;
    private int mConnState = -1;
    private long mLastRssiStartAskAt = 0;

    // NEAR / LAUNCHED flow
    private long mNearStartedAt = 0;
    private int mAmStartAttempts = 0;
    private long mNearAmBaseAt = 0;           // t0 of the current am start round (offset schedule base)
    private int mAmRounds = 1;                // 1..MAX_AM_ROUNDS (pidof empty -> one more full round)
    private boolean mAmStartInFlight = false;
    private boolean mPidofChecking = false;
    private long mGateDeadline = 0;
    private boolean mConnectSent = false;
    private long mConnectSentAt = 0;
    private int mConnectAttempts = 0;
    private long mNextConnectAt = 0;
    private int mConnFailCount = 0;
    private boolean mNearIssuedUnlock = false;
    // v0.7.5: event-driven CONNECT (docs/14 s4.3/s4.6) + frozen-App wake
    private boolean mHooksReady = false;      // module READY / HELLO hooks=installed
    private long mGateOpenAt = 0;             // session ready time (hooks wait cap)
    private long mHooksWaitPingAt = 0;
    private long mConnectProgressAt = 0;      // last progress event while CONNECT in flight
    private boolean mChanReady = false;       // CHAN_READY seen for the current CONNECT
    private long mDeferConnectUntil = 0;      // defer G CONNECT while official App's own connect is in flight
    private long mLastDeferLogAt = 0;
    private long mLastWakeAt = 0;             // background wake throttle (frozen/unresponsive App)
    // v0.7.6: background-only App launch (docs/14 v0.7.6). Binding holds the BYD process at bound state
    // (never foreground); unbind on release (disconnectLink / connect fail), system manages the process.
    private BydConn mBydConn = null;
    private int mBydGen = 0;
    private boolean mBydBound = false;
    private long mBydBindAt = 0;              // v0.7.7: elapsedRealtime of the current bindService request (watchdog)
    private long mLastWakeBoundLogAt = 0;

    // v0.16: CDM presence -> direct CONNECT path (screen-off discovery on HyperOS; no PI samples, no RSSI)
    private boolean mCdmNear = false;         // current NEAR flow originated from onDeviceAppeared
    private long mCdmLastAppearedAt = 0;
    private long mCdmLastGoneAt = 0;
    private long mCdmLastTriggerAt = 0;       // dedup anchor for trigger
    private long mCdmSuppressUntil = 0;       // after LEFT done / manual_lock: ignore CDM triggers
    private long mCdmPendingAt = 0;           // appeared arrived while backoff/cooldown -> one catch-up retry
    // v0.17.0 (option C): motion gate + CDM failure backoff/pause + scan recovery
    private long mLastMotionAt = 0;           // last ArmGate motion (steps/sig-motion), elapsedRealtime
    private boolean mCdmPaused = false;       // MAX_CONSECUTIVE_FAIL consecutive CDM failures -> wait for motion
    private int mCdmFailCount = 0;

    // UNLOCK phases: 0 none, 1 sent awaiting CMD_RESULT, 2 timed out awaiting LOCKSTATE LOCK,
    // 3 retry scheduled, 4 retry sent awaiting CMD_RESULT
    private int mUnlockPhase = 0;
    private long mUnlockSentAt = 0;
    private int mUnlockRetryCount = 0;
    private long mUnlockRetryAt = 0;
    private boolean mUnlockWaitLockstate = false;
    private long mUnlockLockstateAt = 0;
    private int mState7Phase = 0;             // 0 none, 1 waiting PING status
    private long mState7At = 0;

    // WATCH_LEFT
    private long mWatchStartedAt = 0;
    private long mRelinkNextAt = 0;
    private int mRelinkAttempts = 0;

    // lock pull
    private int mLockQueryPurpose = 0;        // 0 none, 1 pre-lock LOCKSTATE
    private long mLockQueryAt = 0;
    private boolean mLockCmdPending = false;
    private long mLockSentAt = 0;
    private int mLockAttempts = 0;
    private long mLockRetryAt = 0;
    // v0.18.0/v0.19.0 lock flow: active from LEFT_CONFIRMED until finishLeft/cancel; purpose 0 none, 1 pre-lock, 2 VERIFY_LOCK
    private boolean mLockFlowActive = false;
    private String mLockFailReason = null;    // v0.20.0 A: gear_not_off / conflict carried into VERIFY_LOCK notification text
    private int mLastAppCmdId = 0;            // v0.20.0 C: last official-App onSendBtKeyCmd (record only)
    private long mLastAppCmdAt = 0;

    private long mLastAbortAt = 0;

    // IPC
    private String mNonce = "";
    private int mLastSeq = 0;
    private int mCmdSeq = 0;

    // FGS window
    private long mFgsUntil = 0;

    private final Runnable mTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mEnabled) return;
            try {
                tick();
            } catch (Throwable t) {
                GuardLog.e("tick ex " + t);
            }
            if (mEnabled) mH.postDelayed(this, 1000L);
        }
    };

    private GuardEngine(Context ctx) {
        mCtx = ctx;
        mThread = new HandlerThread("guard-fsm");
        mThread.start();
        mH = new Handler(mThread.getLooper());
        mSp = mCtx.getSharedPreferences("guard", Context.MODE_PRIVATE);
        GuardLog.init(mCtx);   // v0.7.4: was never called -> files/guard.log never written
        UsageLog.init(mCtx);   // v0.7.4: files/usage/usage-yyyyMMdd.log (docs/14 s4.7)
        loadConfig();
        restoreRuntime();
        mScan = new BleScan(mCtx, new BleScan.Listener() {
            @Override
            public void onBatch(List<ScanResult> list, String src) {
                post(new Runnable() {
                    @Override
                    public void run() {
                        handlePiBatch(list, src);
                    }
                });
            }

            @Override
            public void onScanError(final int code, final String src) {
                post(new Runnable() {
                    @Override
                    public void run() {
                        GuardLog.w("scan error code=" + code + " src=" + src);
                    }
                });
            }
        });
        mGate = new ArmGate(mCtx, mH, new ArmGate.Callback() {
            @Override
            public void onMotion(final String why) {
                // trigger-sensor callbacks may arrive on the main thread -> always hop to fsm thread
                post(new Runnable() {
                    @Override
                    public void run() {
                        onArmMotion(why);
                    }
                });
            }

            @Override
            public void onStill() {
                post(new Runnable() {
                    @Override
                    public void run() {
                        onArmStill();
                    }
                });
            }
        });
        rotateNonce();
        mH.post(new Runnable() {
            @Override
            public void run() {
                registerBtReceiver();
                if (mEnabled) {
                    UsageLog.setEnabled(true);
                    // v0.7.6: keep a persistent FGS while enabled so the ArmGate step-counter gets sensor
                    // access in background/screen-off (docs/14 v0.7.6). Best effort when started from a
                    // background context (Android 15 may reject; UI enable path always succeeds).
                    GuardKeepService.start(mCtx);
                }
                GuardLog.i("engine init enabled=" + mEnabled + " armed=" + mUnlockArmed + " lastLock=" + mLastKnownLock);
                if (mEnabled) {
                    startTicker();
                    sendCmd("PING");
                }
            }
        });
    }

    // ---------------- config / persistence ----------------

    private void loadConfig() {
        mEnabled = mSp.getBoolean("enabled", false);
        int u = mSp.getInt("unlock_fire", Thresholds.DEFAULT_UNLOCK_FIRE);
        int l = mSp.getInt("lock_fire", Thresholds.DEFAULT_LOCK_FIRE);
        mTh = Thresholds.of(u, l);
        mAnchorPreheat = mSp.getBoolean("anchor_preheat", false);
        mFgsWindowOnPull = mSp.getBoolean("fgs_window_on_pull", false);
        mPiNearFallback = mSp.getBoolean("pi_near_fallback", true);
        mAutoMac = mSp.getString("auto_mac", "");
        parseAutoMac(mAutoMac);
    }

    private void restoreRuntime() {
        mUnlockArmed = mSp.getBoolean("rt_armed", true);
        mLastKnownLock = mSp.getInt("rt_last_lock", 0);
        mLastLockAt = fromWall(mSp.getLong("rt_last_lock_wall", 0));
        mLastUnlockAckAt = fromWall(mSp.getLong("rt_unlock_ack_wall", 0));
        mSeenLock1AfterAck = mSp.getBoolean("rt_seen_lock1", false);
        mLastLockCmdAt = fromWall(mSp.getLong("rt_last_lock_cmd_wall", 0));
        mBackoffLevel = mSp.getInt("rt_backoff_level", 0);
        mBackoffUntil = fromWall(mSp.getLong("rt_backoff_until_wall", 0));
        mLastIssueAt = fromWall(mSp.getLong("rt_last_issue_wall", 0));
        mLastAmStartAt = fromWall(mSp.getLong("rt_last_am_start_wall", 0));
    }

    private void persistRuntime(long now) {
        mSp.edit()
                .putBoolean("rt_armed", mUnlockArmed)
                .putInt("rt_last_lock", mLastKnownLock)
                .putLong("rt_last_lock_wall", toWall(now, mLastLockAt))
                .putLong("rt_unlock_ack_wall", toWall(now, mLastUnlockAckAt))
                .putBoolean("rt_seen_lock1", mSeenLock1AfterAck)
                .putLong("rt_last_lock_cmd_wall", toWall(now, mLastLockCmdAt))
                .putInt("rt_backoff_level", mBackoffLevel)
                .putLong("rt_backoff_until_wall", toWall(now, mBackoffUntil))
                .putLong("rt_last_issue_wall", toWall(now, mLastIssueAt))
                .putLong("rt_last_am_start_wall", toWall(now, mLastAmStartAt))
                .putInt("rt_state", mState)
                .putLong("rt_watch_wall", mState == ST_WATCH_LEFT ? (System.currentTimeMillis() - (now - mWatchStartedAt)) : 0L)
                .apply();
    }

    private static long toWall(long now, long elapsed) {
        if (elapsed <= 0) return 0L;
        return System.currentTimeMillis() - (now - elapsed);
    }

    private static long fromWall(long wall) {
        if (wall <= 0) return 0L;
        long el = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - wall);
        return Math.max(0L, el);
    }

    public void setEnabled(final boolean on) {
        post(new Runnable() {
            @Override
            public void run() {
                doSetEnabled(on);
            }
        });
    }

    private void doSetEnabled(boolean on) {
        long now = SystemClock.elapsedRealtime();
        if (on == mEnabled) return;
        mEnabled = on;
        mSp.edit().putBoolean("enabled", on).apply();
        if (on) {
            UsageLog.setEnabled(true);
            boolean keepOk = GuardKeepService.start(mCtx); // v0.7.6: persistent connectedDevice FGS while enabled
            GuardLog.i("keep FGS start request (enable) -> " + (keepOk ? "sent" : "failed (background start?)"));
            mState = ST_IDLE;
            mUnlockArmed = true;
            mLastError = "";
            mBootOkAt = 0;
            mUnsupported = false;
            mLastKnownLock = 0;
            mLastLockAt = 0;
            mLastUnlockAckAt = 0;
            mSeenLock1AfterAck = false;
            mLastLockCmdAt = 0;
            mBackoffLevel = 0;
            mBackoffUntil = 0;
            mCooldownUntil = 0;
            mCooldownReason = "";
            mLastIssueAt = 0;
            mLastAmStartAt = 0;
            mLastAbortAt = 0;
            mSessAlive = false;
            mAuthOk = false;
            mHooksReady = false;
            mGateOpenAt = 0;
            mHooksWaitPingAt = 0;
            mConnectProgressAt = 0;
            mChanReady = false;
            mDeferConnectUntil = 0;
            mLastWakeAt = 0;
            mLockQueryPurpose = 0;
            mLockCmdPending = false;
            mLockRetryAt = 0;
            mLockFlowActive = false;
            mLockAttempts = 0;
            mLinkLost = false;
            resetNearFlow();
            clearPiWindow();
            clearLinkWin();
            rotateNonce();
            persistRuntime(now);
            GuardLog.i("guard ENABLED");
            startTicker();
            if (bootCheckNow()) {
                startAfterBootGate(now);
            } else {
                GuardLog.i("waiting boot gate (elapsed=" + (SystemClock.elapsedRealtime() / 1000) + "s buildType=" + buildType() + ")");
            }
            sendCmd("PING");
            updateStatus(now);
        } else {
            GuardLog.i("guard disabling");
            stopFgsWindowIfAny();
            // v0.7.5 red line: never force-stop the official App. Master off = stop scan / stop recording
            // + best-effort RSSI_STOP -> DISCONNECT only; the App's process lifetime belongs to the system.
            disconnectLink("guard disabled");
            GuardKeepService.stop(mCtx);
            GuardLog.i("keep FGS stop requested (disable)");
            stopPiScan();
            if (mGate != null) mGate.stop();
            resetNearFlow();
            mLockQueryPurpose = 0;
            mLockCmdPending = false;
            mLockRetryAt = 0;
            mLockFlowActive = false;
            mLockAttempts = 0;
            mState = ST_IDLE;
            mUnlockArmed = true;
            mBackoffLevel = 0;
            mBackoffUntil = 0;
            mCooldownUntil = 0;
            mFgsUntil = 0;
            persistRuntime(SystemClock.elapsedRealtime());
            updateStatus(SystemClock.elapsedRealtime());
            UsageLog.setEnabled(false);
        }
    }

    public void applyConfig(final int unlockFire, final int lockFire, final boolean preheat,
                            final boolean fgsWindow, final boolean piNear) {
        post(new Runnable() {
            @Override
            public void run() {
                int u = unlockFire, l = lockFire;
                boolean invalid = !Thresholds.validAnchors(u, l);
                if (invalid) {
                    u = Thresholds.DEFAULT_UNLOCK_FIRE;
                    l = Thresholds.DEFAULT_LOCK_FIRE;
                    GuardLog.w("anchors invalid (" + unlockFire + "/" + lockFire + ") -> defaults");
                }
                mTh = Thresholds.of(u, l);
                mAnchorPreheat = preheat;
                mFgsWindowOnPull = fgsWindow;
                mPiNearFallback = piNear;
                mSp.edit().putInt("unlock_fire", u).putInt("lock_fire", l)
                        .putBoolean("anchor_preheat", preheat)
                        .putBoolean("fgs_window_on_pull", fgsWindow)
                        .putBoolean("pi_near_fallback", piNear).apply();
                GuardLog.i("config anchors UNLOCK_FIRE=" + mTh.unlockFire + " LOCK_FIRE=" + mTh.lockFire
                        + " -> PREP=" + mTh.unlockPrep + " PULL=" + mTh.pullAbs + " GATE=" + mTh.connectGate
                        + " LOCK_PREP=" + mTh.lockPrep + " FAST=" + mTh.nearFast + " BREAK=" + mTh.breakStrong
                        + " preheat=" + preheat + " fgsWindow=" + fgsWindow + " piNear=" + piNear);
                updateStatus(SystemClock.elapsedRealtime());
            }
        });
    }

    public Thresholds thresholds() {
        return mTh;
    }

    public boolean isEnabled() {
        return mEnabled;
    }

    public String statusText() {
        return mStatusText;
    }

    public int state() {
        return mState;
    }

    private void startTicker() {
        mH.removeCallbacks(mTickRunnable);
        mH.postDelayed(mTickRunnable, 200L);
    }

    private void startAfterBootGate(long now) {
        mGate.start();
        long watchWall = mSp.getLong("rt_watch_wall", 0);
        if (mState == ST_IDLE && mSp.getInt("rt_state", ST_IDLE) == ST_WATCH_LEFT && watchWall > 0
                && System.currentTimeMillis() - watchWall < Thresholds.WATCH_LEFT_MAX_MS) {
            mState = ST_WATCH_LEFT;
            mWatchStartedAt = fromWall(watchWall);
            mAuthOk = true;
            mLastLinkAt = now;
            mLinkLost = false;
            mLinkStaleLogged = false;
            GuardLog.i("restored WATCH_LEFT (age " + ((System.currentTimeMillis() - watchWall) / 1000) + "s)");
            sendCmd("PING");
        } else {
            mState = ST_ARMED;
            GuardLog.i("-> ARMED (start)");
            startPiScan();
        }
        persistRuntime(now);
        updateStatus(now);
    }

    // ---------------- boot gate / env ----------------

    private String buildType() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class).invoke(null, "ro.build.type");
            return String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    private boolean bootCheckNow() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String bc = (String) sp.getMethod("get", String.class).invoke(null, "sys.boot_completed");
            String bt = String.valueOf(sp.getMethod("get", String.class).invoke(null, "ro.build.type"));
            boolean ok = "1".equals(bc) && "user".equals(bt) && SystemClock.elapsedRealtime() >= 40000L;
            if (ok) {
                mBootOkAt = SystemClock.elapsedRealtime();
                GuardLog.i("boot gate ok: ro.build.type=user elapsed=" + (SystemClock.elapsedRealtime() / 1000) + "s");
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean bootReady() {
        return mBootOkAt > 0;
    }

    private boolean btOn() {
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            return ad != null && ad.isEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean locationOn() {
        try {
            LocationManager lm = (LocationManager) mCtx.getSystemService(Context.LOCATION_SERVICE);
            return lm != null && lm.isLocationEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean notifGranted() {
        try {
            return mCtx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean batteryIgnored() {
        try {
            PowerManager pm = (PowerManager) mCtx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(mCtx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void registerBtReceiver() {
        if (mBtReceiver != null) return;
        mBtReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int st = intent == null ? -1 : intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                post(new Runnable() {
                    @Override
                    public void run() {
                        handleBtState(st);
                    }
                });
            }
        };
        mCtx.registerReceiver(mBtReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
    }

    private void handleBtState(int st) {
        GuardLog.i("BT state=" + st + " state=" + ST_NAMES[mState]);
        if (st == BluetoothAdapter.STATE_ON) {
            if (mEnabled && mState == ST_ARMED && bootReady() && !mScan.isPiScanning()) startPiScan();
        } else if (st == BluetoothAdapter.STATE_OFF) {
            stopFgsWindowIfAny();
            if (mScan.isPiScanning()) {
                mScan.stopPi();
                GuardLog.w("PI scan stopped (BT off)");
            }
        }
    }

    // ---------------- ArmGate callbacks ----------------

    private void onArmMotion(String why) {
        long now = SystemClock.elapsedRealtime();
        mMotionActive = true;
        mLastMotionAt = now; // v0.17.0 B: CDM trigger motion gate (recent motion only; never for leave)
        if (mCdmPaused) {
            mCdmPaused = false;
            mCdmFailCount = 0;
            GuardLog.i("CDM trigger pause cleared by motion (" + why + ")");
        }
        GuardLog.i("ArmGate motion (" + why + ")");
        if (!mEnabled) return;
        if (mState == ST_IDLE) {
            if (!bootReady()) {
                GuardLog.w("motion but boot gate not ready");
                return;
            }
            mState = ST_ARMED;
            persistRuntime(now); // v0.7.9: keep guard.xml rt_state in sync with IDLE->ARMED (motion)
            GuardLog.i("-> ARMED (motion)");
            startPiScan();
            maybePreheat(now);
        } else if (mState == ST_ARMED || mState == ST_COOLDOWN) {
            if (!mScan.isPiScanning()) startPiScan();
            maybePreheat(now);
        } else {
            GuardLog.i("session active, disarm deferred");
        }
        maybeScanRecovery(now);
        maybeCdmMotionCatchUp(now);
        updateStatus(now);
    }

    /**
     * v0.18.0: motion just became fresh while a recent appeared was ignored for lack of motion
     * (06:27:50 appeared ignored -> 06:27:52 steps+10 -> next appeared 40 s later = 30 s delay).
     * Trigger immediately using the recent appeared (TTL 120 s, after last suppress window).
     */
    private void maybeCdmMotionCatchUp(long now) {
        if (!CdmRules.motionCatchUpDue(mEnabled, bootReady(), btOn(), CdmRules.macUsable(mAutoMac),
                screenInteractive(), mAuthOk, mState == ST_ARMED, mCdmPaused, now, mCdmLastTriggerAt,
                mBackoffUntil, mCdmSuppressUntil, mCdmLastAppearedAt)) return;
        GuardLog.i("CDM motion catch-up: last appeared " + ((now - mCdmLastAppearedAt) / 1000)
                + "s ago + motion fresh -> trigger now (no wait for next appeared)");
        cdmTriggerNear(now, "motion catch-up");
    }

    /** v0.17.0 optional (MOD ScanRecoveryPolicy): motion + stale scan registration (>=5 min) + ARMED + not connected. */
    private void maybeScanRecovery(long now) {
        if (!CdmRules.scanRecoveryDue(mEnabled, mScan != null && mScan.isPiScanning(), mState == ST_ARMED,
                mSessAlive || mAuthOk, screenInteractive(), mScanStartedAt, now)) return;
        GuardLog.i("scan recovery: PI scan registered " + ((now - mScanStartedAt) / 1000)
                + "s ago, motion + ARMED + not connected -> re-register");
        stopPiScan();
        startPiScan();
    }

    private void onArmStill() {
        long now = SystemClock.elapsedRealtime();
        mMotionActive = false;
        GuardLog.i("ArmGate still (10 min)");
        if (!mEnabled) return;
        if (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT) {
            GuardLog.i("session active, disarm deferred");
            return;
        }
        stopFgsWindowIfAny();
        stopPiScan();
        if (mState != ST_IDLE) {
            mState = ST_IDLE;
            persistRuntime(now); // v0.7.9: persist IDLE (reviewer 02:25: rt_state stayed ARMED after ArmGate still)
            GuardLog.i("-> IDLE (still)");
        }
        updateStatus(now);
    }

    private void maybePreheat(long now) {
        if (!mAnchorPreheat || !mUnlockArmed) return;
        if (now < mBackoffUntil) return;
        if (mLastPreheatAt > 0 && now - mLastPreheatAt < 600000L) return;
        try {
            long lat = mSp.getLong("anchor_lat_e6", Long.MIN_VALUE);
            long lng = mSp.getLong("anchor_lng_e6", Long.MIN_VALUE);
            long at = mSp.getLong("anchor_at", 0);
            if (lat == Long.MIN_VALUE || at == 0 || System.currentTimeMillis() - at > 30L * 86400000L) {
                GuardLog.i("preheat skipped: no anchor");
                return;
            }
            LocationManager lm = (LocationManager) mCtx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            Location cur = lastLocation(lm);
            if (cur == null) {
                GuardLog.i("preheat skipped: no current location");
                return;
            }
            float[] d = new float[1];
            Location.distanceBetween(lat / 1e6, lng / 1e6, cur.getLatitude(), cur.getLongitude(), d);
            if (d[0] <= 150f) {
                mLastPreheatAt = now;
                GuardLog.i("preheat: " + (int) d[0] + "m <= 150m -> bg launch");
                doAmStart(now, "anchor preheat");
            } else {
                GuardLog.i("preheat skipped: " + (int) d[0] + "m > 150m");
            }
        } catch (Throwable t) {
            GuardLog.w("preheat ex " + t);
        }
    }

    private Location lastLocation(LocationManager lm) {
        Location best = null;
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable t) {
                }
            }
        } catch (Throwable t) {
        }
        return best;
    }

    private void recordAnchorLocation() {
        try {
            LocationManager lm = (LocationManager) mCtx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            Location cur = lastLocation(lm);
            if (cur != null) {
                mSp.edit().putLong("anchor_lat_e6", (long) (cur.getLatitude() * 1e6))
                        .putLong("anchor_lng_e6", (long) (cur.getLongitude() * 1e6))
                        .putLong("anchor_at", System.currentTimeMillis()).apply();
                GuardLog.i("anchor location recorded");
            }
        } catch (Throwable t) {
        }
    }

    // ---------------- tick ----------------

    private void tick() {
        long now = SystemClock.elapsedRealtime();
        if (mBootOkAt == 0) {
            if (!bootCheckNow()) {
                updateStatus(now);
                return;
            }
            startAfterBootGate(now);
        }

        // 1. session liveness (HB 1 Hz during session, HELLO on PING)
        if (mSessAlive && now - mLastSessAt > Thresholds.HB_DEAD_MS) {
            mSessAlive = false;
            boolean hadAuth = mAuthOk;
            mAuthOk = false; // v0.7.4: stale auth must not drive PI_NEAR / onLinkNear without a session
            GuardLog.w("SESSION LOST (no HELLO/HB for " + (now - mLastSessAt) + "ms)"
                    + (hadAuth ? " -> mAuthOk=false" : ""));
        }
        // 1b. frozen/unresponsive App wake (v0.7.5): never force-stop; if an active session goes silent
        // (HB is 1 Hz), resume the existing process with am start (warm resume 39-62 ms; throttled).
        boolean wakeState = (mState == ST_LAUNCHED || mState == ST_WATCH_LEFT
                || (mState == ST_NEAR && mSessAlive));
        if (wakeState && mLastSessAt > 0 && now - mLastSessAt > ConnectRules.WAKE_SILENCE_MS) {
            wakeApp(now, "session silent " + ((now - mLastSessAt) / 1000) + "s");
        }
        // 1c. v0.7.7 binding watchdog: bindService accepted but neither onServiceConnected nor any module
        // event within BIND_CONNECT_TIMEOUT_MS -> the binding is stale (process died/ANR before connect):
        // unbind and rebind (normal state schedules keep the cadence; no tight loop).
        if (mBydConn != null && !mBydBound && mBydBindAt > 0
                && now - mBydBindAt >= ConnectRules.BIND_CONNECT_TIMEOUT_MS
                && mLastSessAt < mBydBindAt) {
            GuardLog.w("bg launch: bind watchdog " + (ConnectRules.BIND_CONNECT_TIMEOUT_MS / 1000)
                    + "s (no onServiceConnected/HELLO) -> unbind + rebind");
            bydUnbind("bind watchdog timeout");
            if (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT) {
                if (!bgBind(now, "bind watchdog rebind")) bgForegroundServiceFallback(now, "bind watchdog rebind");
            }
        }
        // 1d. v0.7.7 LAUNCHED session-lost recovery: no session for LAUNCHED_LOST_RECOVER_MS -> back to NEAR
        // (re-open CONNECT gate + rebind); previously LAUNCHED with auth=0/session=0 did nothing forever.
        if (mState == ST_LAUNCHED && !mSessAlive && !mAuthOk && mLastSessAt > 0
                && now - mLastSessAt >= ConnectRules.LAUNCHED_LOST_RECOVER_MS) {
            recoverLaunched(now);
        }
        // 1e. v0.7.8 binding-regression (reviewer 00:50): release an authed session that never unlocks in
        // ARMED / NEAR / LAUNCHED too (not only LAUNCHED). Without this, official-App self-connect in
        // ARMED/NEAR with mAuthOk=true stayed "authed" forever when RSSI never reached UNLOCK_FIRE.
        maybeReleaseAuthed(now);
        // 1f. v0.16 CDM catch-up retry: an onDeviceAppeared arrived while backoff/cooldown blocked the trigger
        if (mCdmPendingAt > 0) {
            if (CdmRules.pendingExpired(true, now, mCdmLastAppearedAt)) {
                mCdmPendingAt = 0;
                GuardLog.i("CDM pending retry expired (" + (CdmRules.PRESENT_TTL_MS / 1000) + "s since last appeared)");
            } else if (CdmRules.retryDue(true, mEnabled, screenInteractive(), CdmRules.macUsable(mAutoMac),
                    mState == ST_ARMED, mCdmPaused, now, mBackoffUntil, mCdmLastAppearedAt, mLastMotionAt)) {
                mCdmPendingAt = 0;
                cdmTriggerNear(now, "catch-up retry");
            }
        }
        // 2. keepalive PING in session states (keeps M's lastGuardCmdAt fresh -> HB 1 Hz)
        if ((mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT)
                && now - mLastCmdAt >= Thresholds.PING_KEEPALIVE_MS) {
            sendCmd("PING");
        }
        // 3. PI silence / no-sample gap (only while PI scanning and LINK not active)
        boolean linkActive = (mState == ST_WATCH_LEFT && !mLinkLost);
        if (mScan.isPiScanning() && !linkActive) {
            long ref = Math.max(mScanStartedAt, mLastPiRawAt);
            if (mLastPiRawAt == 0) ref = mScanStartedAt;
            long gap = now - ref;
            if (gap >= Thresholds.PI_NO_SAMPLE_GAP && !mGapLogged) {
                mGapLogged = true;
                mPiGate.clear();
                mPiWeakStreak = 0;
                GuardLog.w("PI_NO_SAMPLE_GAP " + (gap / 1000) + "s: clear window only (not LEFT, no re-arm)");
                if (mState == ST_WATCH_LEFT && mLinkLost) {
                    onLeftConfirmed(now, "no-sample-fallback");
                }
            }
            if (gap >= Thresholds.SILENCE_REARM_MS && !mUnlockArmed && !mSessAlive) {
                mUnlockArmed = true;
                persistRuntime(now);
                GuardLog.i("silence re-arm: no sample for " + (gap / 1000) + "s -> unlockArmed=true");
            }
        }
        // 4. cooldown expiry
        if (mState == ST_COOLDOWN && now >= mCooldownUntil) {
            mState = ST_ARMED;
            mCooldownUntil = 0;
            String r = mCooldownReason;
            mCooldownReason = "";
            GuardLog.i("cooldown end (" + r + ") -> ARMED");
            persistRuntime(now); // v0.7.9: keep rt_state in sync with FSM transitions
            if (!mSessAlive) scheduleBydUnbind(1500L, "cooldown end, no session");
            if (mEnabled && !mScan.isPiScanning()) startPiScan();
        }
        // 5. NEAR / LAUNCHED
        if (mState == ST_NEAR) tickNear(now);
        if (mState == ST_LAUNCHED) tickLaunched(now);
        // 6. unlock phases
        tickUnlock(now);
        // 7. lock query / lock cmd
        if (mLockQueryPurpose == 1 && now - mLockQueryAt > Thresholds.LOCKSTATE_TIMEOUT_MS) {
            resolvePrelockQuery(-1, now, "timeout");
        }
        if (mLockQueryPurpose == 2 && now - mLockQueryAt > Thresholds.LOCKSTATE_TIMEOUT_MS) {
            resolveLockVerify(-1, now, "timeout");
        }
        if (mLockCmdPending && now - mLockSentAt > Thresholds.LOCK_TIMEOUT_MS) {
            onLockTimeout(now);
        }
        if (mLockRetryAt > 0 && now >= mLockRetryAt) {
            mLockRetryAt = 0;
            if (mLockFlowActive && mState == ST_WATCH_LEFT) {
                sendLockCmd(now); // v0.19.0: only attempt 2 (never more than LOCK_MAX_ATTEMPTS)
            } else {
                GuardLog.w("LOCK retry dropped (flow inactive, state=" + ST_NAMES[mState] + ")");
                mLockFlowActive = false;
            }
        }
        // 8. WATCH_LEFT
        if (mState == ST_WATCH_LEFT) tickWatch(now);
        // 9. FGS window expiry
        if (mFgsUntil > 0 && now >= mFgsUntil) stopFgsWindowIfAny();
        // 10. scan retry
        if (mScanRetryAt > 0 && now >= mScanRetryAt) {
            mScanRetryAt = 0;
            startPiScan();
        }
        updateStatus(now);
        // 11. usage log 5 s snapshot (docs/14 s4.7; only while the master switch is enabled)
        if (UsageLog.isEnabled() && now - mLastSnapAt >= Thresholds.USAGE_SNAP_MS) {
            mLastSnapAt = now;
            UsageLog.snapshot(buildUsageSnap(now));
        }
    }

    private void tickNear(long now) {
        if (mConnectSent) return;
        if (mAuthOk) return; // v0.7.4: already connected & authed (user-opened App / ACT_SESSION): no CONNECT, no gate timeout, LINK near unlocks
        if (mSessAlive) {
            if (mGateDeadline == 0) {
                onSessionReady(now);
            } else if (now > mGateDeadline) {
                gateTimeout(now);
                return;
            } else {
                evaluateConnectGate(now); // re-check each tick: hooks READY / defer expiry / fresh gate sample
            }
            if (mState == ST_NEAR && mSessAlive && !mHooksReady
                    && now - mHooksWaitPingAt >= ConnectRules.HOOKS_PING_MS) {
                mHooksWaitPingAt = now;
                sendCmd("PING"); // fast handshake: HELLO(PING) carries hooks=installed until READY arrives
            }
            return;
        }
        if (mAmStartInFlight || mPidofChecking) return;
        if (mAmStartAttempts == 0) {
            if (mNearAmBaseAt == 0) mNearAmBaseAt = now;
            doAmStart(now, "PULL");
            return;
        }
        if (mNearAmBaseAt == 0) mNearAmBaseAt = now;
        long since = now - mNearAmBaseAt;
        int nextAttempt = mAmStartAttempts + 1;
        if (nextAttempt <= Thresholds.AM_START_MAX_ATTEMPTS) {
            long off = LockRules.amStartOffsetMs(nextAttempt);
            if (since >= off) doAmStart(now, "retry " + (nextAttempt - 1));
        } else if (since >= Thresholds.SESSION_WAIT_MS) {
            mPidofChecking = true;
            RootShell.exec("pidof " + PKG_APP, new RootShell.Cb() {
                @Override
                public void onDone(final int code, final String out) {
                    post(new Runnable() {
                        @Override
                        public void run() {
                            mPidofChecking = false;
                            if (mState != ST_NEAR || mConnectSent) return;
                            long t = SystemClock.elapsedRealtime();
                            boolean alive = out != null && out.trim().length() > 0;
                            if (alive) {
                                mLastError = "模块未加载（App 在跑但无 HELLO）";
                                GuardLog.w("no session at " + (Thresholds.SESSION_WAIT_MS / 1000)
                                        + "s: pidof alive -> 模块未加载 -> "
                                        + (mCdmNear ? "CDM failure backoff" : "COOLDOWN 60s"));
                                scheduleBydUnbind(800L, "no session (module not loaded)");
                                if (mCdmNear) cdmFailureExit(t, "no session (module not loaded)");
                                else enterCooldown(t, Thresholds.COOLDOWN_MS, "no session (module not loaded)");
                            } else if (mAmRounds < Thresholds.MAX_AM_ROUNDS) {
                                mAmRounds++;
                                mLastError = "App 未起/被 ANR 杀，重试一轮";
                                GuardLog.w("no session at " + (Thresholds.SESSION_WAIT_MS / 1000)
                                        + "s: pidof empty -> start round " + mAmRounds + "/" + Thresholds.MAX_AM_ROUNDS);
                                mAmStartAttempts = 0;
                                mNearAmBaseAt = t;
                                doAmStart(t, "round " + mAmRounds);
                            } else {
                                mLastError = "App 启动失败/被 ANR 杀（" + Thresholds.MAX_AM_ROUNDS + " 轮）";
                                GuardLog.w("no session after " + Thresholds.MAX_AM_ROUNDS + " rounds -> "
                                        + (mCdmNear ? "CDM failure backoff" : "COOLDOWN 60s"));
                                scheduleBydUnbind(800L, "no session (2 rounds)");
                                if (mCdmNear) cdmFailureExit(t, "no session (2 rounds)");
                                else enterCooldown(t, Thresholds.COOLDOWN_MS, "no session (2 rounds)");
                            }
                        }
                    });
                }
            });
        }
    }

    /** v0.7.7: LAUNCHED lost its session (killed/ANR/frozen too long) -> fall back to NEAR and re-gate + rebind. */
    private void recoverLaunched(long now) {
        long silent = mLastSessAt > 0 ? (now - mLastSessAt) : -1;
        boolean cdm = mCdmNear;
        GuardLog.w("LAUNCHED session lost " + (silent / 1000) + "s -> back to NEAR" + (cdm ? " (cdm)" : "") + " (re-gate + bg bind)");
        mLastError = "会话丢失，回到 NEAR 重走靠近流程";
        resetNearFlow();
        mCdmNear = cdm; // v0.16: keep CDM origin so the gate does not require a fresh PI sample
        mState = ST_NEAR;
        mNearStartedAt = now;
        mNearAmBaseAt = now;
        mGateDeadline = 0;
        mGateOpenAt = 0;
        mAuthOk = false;
        mSessAlive = false;
        mConnectSent = false;
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
        doAmStart(now, cdm ? "CDM launched recover" : "launched recover");
        updateStatus(now);
    }

    /**
     * v0.7.8 (reviewer 00:50): unified authed release for ARMED / NEAR / LAUNCHED.
     *  - link stale >= LINK_STALE_MS (10 s without RSSI)
     *  - or authed >= LAUNCHED_HOLD_MS (120 s) without unlock
     * WATCH_LEFT keeps its own 3 min timeout/relink; COOLDOWN keeps unlock-fail retry semantics.
     */
    private void maybeReleaseAuthed(long now) {
        if (!mAuthOk) return;
        if (mState != ST_ARMED && mState != ST_NEAR && mState != ST_LAUNCHED) return;
        int rel = ConnectRules.authedRelease(mLastLinkAt, mAuthOkAt, now);
        if (rel == ConnectRules.REL_LINK_STALE) {
            long ref = Math.max(mLastLinkAt, mAuthOkAt);
            releaseAuthed(now, "link stale " + ((now - ref) / 1000) + "s");
        } else if (rel == ConnectRules.REL_HOLD) {
            releaseAuthed(now, "hold " + (ConnectRules.LAUNCHED_HOLD_MS / 1000) + "s without unlock");
        }
    }

    /** v0.7.7/0.7.8: release an authed session that is no longer useful (link lost / never unlocked). */
    private void releaseAuthed(long now, String why) {
        boolean launched = (mState == ST_LAUNCHED);
        String tag = launched ? "LAUNCHED" : (ST_NAMES[mState] + " authed");
        String reason = launched ? ("launched " + why) : (ST_NAMES[mState].toLowerCase(Locale.US) + " " + why);
        GuardLog.w(tag + " release (" + why + ") -> disconnect + backoff (App untouched)");
        disconnectLink(reason);
        enterBackoff(now, reason);
        stopFgsWindowIfAny();
        resetNearFlow();
        mState = ST_ARMED;
        mAuthOk = false;
        mLinkLost = false;
        clearLinkWin();
        clearPiWindow();
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st (enterBackoff persisted pre-release state)
        updateStatus(now);
    }

    private void tickLaunched(long now) {
        if (mAuthOk) return;
        // v0.7.5 event-driven CONNECT: retry only after an explicit delay, or after a window with NO progress.
        if (mNextConnectAt > 0) {
            if (now >= mNextConnectAt) {
                mNextConnectAt = 0;
                sendConnect(now, "retry");
            }
            return;
        }
        if (!mConnectSent) {
            if (mDeferConnectUntil > 0 && now >= mDeferConnectUntil) {
                mDeferConnectUntil = 0;
                GuardLog.i("official App connect grace over -> send CONNECT");
                sendConnect(now, "after app-connect grace");
            }
            return;
        }
        long win = ConnectRules.waitWindowMs(mChanReady);
        if (now - mConnectProgressAt > win) {
            GuardLog.w("CONNECT no progress for " + ((now - mConnectProgressAt) / 1000)
                    + "s (chanReady=" + mChanReady + ", window=" + (win / 1000) + "s) -> timeout");
            onConnectTimeout(now);
        }
    }

    private void tickUnlock(long now) {
        if (mState7Phase == 1 && now - mState7At > 400L) {
            mState7Phase = 0;
            if (!mSuccess) {
                GuardLog.w("state7: success=false -> reconnect (CONNECT)");
                if (mState == ST_LAUNCHED || mState == ST_NEAR) sendConnect(now, "state7 reconnect");
            } else {
                if (mUnlockRetryCount < 1) scheduleUnlockRetry(now, 10000L, "state7");
                else {
                    mUnlockPhase = 0;
                    enterCooldown(now, Thresholds.UNLOCK_FAIL_COOLDOWN_MS, "state7");
                }
            }
        }
        if ((mUnlockPhase == 1 || mUnlockPhase == 4) && now - mUnlockSentAt > Thresholds.UNLOCK_TIMEOUT_MS) {
            if (mUnlockPhase == 1) {
                GuardLog.w("UNLOCK timeout 1.5s -> LOCKSTATE check");
                mUnlockPhase = 2;
                mUnlockWaitLockstate = true;
                mUnlockLockstateAt = now;
                sendCmd("LOCKSTATE");
            } else {
                GuardLog.w("UNLOCK retry timeout 1.5s");
                mUnlockPhase = 0;
                mLastError = "解锁超时";
                enterCooldown(now, Thresholds.UNLOCK_FAIL_COOLDOWN_MS, "unlock timeout");
            }
        } else if (mUnlockPhase == 2 && mUnlockWaitLockstate && now - mUnlockLockstateAt > Thresholds.LOCKSTATE_TIMEOUT_MS) {
            mUnlockWaitLockstate = false;
            GuardLog.w("UNLOCK timeout: LOCKSTATE unknown");
            resolveUnlockUnknown(now);
        }
        if (mUnlockRetryAt > 0 && now >= mUnlockRetryAt) {
            mUnlockRetryAt = 0;
            mUnlockRetryCount++;
            mUnlockPhase = 4;
            mUnlockSentAt = now;
            mLastIssueAt = now;
            GuardLog.i("UNLOCK retry #" + mUnlockRetryCount);
            sendCmd("UNLOCK");
        }
    }

    private void tickWatch(long now) {
        if (!mLinkLost) {
            long ref = mLastLinkAt > 0 ? mLastLinkAt : mWatchStartedAt;
            if (!mLinkStaleLogged && mAuthOk && now - ref > Thresholds.LINK_STALE_LOG_MS) {
                mLinkStaleLogged = true;
                GuardLog.w("LINK_STALE (5s without RSSI)");
            }
            if (now - ref > Thresholds.LINK_STALE_MS) {
                onLinkLost(now, "RSSI stale 10s");
            }
        } else {
            if (now >= mRelinkNextAt) relinkStep(now);
        }
        if (now - mWatchStartedAt >= Thresholds.WATCH_LEFT_MAX_MS) {
            watchTimeout(now);
        }
    }

    // ---------------- PI scan control ----------------

    private void startPiScan() {
        long now = SystemClock.elapsedRealtime();
        if (mScan.isPiScanning()) return;
        if (!bootReady()) {
            GuardLog.w("scan start blocked: boot gate");
            return;
        }
        if (!btOn()) {
            GuardLog.w("scan start: bluetooth off");
            return;
        }
        boolean ok = mScan.startPi();
        if (ok) {
            mScanStartedAt = now;
            mLastPiRawAt = now;
            mGapLogged = false;
            mScanFailCount = 0;
            mScanRetryAt = 0;
            GuardLog.i("PI scan started (UUID filter, LOW_POWER)");
        } else {
            mScanFailCount++;
            long delay = mScanFailCount == 1 ? 5000L : (mScanFailCount == 2 ? 10000L : 20000L);
            mScanRetryAt = now + delay;
            GuardLog.w("PI scan start FAILED (" + mScanFailCount + ") -> retry in " + (delay / 1000) + "s");
        }
    }

    private void stopPiScan() {
        if (mScan.isPiScanning()) {
            mScan.stopPi();
            GuardLog.i("PI scan stopped");
        }
        clearPiWindow();
        mGapLogged = false;
    }

    private void startFgsWindow(long now) {
        if (mFgsUntil > 0) {
            mFgsUntil = now + Thresholds.FGS_WINDOW_MS;
            return;
        }
        if (!bootReady()) return;
        if (mScan.startFgsWindow()) {
            mFgsUntil = now + Thresholds.FGS_WINDOW_MS;
            GuardLog.i("FGS speed window start (<=2 min, LOW_LATENCY callback)");
        } else {
            GuardLog.w("FGS speed window start failed");
        }
    }

    private void stopFgsWindowIfAny() {
        if (mFgsUntil > 0 || mScan.isFgsOn()) {
            mScan.stopFgsWindow();
            mFgsUntil = 0;
            GuardLog.i("FGS speed window stop");
        }
    }

    // ---------------- PI samples ----------------

    public void onBatchFromReceiver(final List<ScanResult> list, final String src) {
        post(new Runnable() {
            @Override
            public void run() {
                handlePiBatch(list, src);
            }
        });
    }

    private void handlePiBatch(List<ScanResult> list, String src) {
        if (!mEnabled || list == null || list.isEmpty()) return;
        if (!bootReady()) return;
        long now = SystemClock.elapsedRealtime();
        int best = -127;
        for (ScanResult r : list) {
            try {
                if (isOurCar(r) && r.getRssi() > best) best = r.getRssi();
            } catch (Throwable t) {
            }
        }
        if (best == -127) return;
        acceptPi(best, now, src);
    }

    private boolean isOurCar(ScanResult r) {
        if (r == null) return false;
        ScanRecord rec = r.getScanRecord();
        if (rec == null) return false;
        List<ParcelUuid> uuids = rec.getServiceUuids();
        boolean uuidHit = false;
        if (uuids != null) {
            for (ParcelUuid u : uuids) {
                if (u != null && BleScan.SERVICE_UUID.equalsIgnoreCase(u.toString())) {
                    uuidHit = true;
                    break;
                }
            }
        }
        if (!uuidHit) return false; // service UUID MUST match (A2)
        byte[] mac = mAutoMacBytes;
        if (mac == null) return true; // autoMac not yet known -> UUID alone
        SparseArray<byte[]> mfr = rec.getManufacturerSpecificData();
        if (mfr == null) return false;
        int wantId = (mac[0] & 0xff) | ((mac[1] & 0xff) << 8);
        for (int k = 0; k < mfr.size(); k++) {
            int id = mfr.keyAt(k);
            byte[] data = mfr.valueAt(k);
            if (id != wantId || data == null) continue;
            if (data.length >= 6 && data[0] == mac[0] && data[1] == mac[1] && data[2] == mac[2]
                    && data[3] == mac[3] && data[4] == mac[4] && data[5] == mac[5]) return true;
            if (data.length >= 4 && data[0] == mac[2] && data[1] == mac[3] && data[2] == mac[4] && data[3] == mac[5]) return true;
        }
        return false;
    }

    private void acceptPi(int rssi, long now, String src) {
        // cluster dedupe: same batch is already collapsed to max; within PI_DEDUP_MS of last accepted sample = same cluster
        if (mLastPiAt > 0 && now - mLastPiAt < Thresholds.PI_DEDUP_MS && mLastPiRssi > -127) {
            if (rssi > mLastPiRssi) {
                mLastPiRssi = rssi;
                mPiGate.replaceLast(rssi);
                mLastPiRawAt = now;
                GuardLog.i("PI " + src + " merge-cluster rssi=" + rssi + " med=" + mPiGate.median());
                evaluatePi(rssi, now, false);
            } else {
                mLastPiRawAt = now;
            }
            return;
        }
        int act = mPiGate.feed(rssi);
        if (act == PiGate.ACT_DROP) {
            GuardLog.w("OUTLIER rssi=" + rssi + " med=" + mPiGate.median() + " (> " + Thresholds.OUTLIER_DB
                    + "dB) dropped hold=" + mPiGate.isHold() + " lastRejected=" + mPiGate.lastRejected());
            return;
        }
        mLastPiAt = now;
        mLastPiRssi = rssi;
        mLastPiRawAt = now;
        mGapLogged = false;
        if (act == PiGate.ACT_RECOVER) {
            GuardLog.i("OUTLIER recover rssi=" + rssi + " med=" + mPiGate.median() + " n=" + mPiGate.size()
                    + " (window only, no trigger)");
            return;
        }
        if (act == PiGate.ACT_SHIFT) {
            GuardLog.i("OUTLIER level-shift rssi=" + rssi + " -> window reset, med=" + mPiGate.median() + " (may trigger)");
        }
        GuardLog.i("PI " + src + " rssi=" + rssi + " med=" + mPiGate.median() + " n=" + mPiGate.size());
        evaluatePi(rssi, now, true);
    }

    private void evaluatePi(int rssi, long now, boolean isNew) {
        if (mState == ST_IDLE) return;
        boolean connected = (mState == ST_WATCH_LEFT && !mLinkLost);
        if (isNew) {
            if (rssi <= mTh.lockPrep) mPiWeakStreak++;
            else mPiWeakStreak = 0;
            if (rssi >= mTh.unlockFire) mPiNearStreak++;
            else mPiNearStreak = 0;
        }
        int med = mPiGate.median();
        if (!mUnlockArmed) {
            if (!connected && isNew && mPiWeakStreak >= 3) {
                GuardLog.i("LEFT_PI: 3 samples <= " + mTh.lockPrep + " (med=" + med + ")");
                if (mState == ST_WATCH_LEFT) {
                    onLeftConfirmed(now, "LEFT_PI");
                    return;
                }
                mUnlockArmed = true;
                persistRuntime(now);
                GuardLog.i("unlockArmed=true (LEFT_PI)");
            }
            if (rssi >= mTh.pullAbs) logNearIgnored(now, rssi);
            return;
        }
        boolean broke = false;
        if (rssi >= mTh.breakStrong) broke = breakStrong(now, rssi, "PI");
        if (mState == ST_COOLDOWN) return;
        if (mState == ST_WATCH_LEFT) {
            if (mLinkLost && isNew && mPiWeakStreak >= 3) onLeftConfirmed(now, "LEFT_PI");
            return;
        }
        if (mState == ST_NEAR) {
            if (mAuthOk) return; // v0.7.4: session alive & authed (manual App connect): LINK near handles unlock; no CONNECT, no cancel
            if (!mConnectSent) {
                if (mSessAlive && mLastPiAt > 0 && now - mLastPiAt <= Thresholds.PI_FRESH_MS && rssi >= mTh.connectGate) {
                    evaluateConnectGate(now); // v0.7.5: single gate path (hooks READY wait / official-App defer / gate sample)
                } else if (isNew && mPiWeakStreak >= 3) {
                    cancelNear(now, "3 weak samples <= " + mTh.lockPrep);
                }
            }
            return;
        }
        if (mState == ST_LAUNCHED) {
            if (mAuthOk && mPiNearFallback && mPiNearStreak >= 2 && med >= mTh.unlockFire
                    && mLastLinkAt > 0 && now - mLastLinkAt > Thresholds.LINK_STALE_MS) {
                GuardLog.i("PI_NEAR fallback: 2 samples >= " + mTh.unlockFire + " (med=" + med + "), LINK stale");
                onLinkNear(now, "pi_near");
            }
            return;
        }
        if (mState == ST_ARMED) {
            if (mAuthOk && mPiNearFallback && mPiNearStreak >= 2 && med >= mTh.unlockFire
                    && mLastLinkAt > 0 && now - mLastLinkAt > Thresholds.LINK_STALE_MS) {
                GuardLog.i("PI_NEAR fallback: 2 samples >= " + mTh.unlockFire + " (med=" + med + "), LINK stale");
                onLinkNear(now, "pi_near");
                return;
            }
            boolean inBackoff = now < mBackoffUntil;
            int act;
            int prev = -127;
            if (isNew) {
                if (mPullGate.isCandidate() && now - mPullGate.candidateAt() > Thresholds.PULL_CANDIDATE_TTL_MS) {
                    GuardLog.i("PULL candidate expired after " + ((now - mPullGate.candidateAt()) / 1000)
                            + "s -> normal");
                }
                prev = mPiGate.prevSample();
                act = mPullGate.onSample(rssi, prev, now, mUnlockArmed, mSessAlive, mTh);
            } else if (rssi >= mTh.breakStrong) {
                act = PullGate.ACT_ESCAPE;
            } else {
                return;
            }
            if (act == PullGate.ACT_NONE) return;
            if (act == PullGate.ACT_SESSION) {
                // v0.7.4 (PullGate dead-code fix): session alive -> NEAR without launch.
                // v0.7.7: respect backoff here too, otherwise an orphaned session re-enters NEAR right after
                // LAUNCHED release and the hold+release loop never backs off.
                if (inBackoff && !broke) {
                    GuardLog.i("PULL session alive rssi=" + rssi + " but backoff active ("
                            + remain(mBackoffUntil, now) + "s left) -> no pull (wait backoff expiry or BREAK_STRONG)");
                    return;
                }
                GuardLog.i("PULL session alive rssi=" + rssi + " (no launch)");
                enterNear(now, rssi, false);
                return;
            }
            if (act == PullGate.ACT_CANDIDATE) {
                GuardLog.i("PULL candidate rssi=" + rssi + " prev=" + prev + " (no launch, ttl "
                        + (Thresholds.PULL_CANDIDATE_TTL_MS / 1000) + "s)");
                return;
            }
            if (act == PullGate.ACT_CONFIRM) {
                boolean rise = prev > -127 && rssi >= prev + Thresholds.RISE_DB;
                GuardLog.i("PULL confirm rssi=" + rssi + " prev=" + prev
                        + (rise ? " (rise>=" + Thresholds.RISE_DB + "dB)" : " (>=CONNECT_GATE)"));
                if (inBackoff && !broke) {
                    GuardLog.w("PULL confirmed but backoff active (" + remain(mBackoffUntil, now)
                            + "s left) -> no pull (wait backoff expiry or BREAK_STRONG)");
                    return;
                }
            } else if (act == PullGate.ACT_ESCAPE) {
                inBackoff = false; // breakStrong cleared backoff already
            }
            if (rssi >= mTh.pullAbs) {
                if (mSessAlive) {
                    enterNear(now, rssi, false);
                } else if (broke || act == PullGate.ACT_ESCAPE || now - mLastAmStartAt >= Thresholds.PULL_GAP_MS) {
                    enterNear(now, rssi, true);
                } else {
                    GuardLog.i("PULL suppressed: launch gap (" + ((now - mLastAmStartAt) / 1000) + "s < 30s)");
                }
            }
            return;
        }
    }

    /**
     * Strong-signal break (docs/14 s4.6 v0.7.4): PI and LINK inputs are equivalent. Clears am-start backoff
     * and ends a cooldown early (-> ARMED). Exception: unlock-failure cooldowns (unlock timeout / unlock result /
     * state7, 30 s) are retry-limited and are NOT broken, to avoid "timeout -> cooldown -> break -> 9001" loops.
     */
    private boolean breakStrong(long now, int rssi, String src) {
        if (mState == ST_COOLDOWN && isUnlockFailCooldown()) {
            if (mBackoffLevel > 0 || mBackoffUntil > now) {
                mBackoffLevel = 0;
                mBackoffUntil = 0;
            }
            if (!mUnlockFailBreakLogged) {
                mUnlockFailBreakLogged = true;
                GuardLog.i("BREAK_STRONG(" + src + ") rssi=" + rssi + " kept unlock-fail cooldown (" + mCooldownReason
                        + ") retry-limited (no early 9001 loop)");
            }
            return false;
        }
        boolean acted = false;
        if (mBackoffLevel > 0 || mBackoffUntil > now) {
            mBackoffLevel = 0;
            mBackoffUntil = 0;
            acted = true;
        }
        if (mLastAmStartAt > now - Thresholds.PULL_GAP_MS) mLastAmStartAt = now - Thresholds.PULL_GAP_MS;
        if (mState == ST_COOLDOWN) {
            mState = ST_ARMED;
            mCooldownUntil = 0;
            mCooldownReason = "";
            acted = true;
            GuardLog.i("BREAK_STRONG ends cooldown early");
        }
        GuardLog.i("BREAK_STRONG(" + src + ") rssi=" + rssi + " (>= " + mTh.breakStrong + ")"
                + (acted ? " (cleared backoff/cooldown)" : ""));
        if (acted) persistRuntime(now); // v0.7.9: rt_state/backoff follow FSM transitions
        return acted;
    }

    private boolean isUnlockFailCooldown() {
        if (mState != ST_COOLDOWN) return false;
        return "state7".equals(mCooldownReason)
                || (mCooldownReason != null && mCooldownReason.startsWith("unlock "));
    }

    private void logNearIgnored(long now, int rssi) {
        if (now - mLastNearIgnoredLogAt >= 5000L) {
            mLastNearIgnoredLogAt = now;
            GuardLog.i("near ignored (unlock not armed) rssi=" + rssi);
        }
    }

    private void clearPiWindow() {
        mPiGate.clear();
        mPullGate.clear();
        mPiWeakStreak = 0;
        mPiNearStreak = 0;
        mLastPiAt = 0;
        mLastPiRssi = -127;
    }

    private void clearLinkWin() {
        mLinkWin.clear();
        mFastStreak = 0;
        mNormalStreak = 0;
        mWeakStreak = 0;
        mLastRssiTs = -1;
        mLastLinkRssi = -127;
    }

    private void addLinkWin(int rssi) {
        mLinkWin.add(rssi);
        while (mLinkWin.size() > 3) mLinkWin.remove(0);
    }

    private int linkMed() {
        int n = mLinkWin.size();
        if (n == 0) return 0;
        int[] v = new int[n];
        for (int i = 0; i < n; i++) v[i] = mLinkWin.get(i);
        return Thresholds.median(v, n);
    }

    // ---------------- LINK RSSI ----------------

    private void onRssiEvent(int rssi, long ts, float avg, String state, int n, long now) {
        if (ts > 0 && ts == mLastRssiTs) return;
        mLastRssiTs = ts;
        mLastLinkAt = now;
        mLastLinkRssi = rssi;
        mLinkStaleLogged = false;
        mAvg = avg;
        mSampleN = n;
        addLinkWin(rssi);
        int med = linkMed();
        GuardLog.i("RSSI " + rssi + " med=" + med + " avg=" + avg + " st=" + state + " n=" + n);
        if (rssi >= mTh.nearFast) mFastStreak++;
        else if (rssi < mTh.nearFast - Thresholds.HYST_DB) mFastStreak = 0;
        if (rssi >= mTh.unlockFire) mNormalStreak++;
        else if (rssi < mTh.unlockFire - Thresholds.HYST_DB) mNormalStreak = 0;
        if (rssi <= mTh.lockFire) mWeakStreak++;
        else mWeakStreak = 0;

        // v0.7.4: LINK strong-signal break (docs/14 s4.3/s4.6) - same rule as PI samples.
        // After breakStrong the state is ARMED so this same sample continues into the NEAR evaluation below.
        if (mUnlockArmed && rssi >= mTh.breakStrong
                && (mState == ST_COOLDOWN || mBackoffLevel > 0 || now < mBackoffUntil)) {
            breakStrong(now, rssi, "LINK");
        }
        if (mAuthOk && (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_ARMED)) {
            boolean fast = mFastStreak >= 2 && med >= mTh.nearFast;
            boolean normal = mNormalStreak >= 3 && med >= mTh.unlockFire;
            if (fast || normal) onLinkNear(now, fast ? "fast" : "normal");
        } else if (mState == ST_WATCH_LEFT && !mLinkLost) {
            if (mWeakStreak >= 3 && med <= mTh.lockFire) {
                if (now - mLastAbortAt < Thresholds.ABORT_SUPPRESS_MS) {
                    GuardLog.i("LEFT_LINK candidate suppressed (ABORT_SUPPRESS 30s)");
                } else {
                    onLeftConfirmed(now, "LEFT_LINK");
                }
            }
        }
    }

    private void onLinkNear(long now, String kind) {
        if (!mAuthOk) return;
        if (!mUnlockArmed) {
            logNearIgnored(now, mLastLinkRssi);
            return;
        }
        if (now - mLastIssueAt < Thresholds.NEAR_COOLDOWN_MS) {
            GuardLog.i("near ignored, cooldown (" + kind + ")");
            return;
        }
        if (mNearIssuedUnlock) return;
        boolean fresh = mLastLockAt > 0 && now - mLastLockAt <= Thresholds.LOCK_FRESH_MS;
        if (LockRules.skipAlreadyUnlocked(fresh, mLastKnownLock)) {
            GuardLog.i("skip:already_unlocked (lastLock fresh " + (now - mLastLockAt) + "ms, lock=1)");
            mUnlockArmed = false;
            persistRuntime(now);
            enterWatchLeft(now, "skip:already_unlocked");
            return;
        }
        sendUnlock(now, kind);
    }

    private void sendUnlock(long now, String why) {
        mNearIssuedUnlock = true;
        mLastIssueAt = now;
        mUnlockPhase = 1;
        mUnlockSentAt = now;
        mUnlockRetryCount = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        GuardLog.i("UNLOCK send (" + why + ")");
        sendCmd("UNLOCK");
    }

    private void scheduleUnlockRetry(long now, long delay, String why) {
        mUnlockPhase = 3;
        mUnlockRetryAt = now + delay;
        GuardLog.i("UNLOCK retry scheduled in " + (delay / 1000) + "s (" + why + ")");
    }

    private void resolveUnlockUnknown(long now) {
        if (mUnlockRetryCount < 1) {
            scheduleUnlockRetry(now, 1000L, "lockstate unknown");
        } else {
            mUnlockPhase = 0;
            mLastError = "解锁超时";
            enterCooldown(now, Thresholds.UNLOCK_FAIL_COOLDOWN_MS, "unlock timeout");
        }
    }

    private void resolveUnlockLockstate(int lock, long now) {
        mUnlockWaitLockstate = false;
        if (lock == 1) {
            GuardLog.i("UNLOCK ack lost but lock=1 -> success");
            onUnlockAck(now);
        } else {
            GuardLog.w("UNLOCK timeout: lock=" + lock + " -> " + (mUnlockRetryCount < 1 ? "retry once" : "fail"));
            resolveUnlockUnknown(now);
        }
    }

    // ---------------- NEAR / CONNECT / AUTH ----------------

    private void resetNearFlow() {
        mPullGate.clear();
        mAmStartAttempts = 0;
        mNearAmBaseAt = 0;
        mAmRounds = 1;
        mAmStartInFlight = false;
        mPidofChecking = false;
        mGateDeadline = 0;
        mGateOpenAt = 0;
        mConnectSent = false;
        mConnectSentAt = 0;
        mNextConnectAt = 0;
        mConnectAttempts = 0;
        mConnFailCount = 0;
        mConnectProgressAt = 0;
        mChanReady = false;
        mDeferConnectUntil = 0;
        mNearIssuedUnlock = false;
        mNearStartedAt = 0;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mState7Phase = 0;
        mCdmNear = false; // v0.16: cleared on every flow reset (enterNear/recoverLaunched re-set it when CDM)
    }

    private void enterNear(long now, int rssi, boolean launch) {
        enterNear(now, rssi, launch, false);
    }

    private void enterNear(long now, int rssi, boolean launch, boolean cdm) {
        resetNearFlow();
        mCdmNear = cdm;
        mState = ST_NEAR;
        mNearStartedAt = now;
        mNearAmBaseAt = now;
        // v0.7.4: only forget authentication when the session is really gone. If the session is alive and
        // already authed (user opened the App manually), keep mAuthOk -> LINK near unlocks, no CONNECT.
        if (!mSessAlive) mAuthOk = false;
        mGateDeadline = 0;
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
        if (!cdm && mLastPiAt == 0) {
            // v0.16: CDM flow never fabricates a PI sample (PI window stays untouched)
            mLastPiAt = now;
            mLastPiRssi = rssi;
        }
        GuardLog.i("-> NEAR rssi=" + rssi
                + (cdm ? " (CDM direct, screen off, no PI sample)" : (launch ? " (bg launch)" : " (session alive)")));
        if (launch && mFgsWindowOnPull && !cdm) startFgsWindow(now); // CDM: screen off, FGS scan window is useless
        if (launch) {
            doAmStart(now, cdm ? "CDM appeared" : ("PULL rssi=" + rssi));
        } else if (mBydConn == null) {
            // v0.7.7: session already alive (residual process / user-opened App) -> pin it with the same
            // background binding while the session is needed (bound priority, no Activity, App untouched).
            if (!bgBind(now, "session alive")) {
                GuardLog.w("bg launch (session alive): bind failed, App left to system");
            }
        }
        if (mSessAlive) onSessionReady(now);
    }

    private void onSessionReady(long now) {
        if (mGateDeadline != 0) return;
        mGateDeadline = now + Thresholds.CONNECT_WAIT_MS;
        mGateOpenAt = now;
        GuardLog.i("session ready (valid HELLO/HB) -> CONNECT gate open 60s");
        evaluateConnectGate(now);
    }

    private void evaluateConnectGate(long now) {
        if (mState != ST_NEAR || mConnectSent) return;
        if (mAuthOk) return; // v0.7.4: never send CONNECT on an already-authenticated session
        if (!mSessAlive) return;
        // v0.16: CDM flow has no PI sample (screen off) -> bypass PI freshness/RSSI gate; hooks wait and
        // official-App serialization below still apply.
        if (!mCdmNear
                && (mLastPiAt <= 0 || now - mLastPiAt > Thresholds.PI_FRESH_MS || mLastPiRssi < mTh.connectGate)) return;
        // v0.7.5: wait for module hooks (READY event / HELLO hooks=installed) before the first CONNECT;
        // 20:50 log: HELLO(init) arrived ~1.7 s before "W all installed", CONNECT was sent too early.
        if (!mHooksReady) {
            if (mGateOpenAt > 0 && now - mGateOpenAt < ConnectRules.HOOKS_WAIT_MS) {
                return; // tickNear sends PING every 2 s until READY/HELLO(hooks=installed)
            }
            GuardLog.w("hooks not ready after " + (ConnectRules.HOOKS_WAIT_MS / 1000) + "s -> CONNECT anyway");
            mHooksReady = true;
        }
        // v0.7.5: serialize with the official App's own connect flow (it fires requestConnect on foreground
        // return; 20:51:08/20:51:48): do not add a competing CONNECT while that flow is in progress.
        if (now < mDeferConnectUntil) {
            if (now - mLastDeferLogAt >= 5000L) {
                mLastDeferLogAt = now;
                GuardLog.i("CONNECT deferred " + ((mDeferConnectUntil - now) / 1000)
                        + "s (official App requestConnect in progress, no competing CONNECT)");
            }
            return;
        }
        sendConnect(now, mCdmNear ? "cdm direct" : ("gate rssi=" + mLastPiRssi));
    }

    private void gateTimeout(long now) {
        if (mCdmNear) {
            GuardLog.w("CDM gate timeout " + (Thresholds.CONNECT_WAIT_MS / 1000)
                    + "s (no CONNECT after session ready) -> disconnect + CDM failure backoff (App untouched)");
            disconnectLink("cdm gate timeout");
            cdmFailureExit(now, "gate timeout");
            return;
        }
        GuardLog.w("CONNECT gate timeout 60s (no sample >= " + mTh.connectGate + ") -> disconnect + backoff (App untouched)");
        disconnectLink("gate timeout");
        enterBackoff(now, "gate timeout");
        stopFgsWindowIfAny();
        resetNearFlow();
        mState = ST_ARMED;
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
    }

    private void enterBackoff(long now, String why) {
        long wait = LockRules.backoffIntervalMs(mBackoffLevel);
        mBackoffLevel = LockRules.nextBackoffLevel(mBackoffLevel);
        mBackoffUntil = now + wait;
        persistRuntime(now);
        GuardLog.w("launch backoff " + (wait / 1000) + "s (level " + mBackoffLevel + ") reason=" + why);
    }

    private void sendConnect(long now, String why) {
        if (mState == ST_WATCH_LEFT) {
            // relink inside WATCH_LEFT: do not change state
        } else if (mState == ST_NEAR) {
            mState = ST_LAUNCHED;
        } else if (mState != ST_LAUNCHED) {
            GuardLog.w("sendConnect ignored in state " + ST_NAMES[mState]);
            return;
        }
        mConnectSent = true;
        mConnectSentAt = now;
        mConnectProgressAt = now;
        mChanReady = false;
        mDeferConnectUntil = 0;
        mConnectAttempts++;
        mNextConnectAt = 0;
        mGateDeadline = 0;
        mAuthOk = false;
        int connRssi = mCdmNear ? CdmRules.CONNECT_RSSI : mLastPiRssi; // v0.16: CDM placeholder (never used for unlock)
        GuardLog.i("CONNECT (" + why + ") attempt=" + mConnectAttempts + " max=" + ConnectRules.MAX_ATTEMPTS
                + " mac=" + maskMac(mAutoMac) + " rssi=" + connRssi + " hooks=" + (mHooksReady ? "ready" : "?")
                + (mCdmNear ? " cdm=1" : ""));
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
        sendCmdConnect(connRssi);
    }

    private void onConnectTimeout(long now) {
        if (ConnectRules.onTimeout(mConnectAttempts) == ConnectRules.ACT_RETRY) {
            mConnectSent = false;
            mNextConnectAt = now + ConnectRules.TIMEOUT_RETRY_DELAY_MS;
            GuardLog.w("CONNECT no-progress timeout -> retry in " + (ConnectRules.TIMEOUT_RETRY_DELAY_MS / 1000)
                    + "s (attempt " + mConnectAttempts + "/" + ConnectRules.MAX_ATTEMPTS + ")");
        } else {
            failConnect(now, "timeout");
        }
    }

    private void failConnect(long now, String reason) {
        mLastError = "连接失败(" + reason + ")";
        if (mCdmNear) {
            GuardLog.w("CONNECT failed (" + reason + ") [CDM flow] -> backoff (App untouched)");
            scheduleBydUnbind(800L, "connect fail");
            cdmFailureExit(now, "connect fail " + reason);
            return;
        }
        GuardLog.w("CONNECT failed (" + reason + ") -> cooldown 30s (disconnect only, App untouched)");
        scheduleBydUnbind(800L, "connect fail");
        enterCooldown(now, Thresholds.CONNECT_FAIL_COOLDOWN_MS, "connect fail " + reason);
    }

    private void cancelNear(long now, String why) {
        GuardLog.w("NEAR cancel (" + why + ") -> disconnect + backoff (App untouched)");
        if (mLastAmStartAt > 0 || mSessAlive || mAuthOk) disconnectLink("near cancel");
        stopFgsWindowIfAny();
        enterBackoff(now, "near cancel: " + why);
        resetNearFlow();
        mState = ST_ARMED;
        clearPiWindow();
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
    }

    private void enterCooldown(long now, long ms, String reason) {
        mPullGate.clear();
        mState = ST_COOLDOWN;
        mCooldownUntil = now + ms;
        mCooldownReason = reason;
        mUnlockFailBreakLogged = false;
        mGateDeadline = 0;
        mConnectSent = false;
        mConnectProgressAt = 0;
        mChanReady = false;
        mDeferConnectUntil = 0;
        mNextConnectAt = 0;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mNearIssuedUnlock = false;
        mState7Phase = 0;
        mCdmNear = false; // v0.16: cooldown ends any CDM-origin NEAR flow
        persistRuntime(now); // v0.7.9: rt_state follows SNAP st
        GuardLog.w("-> COOLDOWN " + (ms / 1000) + "s (" + reason + "); PI scan keeps running");
        if (mEnabled && !mScan.isPiScanning()) startPiScan();
    }

    private void onAuthOk(long now) {
        mSessAlive = true;
        mLastSessAt = now;
        // v0.7.4: the same auth arrives via CONN(5) (two overloads) and the AUTH_OK event (20:51:59: four
        // events -> two RSSI_STARTs). Duplicates within 2 s only refresh session liveness.
        if (mAuthOk && mAuthOkAt > 0 && now - mAuthOkAt < 2000L) {
            GuardLog.i("AUTH_OK duplicate ignored (" + (now - mAuthOkAt) + "ms)");
            return;
        }
        mAuthOk = true;
        mAuthOkAt = now;
        mLastError = "";
        mHooksReady = true; // module is alive and answering -> hooks are installed
        mConnectAttempts = 0;
        mConnFailCount = 0;
        mNextConnectAt = 0;
        mConnectSent = false;
        mConnectProgressAt = 0;
        mChanReady = false;
        mDeferConnectUntil = 0;
        GuardLog.i("AUTH_OK -> RSSI_START");
        sendCmd("RSSI_START");
        mLastRssiStartAskAt = now;
        mLastLinkAt = now;
        mLinkStaleLogged = false;
        clearLinkWin();
        if (mCdmNear && (mBackoffLevel > 0 || mBackoffUntil > 0 || mCdmFailCount > 0 || mCdmPaused)) {
            // v0.17.0 A: "成功清零" - a CDM-origin flow that reaches AUTH_OK resets backoff/fail counter
            mBackoffLevel = 0;
            mBackoffUntil = 0;
            mCdmFailCount = 0;
            mCdmPaused = false;
            persistRuntime(now);
            GuardLog.i("CDM flow success (AUTH_OK) -> backoff level/fail count reset");
        }
        if (mState == ST_WATCH_LEFT) {
            if (mLinkLost) {
                GuardLog.i("WATCH_LEFT relinked (AUTH_OK)");
                mLinkLost = false;
                mRelinkAttempts = 0;
                mRelinkNextAt = 0;
                stopPiScan();
            }
        }
    }

    // ---------------- WATCH_LEFT / lock pull ----------------

    private void enterWatchLeft(long now, String why) {
        mState = ST_WATCH_LEFT;
        mWatchStartedAt = now;
        mLinkLost = false;
        mLinkStaleLogged = false;
        mRelinkAttempts = 0;
        mRelinkNextAt = 0;
        mFastStreak = 0;
        mNormalStreak = 0;
        mWeakStreak = 0;
        if (mLastLinkAt == 0) mLastLinkAt = now;
        GuardLog.i("-> WATCH_LEFT (" + why + ") 3min max, PI scan paused, LINK kept");
        stopPiScan();
        stopFgsWindowIfAny();
        persistRuntime(now);
    }

    private void onLinkLost(long now, String why) {
        if (mLinkLost) return;
        if (mLockFlowActive || mLockQueryPurpose == 1 || mLockQueryPurpose == 2
                || mLockCmdPending || mLockRetryAt > 0) {
            // v0.19.0: link dropped while locking/verifying -> cannot confirm -> alert + end flow (no loop)
            GuardLog.w("WATCH_LEFT link lost (" + why + ") during lock flow (purpose=" + mLockQueryPurpose
                    + ", attempts=" + mLockAttempts + ") -> unconfirmed");
            mLockQueryPurpose = 0;
            mLockCmdPending = false;
            mLockRetryAt = 0;
            finishLockUnconfirmed(now, LockRules.lockUnconfirmedText(mLockFailReason, false));
            return;
        }
        mLinkLost = true;
        mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        mRelinkAttempts = 0;
        clearPiWindow();
        clearLinkWin();
        mLastPiRawAt = now;
        mGapLogged = false;
        GuardLog.w("WATCH_LEFT link lost (" + why + ") -> 60s broadcast grace, PI scan on, relink queue");
        startPiScan();
        mLastPiRawAt = now;
        mScanStartedAt = now;
    }

    private void relinkStep(long now) {
        if (!mSessAlive) {
            if (now - mLastAmStartAt >= 10000L) doAmStart(now, "relink");
        } else if (!mConnectSent || now - mConnectProgressAt > ConnectRules.waitWindowMs(mChanReady)) {
            // v0.7.5: event-driven - do not resend CONNECT while one is in flight and making progress
            sendConnect(now, "relink");
        }
        mRelinkAttempts++;
        if (mRelinkAttempts >= Thresholds.RELINK_MAX_ATTEMPTS) {
            mRelinkAttempts = 0;
            mRelinkNextAt = now + Thresholds.RELINK_GIVEUP_COOLDOWN_MS;
            GuardLog.i("relink batch done (8 x 2s) -> 20s cooldown");
        } else {
            mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        }
    }

    private void watchTimeout(long now) {
        GuardLog.w("WATCH_LEFT timeout 3min (loiter) -> disconnect + stop scan -> IDLE, unlockArmed stays false (App untouched)");
        mUnlockArmed = false;
        persistRuntime(now);
        finishLeft(now, "watch timeout", false);
    }

    private void onLeftConfirmed(long now, String why) {
        if (mState != ST_WATCH_LEFT) {
            GuardLog.i("LEFT_CONFIRMED (" + why + ")");
            finishLeft(now, why, true);
            return;
        }
        if (mLockFlowActive || mLockQueryPurpose == 1 || mLockQueryPurpose == 2 || mLockCmdPending || mLockRetryAt > 0) return; // v0.18.0: one lock flow only
        if (now - mLastAbortAt < Thresholds.ABORT_SUPPRESS_MS) {
            GuardLog.i("LEFT(" + why + ") suppressed (ABORT_SUPPRESS 30s)");
            return;
        }
        mLockAttempts = 0;
        mLockFailReason = null; // v0.20.0 A
        mLockFlowActive = true; // v0.18.0: blocks repeated LEFT_CONFIRMED re-entry (no LOCKSTATE rerun/reset)
        mLockQueryPurpose = 1;
        mLockQueryAt = now;
        GuardLog.i("LEFT_CONFIRMED (" + why + ") -> LOCKSTATE pre-check");
        sendCmd("LOCKSTATE");
    }

    private void resolvePrelockQuery(int lock, long now, String why) {
        if (mLockQueryPurpose != 1) return;
        mLockQueryPurpose = 0;
        GuardLog.i("pre-lock LOCKSTATE -> lock=" + lock + " (" + why + ")");
        if (lock == 2) {
            GuardLog.i("auto_relock: lock already 2 -> skip 9002");
            LockAlert.clear(mCtx);
            finishLeft(now, "auto_relock", true);
            return;
        }
        sendLockCmd(now);
    }

    private void sendLockCmd(long now) {
        mLockCmdPending = true;
        mLockSentAt = now;
        mLockAttempts++;
        mLockRetryAt = 0;
        mLastLockCmdAt = now;
        persistRuntime(now);
        GuardLog.i("LOCK send (9002) attempt=" + mLockAttempts + (mLockAttempts > 1 ? " (retry)" : "")
                + " (LOCK_MIN_AFTER_UNLOCK " + (now - mLastUnlockAckAt) + "ms)");
        sendCmd("LOCK");
    }

    /**
     * v0.19.0 (reviewer 07:00): max 2 x 9002. After attempt 1 no result -> resend only 9002 after 1 s;
     * after attempt 2 still no result -> one VERIFY_LOCK LOCKSTATE query (purpose 2). Never loops.
     */
    private void onLockTimeout(long now) {
        mLockCmdPending = false;
        GuardLog.w("LOCK 9002 timeout after " + Thresholds.LOCK_TIMEOUT_MS + "ms (attempt " + mLockAttempts + ")");
        lockAttemptFailed(now, "timeout");
    }

    /** Common failure path for timeout / non-1 result: retry 9002 once, then VERIFY_LOCK query. */
    private void lockAttemptFailed(long now, String why) {
        if (!LockRules.lockAttemptsExhausted(mLockAttempts)) {
            mLockRetryAt = LockRules.nextLockRetryAt(now);
            GuardLog.i("LOCK retry (9002 only) in " + (Thresholds.LOCK_RETRY_INTERVAL_MS / 1000) + "s (next attempt="
                    + (mLockAttempts + 1) + ", " + why + ")");
            return;
        }
        startLockVerify(now, why + " x" + mLockAttempts);
    }

    private void startLockVerify(long now, String why) {
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockQueryPurpose = 2; // VERIFY_LOCK
        mLockQueryAt = now;
        GuardLog.w("LOCK verify: " + why + " no ack -> LOCKSTATE query (VERIFY_LOCK, timeout "
                + (Thresholds.LOCKSTATE_TIMEOUT_MS / 1000) + "s)");
        sendCmd("LOCKSTATE");
    }

    private void resolveLockVerify(int lock, long now, String src) {
        if (mLockQueryPurpose != 2) return;
        mLockQueryPurpose = 0;
        int out = LockRules.lockVerifyOutcome(lock);
        if (out == LockRules.VERIFY_LOCKED) {
            GuardLog.i("LOCK verify LOCKSTATE -> lock=2 (" + src + ") -> locked confirmed");
            LockAlert.clear(mCtx);
            finishLeft(now, "LOCK verified lock=2", true);
        } else if (out == LockRules.VERIFY_UNLOCKED) {
            GuardLog.w("LOCK verify LOCKSTATE -> lock=1 (" + src + ", reason=" + mLockFailReason + ") -> still unlocked -> alert + finish");
            finishLockUnconfirmed(now, LockRules.lockUnconfirmedText(mLockFailReason, true));
        } else {
            GuardLog.w("LOCK verify LOCKSTATE -> lock=" + lock + " (" + src + ", reason=" + mLockFailReason + ") -> no reply/unknown -> alert + finish");
            finishLockUnconfirmed(now, LockRules.lockUnconfirmedText(mLockFailReason, false));
        }
    }

    private void finishLockUnconfirmed(long now, String text) {
        mLastError = "上锁未确认";
        GuardLog.w("LOCK unconfirmed -> notify: " + text);
        LockAlert.notifyUnconfirmed(mCtx, text);
        finishLeft(now, "LOCK unconfirmed", false);
    }

    private void onLockResult(int result, String failReason, int doorStates, long now) {
        if (LockRules.lockResultIsSuccess(mLockCmdPending, mLockFlowActive, mLockAttempts, result)) {
            GuardLog.i("LOCK result=1 ok (pending=" + mLockCmdPending + ", flow=" + mLockFlowActive
                    + ", attempts=" + mLockAttempts + ", verify=" + (mLockQueryPurpose == 2)
                    + ", doorStates=" + doorStates + ")");
            mLockCmdPending = false;
            mLockRetryAt = 0;
            boolean doorWarn = LockRules.doorOpenWarning(doorStates); // v0.20.0 B
            LockAlert.clear(mCtx);
            finishLeft(now, "LOCK 9002 ok", true);
            if (doorWarn) {
                GuardLog.w("LOCK 9002 ok but doorStates=" + doorStates + " (&0x3F != 0) -> door-open reminder");
                LockAlert.notifyDoorOpen(mCtx, doorStates);
            }
            return;
        }
        if (!mLockCmdPending) {
            GuardLog.i("LOCK result=" + result + " ignored (no pending 9002; flow=" + mLockFlowActive
                    + ", attempts=" + mLockAttempts + ")");
            return;
        }
        mLockCmdPending = false;
        GuardLog.w("LOCK 9002 failed result=" + result + " failReason=" + failReason + " (attempt " + mLockAttempts + ")");
        mLastError = "上锁失败(" + failReason + "/" + result + ")";
        if (LockRules.lockSkipSecondAttempt(failReason)) {
            // v0.20.0 A: gear_not_off / conflict -> skip the 2nd 9002, go straight to VERIFY_LOCK with reason kept
            mLockFailReason = failReason;
            GuardLog.w("LOCK failReason=" + failReason + " -> skip attempt 2, straight to VERIFY_LOCK");
            startLockVerify(now, "failReason=" + failReason);
            return;
        }
        mLockFailReason = null;
        lockAttemptFailed(now, "result=" + result + " failReason=" + failReason);
    }

    private void finishLeft(long now, String why, boolean rearm) {
        mLockQueryPurpose = 0;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockFlowActive = false;
        mLockAttempts = 0;
        mLockFailReason = null;
        mBackoffLevel = 0;
        mBackoffUntil = 0;
        mUnlockArmed = rearm;
        mCdmSuppressUntil = now + CdmRules.SUPPRESS_AFTER_LEAVE_MS; // v0.16: do not re-trigger while walking away in BLE range
        mCdmPendingAt = 0;
        mCdmFailCount = 0; // v0.17.0 A: LEFT resets CDM failure backoff/pause
        mCdmPaused = false;
        persistRuntime(now);
        disconnectLink("left:" + why);
        stopPiScan();
        stopFgsWindowIfAny();
        resetNearFlow();
        clearLinkWin();
        mAuthOk = false;
        mLinkLost = false;
        mState = ST_IDLE;
        persistRuntime(now); // v0.7.4: persist the final IDLE state (rt_state was left stale as WATCH_LEFT)
        GuardLog.i("LEFT done (" + why + ") -> unlockArmed=" + rearm + ", state=IDLE");
        updateStatus(now);
    }

    // ---------------- manual_lock / lock events ----------------

    private void onLockEvent(int lock, String src, long now) {
        if (lock != 1 && lock != 2) {
            GuardLog.i("LOCK(" + src + ") unknown/placeholder ignored (lock=" + lock + ")");
            if (mLockQueryPurpose == 1) {
                resolvePrelockQuery(-1, now, "unknown from " + src);
            } else if (mLockQueryPurpose == 2) {
                resolveLockVerify(lock, now, "unknown from " + src);
            } else if (mUnlockPhase == 2 && mUnlockWaitLockstate) {
                mUnlockWaitLockstate = false;
                GuardLog.w("UNLOCK timeout: LOCKSTATE unknown (" + src + ")");
                resolveUnlockUnknown(now);
            }
            return;
        }
        int prev = mLastKnownLock;
        mLastKnownLock = lock;
        mLastLockAt = now;
        if (lock == 1 && mLastUnlockAckAt > 0) mSeenLock1AfterAck = true;
        persistRuntime(now);
        GuardLog.i("LOCK(" + src + ") lock=" + lock + " prev=" + prev);
        if (lock == 1) LockAlert.clear(mCtx); // v0.19.0: next unlock clears any stale unconfirmed alert
        if (mLockQueryPurpose == 1) {
            resolvePrelockQuery(lock, now, src);
            return;
        }
        if (mLockQueryPurpose == 2) {
            resolveLockVerify(lock, now, src);
            return;
        }
        if (mUnlockPhase == 2 && mUnlockWaitLockstate) {
            resolveUnlockLockstate(lock, now);
            return;
        }
        // v0.18.0 (4): car says lock=1 while we are locking -> user unlocked; drop pending 9002 retries, abandon lock
        if (lock == 1 && prev != 1 && mLockFlowActive && mLockAttempts > 0 && mState == ST_WATCH_LEFT) {
            GuardLog.w("LOCK cancel: car callback lock=1 (user unlocked) -> drop pending 9002 retries, abandon lock");
            mLockCmdPending = false;
            mLockRetryAt = 0;
            LockAlert.clear(mCtx);
            finishLeft(now, "lock canceled (car lock=1)", true);
            return;
        }
        // v0.18.0 (3): car lock callback lock=2 during lock flow counts as success (stop retries early)
        if (lock == 2 && prev != 2 && mLockFlowActive && (mLockCmdPending || mLockAttempts > 0 || mLockRetryAt > 0)) {
            GuardLog.i("LOCK cb lock=2 during lock flow -> success (attempts=" + mLockAttempts
                    + ", pending=" + mLockCmdPending + ")");
            mLockCmdPending = false;
            mLockRetryAt = 0;
            LockAlert.clear(mCtx);
            finishLeft(now, "LOCK cb lock=2", true);
            return;
        }
        boolean posOk = mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT
                || (mLastPiAt > 0 && now - mLastPiAt <= Thresholds.PI_FRESH_MS && mLastPiRssi >= mTh.unlockPrep);
        if (LockRules.isManualLock(posOk, prev, lock, now, mLastUnlockAckAt, mSeenLock1AfterAck, mLastLockCmdAt)) {
            onManualLock(now, lock);
        }
    }

    private void onManualLock(long now, int lock) {
        GuardLog.w("manual_lock: lastKnownLock 1->2, cond3 ok, not own 9002 within 10s (state=" + ST_NAMES[mState] + ")");
        if (mUnlockPhase == 1 || mUnlockPhase == 4) GuardLog.w("manual_lock cancels pending UNLOCK");
        resetNearFlow();
        mLockQueryPurpose = 0;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockFlowActive = false;
        mLockAttempts = 0;
        mLockFailReason = null;
        LockAlert.clear(mCtx);
        mUnlockArmed = false;
        mCdmSuppressUntil = now + CdmRules.SUPPRESS_AFTER_LEAVE_MS; // v0.16: same walk-away suppress as LEFT
        mCdmPendingAt = 0;
        mCdmFailCount = 0; // v0.17.0 A
        mCdmPaused = false;
        persistRuntime(now);
        disconnectLink("manual_lock");
        stopPiScan();
        stopFgsWindowIfAny();
        mAuthOk = false;
        mLinkLost = false;
        mState = ST_IDLE;
        persistRuntime(now); // v0.7.4: persist the final IDLE state (rt_state was left stale as WATCH_LEFT)
        GuardLog.w("manual_lock -> disconnect + stop scan -> IDLE, unlockArmed=false (re-arm only by LEFT_PI / 100s silence; App untouched)");
        updateStatus(now);
    }

    // ---------------- app lifecycle (v0.7.6: background only, never Activity/foreground) ----------------

    /** Binding to BYD's exported BleICCEService: creates/unfreezes the process, module loads + HELLO, no UI. */
    private final class BydConn implements ServiceConnection {
        final int gen;

        BydConn(int g) {
            gen = g;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mBydGen || mBydConn != BydConn.this) return;
                    mBydBound = true;
                    mBydBindAt = 0;
                    GuardLog.i("bg launch: connected to " + BG_SVC_CLS
                            + " (process up, no Activity, App untouched)");
                    updateStatus(SystemClock.elapsedRealtime());
                }
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mBydGen || mBydConn != BydConn.this) return;
                    GuardLog.w("bg launch: BYD service disconnected (process went away, App untouched) -> drop binding");
                    bydUnbind("service disconnected");
                    updateStatus(SystemClock.elapsedRealtime());
                }
            });
        }

        @Override
        public void onBindingDied(ComponentName name) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mBydGen || mBydConn != BydConn.this) return;
                    GuardLog.w("bg launch: binding died -> drop binding (will rebind on next wake)");
                    bydUnbind("binding died");
                }
            });
        }

        @Override
        public void onNullBinding(ComponentName name) {
            post(new Runnable() {
                @Override
                public void run() {
                    if (gen != mBydGen || mBydConn != BydConn.this) return;
                    GuardLog.w("bg launch: null binding from " + BG_SVC_CLS + " -> drop binding");
                    bydUnbind("null binding");
                }
            });
        }
    }

    /** bindService to BYD's exported service; returns true if a binding is held (or already held). */
    private boolean bgBind(long now, String why) {
        if (mBydConn != null) return true;
        try {
            mBydGen++;
            BydConn c = new BydConn(mBydGen);
            Intent i = new Intent();
            i.setComponent(new ComponentName(PKG_APP, BG_SVC_CLS));
            boolean ok = mCtx.bindService(i, c, Context.BIND_AUTO_CREATE);
            if (!ok) {
                GuardLog.w("bg launch (" + why + "): bindService returned false");
                return false;
            }
            mBydConn = c;
            mBydBound = false;
            mBydBindAt = now;
            mLastAmStartAt = now;
            GuardLog.i("bg launch (" + why + "): bindService(" + BG_SVC_CLS
                    + ") requested (background, no Activity)");
            return true;
        } catch (Throwable t) {
            GuardLog.w("bg launch (" + why + "): bindService ex " + t);
            mBydConn = null;
            return false;
        }
    }

    /** Fallback when bindService fails: root am start-foreground-service on the same BYD service (no Activity). */
    private void bgForegroundServiceFallback(final long now, final String why) {
        GuardLog.w("bg launch (" + why + "): bindService failed -> am start-foreground-service " + BG_SVC
                + " (no Activity)");
        RootShell.exec("am start-foreground-service -n " + BG_SVC, new RootShell.Cb() {
            @Override
            public void onDone(final int code, final String out) {
                post(new Runnable() {
                    @Override
                    public void run() {
                        mRootChecked = true;
                        if (code == 0) {
                            mRootOk = true;
                            GuardLog.i("bg launch (" + why + "): am start-foreground-service ok (no Activity)");
                        } else {
                            mRootOk = false;
                            mLastError = "bg launch failed code=" + code;
                            GuardLog.w("bg launch (" + why + ") fallback failed code=" + code + " out=" + out);
                        }
                    }
                });
            }
        });
    }

    private void bydUnbind(String why) {
        if (mBydConn == null) return;
        try {
            mCtx.unbindService(mBydConn);
        } catch (Throwable t) {
        }
        mBydConn = null;
        mBydBound = false;
        mBydBindAt = 0;
        mBydGen++;
        GuardLog.i("bg release: unbind BYD service (" + why + ") -> system manages process (App untouched)");
    }

    private void scheduleBydUnbind(final long delayMs, final String why) {
        if (mBydConn == null) return;
        mH.postDelayed(new Runnable() {
            @Override
            public void run() {
                bydUnbind(why);
            }
        }, delayMs);
    }

    private void doAmStart(long now, String why) {
        if (!bootReady()) {
            GuardLog.w("bg launch blocked: boot gate");
            return;
        }
        mAmStartAttempts++;
        if (mNearAmBaseAt == 0) mNearAmBaseAt = now;
        mLastAmStartAt = now;
        if (mBydConn != null) {
            GuardLog.i("bg launch (" + why + ") attempt=" + mAmStartAttempts + "/" + Thresholds.AM_START_MAX_ATTEMPTS
                    + " round=" + mAmRounds + " +" + ((now - mNearAmBaseAt) / 1000)
                    + "s: already bound (" + (mBydBound ? "connected" : "waiting") + "), wait HELLO");
            return;
        }
        GuardLog.i("bg launch (" + why + ") attempt=" + mAmStartAttempts + "/" + Thresholds.AM_START_MAX_ATTEMPTS
                + " round=" + mAmRounds + " +" + ((now - mNearAmBaseAt) / 1000) + "s -> bindService (no Activity)");
        if (!bgBind(now, why)) {
            bgForegroundServiceFallback(now, why);
        }
    }

    /**
     * v0.7.5 red line (user): G must NEVER force-stop the official App. Release = best-effort
     * RSSI_STOP -> 250 ms DISCONNECT only; the App's process lifetime belongs to the system.
     * v0.7.6: also release our background binding after DISCONNECT has been delivered.
     */
    private void disconnectLink(String why) {
        if (mSessAlive || mAuthOk) {
            GuardLog.i("disconnect link (" + why + "): RSSI_STOP -> 250ms DISCONNECT (App untouched)");
            sendCmd("RSSI_STOP");
            mH.postDelayed(new Runnable() {
                @Override
                public void run() {
                    sendCmd("DISCONNECT");
                }
            }, 250L);
        } else {
            GuardLog.i("disconnect link (" + why + "): no session/auth, nothing sent (App untouched)");
        }
        scheduleBydUnbind(1500L, why);
    }

    /**
     * v0.7.5/0.7.6: wake a frozen/unresponsive App without killing it and without bringing it to the
     * foreground. If our binding is alive the process is already pinned; otherwise re-bind (background
     * service, no UI) or fallback to am start-foreground-service. Throttled to WAKE_MIN_INTERVAL_MS.
     */
    private void wakeApp(long now, String why) {
        if (!bootReady()) return;
        if (mLastWakeAt > 0 && now - mLastWakeAt < ConnectRules.WAKE_MIN_INTERVAL_MS) return;
        mLastWakeAt = now;
        mLastAmStartAt = now;
        if (mBydConn != null) {
            if (now - mLastWakeBoundLogAt >= 30000L) {
                mLastWakeBoundLogAt = now;
                GuardLog.i("bg wake (" + why + "): already bound (" + (mBydBound ? "connected" : "waiting")
                        + "), no Activity, App untouched");
            }
            return;
        }
        GuardLog.i("bg wake (" + why + ") -> bindService (resume/create background process, no Activity, App untouched)");
        if (!bgBind(now, why)) {
            bgForegroundServiceFallback(now, why);
        }
    }

    // ---------------- v0.16 CDM presence (screen-off discovery on HyperOS) ----------------

    /** Called from GuardCompanionService (binder thread); posted onto the FSM thread. */
    public void onCdmEvent(final boolean appeared, final String mac) {
        post(new Runnable() {
            @Override
            public void run() {
                handleCdmEvent(appeared, mac, SystemClock.elapsedRealtime());
            }
        });
    }

    private boolean screenInteractive() {
        try {
            PowerManager pm = (PowerManager) mCtx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) {
            return true; // unknown -> stay on the existing PI path only
        }
    }

    private void handleCdmEvent(boolean appeared, String mac, long now) {
        if (appeared) {
            boolean macOk = CdmRules.macMatches(mAutoMac, mac);
            if (macOk) mCdmLastAppearedAt = now; // v0.18.0: only matching-car appeared feeds motion catch-up/pending TTL
            boolean interactive = screenInteractive();
            int act = CdmRules.appearedAction(mEnabled, bootReady(), btOn(), macOk, interactive, mAuthOk,
                    mState == ST_ARMED, mState == ST_COOLDOWN, mCdmPaused, now, mCdmLastTriggerAt, mBackoffUntil,
                    mCdmSuppressUntil, mLastMotionAt);
            if (act == CdmRules.ACT_PENDING) {
                mCdmPendingAt = now;
                GuardLog.i("CDM appeared (mac=" + maskMac(mac) + ") while backoff/cooldown active -> pending retry");
            } else if (act == CdmRules.ACT_TRIGGER) {
                cdmTriggerNear(now, "appeared");
            } else {
                String why;
                if (!mEnabled) why = "disabled";
                else if (!bootReady()) why = "boot gate";
                else if (!btOn()) why = "bluetooth off";
                else if (!macOk) why = "mac mismatch/unknown (auto=" + maskMac(mAutoMac) + " evt=" + maskMac(mac) + ")";
                else if (interactive) why = "screen on (PI path handles discovery)";
                else if (mAuthOk) why = "already authed";
                else if (mState != ST_ARMED) why = "state=" + ST_NAMES[mState];
                else if (now < mCdmSuppressUntil) why = "suppress " + remain(mCdmSuppressUntil, now) + "s after left/manual_lock";
                else if (mCdmPaused) why = "CDM paused after " + mCdmFailCount + " consecutive failures (wait motion/unlock)";
                else if (!CdmRules.motionFresh(mLastMotionAt, now)) why = "no recent motion (steps/sig-motion > "
                        + (CdmRules.MOTION_GATE_MS / 1000) + "s ago)";
                else why = "dedup <" + CdmRules.DEDUP_MS + "ms";
                GuardLog.i("CDM appeared ignored (" + why + ")");
            }
        } else {
            // v0.16: jitter is expected (10-40 s appeared/disappeared cycles) -> never leave/disconnect here.
            mCdmLastGoneAt = now;
            GuardLog.i("CDM disappeared -> ignored for FSM (presence hint only; state=" + ST_NAMES[mState]
                    + (mCdmNear ? ", cdm flow active" : "") + ")");
        }
    }

    private void cdmTriggerNear(long now, String why) {
        if (!CdmRules.macUsable(mAutoMac)) {
            GuardLog.w("CDM trigger skipped: no autoMac yet");
            return;
        }
        mCdmLastTriggerAt = now;
        mCdmPendingAt = 0;
        GuardLog.i("CDM trigger (" + why + "): screen off, state=" + ST_NAMES[mState]
                + ", failures=" + mCdmFailCount + " -> NEAR (cdm direct)");
        enterNear(now, CdmRules.CONNECT_RSSI, true, true);
    }

    /**
     * v0.17.0 A: CDM-origin failure exit. Escalating backoff (30/60/120/240/300 s via LockRules) instead of
     * the old flat 30 s cooldown; after MAX_CONSECUTIVE_FAIL failures CDM triggers pause until next motion
     * or unlock/LEFT (onAuthOk / finishLeft / onManualLock reset the counter).
     */
    private void cdmFailureExit(long now, String why) {
        mCdmFailCount++;
        if (mCdmFailCount >= CdmRules.MAX_CONSECUTIVE_FAIL) {
            mCdmPaused = true;
            mCdmPendingAt = 0;
            GuardLog.w("CDM failures " + mCdmFailCount + "/" + CdmRules.MAX_CONSECUTIVE_FAIL
                    + " -> pause CDM triggers until next motion/unlock");
        }
        GuardLog.w("CDM failure #" + mCdmFailCount + " (" + why + ") -> backoff (not flat cooldown)");
        enterBackoff(now, "cdm " + why);
        stopFgsWindowIfAny();
        resetNearFlow();
        mState = ST_ARMED;
        mAuthOk = false;
        mLinkLost = false;
        clearLinkWin();
        clearPiWindow();
        persistRuntime(now);
        updateStatus(now);
    }

    // ---------------- IPC: events in ----------------

    public void onEventIntent(final Intent intent) {
        post(new Runnable() {
            @Override
            public void run() {
                handleEvent(intent);
            }
        });
    }

    private void handleEvent(Intent it) {
        if (it == null) return;
        String ev = it.getStringExtra("ev");
        if (ev == null) return;
        String nonce = it.getStringExtra("nonce");
        int seq = it.getIntExtra("seq", 0);
        long now = SystemClock.elapsedRealtime();
        if (nonce == null || nonce.length() == 0) {
            GuardLog.i("EV " + ev + " without nonce -> wait for HELLO/PING handshake"
                    + ("HELLO".equals(ev) ? " (nonce rotate + PING)" : " (dropped)"));
            if ("HELLO".equals(ev)) {
                rotateNonce();
                sendCmd("PING");
            }
            return;
        }
        if (!nonce.equals(mNonce)) {
            if (mEnabled) GuardLog.i("EV " + ev + " dropped (nonce mismatch)");
            return;
        }
        if (seq <= mLastSeq) {
            GuardLog.i("EV " + ev + " dropped (seq " + seq + " <= " + mLastSeq + ")");
            return;
        }
        mLastSeq = seq;
        mLastSessAt = now;
        mSessAlive = true;
        if (mBydConn != null && !mBydBound && mBydBindAt > 0 && now >= mBydBindAt) {
            // v0.7.7: module is alive after our bind request -> binding is functionally connected even if
            // onServiceConnected is late/lost. Stops the watchdog from tearing down a working session.
            mBydBound = true;
            mBydBindAt = 0;
            GuardLog.i("bg launch: module event after bind (" + ev + ") -> bound");
        }
        if (!mEnabled) return;
        try {
            if ("HELLO".equals(ev)) {
                onHello(it, now);
            } else if ("HB".equals(ev)) {
                onHb(it, now);
            } else if ("AUTH_OK".equals(ev)) {
                onAuthOk(now);
            } else if ("CONN".equals(ev)) {
                onConn(it.getIntExtra("state", -1), it.getIntExtra("errNo", -1), it.getIntExtra("subErrNo", -1), now);
            } else if ("CONN_FAIL".equals(ev)) {
                onConnFail(it.getIntExtra("code", -1), now);
            } else if ("SCAN_FAIL".equals(ev)) {
                onScanFail(it.getIntExtra("code", -1), now);
            } else if ("RSSI".equals(ev)) {
                onRssiEvent(it.getIntExtra("rssi", 0), it.getLongExtra("ts", 0), it.getFloatExtra("avg", 0f),
                        String.valueOf(it.getStringExtra("state")), it.getIntExtra("n", 0), now);
            } else if ("LOCK".equals(ev)) {
                onLockEvent(it.getIntExtra("lock", -1), String.valueOf(it.getStringExtra("src")), now);
            } else if ("CMD_RESULT".equals(ev)) {
                onCmdResult(it.getIntExtra("id", 0), it.getIntExtra("result", -1), it.getIntExtra("state", -1),
                        String.valueOf(it.getStringExtra("failReason")), it.getIntExtra("doorStates", -1), now);
            } else if ("APP_CMD".equals(ev)) {
                onAppCmd(it.getIntExtra("id", 0), String.valueOf(it.getStringExtra("src")), now);
            } else if ("READY".equals(ev)) {
                onReadyEvent(now); // v0.7.5: module hooks installed
            } else if ("CHAN_READY".equals(ev)) {
                onChanReadyEvent(now); // v0.7.5: BtKeyService.onChannelReady -> CONNECT progress
            } else if ("CONN_REQ".equals(ev)) {
                onConnReqEvent(String.valueOf(it.getStringExtra("src")), now); // v0.7.5: requestConnect (g/app)
            } else if ("ERR".equals(ev)) {
                onErr(String.valueOf(it.getStringExtra("code")), now);
            } else {
                GuardLog.w("EV unknown " + ev);
            }
        } catch (Throwable t) {
            GuardLog.e("handleEvent " + ev + " ex " + t);
        }
    }

    private void onHello(Intent it, long now) {
        String modver = it.getStringExtra("modver");
        int vc = it.getIntExtra("vc", -1);
        if (modver != null) mModVer = modver;
        if (vc > 0) mAppVc = vc;
        String mac = it.getStringExtra("autoMac");
        if (mac != null && mac.length() >= 17 && !mac.equals(mAutoMac)) {
            mAutoMac = mac;
            parseAutoMac(mac);
            mSp.edit().putString("auto_mac", mac).apply();
            GuardLog.i("HELLO autoMac set (" + maskMac(mac) + ")");
        }
        String hooks = it.getStringExtra("hooks");
        if (hooks != null) {
            boolean ready = ConnectRules.hooksInstalled(hooks);
            if (ready != mHooksReady) {
                mHooksReady = ready;
                GuardLog.i("hooks " + (ready ? "ready" : "not ready") + " (HELLO)");
            }
        }
        GuardLog.i("HELLO modver=" + mModVer + " vc=" + mAppVc + " autoMac=" + maskMac(mAutoMac)
                + " hooks=" + (mHooksReady ? "ready" : "pending"));
        if (mState == ST_NEAR && !mConnectSent && !mAuthOk) {
            if (mGateDeadline == 0) onSessionReady(now);
            else evaluateConnectGate(now);
        }
    }

    /** v0.7.5: module READY event (hooks installed) -> stop waiting and open the CONNECT gate. */
    private void onReadyEvent(long now) {
        if (!mHooksReady) {
            mHooksReady = true;
            GuardLog.i("READY hooks=installed (module)");
        }
        if (mState == ST_NEAR && !mConnectSent && !mAuthOk) evaluateConnectGate(now);
    }

    /** v0.7.5: channel ready -> CONNECT progress + shorter AUTH window (docs/14 s4.3). */
    private void onChanReadyEvent(long now) {
        GuardLog.i("CHAN_READY (module onChannelReady)" + (mConnectSent && !mAuthOk
                ? " -> CONNECT progress, wait AUTH " + (ConnectRules.CHAN_AUTH_WAIT_MS / 1000) + "s" : ""));
        if (mConnectSent && !mAuthOk) {
            mConnectProgressAt = now;
            mChanReady = true;
        }
    }

    /** v0.7.5: any requestConnect reported by the module; src "g" = our CONNECT, "app" = official App itself. */
    private void onConnReqEvent(String src, long now) {
        boolean app = !"g".equals(src);
        GuardLog.i("CONN_REQ src=" + (app ? "app" : "g") + (mConnectSent && !mAuthOk ? " (progress)" : ""));
        if (mConnectSent && !mAuthOk) mConnectProgressAt = now;
        if (app && !mAuthOk && (mState == ST_NEAR || mState == ST_LAUNCHED)) {
            // serialize with the official App's own connect: don't compete; wait up to APP_CONNECT_GRACE_MS
            if (mNextConnectAt > 0) {
                mNextConnectAt = 0;
                mConnectSent = false;
            }
            mDeferConnectUntil = now + ConnectRules.APP_CONNECT_GRACE_MS;
            GuardLog.i("official App requestConnect in progress -> defer G CONNECT up to "
                    + (ConnectRules.APP_CONNECT_GRACE_MS / 1000) + "s (events still drive progress)");
        }
    }

    private void onHb(Intent it, long now) {
        mConn = it.getBooleanExtra("conn", false);
        mReady = it.getBooleanExtra("ready", false);
        mSuccess = it.getBooleanExtra("success", false);
        mRssiMon = it.getBooleanExtra("rssiMon", false);
        mAvg = it.getFloatExtra("avg", 0f);
        mSampleN = it.getIntExtra("n", 0);
        if (mState == ST_NEAR && !mConnectSent && mGateDeadline == 0) onSessionReady(now);
        if (mState == ST_WATCH_LEFT && !mLinkLost && mSuccess && !mRssiMon
                && now - mLastRssiStartAskAt > Thresholds.PING_KEEPALIVE_MS) {
            mLastRssiStartAskAt = now;
            GuardLog.i("HB says rssiMon=false while linked -> RSSI_START");
            sendCmd("RSSI_START");
        }
    }

    private void onConn(int state, int errNo, int subErrNo, long now) {
        mConnState = state;
        GuardLog.i("CONN state=" + state + " errNo=" + errNo + " subErrNo=" + subErrNo
                + (mConnectSent && !mAuthOk ? " (progress)" : ""));
        if (mConnectSent && !mAuthOk) mConnectProgressAt = now; // v0.7.5: any CONN state = connect progress
        if (state == 5) {
            if (!mAuthOk) onAuthOk(now);
        } else if (state == 3) {
            if (mState == ST_WATCH_LEFT && !mLinkLost) {
                onLinkLost(now, "CONN(3)");
            } else if (mState == ST_NEAR && mAuthOk) {
                mAuthOk = false; // v0.7.4: manual-connect link dropped inside NEAR -> fall back to normal gate flow
                mGateDeadline = 0; // fresh CONNECT_WAIT_MS gate once the session is seen again
                GuardLog.w("NEAR link lost (CONN 3) -> mAuthOk=false");
            } else if (mState == ST_LAUNCHED && !mAuthOk) {
                GuardLog.w("CONN(3) during connect -> attempt failed");
                onConnFail(3, now);
            }
        } else if (state == 1) {
            if (mState == ST_LAUNCHED && !mAuthOk) onConnFail(errNo > 0 ? errNo : 1, now);
        } else if (state == 7) {
            onConnState7(now, errNo, subErrNo);
        }
    }

    private void onConnState7(long now, int errNo, int subErrNo) {
        boolean unlockPending = (mUnlockPhase == 1 || mUnlockPhase == 4);
        if (unlockPending) {
            mUnlockPhase = 0;
            mUnlockRetryAt = 0;
            mUnlockWaitLockstate = false;
            mState7Phase = 1;
            mState7At = now;
            GuardLog.w("CONN(7, errNo=" + errNo + ", sub=" + subErrNo + ") during UNLOCK -> PING status check");
            sendCmd("PING");
        }
    }

    private void onConnFail(int code, long now) {
        GuardLog.w("CONN_FAIL code=" + code + (mState == ST_LAUNCHED && !mAuthOk ? " (explicit failure)" : ""));
        if (mState == ST_LAUNCHED && !mAuthOk) {
            mConnFailCount++;
            if (ConnectRules.onConnFail(mConnectAttempts) == ConnectRules.ACT_RETRY) {
                mLastError = "连接失败(" + code + ")";
                mConnectSent = false;
                mConnectProgressAt = now;
                mNextConnectAt = now + ConnectRules.CONN_FAIL_RETRY_DELAY_MS;
                GuardLog.w("CONN_FAIL " + code + " -> retry CONNECT in " + (ConnectRules.CONN_FAIL_RETRY_DELAY_MS / 1000)
                        + "s (attempt " + mConnectAttempts + "/" + ConnectRules.MAX_ATTEMPTS + ")");
            } else {
                failConnect(now, String.valueOf(code));
            }
        } else if (mState == ST_WATCH_LEFT && mLinkLost) {
            // relink attempt failed: keep relink queue
            GuardLog.w("CONN_FAIL " + code + " during relink");
        } else if (mConnectSent && !mAuthOk) {
            mConnectProgressAt = now; // progress event even outside LAUNCHED
        }
    }

    private void onScanFail(int code, long now) {
        GuardLog.w("SCAN_FAIL code=" + code);
        if (mState == ST_LAUNCHED && !mAuthOk && mConnectSent) {
            // v0.7.5: SCAN_FAIL is a progress event (resets the no-progress timer); only an explicit
            // CONN_FAIL decides the next step immediately (no blind fail on scan error).
            mConnectProgressAt = now;
            GuardLog.i("SCAN_FAIL during connect -> progress reset (window "
                    + (ConnectRules.waitWindowMs(mChanReady) / 1000) + "s)");
        }
    }

    private void onCmdResult(int id, int result, int state, long now) {
        onCmdResult(id, result, state, null, -1, now);
    }

    private void onCmdResult(int id, int result, int state, String failReason, int doorStates, long now) {
        String fr = LockRules.normalizeFailReason(failReason, result);
        GuardLog.i("CMD_RESULT id=" + id + " result=" + result + " state=" + state + " failReason=" + fr
                + (id == 9002 && result == 1 ? " doorStates=" + doorStates : ""));
        if (id == 9001) {
            onUnlockResult(result, fr, now);
        } else if (id == 9002) {
            onLockResult(result, fr, doorStates, now);
        }
    }

    /** v0.20.0 C: official App sent a key command; record only (no FSM change). */
    private void onAppCmd(int id, String src, long now) {
        mLastAppCmdId = id;
        mLastAppCmdAt = now;
        GuardLog.i("APP_CMD id=" + id + " src=" + src + " (official App key cmd; record only, FSM unchanged)");
    }

    private void onUnlockResult(int result, String failReason, long now) {
        if (mUnlockPhase != 1 && mUnlockPhase != 4) {
            GuardLog.i("UNLOCK result ignored (no pending unlock)");
            return;
        }
        if (result == 1) {
            onUnlockAck(now);
            return;
        }
        GuardLog.w("UNLOCK result=" + result + " failReason=" + failReason + " (failed)");
        mLastError = LockRules.unlockFailText(failReason, result);
        if (LockRules.unlockRetryAllowed(failReason, mUnlockRetryCount)) {
            scheduleUnlockRetry(now, 1000L, "failReason=" + failReason);
        } else {
            mUnlockPhase = 0;
            enterCooldown(now, Thresholds.UNLOCK_FAIL_COOLDOWN_MS, "unlock " + failReason + " result=" + result);
        }
    }

    private void onUnlockAck(long now) {
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mLastUnlockAckAt = now;
        mSeenLock1AfterAck = false;
        mBackoffLevel = 0;
        mBackoffUntil = 0;
        mUnlockArmed = false;
        LockAlert.clear(mCtx);
        persistRuntime(now);
        GuardLog.i("UNLOCK ack ok (9001 result=1) -> unlockArmed=false");
        recordAnchorLocation();
        enterWatchLeft(now, "unlock ack ok");
    }

    private void onErr(String code, long now) {
        GuardLog.w("ERR " + code);
        if ("E_UNSUPPORTED".equals(code)) {
            mUnsupported = true;
            mLastError = "该车型/钥匙类型不支持 (E_UNSUPPORTED)";
            mUnlockArmed = false;
            stopFgsWindowIfAny();
            stopPiScan();
            resetNearFlow();
            mState = ST_IDLE;
            persistRuntime(now);
        }
    }

    private void rotateNonce() {
        byte[] b = new byte[16];
        RND.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        mNonce = sb.toString();
        mLastSeq = 0;
        mCmdSeq = 0;
        GuardLog.i("nonce rotated (seq reset)");
    }

    private void sendCmd(String cmd) {
        sendCmdConnectInternal(cmd, null, 0);
    }

    private void sendCmdConnect(int rssi) {
        if (mAutoMac != null && mAutoMac.length() >= 17) {
            sendCmdConnectInternal("CONNECT", mAutoMac, rssi);
        } else {
            sendCmdConnectInternal("CONNECT", null, 0);
        }
    }

    private void sendCmdConnectInternal(String cmd, String mac, int rssi) {
        try {
            if (mNonce.length() == 0) rotateNonce();
            Intent i = new Intent(ACTION_CMD);
            i.setPackage(PKG_APP);
            i.putExtra("cmd", cmd);
            i.putExtra("nonce", mNonce);
            i.putExtra("seq", ++mCmdSeq);
            if (mac != null) {
                i.putExtra("mac", mac);
                i.putExtra("rssi", rssi);
            }
            mCtx.sendBroadcast(i);
            mLastCmdAt = SystemClock.elapsedRealtime();
            GuardLog.i("CMD -> " + cmd + (mac != null ? " (mac " + maskMac(mac) + ", rssi=" + rssi + ")" : ""));
        } catch (Throwable t) {
            GuardLog.e("sendCmd " + cmd + " ex " + t);
        }
    }

    // ---------------- MAC helpers ----------------

    private void parseAutoMac(String mac) {
        try {
            if (mac == null || mac.length() < 17) {
                mAutoMacBytes = null;
                return;
            }
            String[] p = mac.split(":");
            if (p.length != 6) {
                mAutoMacBytes = null;
                return;
            }
            byte[] b = new byte[6];
            for (int i = 0; i < 6; i++) b[i] = (byte) Integer.parseInt(p[i], 16);
            mAutoMacBytes = b;
        } catch (Throwable t) {
            mAutoMacBytes = null;
        }
    }

    static String maskMac(String mac) {
        if (mac == null || mac.length() < 5) return String.valueOf(mac);
        return "**:**:**:" + mac.substring(mac.length() - 5);
    }

    // ---------------- status ----------------

    private static long remain(long until, long now) {
        return Math.max(0L, (until - now + 999) / 1000);
    }

    private void updateStatus(long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("state=").append(ST_NAMES[mState]).append(mUnlockArmed ? " ARMED" : " unarmed");
        if (mState == ST_COOLDOWN) sb.append(" cd=").append(remain(mCooldownUntil, now)).append("s(").append(mCooldownReason).append(")");
        if (mState == ST_NEAR) sb.append(" amTry=").append(mAmStartAttempts).append("/").append(Thresholds.AM_START_MAX_ATTEMPTS).append(" round=").append(mAmRounds);
        if (mBackoffUntil > now) sb.append(" backoff=").append(remain(mBackoffUntil, now)).append("s L").append(mBackoffLevel);
        if (mUnsupported) sb.append(" UNSUPPORTED");
        sb.append('\n');
        sb.append("ArmGate: ").append(mGate != null ? "running" : "-").append(mMotionActive ? " motion" : " still")
                .append("  bootGate=").append(bootReady() ? "ok" : "wait(" + buildType() + ")");
        sb.append('\n');
        sb.append("session: ").append(mSessAlive ? "alive" : "dead")
                .append(" hooks=").append(mHooksReady ? "ready" : (mModVer.isEmpty() ? "-" : "pending"))
                .append(" conn=").append(mConn).append(" ready=").append(mReady).append(" success=").append(mSuccess)
                .append(" rssiMon=").append(mRssiMon).append(" avg=").append(String.format("%.1f", mAvg)).append(" n=").append(mSampleN);
        sb.append('\n');
        sb.append("PI: last=").append(mLastPiAt > 0 ? (mLastPiRssi + " (" + ((now - mLastPiAt) / 1000) + "s)") : "-")
                .append(" med=").append(mPiGate.median()).append(" n=").append(mPiGate.size())
                .append(mPullGate.isCandidate() ? " pullCand" : "")
                .append(" scan=").append(mScan != null && mScan.isPiScanning() ? "on" : "off");
        sb.append('\n');
        sb.append("LINK: last=").append(mLastLinkAt > 0 ? (mLastLinkRssi + " (" + ((now - mLastLinkAt) / 1000) + "s)") : "-")
                .append(" med=").append(linkMed()).append(" n=").append(mLinkWin.size()).append(mLinkLost ? " LOST" : "");
        sb.append('\n');
        sb.append("lock: ").append(mLastKnownLock == 0 ? "unknown" : (mLastKnownLock == 1 ? "UNLOCK(1)" : "LOCKED(2)"))
                .append(mLastLockAt > 0 ? " age=" + ((now - mLastLockAt) / 1000) + "s" : "")
                .append(" ackAge=").append(mLastUnlockAckAt > 0 ? ((now - mLastUnlockAckAt) / 1000) + "s" : "-")
                .append(mSeenLock1AfterAck ? " seen1" : "");
        sb.append('\n');
        sb.append("anchors: U=").append(mTh.unlockFire).append(" L=").append(mTh.lockFire)
                .append(" | PULL=").append(mTh.pullAbs).append(" GATE=").append(mTh.connectGate)
                .append(" LOCK_PREP=").append(mTh.lockPrep).append(" FAST=").append(mTh.nearFast).append(" BREAK=").append(mTh.breakStrong);
        sb.append('\n');
        sb.append("mac: ").append(maskMac(mAutoMac)).append("  mod=").append(mModVer.isEmpty() ? "-" : mModVer)
                .append(" vc=").append(mAppVc).append("  nonce=").append(mNonce.length() >= 6 ? mNonce.substring(0, 6) + ".." : "-");
        sb.append('\n');
        sb.append("env: bt=").append(btOn() ? "on" : "OFF").append(" loc=").append(locationOn() ? "on" : "OFF")
                .append(" root=").append(mRootChecked ? (mRootOk ? "ok" : "FAIL") : "-")
                .append(" notif=").append(notifGranted() ? "ok" : "no")
                .append(" battIgn=").append(batteryIgnored() ? "yes" : "no")
                .append(" bg=").append(mBydConn == null ? "none" : (mBydBound ? "bound" : "binding"));
        if (mLastError != null && mLastError.length() > 0) sb.append("\nerr: ").append(mLastError);
        mStatusText = sb.toString();
    }

    /** v0.7.4 usage log: single-line 5 s snapshot (docs/14 s4.7); called on the fsm thread only. */
    private String buildUsageSnap(long now) {
        StringBuilder sb = new StringBuilder(240);
        sb.append("st=").append(ST_NAMES[mState]);
        sb.append(" armed=").append(mUnlockArmed ? 1 : 0);
        sb.append(" cd=");
        if (mState == ST_COOLDOWN) sb.append(remain(mCooldownUntil, now)).append(':').append(mCooldownReason);
        else sb.append("none");
        sb.append(" bo=").append(mBackoffLevel).append(':').append(mBackoffUntil > now ? remain(mBackoffUntil, now) : 0);
        sb.append(" sess=").append(mSessAlive ? 1 : 0);
        sb.append(" auth=").append(mAuthOk ? 1 : 0);
        sb.append(" conn=").append(mConn ? 1 : 0).append(" ready=").append(mReady ? 1 : 0)
                .append(" succ=").append(mSuccess ? 1 : 0).append(" rmon=").append(mRssiMon ? 1 : 0);
        sb.append(" avg=").append(String.format(Locale.US, "%.1f", mAvg)).append(" n=").append(mSampleN);
        sb.append(" pi=").append(mLastPiAt > 0 ? String.valueOf(mLastPiRssi) : "-")
                .append('@').append(mLastPiAt > 0 ? (now - mLastPiAt) / 1000 : -1).append('s');
        sb.append(" med=").append(mPiGate.median()).append(" n=").append(mPiGate.size())
                .append(" cand=").append(mPullGate.isCandidate() ? 1 : 0)
                .append(" scan=").append(mScan != null && mScan.isPiScanning() ? 1 : 0);
        sb.append(" link=").append(mLastLinkAt > 0 ? String.valueOf(mLastLinkRssi) : "-")
                .append('@').append(mLastLinkAt > 0 ? (now - mLastLinkAt) / 1000 : -1).append('s');
        sb.append(" med=").append(linkMed()).append(" n=").append(mLinkWin.size())
                .append(" fast=").append(mFastStreak).append(" norm=").append(mNormalStreak).append(" weak=").append(mWeakStreak)
                .append(" lost=").append(mLinkLost ? 1 : 0);
        sb.append(" lock=").append(mLastKnownLock)
                .append('@').append(mLastLockAt > 0 ? (now - mLastLockAt) / 1000 : -1).append('s')
                .append(" ack=").append(mLastUnlockAckAt > 0 ? (now - mLastUnlockAckAt) / 1000 : -1).append('s')
                .append(" seen1=").append(mSeenLock1AfterAck ? 1 : 0);
        sb.append(" am=").append(mLastAmStartAt > 0 ? (now - mLastAmStartAt) / 1000 : -1).append('s');
        sb.append(" bg=").append(mBydConn == null ? "none" : (mBydBound ? "bound" : "binding"));
        sb.append(" iss=").append(mLastIssueAt > 0 ? (now - mLastIssueAt) / 1000 : -1).append('s');
        sb.append(" appcmd=").append(mLastAppCmdAt > 0 ? (mLastAppCmdId + "@" + ((now - mLastAppCmdAt) / 1000) + "s") : "-");
        return sb.toString();
    }

    // ---------------- manual buttons (UI) ----------------

    public void manualConnect() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("manual CONNECT");
                mLastPiRssi = mLastPiRssi == -127 ? -70 : mLastPiRssi;
                mConnectSent = true;
                mConnectSentAt = SystemClock.elapsedRealtime();
                mConnectAttempts = 1;
                sendCmdConnect(mLastPiRssi);
            }
        });
    }

    public void manualUnlock() {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                GuardLog.i("manual UNLOCK (unlockArmed=true)");
                mUnlockArmed = true;
                persistRuntime(now);
                sendUnlock(now, "manual");
            }
        });
    }

    public void manualLock() {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                GuardLog.i("manual LOCK (9002)");
                mLastLockCmdAt = now;
                persistRuntime(now);
                sendCmd("LOCK");
            }
        });
    }

    public void manualDisconnect() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("manual DISCONNECT");
                sendCmd("DISCONNECT");
            }
        });
    }

    public void manualLockState() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("manual LOCKSTATE");
                sendCmd("LOCKSTATE");
            }
        });
    }

    // ---------------- debug hooks (BuildFlags.DEBUG only; CtlReceiver) ----------------

    public void debugInjectPi(final int rssi) {
        post(new Runnable() {
            @Override
            public void run() {
                acceptPi(rssi, SystemClock.elapsedRealtime(), "DBG");
            }
        });
    }

    public void debugInjectLock(final int lock) {
        post(new Runnable() {
            @Override
            public void run() {
                onLockEvent(lock, "dbg", SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectRssi(final int rssi) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                onRssiEvent(rssi, now, rssi, "NORMAL", 0, now);
            }
        });
    }

    public void debugInjectAuthOk() {
        post(new Runnable() {
            @Override
            public void run() {
                onAuthOk(SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectConn(final int state, final int errNo, final int subErrNo) {
        post(new Runnable() {
            @Override
            public void run() {
                onConn(state, errNo, subErrNo, SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectConnFail(final int code) {
        post(new Runnable() {
            @Override
            public void run() {
                onConnFail(code, SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectScanFail(final int code) {
        post(new Runnable() {
            @Override
            public void run() {
                onScanFail(code, SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectReady() {
        post(new Runnable() {
            @Override
            public void run() {
                onReadyEvent(SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectChanReady() {
        post(new Runnable() {
            @Override
            public void run() {
                onChanReadyEvent(SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectConnReq(final String src) {
        post(new Runnable() {
            @Override
            public void run() {
                onConnReqEvent(src == null ? "app" : src, SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectCmdResult(final int id, final int result) {
        debugInjectCmdResult(id, result, null, -1);
    }

    public void debugInjectCmdResult(final int id, final int result, final String failReason, final int doorStates) {
        post(new Runnable() {
            @Override
            public void run() {
                onCmdResult(id, result, 6, failReason, doorStates, SystemClock.elapsedRealtime());
            }
        });
    }

    /** v0.20.0 debug: inject an official-App APP_CMD event (record only; tests FSM unchanged). */
    public void debugInjectAppCmd(final int id) {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("DEBUG APP_CMD id=" + id);
                onAppCmd(id, "app", SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugInjectHello(final String mac) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                mSessAlive = true;
                mLastSessAt = now;
                if (mac != null && mac.length() >= 17) {
                    mAutoMac = mac;
                    parseAutoMac(mac);
                }
                GuardLog.i("DEBUG HELLO autoMac=" + maskMac(mAutoMac));
                if (mState == ST_NEAR && !mConnectSent && mGateDeadline == 0) onSessionReady(now);
            }
        });
    }

    public void debugSetSession(final boolean alive, final boolean success) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                mSessAlive = alive;
                mLastSessAt = alive ? now : 0;
                mSuccess = success;
                GuardLog.i("DEBUG session alive=" + alive + " success=" + success);
            }
        });
    }

    public void debugSetArmed(final boolean armed) {
        post(new Runnable() {
            @Override
            public void run() {
                mUnlockArmed = armed;
                persistRuntime(SystemClock.elapsedRealtime());
                GuardLog.i("DEBUG unlockArmed=" + armed);
            }
        });
    }

    public void debugForceScan() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("DEBUG startPiScan");
                mScanRetryAt = 0;
                startPiScan();
            }
        });
    }

    public void debugStopScan() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("DEBUG stopPiScan");
                stopPiScan();
            }
        });
    }

    /** v0.16 debug: inject a CDM presence event (mac null/empty -> current autoMac). v0.17: use CTL "motion" first for the motion gate. */
    public void debugInjectCdm(final boolean appeared, final String mac) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                String m = (mac == null || mac.length() < 17) ? mAutoMac : mac;
                GuardLog.i("DEBUG cdm " + (appeared ? "appeared" : "disappeared") + " mac=" + maskMac(m));
                handleCdmEvent(appeared, m, now);
            }
        });
    }

    /** v0.18.0 debug: force a LEFT_CONFIRMED in WATCH_LEFT (tests lock retry / late result / cancel on lock=1). */
    public void debugInjectLeft() {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                GuardLog.i("DEBUG inject LEFT_CONFIRMED");
                if (mState != ST_WATCH_LEFT) {
                    mState = ST_WATCH_LEFT;
                    mWatchStartedAt = now;
                    mAuthOk = true;
                    mLastLinkAt = now;
                    mLinkLost = false;
                }
                onLeftConfirmed(now, "debug");
            }
        });
    }

    /** v0.17.0 debug: inject an ArmGate-like motion event (tests motion gate, pause clear, scan recovery). */
    public void debugInjectMotion() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("DEBUG motion");
                onArmMotion("debug");
            }
        });
    }

    public void debugSetState(final int st) {
        post(new Runnable() {
            @Override
            public void run() {
                mState = st;
                GuardLog.i("DEBUG state=" + ST_NAMES[st]);
                updateStatus(SystemClock.elapsedRealtime());
            }
        });
    }

    public void debugDumpStatus() {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                updateStatus(now);
                GuardLog.i("STATUS\n" + mStatusText);
            }
        });
    }
}

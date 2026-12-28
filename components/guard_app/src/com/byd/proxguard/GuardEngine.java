package com.byd.proxguard;

import com.byd.proxmod.RssiWatchdog;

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
    private boolean mPiNearFallback = true;
    private BleScan mScan;
    private ArmGate mGate;
    private BroadcastReceiver mBtReceiver;
    private volatile String mStatusText = "";

    // ---- runtime state (fsm thread only, except persisted) ----
    private int mState = ST_IDLE;
    private boolean mUnlockArmed = true;     // derived from mFk (FactRules.armedDerived); never an independent fact
    private int mFk = FactRules.FK_UNKNOWN;  // v0.21.0 D1 fact ledger: UNKNOWN / IN_USE / LEFT_OBSERVED
    private final ApproachRules mApproach = new ApproachRules();
    private final CarCondition mCar = new CarCondition();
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
    private long mLastNoNonceHelloAt = 0; // v0.21.6 F4: throttle for no-nonce HELLO re-handshake triggers
    private boolean mAuthOk = false;
    private long mAuthOkAt = 0;
    private long mLastCmdAt = 0;
    private boolean mConn = false, mReady = false, mSuccess = false, mRssiMon = false;
    private float mAvg = 0f;
    private int mSampleN = 0;
    private boolean mUnsupported = false;
    private String mModVer = "";
    private String mInstalledVer = "";    // v0.21.6 B-001: installed G app versionName (read once at init)
    private String mHookModVer = "";      // v0.21.6 B-001: last HELLO modver, persisted (hook_modver)
    private long mHookModVerWall = 0L;    // v0.21.6 B-001: wall time of that HELLO (hook_modver_wall)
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
    // v0.21.0 review 03:45: removed mDeferConnectUntil / mLastDeferLogAt (no official-app CONNECT defer).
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
    private boolean mCdmPresent = false;      // v0.21.0 06:25: CDM appeared without disappear (stale presence retrigger)
    private long mCdmStaleRetrigAt = 0;       // cooldown anchor for stale-present + motion retrigger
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
    // v0.21.0 06:25 blocking fix: explicit unlock LOCKSTATE snapshot refresh (independent of lock-flow purposes)
    private long mUnlockSnapQueryAt = 0;
    private int mUnlockSnapQueryCount = 0;
    private long mLastUnlockBlockedAt = 0;    // last time onLinkNear saw WAIT_SNAPSHOT / LOCK_UNKNOWN
    private long mHoldDeadlineAt = 0;         // LAUNCHED/NEAR authed hold deadline (extendable when snapshot-blocked)
    private int mHoldExtendCount = 0;
    private int mState7Phase = 0;             // 0 none, 1 waiting PING status
    private long mState7At = 0;

    // WATCH_LEFT
    private long mWatchStartedAt = 0;
    private long mRelinkNextAt = 0;
    private int mRelinkAttempts = 0;
    private int mRelinkBatches = 0;      // v0.21.6 F2b: completed 8-send batches; terminal at RELINK_MAX_BATCHES (alert + scan off)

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

    // v0.21.0 D1-D10: fact/left/car/log state
    private long mWeakSinceAt = 0;
    private long mLastLeftAt = 0;
    private volatile long mLeftUnconfirmedWall = 0; // v0.21.4: wall time of last left-unconfirmed-lock alert (first-screen trace)
    private long mLeftAlertAt = 0;
    private boolean mLockPendingAfterLeft = false;
    private boolean mLockFlowFromLeft = false;
    private long mLastLockOkAt = 0;
    private int mLastLockOkDoorStates = -1;
    private boolean mPowerWarnedForLock = false;
    private boolean mDoorWarnedForLock = false;
    private volatile int mRootDetectState = RootRules.UNKNOWN; // v0.21.0 UI R-2: auto-detected root (no manual switch)
    private volatile boolean mRootDetecting = false;
    private volatile long mLastRootProbeAt = 0;
    private boolean mLinkLostFromRestart = false; // IN_USE restored after process restart: link loss is G-side, not leave evidence
    private long mLinkLostAt = 0;
    private boolean mLinkLostWeakBefore = false;
    private long mLastStepsMotionAt = 0;
    private long mCdmNextTryAt = 0;
    private long mCdmLastAttemptAt = 0; // last CDM attempt (for paused >=3 min single probe)
    private boolean mLeftLockRetryPending = false; // bounded supplemental lock after a failed LEFT lock flow
    private boolean mLeftLockRetryUsed = false;
    private long mLeftLockRetryAt = 0;

    private long mLastAbortAt = 0;

    // IPC
    private String mNonce = "";
    private int mLastSeq = 0;
    private int mCmdSeq = 0;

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

    /** R-4: dedicated grace-deadline check (tick is 1 s, but HyperOS may defer timers ~10 s when sleeping). */
    private final Runnable mLeftGraceCheck = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (mFk == FactRules.FK_IN_USE && mLinkLost) maybeLeftByLinkLost(now, "grace timer");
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
                try {
                    registerBtReceiver();
                } catch (Throwable t) {
                    // v0.21.6 F6: clear the field so registerBtReceiver stays retry-eligible (810 null-check),
                    // and one failing receiver registration must never kill the ticker below.
                    mBtReceiver = null;
                    GuardLog.e("registerBtReceiver failed: " + t);
                }
                if (mEnabled) {
                    try {
                        UsageLog.setEnabled(true);
                        // v0.7.6: keep a persistent FGS while enabled so the ArmGate step-counter gets sensor
                        // access in background/screen-off (docs/14 v0.7.6). Best effort when started from a
                        // background context (Android 15 may reject; UI enable path always succeeds).
                        GuardKeepService.start(mCtx);
                    } catch (Throwable t) {
                        GuardLog.e("keep service start failed: " + t);
                    }
                }
                String initVer = "?";
                try {
                    initVer = mCtx.getPackageManager().getPackageInfo(mCtx.getPackageName(), 0).versionName;
                } catch (Throwable t) {
                    // v0.21.1: log-only app version for matching logs to builds; never affects state
                }
                if (initVer != null && !"?".equals(initVer)) mInstalledVer = initVer; // v0.21.6 B-001
                GuardLog.i("engine init v=" + initVer + " enabled=" + mEnabled + " fk=" + FactRules.name(mFk)
                        + " armed=" + armedNow() + " state=" + ST_NAMES[mState] + " lastLock=" + mLastKnownLock);
                try {
                    if (mRootDetectState == RootRules.UNKNOWN) detectRootAuto("init");
                } catch (Throwable t) {
                    GuardLog.e("root detect failed: " + t);
                }
                if (mEnabled) {
                    // v0.21.6 F6: the ticker is the heartbeat of every timer path — must survive anything above.
                    try {
                        startTicker();
                    } catch (Throwable t) {
                        GuardLog.e("startTicker failed: " + t);
                    }
                    try {
                        sendCmd("PING");
                    } catch (Throwable t) {
                        GuardLog.e("init PING failed: " + t);
                    }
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
        mPiNearFallback = mSp.getBoolean("pi_near_fallback", true);
        mAutoMac = mSp.getString("auto_mac", "");
        parseAutoMac(mAutoMac);
        // v0.21.0 UI R-2: the manual "no-root cold start" switch is removed; any old pref value is simply
        // ignored (never read, never migrated) and root comes from detectRoot() runtime probing.
        int rs = mSp.getInt("rt_root_state", RootRules.UNKNOWN);
        mRootDetectState = (rs == RootRules.YES || rs == RootRules.NO) ? rs : RootRules.UNKNOWN;
        GuardLog.setLevel(mSp.getInt("log_level", LogRules.DEFAULT_LEVEL));
    }

    private void restoreRuntime() {
        // v0.21.0 D1: fact ledger persisted; old prefs without rt_fk migrate to UNKNOWN (not old rt_armed).
        mFk = FactRules.restore(mSp.getInt("rt_fk", -1), mSp.contains("rt_fk"));
        mUnlockArmed = FactRules.armedDerived(mFk);
        if (mFk == FactRules.FK_LEFT_OBSERVED) mApproach.noteFar();
        mLastKnownLock = mSp.getInt("rt_last_lock", 0);
        mLastLockAt = fromWall(mSp.getLong("rt_last_lock_wall", 0));
        mLastUnlockAckAt = fromWall(mSp.getLong("rt_unlock_ack_wall", 0));
        mSeenLock1AfterAck = mSp.getBoolean("rt_seen_lock1", false);
        mLastLockCmdAt = fromWall(mSp.getLong("rt_last_lock_cmd_wall", 0));
        mBackoffLevel = mSp.getInt("rt_backoff_level", 0);
        mBackoffUntil = fromWall(mSp.getLong("rt_backoff_until_wall", 0));
        mLastIssueAt = fromWall(mSp.getLong("rt_last_issue_wall", 0));
        mLastAmStartAt = fromWall(mSp.getLong("rt_last_am_start_wall", 0));
        mLeftUnconfirmedWall = mSp.getLong("left_unconfirmed_wall", 0L); // v0.21.4: persistent trace
        mHookModVer = mSp.getString("hook_modver", "");                   // v0.21.6 B-001
        mHookModVerWall = mSp.getLong("hook_modver_wall", 0L);            // v0.21.6 B-001
    }

    /** v0.21.0: armed is derived from FK AND the operational state; IDLE never keeps armed=true (03:22 C). */
    private boolean armedNow() {
        if (mUnsupported) return false;
        return FactRules.armedInState(mFk, mState == ST_ARMED || mState == ST_NEAR || mState == ST_LAUNCHED);
    }

    private void syncArmed() {
        mUnlockArmed = armedNow();
    }

    /** 03:22 C: idle-time runtime residues must not persist into the next motion (backoff/lock/unlock/pending). */
    private void clearIdleResidue() {
        mBackoffLevel = 0;
        mBackoffUntil = 0;
        mCooldownUntil = 0;
        mCooldownReason = "";
        mUnlockFailBreakLogged = false;
        mLockQueryPurpose = 0;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockFlowActive = false;
        mLockAttempts = 0;
        mLockFailReason = null;
        mLockFlowFromLeft = false;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mState7Phase = 0;
        mNearIssuedUnlock = false;
        mCdmPendingAt = 0;
        // v0.21.0 review 03:45 (三.2): CDM failCount / paused / CDM cooldown are NOT cleared here
        // (they are cleared only by unlock ack or real LEFT).
    }

    private void persistRuntime(long now) {
        mUnlockArmed = armedNow();
        mSp.edit()
                .putInt("rt_fk", mFk)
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
            detectRoot("enable");
            UsageLog.setEnabled(true);
            boolean keepOk = GuardKeepService.start(mCtx); // v0.7.6: persistent connectedDevice FGS while enabled
            GuardLog.i("keep FGS start request (enable) -> " + (keepOk ? "sent" : "failed (background start?)"));
            mState = ST_IDLE;
            mFk = FactRules.onEnable();
            mUnlockArmed = FactRules.armedDerived(mFk);
            mApproach.reset();
            mCar.clear();
            mWeakSinceAt = 0;
            mLockPendingAfterLeft = false;
            clearIdleResidue();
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
            mFk = FactRules.onEnable();
            mApproach.reset();
            clearIdleResidue();
            persistRuntime(SystemClock.elapsedRealtime());
            updateStatus(SystemClock.elapsedRealtime());
            UsageLog.setEnabled(false);
        }
    }

    public void applyConfig(final int unlockFire, final int lockFire, final boolean piNear) {
        post(new Runnable() {
            @Override
            public void run() {
                int u = unlockFire, l = lockFire;
                String err = Thresholds.anchorError(u, l); // v0.21.0 D11: reject invalid, never silently fall back
                if (err != null) {
                    mLastError = "锚点未应用：" + err;
                    GuardLog.w("anchors rejected (" + u + "/" + l + "): " + err
                            + " (kept U=" + mTh.unlockFire + " L=" + mTh.lockFire + ")");
                    updateStatus(SystemClock.elapsedRealtime());
                    return;
                }
                mTh = Thresholds.of(u, l);
                mPiNearFallback = piNear;
                mSp.edit().putInt("unlock_fire", u).putInt("lock_fire", l)
                        .putBoolean("pi_near_fallback", piNear).apply();
                GuardLog.i("config anchors UNLOCK_FIRE=" + mTh.unlockFire + " LOCK_FIRE=" + mTh.lockFire
                        + " -> " + Thresholds.derivedText(mTh) + " piNear=" + piNear);
                updateStatus(SystemClock.elapsedRealtime());
            }
        });
    }

    /**
     * v0.21.0 UI R-2: runtime root detection replaces the manual "no-root cold start" switch.
     * Runs off the UI thread (su -c id, <= 2 s); result cached in memory + rt_root_state.
     * No root is not an error: both su call sites are skipped automatically and only an info line is logged.
     * R-8: detectRoot() is the EXPLICIT path (manual "重新检测" / enabling the guard / internal need) and
     * always probes; detectRootAuto() is for onResume/init and obeys RootRules.autoProbeAllowed().
     */
    public void detectRoot(final String why) {
        startRootProbe(why, true);
    }

    /** R-8: automatic probe (foreground resume / init) with 30 s cooldown and no retry after NO. */
    public void detectRootAuto(final String why) {
        long now = SystemClock.elapsedRealtime();
        if (!RootRules.autoProbeAllowed(now, mLastRootProbeAt, mRootDetectState)) {
            if (!mRootDetecting && mRootDetectState == RootRules.NO) {
                GuardLog.v("root auto-probe skipped (" + why + "): last result no-root (use 重新检测 or enable)");
            }
            return;
        }
        startRootProbe(why, false);
    }

    /** P3: only explicit probes (manual / enable) clear RootShell's failure cache; auto re-probes keep it. */
    private void startRootProbe(final String why, boolean resetShellCache) {
        if (mRootDetecting) return;
        mRootDetecting = true;
        if (resetShellCache) RootShell.resetProbe();

        post(new Runnable() {
            @Override
            public void run() {
                updateStatus(SystemClock.elapsedRealtime());
            }
        });
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                final RootDetect.Result r = RootDetect.detect();
                post(new Runnable() {
                    @Override
                    public void run() {
                        mRootDetecting = false;
                        mLastRootProbeAt = SystemClock.elapsedRealtime();
                        mRootDetectState = r.state;
                        mRootChecked = true;
                        mRootOk = (r.state == RootRules.YES);
                        mSp.edit().putInt("rt_root_state", r.state).apply();
                        if (r.state == RootRules.YES) {
                            GuardLog.i("root auto-detect: root=true (" + why + ")");
                        } else {
                            GuardLog.i("root auto-detect: root=false (" + why + ", " + r.detail + ")");
                        }
                        updateStatus(SystemClock.elapsedRealtime());
                    }
                });
            }
        }, "guard-root-detect");
        t.setDaemon(true);
        t.start();
    }

    public int rootState() {
        return mRootDetectState;
    }

    public boolean rootDetecting() {
        return mRootDetecting;
    }

    /** R-5: record su unavailable (any non-zero code) as a hint only: state=NO, no lastError, persisted. */
    private void noteRootUnavailable(int code, String where) {
        mRootChecked = true;
        mRootOk = false;
        mRootDetectState = RootRules.NO;
        mLastRootProbeAt = SystemClock.elapsedRealtime();
        mSp.edit().putInt("rt_root_state", RootRules.NO).apply();
    }

    public void setLogLevel(final int level) {
        final int lv = LogRules.clampLevel(level);
        GuardLog.setLevel(lv);
        mSp.edit().putInt("log_level", lv).apply();
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("config log_level=" + lv + " (" + LogRules.levelName(lv) + ")");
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

    /** v0.21.0 UI R-5: Chinese one-line summary for the top of the screen (no internal keys). */
    public String statusSummary() {
        return UiText.friendlyStatus(mEnabled, mUnsupported, mState, mFk, mLinkLost);
    }

    /** Last user-facing hint/error (empty when none). */
    public String lastError() {
        return mLastError == null ? "" : mLastError;
    }

    public int fk() {
        return mFk;
    }

    public boolean unsupported() {
        return mUnsupported;
    }

    public boolean batteryIgnoredNow() {
        return batteryIgnored();
    }

    public boolean notificationsGranted() {
        return notifGranted();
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
        clearIdleResidue(); // 03:22 C: old rt_backoff_level/rt_state residues must not survive boot/IDLE restart
        if (mFk == FactRules.FK_IN_USE) {
            // v0.21.0 D1: IN_USE survives engine/process restart; link is gone with the old process,
            // but the fact is NOT dropped (22:48:10 engine init armed=false lost it in v0.20).
            mState = ST_WATCH_LEFT;
            mWatchStartedAt = now;
            mAuthOk = false;
            mSessAlive = false;
            mLastLinkAt = 0;
        mLinkLost = true;
        mLinkLostFromRestart = true;
        mLinkLostAt = now;
        mLinkLostWeakBefore = false;
        mLinkStaleLogged = false;
        mRelinkAttempts = 0;
        mRelinkBatches = 0; // v0.21.6 F2b: restart relink starts its own batch budget
        mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        GuardLog.i("restored IN_USE (FK persisted; link lost after process restart; 30s relink grace, (c) disabled; NOT immediate LEFT)");
            startPiScan();
        } else {
            mState = ST_ARMED;
            GuardLog.i("-> ARMED (start) fk=" + FactRules.name(mFk));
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
            if (mScan.isPiScanning()) {
                mScan.stopPi();
                GuardLog.w("PI scan stopped (BT off)");
            }
        }
    }

    // ---------------- v0.21.0 fact state / evidence / guard helpers ----------------

    private void setFk(int fk, String why, long now) {
        if (fk == mFk) return;
        int old = mFk;
        mFk = fk;
        mUnlockArmed = armedNow();
        if (fk == FactRules.FK_IN_USE) {
            mApproach.reset();
            mLockPendingAfterLeft = false;
            mLastLeftAt = 0;
            mLeftAlertAt = 0;
            mLinkLostFromRestart = false;
            mLeftLockRetryPending = false;
            mLeftLockRetryUsed = false;
            mLeftLockRetryAt = 0;
        } else if (fk == FactRules.FK_LEFT_OBSERVED) {
            mApproach.noteFar();
        }
        persistRuntime(now);
        GuardLog.i("FK " + FactRules.name(old) + " -> " + FactRules.name(fk) + " (" + why + ")"
                + " derivedArmed=" + mUnlockArmed + " state=" + ST_NAMES[mState]);
    }

    private boolean canApproach() {
        return !mUnsupported && FactRules.canApproach(mFk);
    }

    private void onLeftEvidence(long now, String why) {
        if (!mEnabled) return;
        if (mFk == FactRules.FK_LEFT_OBSERVED) {
            boolean flowActive = mLockFlowActive || mLockQueryPurpose != 0 || mLockCmdPending || mLockRetryAt > 0;
            if (!LeftRules.newLeftCycleAllowed(true, mLastLeftAt, now, flowActive)) {
                GuardLog.i("LEFT evidence ignored (already LEFT_OBSERVED; new cycle needs >=5min): " + why);
                return;
            }
            GuardLog.i("LEFT evidence accepted as NEW cycle (>=5min since last LEFT): " + why);
        }
        GuardLog.i("LEFT evidence (" + why + "): fk=" + FactRules.name(mFk)
                + " linkMed=" + linkMed() + " weak=" + mWeakStreak
                + " motionAge=" + (mLastMotionAt > 0 ? ((now - mLastMotionAt) / 1000) + "s" : "-")
                + " linkLost=" + mLinkLost + " auth=" + mAuthOk);
        mH.removeCallbacks(mLeftGraceCheck);
        mLastLeftAt = now;
        mLockPendingAfterLeft = true;
        mLeftLockRetryPending = false;
        mLeftLockRetryUsed = false;
        mLeftLockRetryAt = 0;
        // review 03:45 (三.1): CDM failCount/backoff/paused cleared ONLY by unlock ack or real LEFT.
        if (mCdmFailCount > 0 || mCdmPaused || mCdmNextTryAt > 0) {
            GuardLog.i("CDM failure state reset by real LEFT (failCount=" + mCdmFailCount
                    + ", paused=" + mCdmPaused + ")");
        }
        mCdmFailCount = 0;
        mCdmPaused = false;
        mCdmNextTryAt = 0;
        mCdmLastAttemptAt = 0;
        mCdmPendingAt = 0;
        setFk(FactRules.FK_LEFT_OBSERVED, why, now);
        mApproach.noteFar();
        startLockFlow(now, why);
    }

    private void startLockFlow(long now, String why) {
        if (LeftRules.lockFlowBusy(mLockFlowActive, mLockQueryPurpose, mLockCmdPending, mLockRetryAt)) {
            // v0.21.6 F2c: silent drop of a duplicate LEFT while a lock flow is busy -> must be visible.
            GuardLog.w("startLockFlow dropped (" + why + "): lock flow already busy (active=" + mLockFlowActive
                    + " purpose=" + mLockQueryPurpose + " pending=" + mLockCmdPending
                    + " retryAt>0=" + (mLockRetryAt > 0) + ")");
            return;
        }
        mLockFlowFromLeft = true;
        if (mAuthOk && !mLinkLost) {
            mLockAttempts = 0;
            mLockFailReason = null;
            mLockFlowActive = true;
            mLockQueryPurpose = 1;
            mLockQueryAt = now;
            GuardLog.i("LEFT_CONFIRMED (" + why + ") -> LOCKSTATE pre-check (state=" + ST_NAMES[mState] + ")");
            sendCmd("LOCKSTATE");
            return;
        }
        // LEFT observed without a live link: try to regain a session to send 9002 (relink queue + fallback alert)
        GuardLog.w("LEFT_CONFIRMED (" + why + ") without live link -> lock pending, relink attempt");
        if (mState != ST_WATCH_LEFT) {
            mState = ST_WATCH_LEFT;
            mWatchStartedAt = now;
        }
        mLinkLost = true;
        // v0.21.6 F2a: stamp the loss time — with mLinkLostAt==0, tickLeftByDisconnect (<=0 early return)
        // AND a later real onLinkLost (mLinkLost==true early return) are both dead forever once the
        // flow is cancelled back to IN_USE (2715 branch does not clear mLinkLost) -> chain (a) dies.
        mLinkLostAt = now;
        mLinkLostWeakBefore = (mWeakStreak >= 1)
                || (mLastLinkRssi > -127 && mLastLinkRssi <= mTh.lockFire);
        mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        mRelinkAttempts = 0;
        mRelinkBatches = 0;
        if (mEnabled && !mScan.isPiScanning()) startPiScan();
        mLastPiRawAt = now;   // v0.21.6 F2a: absence gap starts here (mirrors onLinkLost)
        mGapLogged = false;
        persistRuntime(now);
    }

    /** (b) weak + same-link drop + motion + dwell + quiet; never uses power state. */
    private void maybeLeftByWeak(long now) {
        if (mFk != FactRules.FK_IN_USE) return;
        if (!mAuthOk || mLinkLost) return;
        long quietUntil = LeftRules.quietUntil(mLastUnlockAckAt, mAuthOkAt);
        long ackRef = mLastUnlockAckAt > 0 ? mLastUnlockAckAt : mAuthOkAt;
        boolean stepsAfterAck = LeftRules.stepsMotionAfterAck(mLastStepsMotionAt, ackRef, now);
        // v0.21.3 (B, DEBT-1 closed): absolute line only (3 frames <= LOCK_FIRE & med <= LOCK_FIRE) + dwell
        // + quiet + steps-after-ack; the relative baseline/drop line was removed (DEBT-1 closed).
        if (LeftRules.weakLeftAllowed(mWeakStreak, linkMed(), mWeakSinceAt,
                now, stepsAfterAck, quietUntil, mTh)) {
            onLeftEvidence(now, "weak+steps-after-ack (med=" + linkMed() + " weak=" + mWeakStreak
                    + " stepsAge=" + ((now - mLastStepsMotionAt) / 1000) + "s dwell="
                    + ((now - mWeakSinceAt) / 1000) + "s quietUntilPassed)");
        }
    }

    private boolean motionStepsFresh(long now) {
        return mLastStepsMotionAt > 0 && now - mLastStepsMotionAt <= CdmRules.MOTION_GATE_MS;
    }

    /**
     * (a) IN_USE link lost with reconnect grace (review 03:45):
     *   - relink success (onAuthOk) cancels LEFT and keeps IN_USE (no noteFar);
     *   - grace 15 s (30 s after engine restart); after grace: pre-loss weak trend OR steps-motion
     *     (sig-motion from a driving car must NOT count as leaving); speed>2 veto when available;
     *   - restart never uses (c); absence fallback is non-restart and >= 5 min.
     */
    private void maybeLeftByLinkLost(long now, String why) {
        if (mFk != FactRules.FK_IN_USE) return;
        if (!mLinkLost) return;
        long grace = mLinkLostFromRestart ? LeftRules.RESTART_GRACE_MS : LeftRules.DISCONNECT_GRACE_MS;
        long lostFor = mLinkLostAt > 0 ? now - mLinkLostAt : 0L;
        long quietUntil = LeftRules.quietUntil(mLastUnlockAckAt, mAuthOkAt);
        if (LeftRules.disconnectLeft(true, false, lostFor, grace, CdmRules.motionFresh(mLastMotionAt, now),
                motionStepsFresh(now), mLinkLostWeakBefore, mCar.speedVeto(now, Thresholds.LOCK_FRESH_MS),
                quietUntil, now)) {
            onLeftEvidence(now, "link lost grace " + (grace / 1000) + "s expired + "
                    + (mLinkLostWeakBefore ? "pre-loss weak" : "steps motion")
                    + (mLinkLostFromRestart ? " [restart]" : "") + " (" + why + ")");
        } else if (why != null && !"tick".equals(why)) {
            GuardLog.i("link lost (" + why + ") while IN_USE: grace " + (lostFor / 1000) + "s/" + (grace / 1000)
                    + "s, relink... weakBefore=" + mLinkLostWeakBefore + " stepsMotion=" + motionStepsFresh(now)
                    + (mLinkLostFromRestart ? " [restart: (c) disabled]" : ""));
        }
    }

    /** Tick helper: evaluate disconnect grace once it expires (silent while waiting / when not met). */
    private void tickLeftByDisconnect(long now) {
        if (mFk != FactRules.FK_IN_USE || !mLinkLost || mLinkLostAt <= 0) return;
        long grace = mLinkLostFromRestart ? LeftRules.RESTART_GRACE_MS : LeftRules.DISCONNECT_GRACE_MS;
        if (now - mLinkLostAt >= grace) maybeLeftByLinkLost(now, "tick");
    }

    /** R-4: evaluate a due IN_USE disconnect grace from event paths (HELLO/CONN_REQ/relink tick). */
    private void evaluateLeftGraceOnEvent(long now, String src) {
        if (mFk == FactRules.FK_IN_USE && mLinkLost) maybeLeftByLinkLost(now, src);
    }

    private boolean freshLockSnapshot(long now) {
        return mLastLockAt > 0 && now - mLastLockAt <= Thresholds.LOCK_FRESH_MS
                && mLastLockAt >= mAuthOkAt - 250L;
    }

    private void enterInUseFromLock1(long now, String why) {
        boolean wasInUse = (mFk == FactRules.FK_IN_USE);
        GuardLog.i((wasInUse ? "already IN_USE (lock=1)" : "already unlocked (lock=1) -> IN_USE, no 9001") + " (" + why + ")");
        mNearIssuedUnlock = false;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        if (!wasInUse) setFk(FactRules.FK_IN_USE, why, now);
        if (mState != ST_WATCH_LEFT) enterWatchLeft(now, why);
    }

    private void maybeWarnLockLeftUnreachable(long now) {
        if (mFk != FactRules.FK_LEFT_OBSERVED || !mLockPendingAfterLeft) return;
        if (mAuthOk && !mLinkLost) return;
        if (mLastLeftAt <= 0 || now - mLastLeftAt < LeftRules.RELINK_ALERT_DELAY_MS) return;
        if (mLeftAlertAt > 0 && mLeftAlertAt >= mLastLeftAt) return; // once per LEFT event (cooldown until next cycle)
        mLeftAlertAt = now;
        GuardLog.w("LEFT pending lock but no live link after " + ((now - mLastLeftAt) / 1000)
                + "s -> alert: possible unlocked");
        setLeftUnconfirmedTrace(); // v0.21.4: persistent first-screen trace until next successful lock/unlock
        LockAlert.notifyUnconfirmed(mCtx, AlertRules.TEXT_UNREACHABLE);
    }

    /** v0.21.4: persistent first-screen trace "上次离开未确认上锁（时间）" (prefs left_unconfirmed_wall). */
    private void setLeftUnconfirmedTrace() {
        mLeftUnconfirmedWall = System.currentTimeMillis();
        mSp.edit().putLong("left_unconfirmed_wall", mLeftUnconfirmedWall).apply();
        GuardLog.i("left-unconfirmed trace set (first-screen until next successful lock/unlock)");
    }

    private void clearLeftUnconfirmedTrace() {
        if (mLeftUnconfirmedWall == 0L) return;
        mLeftUnconfirmedWall = 0L;
        mSp.edit().remove("left_unconfirmed_wall").apply();
        GuardLog.i("left-unconfirmed trace cleared");
    }

    /** v0.21.4: wall-clock time of the last unconfirmed/blocked left-lock alert; 0 = none. */
    public long leftUnconfirmedWall() {
        return mLeftUnconfirmedWall;
    }

    /** v0.21.4: clear the notification and the first-screen trace together (next successful lock/unlock). */
    private void clearAlertAndTrace() {
        LockAlert.clear(mCtx);
        clearLeftUnconfirmedTrace();
    }

    /** v0.21.0 D2/decision A: release after lock = stop monitoring + unbind, NEVER send DISCONNECT. */
    private void releaseLinkNoDisconnect(String why) {
        if (mSessAlive || mAuthOk) {
            GuardLog.i("release link (" + why + "): RSSI_STOP only, NO DISCONNECT (v0.21.0 decision A)");
            sendCmd("RSSI_STOP");
        } else {
            GuardLog.i("release link (" + why + "): no session/auth, nothing sent");
        }
        scheduleBydUnbind(800L, why);
    }

    private void maybePostLockWarnings(long now, int doorStates, boolean triggeredByLockEvent) {
        boolean door = LockRules.doorOpenWarning(doorStates);
        if (door && (mDoorWarnedForLock || triggeredByLockEvent)) door = false;
        boolean powered = mCar.hasAny() && mCar.fresh(now, 8000L) && mCar.powerWarning();
        if (powered && mPowerWarnedForLock) powered = false;
        if (!door && !powered) return;
        if (door) mDoorWarnedForLock = true;
        if (powered) mPowerWarnedForLock = true;
        GuardLog.w("LOCK warnings: doorOpen=" + door + " (doorStates=" + doorStates + ")"
                + " stillPowered=" + powered + " " + mCar.summary());
        LockAlert.notifyLockedWarnings(mCtx, door ? doorStates : 0, powered);
    }

    // ---------------- ArmGate callbacks ----------------

    private void onArmMotion(String why) {
        long now = SystemClock.elapsedRealtime();
        mMotionActive = true;
        mLastMotionAt = now; // motion freshness only (trigger gate / left evidence), never a fact by itself
        if (why != null && why.startsWith("steps")) mLastStepsMotionAt = now;
        // v0.21.0 review 03:45 (三.1): motion no longer clears CDM pause/failCount (home white-launch mitigation);
        // a paused CDM flow only gets a single probe >=3 min after last attempt (see CdmRules.pausedProbeDue).
        GuardLog.i("ArmGate motion (" + why + ")");
        if (!mEnabled) return;
        if (mFk == FactRules.FK_IN_USE) {
            if (mLinkLost) maybeLeftByLinkLost(now, "motion after link lost");
            else maybeLeftByWeak(now);
        }
        // v0.21.6 F2b: motion wakes the exhausted relink terminal state for exactly one fresh batch.
        if (mState == ST_WATCH_LEFT && mLinkLost && mRelinkNextAt == 0
                && LeftRules.relinkWakeOnMotion(LeftRules.relinkTerminalReached(mRelinkBatches))) {
            mRelinkBatches = 0;
            mRelinkAttempts = 0;
            mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
            GuardLog.i("motion wakes exhausted WATCH_LEFT -> fresh relink batch (scan on)");
            if (mEnabled && !mScan.isPiScanning()) startPiScan();
        }
        if (mState == ST_IDLE) {
            if (mFk == FactRules.FK_IN_USE) {
                GuardLog.i("IN_USE: motion does not re-arm/scan (fact does not expire)");
            } else if (!bootReady()) {
                GuardLog.w("motion but boot gate not ready");
                return;
            } else {
                mState = ST_ARMED;
                persistRuntime(now); // v0.7.9: keep guard.xml rt_state in sync with IDLE->ARMED (motion)
                GuardLog.i("-> ARMED (motion) fk=" + FactRules.name(mFk));
                startPiScan();
            }
        } else if (mState == ST_ARMED || mState == ST_COOLDOWN) {
            if (mFk != FactRules.FK_IN_USE) {
                if (!mScan.isPiScanning()) startPiScan();
            }
        } else {
            GuardLog.i("session active, disarm deferred");
        }
        maybeScanRecovery(now);
        maybeCdmMotionCatchUp(now);
        maybeCdmStaleMotionTrigger(now);
        updateStatus(now);
    }

    /**
     * v0.18.0: motion just became fresh while a recent appeared was ignored for lack of motion
     * (06:27:50 appeared ignored -> 06:27:52 steps+10 -> next appeared 40 s later = 30 s delay).
     * Trigger immediately using the recent appeared (TTL 120 s, after last suppress window).
     */
    private void maybeCdmMotionCatchUp(long now) {
        if (!canApproach()) return;
        boolean probeDue = CdmRules.pausedProbeDue(mCdmPaused, mCdmLastAttemptAt, mCdmNextTryAt, now);
        boolean pausedEff = mCdmPaused && !probeDue;
        if (!CdmRules.motionCatchUpDue(mEnabled, bootReady(), btOn(), CdmRules.macUsable(mAutoMac),
                screenInteractive(), mAuthOk, mState == ST_ARMED, pausedEff, now, mCdmLastTriggerAt,
                mCdmNextTryAt, mCdmSuppressUntil, mCdmLastAppearedAt)) return;
        GuardLog.i("CDM motion catch-up: last appeared " + ((now - mCdmLastAppearedAt) / 1000)
                + "s ago + motion fresh -> trigger now (no wait for next appeared)"
                + (mCdmPaused ? " [paused single probe >=3min]" : ""));
        cdmTriggerNear(now, mCdmPaused ? "paused motion probe" : "motion catch-up");
    }

    /**
     * v0.21.0 06:25 fix (secondary): CDM still "present" but last appeared older than PRESENT_TTL_MS
     * (06:25:46 appeared -> 06:28:56 disappeared, no re-appeared for >3 min). After release + backoff,
     * a fresh motion at the door retriggers once (cooldown 90 s).
     */
    private void maybeCdmStaleMotionTrigger(long now) {
        if (!canApproach()) return;
        boolean probeDue = CdmRules.pausedProbeDue(mCdmPaused, mCdmLastAttemptAt, mCdmNextTryAt, now);
        boolean pausedEff = mCdmPaused && !probeDue;
        if (!CdmRules.staleMotionTriggerDue(mEnabled, bootReady(), btOn(), CdmRules.macUsable(mAutoMac),
                screenInteractive(), mAuthOk, mState == ST_ARMED, pausedEff, mCdmPresent, canApproach(),
                mCdmLastAppearedAt, mLastMotionAt, mCdmLastTriggerAt, mCdmNextTryAt, mCdmSuppressUntil,
                mCdmStaleRetrigAt, now)) return;
        mCdmStaleRetrigAt = now;
        GuardLog.i("CDM stale presence (appeared " + ((now - mCdmLastAppearedAt) / 1000)
                + "s ago, still present) + motion fresh -> retrigger once (cooldown "
                + (CdmRules.STALE_PRESENT_RETRIG_COOLDOWN_MS / 1000) + "s)");
        cdmTriggerNear(now, "stale present + motion");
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
        if (mFk == FactRules.FK_IN_USE) {
            GuardLog.i("IN_USE: still does not change fact/state (no timeout)");
            return;
        }
        if (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT) {
            GuardLog.i("session active, disarm deferred");
            return;
        }
        stopPiScan();
        if (mState != ST_IDLE) {
            mState = ST_IDLE;
            clearIdleResidue();
            persistRuntime(now); // v0.7.9: persist IDLE (reviewer 02:25: rt_state stayed ARMED after ArmGate still)
            GuardLog.i("-> IDLE (still; runtime residue cleared, FK=" + FactRules.name(mFk) + " unchanged)");
        }
        updateStatus(now);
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
            // P2 (reviewer 06:20): IDLE + not IN_USE (no session wanted) -> info only (residual HB churn)
            boolean idleNoise = (mState == ST_IDLE && mFk != FactRules.FK_IN_USE);
            String msg = "SESSION LOST (no HELLO/HB for " + (now - mLastSessAt) + "ms)"
                    + (hadAuth ? " -> mAuthOk=false" : "") + (idleNoise ? " (idle, info only)" : "");
            if (idleNoise) GuardLog.i(msg); else GuardLog.w(msg);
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
            } else if (canApproach() && CdmRules.retryDue(true, mEnabled, screenInteractive(), CdmRules.macUsable(mAutoMac),
                    mState == ST_ARMED,
                    mCdmPaused && !CdmRules.pausedProbeDue(mCdmPaused, mCdmLastAttemptAt, mCdmNextTryAt, now),
                    now, mCdmNextTryAt, mCdmLastAppearedAt, mLastMotionAt)) {
                mCdmPendingAt = 0;
                cdmTriggerNear(now, mCdmPaused ? "paused pending probe" : "catch-up retry");
            }
        }
        // 2. keepalive PING in session states (keeps M's lastGuardCmdAt fresh -> HB 1 Hz)
        if ((mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_WATCH_LEFT)
                && now - mLastCmdAt >= Thresholds.PING_KEEPALIVE_MS) {
            sendCmd("PING");
        }
        // 3. PI no-sample gap (only while PI scanning and LINK not active). v0.21.0 D1/D3:
        //    - clears the window only; NOT LEFT by itself; NO silence re-arm (v0.20 backdoor removed);
        //    - (c) absence + motion counts as LEFT only with presence memory (FK IN_USE).
        boolean linkActive = (mState == ST_WATCH_LEFT && !mLinkLost);
        if (mScan.isPiScanning() && !linkActive) {
            long ref = Math.max(mScanStartedAt, mLastPiRawAt);
            if (mLastPiRawAt == 0) ref = mScanStartedAt;
            long gap = now - ref;
            if (gap >= Thresholds.PI_NO_SAMPLE_GAP) {
                if (!mGapLogged) {
                    mGapLogged = true;
                    mPiGate.clear();
                    mPiWeakStreak = 0;
                    GuardLog.w("PI_NO_SAMPLE_GAP " + (gap / 1000)
                            + "s: clear window only (not LEFT by itself, no re-arm)");
                }
                // v0.21.6 F1: the one-shot log gate must NOT also gate the absence evaluation —
                // stood-up-later motion at gap 7min used to be invisible (mGapLogged already true).
                if (LeftRules.absenceEvalDue(gap)
                        && LeftRules.absenceLeft(mFk == FactRules.FK_IN_USE, mAuthOk && !mLinkLost,
                        gap, motionStepsFresh(now), mFk == FactRules.FK_IN_USE, mLinkLostFromRestart)) {
                    onLeftEvidence(now, "absence " + (gap / 1000) + "s + steps motion (presence memory, no link, >=5min)");
                }
            }
            // v0.21.0 03:22 A: ARMED + no link/session + 60-120 s zero PI samples -> IDLE (power saving only;
            // fact state and approach eligibility are untouched; motion wakes ARMED again).
            if (PowerRules.armedScanIdle(mState == ST_ARMED, linkActive, mSessAlive,
                    mScan.isPiScanning(), gap)) {
                GuardLog.i("ARMED scan idle: no PI sample for " + (gap / 1000) + "s -> stop scan -> IDLE "
                        + "(power saving only; FK=" + FactRules.name(mFk) + " unchanged; motion wakes)");
                stopPiScan();
                clearIdleResidue();
                mState = ST_IDLE;
                syncArmed();
                persistRuntime(now);
                updateStatus(now);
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
            if (mLockFlowActive) {
                sendLockCmd(now); // v0.19.0: only attempt 2 (never more than LOCK_MAX_ATTEMPTS)
            } else {
                GuardLog.w("LOCK retry dropped (flow inactive, state=" + ST_NAMES[mState] + ")");
                mLockFlowActive = false;
            }
        }
        // 8. WATCH_LEFT (v0.21.0: IN_USE guard; no 3-min timeout)
        if (mState == ST_WATCH_LEFT) tickWatch(now);
        tickLeftByDisconnect(now);
        maybeWarnLockLeftUnreachable(now);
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
            // R-5 (user 06:05): no pre-gate - always try the su path; RootShell caches failure (0 wait afterwards).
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
                            if (RootRules.pidofRootUnavailable(code)) {
                                // R-5 unified no-root tail: info only, state=NO hint, no lastError, cached by RootShell
                                // (code 1 with empty output is pidof's normal "not running" answer, not no-root)
                                noteRootUnavailable(code, "pidof");
                                GuardLog.i("root=false (auto): pidof unavailable at " + (Thresholds.SESSION_WAIT_MS / 1000)
                                        + "s (code=" + code + ") -> no session (no-root tail; keep BYD app in background)");
                                scheduleBydUnbind(800L, "no session (no root)");
                                if (mCdmNear) {
                                    cdmFailureExit(t, "no session (no root)");
                                } else {
                                    enterBackoff(t, "no session (no root)");
                                    resetNearFlow();
                                    mState = ST_ARMED;
                                    persistRuntime(t);
                                }
                                updateStatus(t);
                                return;
                            }
                            boolean alive = out != null && out.trim().length() > 0;
                            if (alive) {
                                mLastError = "模块未加载（App 在跑但无 HELLO）";
                                GuardLog.w("no session at " + (Thresholds.SESSION_WAIT_MS / 1000)
                                        + "s: pidof alive -> 模块未加载 -> "
                                        + (mCdmNear ? "CDM failure backoff" : "COOLDOWN 60s"));
                                scheduleBydUnbind(800L, "no session (module not loaded)");
                                if (mCdmNear) {
                                    cdmFailureExit(t, "no session (module not loaded)");
                                } else {
                                    enterBackoff(t, "no session (module not loaded)");
                                    resetNearFlow();
                                    mState = ST_ARMED;
                                    persistRuntime(t);
                                }
                                updateStatus(t);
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
                                if (mCdmNear) {
                                    cdmFailureExit(t, "no session (2 rounds)");
                                } else {
                                    enterBackoff(t, "no session (2 rounds)");
                                    resetNearFlow();
                                    mState = ST_ARMED;
                                    persistRuntime(t);
                                }
                                updateStatus(t);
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
        if (mFk == FactRules.FK_IN_USE) return; // D2: IN_USE keeps its link; left evidence/lock decides release
        if (mState != ST_ARMED && mState != ST_NEAR && mState != ST_LAUNCHED) return;
        int rel = ConnectRules.authedRelease(mLastLinkAt, mAuthOkAt, now);
        if (rel == ConnectRules.REL_LINK_STALE) {
            long ref = Math.max(mLastLinkAt, mAuthOkAt);
            releaseAuthed(now, "link stale " + ((now - ref) / 1000) + "s");
            return;
        }
        if (mHoldDeadlineAt == 0) mHoldDeadlineAt = mAuthOkAt + ConnectRules.LAUNCHED_HOLD_MS;
        if (now >= mHoldDeadlineAt) {
            // v0.21.0 06:25 fix: if near samples were seen and only blocked by a stale/unknown snapshot
            // (or an unlock was just sent), do NOT release at 120 s — extend up to 2 x 60 s first.
            if (UnlockRules.holdExtendAllowed(now, mLastUnlockBlockedAt, mHoldExtendCount)) {
                mHoldExtendCount++;
                mHoldDeadlineAt = now + UnlockRules.HOLD_EXTEND_MS;
                GuardLog.i("LAUNCHED hold extended +" + (UnlockRules.HOLD_EXTEND_MS / 1000) + "s ("
                        + mHoldExtendCount + "/" + UnlockRules.HOLD_MAX_EXTENDS
                        + ") - near samples blocked by snapshot wait/unlock (snapshotAge="
                        + (mLastLockAt > 0 ? ((now - mLastLockAt) / 1000) + "s" : "-")
                        + ", lock=" + mLastKnownLock + ")");
            } else {
                releaseAuthed(now, "hold " + (ConnectRules.LAUNCHED_HOLD_MS / 1000) + "s without unlock");
            }
        }
    }

    /** v0.7.7/0.7.8: release an authed session that is no longer useful (link lost / never unlocked). */
    private void releaseAuthed(long now, String why) {
        boolean launched = (mState == ST_LAUNCHED);
        String tag = launched ? "LAUNCHED" : (ST_NAMES[mState] + " authed");
        String reason = launched ? ("launched " + why) : (ST_NAMES[mState].toLowerCase(Locale.US) + " " + why);
        GuardLog.w(tag + " release (" + why + ") -> release link w/o DISCONNECT + backoff (App untouched)");
        releaseLinkNoDisconnect(reason);
        enterBackoff(now, reason);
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
            // v0.21.0 D7: no defer/grace for official App requestConnect; gate decides when to send.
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
            // v0.21.5 RSSI monitor self-heal: official com.byd.ble.rssi.c can keep isMonitoring()=true while the
            // sampling loop is dead; one rate-limited kick asks the module to watchdog-restart it. Active linked
            // session only (WATCH_LEFT + alive + success); mLastRssiStartAskAt is shared with the HB rssiMon=false retry.
            if (now - ref > Thresholds.LINK_KICK_STALE_MS
                    && RssiWatchdog.kickDue(mState == ST_WATCH_LEFT, mLinkLost, mSessAlive, mSuccess,
                    now - ref, now - mLastRssiStartAskAt)) {
                mLastRssiStartAskAt = now;
                GuardLog.w("RSSI stale 5s while linked -> RSSI_START (kick)");
                sendCmd("RSSI_START");
            }
            if (now - ref > Thresholds.LINK_STALE_MS) {
                onLinkLost(now, "RSSI stale 10s");
            }
        } else {
            if (mRelinkNextAt > 0 && now >= mRelinkNextAt) relinkStep(now); // v0.21.6 F2b: 0 = terminal / quiet, wait for motion-CDM wake
        }
        // v0.21.0 D1: no 3-min watch timeout; IN_USE persists until real LEFT evidence and lock flow.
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
                GuardLog.v("PI " + src + " merge-cluster rssi=" + rssi + " med=" + mPiGate.median());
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
        GuardLog.v("PI " + src + " rssi=" + rssi + " med=" + mPiGate.median() + " n=" + mPiGate.size());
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
        if (mFk == FactRules.FK_IN_USE) {
            // v0.21.0 D1: IN_USE never re-arms from weak samples (old LEFT_PI re-arm removed).
            // PI weak x3 + motion without a live link is left evidence (D3); no-sample alone is not.
            if (!connected && isNew && mPiWeakStreak >= 3 && CdmRules.motionFresh(mLastMotionAt, now)) {
                onLeftEvidence(now, "PI weak x3 (med=" + med + ")+motion, no live link");
                return;
            }
            if (rssi >= mTh.pullAbs) logNearIgnored(now, rssi);
            return;
        }
        if (!canApproach()) {
            if (rssi >= mTh.pullAbs) logNearIgnored(now, rssi);
            return;
        }
        boolean broke = false;
        if (rssi >= mTh.breakStrong) broke = breakStrong(now, rssi, "PI");
        if (mState == ST_COOLDOWN) return; // only unlock-fail cooldown can remain here (not broken by design)
        if (mState == ST_WATCH_LEFT) return; // IN_USE handled above; other FK never uses WATCH_LEFT
        if (mState == ST_NEAR) {
            if (mAuthOk) return; // v0.7.4: session alive & authed (manual App connect): LINK near handles unlock; no CONNECT, no cancel
            if (!mConnectSent) {
                if (mSessAlive && mLastPiAt > 0 && now - mLastPiAt <= Thresholds.PI_FRESH_MS && rssi >= mTh.connectGate) {
                    evaluateConnectGate(now); // v0.7.5: single gate path (hooks READY wait / gate sample)
                } else if (isNew && mPiWeakStreak >= 3) {
                    cancelNear(now, "3 weak samples <= " + mTh.lockPrep);
                }
            }
            return;
        }
        if (mState == ST_LAUNCHED) {
            if (mAuthOk && mPiNearFallback && mApproach.isFarSeen() && mPiNearStreak >= 2 && med >= mTh.unlockFire
                    && mLastLinkAt > 0 && now - mLastLinkAt > Thresholds.LINK_STALE_MS) {
                GuardLog.i("PI_NEAR fallback: 2 samples >= " + mTh.unlockFire + " (med=" + med + "), LINK stale");
                onLinkNear(now, "pi_near");
            }
            return;
        }
        if (mState == ST_ARMED) {
            if (mAuthOk && mPiNearFallback && mApproach.isFarSeen() && mPiNearStreak >= 2 && med >= mTh.unlockFire
                    && mLastLinkAt > 0 && now - mLastLinkAt > Thresholds.LINK_STALE_MS) {
                GuardLog.i("PI_NEAR fallback: 2 samples >= " + mTh.unlockFire + " (med=" + med + "), LINK stale");
                onLinkNear(now, "pi_near");
                return;
            }
            if (!isNew) return;
            // v0.21.0 D4: approach trajectory (far -> >=2 samples >= CONNECT_GATE); no single-sample confirm/escape.
            int act = mApproach.onPiSample(rssi, mTh);
            if (act == ApproachRules.ACT_BLOCKED_NO_FAR) {
                if (now - mLastNearIgnoredLogAt >= 5000L) {
                    mLastNearIgnoredLogAt = now;
                    GuardLog.i("PULL blocked: no far->near trajectory rssi=" + rssi
                            + " (single/steady strong samples ignored; D4)");
                }
                return;
            }
            if (act == ApproachRules.ACT_CANDIDATE) {
                GuardLog.i("PULL candidate rssi=" + rssi + " med=" + med + " far=" + mApproach.isFarSeen()
                        + " (needs >=" + ApproachRules.CONFIRM_SAMPLES + " samples >= GATE " + mTh.connectGate + ")");
                return;
            }
            if (act == ApproachRules.ACT_CONFIRM) {
                GuardLog.i("PULL confirm (approach trajectory) rssi=" + rssi + " med=" + med
                        + " far=" + mApproach.isFarSeen() + " streak=" + mApproach.strongStreak()
                        + " >=GATE " + mTh.connectGate + (broke ? " (cleared backoff)" : ""));
                if (mSessAlive) {
                    GuardLog.i("PULL session alive rssi=" + rssi + " (no launch)");
                    enterNear(now, rssi, false);
                } else if (now - mLastAmStartAt >= Thresholds.APPROACH_RELAUNCH_GAP_MS) {
                    enterNear(now, rssi, true);
                } else {
                    GuardLog.i("PULL deferred: relaunch gap (" + ((now - mLastAmStartAt) / 1000) + "s < "
                            + (Thresholds.APPROACH_RELAUNCH_GAP_MS / 1000) + "s)");
                }
            }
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
        mWeakSinceAt = 0;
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
        GuardLog.v("RSSI " + rssi + " med=" + med + " avg=" + avg + " st=" + state + " n=" + n);
        mApproach.onLinkSample(rssi, mTh);
        if (rssi >= mTh.nearFast) mFastStreak++;
        else if (rssi < mTh.nearFast - Thresholds.HYST_DB) mFastStreak = 0;
        if (rssi >= mTh.unlockFire) mNormalStreak++;
        else if (rssi < mTh.unlockFire - Thresholds.HYST_DB) mNormalStreak = 0;
        if (rssi <= mTh.lockFire) {
            mWeakStreak++;
            if (mWeakStreak == 1) mWeakSinceAt = now;
        } else {
            mWeakStreak = 0;
            mWeakSinceAt = 0;
        }

        // v0.7.4: LINK strong-signal break (docs/14 s4.3/s4.6). It only clears backoff/cooldown;
        // v0.21.0 D4: a single strong sample never triggers unlock (ApproachRules needs far + multi-frame).
        if (mUnlockArmed && rssi >= mTh.breakStrong
                && (mState == ST_COOLDOWN || mBackoffLevel > 0 || now < mBackoffUntil)) {
            breakStrong(now, rssi, "LINK");
        }
        if (mAuthOk && (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_ARMED)) {
            boolean fast = mFastStreak >= 2 && med >= mTh.nearFast;
            boolean normal = mNormalStreak >= 3 && med >= mTh.unlockFire;
            if (fast || normal) onLinkNear(now, fast ? "fast" : "normal");
        }
        // v0.21.0 D3: leave evidence (b) evaluated on every LINK sample while IN_USE (any state with auth).
        if (mFk == FactRules.FK_IN_USE) maybeLeftByWeak(now);
    }

    private void onLinkNear(long now, String kind) {
        if (!mAuthOk) return;
        boolean fresh = freshLockSnapshot(now);
        boolean cooldown = now - mLastIssueAt < Thresholds.NEAR_COOLDOWN_MS;
        int act = UnlockRules.decide(canApproach(), mApproach.isFarSeen(), fresh, mLastKnownLock,
                mCar.speedVeto(now, Thresholds.LOCK_FRESH_MS), cooldown, mNearIssuedUnlock);
        if (act == UnlockRules.ACT_UNLOCK) {
            GuardLog.i("UNLOCK guard ok (" + kind + "): fk=" + FactRules.name(mFk) + " far=1 lock=2 snapshotAge="
                    + (now - mLastLockAt) + "ms speed=unknown/ok");
            sendUnlock(now, kind);
            return;
        }
        if (act == UnlockRules.ACT_ALREADY_UNLOCKED) {
            enterInUseFromLock1(now, "lock=1 fresh (" + kind + ")");
            return;
        }
        if (act == UnlockRules.ACT_VETO_NOT_APPROACH) {
            logNearIgnored(now, mLastLinkRssi);
            return;
        }
        if (act == UnlockRules.ACT_ALREADY_ISSUED) {
            return; // unlock already issued in this approach
        }
        if (UnlockRules.isSnapshotAction(act)) {
            // 06:25 blocking fix: snapshot stale (>10 s after AUTH) or lock unknown -> actively refresh via LOCKSTATE
            mLastUnlockBlockedAt = now;
            maybeQueryUnlockSnapshot(now, kind, act);
            if (now - mLastNearIgnoredLogAt >= 5000L) {
                mLastNearIgnoredLogAt = now;
                GuardLog.i("UNLOCK veto (" + kind + "): " + UnlockRules.reason(act) + " rssi=" + mLastLinkRssi
                        + " lock=" + mLastKnownLock + " snapshotAge="
                        + (mLastLockAt > 0 ? ((now - mLastLockAt) / 1000) + "s" : "-")
                        + " queries=" + mUnlockSnapQueryCount + "/" + UnlockRules.SNAP_QUERY_MAX
                        + " fk=" + FactRules.name(mFk));
            }
            return;
        }
        if (now - mLastNearIgnoredLogAt >= 5000L) {
            mLastNearIgnoredLogAt = now;
            GuardLog.i("UNLOCK veto (" + kind + "): " + UnlockRules.reason(act) + " rssi=" + mLastLinkRssi
                    + " lock=" + mLastKnownLock + " snapshotFresh=" + fresh + " fk=" + FactRules.name(mFk));
        }
    }

    /**
     * v0.21.0 06:25 blocking fix: rate-limited explicit LOCKSTATE refresh for unlock snapshot.
     * Independent of mLockQueryPurpose (lock-flow semantics untouched). Response arrives as LOCK event
     * -> onLockEvent updates mLastLockAt/mLastKnownLock -> onLinkNear re-evaluates (lock=2 unlock /
     * lock=1 IN_USE, no 9001). Capped at SNAP_QUERY_MAX per approach/session, 1.8 s interval.
     */
    private void maybeQueryUnlockSnapshot(long now, String kind, int act) {
        if (!UnlockRules.snapshotQueryAllowed(now, mUnlockSnapQueryAt, mUnlockSnapQueryCount)) {
            if (mUnlockSnapQueryCount >= UnlockRules.SNAP_QUERY_MAX
                    && now - mLastNearIgnoredLogAt >= 5000L) {
                mLastNearIgnoredLogAt = now;
                GuardLog.w("UNLOCK snapshot query cap reached (" + mUnlockSnapQueryCount + "/"
                        + UnlockRules.SNAP_QUERY_MAX + ") -> stop querying, wait for release ("
                        + UnlockRules.reason(act) + ")");
            }
            return;
        }
        mUnlockSnapQueryAt = now;
        mUnlockSnapQueryCount++;
        GuardLog.i("UNLOCK wait snapshot -> LOCKSTATE (" + mUnlockSnapQueryCount + "/"
                + UnlockRules.SNAP_QUERY_MAX + ") kind=" + kind + " reason=" + UnlockRules.reason(act)
                + " lock=" + mLastKnownLock + " snapshotAge="
                + (mLastLockAt > 0 ? ((now - mLastLockAt) / 1000) + "s" : "-"));
        sendCmd("LOCKSTATE");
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
        mNearIssuedUnlock = false;
        mNearStartedAt = 0;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mUnlockSnapQueryAt = 0;
        mUnlockSnapQueryCount = 0;
        mLastUnlockBlockedAt = 0;
        mHoldDeadlineAt = 0;
        mHoldExtendCount = 0;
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
        // v0.21.0 D7: official App requestConnect no longer defers G CONNECT (user: 不让路);
        // only one in-flight CONNECT is kept by mConnectSent itself.
        sendConnect(now, mCdmNear ? "cdm direct" : ("gate rssi=" + mLastPiRssi));
    }

    private void gateTimeout(long now) {
        if (mCdmNear) {
            GuardLog.w("CDM gate timeout " + (Thresholds.CONNECT_WAIT_MS / 1000)
                    + "s (no CONNECT after session ready) -> release link (no DISCONNECT) + CDM failure backoff (App untouched)");
            releaseLinkNoDisconnect("cdm gate timeout");
            cdmFailureExit(now, "gate timeout");
            return;
        }
        GuardLog.w("CONNECT gate timeout 60s (no sample >= " + mTh.connectGate
                + ") -> release link (no DISCONNECT) + backoff (App untouched)");
        releaseLinkNoDisconnect("gate timeout");
        enterBackoff(now, "gate timeout");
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
        if (mState == ST_WATCH_LEFT) mConnectAttempts = 1; // R-3: relink is one attempt at a time (was attempt=13 max=3)
        else mConnectAttempts++;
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
            GuardLog.w("CONNECT failed (" + reason + ") [CDM flow] -> release + CDM failure backoff (no DISCONNECT; App untouched)");
            scheduleBydUnbind(800L, "connect fail");
            cdmFailureExit(now, "connect fail " + reason);
            return;
        }
        // v0.21.0 D7: connect failure backoff only throttles relaunch; it must NOT block unlock/approach
        // (v0.20 entered a 30 s COOLDOWN here and blocked the door-side unlock after weak-signal 302).
        GuardLog.w("CONNECT failed (" + reason + ") -> backoff only, non-blocking approach (no DISCONNECT; D7)");
        scheduleBydUnbind(800L, "connect fail");
        enterBackoff(now, "connect fail " + reason);
        resetNearFlow();
        mState = ST_ARMED;
        mAuthOk = false;
        persistRuntime(now);
        updateStatus(now);
    }

    private void cancelNear(long now, String why) {
        GuardLog.w("NEAR cancel (" + why + ") -> release link (no DISCONNECT) + backoff (App untouched)");
        releaseLinkNoDisconnect("near cancel");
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
        // v0.21.0 06:25: new session -> fresh snapshot-query budget + hold deadline (extendable if snapshot-blocked)
        mUnlockSnapQueryAt = 0;
        mUnlockSnapQueryCount = 0;
        mLastUnlockBlockedAt = 0;
        mHoldDeadlineAt = now + ConnectRules.LAUNCHED_HOLD_MS;
        mHoldExtendCount = 0;
        mWeakSinceAt = 0;
        GuardLog.i("AUTH_OK -> RSSI_START (session reset; fk=" + FactRules.name(mFk) + ")");
        sendCmd("RSSI_START");
        mLastRssiStartAskAt = now;
        mLastLinkAt = now;
        mLinkStaleLogged = false;
        boolean relinkOk = (mFk == FactRules.FK_IN_USE && (mLinkLost || mLinkLostFromRestart));
        mH.removeCallbacks(mLeftGraceCheck);
        mLinkLostAt = 0;
        mLinkLostWeakBefore = false;
        mLinkLostFromRestart = false;
        clearLinkWin();
        if (relinkOk) {
            GuardLog.i("IN_USE relink ok (AUTH_OK) -> cancel LEFT grace, stay IN_USE (no noteFar, no 9001)");
        }
        if (mFk == FactRules.FK_IN_USE && (mState == ST_NEAR || mState == ST_LAUNCHED)) {
            enterWatchLeft(now, "auth while IN_USE -> guard (no unlock)");
        }
        if (mCdmNear && (mBackoffLevel > 0 || mBackoffUntil > 0)) {
            // review 03:45: CDM failCount/paused are cleared only by unlock ack or real LEFT (not AUTH_OK)
            mBackoffLevel = 0;
            mBackoffUntil = 0;
            persistRuntime(now);
            GuardLog.i("CDM flow success (AUTH_OK) -> global backoff reset (failCount/paused kept until unlock ack/LEFT)");
        }
        if (mState == ST_WATCH_LEFT) {
            if (mLinkLost) {
                GuardLog.i("WATCH_LEFT relinked (AUTH_OK)");
                mLinkLost = false;
                mRelinkAttempts = 0;
                mRelinkBatches = 0; // v0.21.6 F2b: next loss starts a fresh batch budget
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
        mRelinkBatches = 0; // v0.21.6 F2b: fresh watch = fresh batch budget
        mRelinkNextAt = 0;
        mFastStreak = 0;
        mNormalStreak = 0;
        mWeakStreak = 0;
        mWeakSinceAt = 0;
        if (mLastLinkAt == 0) mLastLinkAt = now;
        GuardLog.i("-> WATCH_LEFT (" + why + ") = IN_USE guard: link kept, PI scan paused, NO timeout");
        stopPiScan();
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
        mLinkLostAt = now;
        mLinkLostWeakBefore = (mWeakStreak >= 1)
                || (mLastLinkRssi > -127 && mLastLinkRssi <= mTh.lockFire);
        mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        mRelinkAttempts = 0;
        mRelinkBatches = 0; // v0.21.6 F2b: fresh loss event = fresh batch budget
        clearPiWindow();
        clearLinkWin();
        if (mFk != FactRules.FK_IN_USE) {
            mApproach.noteFar(); // absence is a far observation for UNKNOWN/LEFT (D4 trajectory)
        }
        mLastPiRawAt = now;
        mGapLogged = false;
        long grace = mLinkLostFromRestart ? LeftRules.RESTART_GRACE_MS : LeftRules.DISCONNECT_GRACE_MS;
        GuardLog.w("WATCH_LEFT link lost (" + why + ") -> PI scan on, relink queue, LEFT grace "
                + (grace / 1000) + "s (no G disconnect, no noteFar in IN_USE); weakBefore=" + mLinkLostWeakBefore
                + (mLinkLostFromRestart ? " [restart]" : ""));
        startPiScan();
        mLastPiRawAt = now;
        mScanStartedAt = now;
        // R-4: schedule the grace deadline explicitly (tick is 1 s but may be deferred while sleeping)
        mH.removeCallbacks(mLeftGraceCheck);
        if (mFk == FactRules.FK_IN_USE) mH.postDelayed(mLeftGraceCheck, grace + 50L);
        // Do NOT judge LEFT here: wait for relink grace (relink success cancels it in onAuthOk).
    }

    private void relinkStep(long now) {
        evaluateLeftGraceOnEvent(now, "relink tick");
        boolean sent = false;
        if (!mSessAlive) {
            if (now - mLastAmStartAt >= 10000L) {
                // P4: count only when doAmStart actually issued a bind/fallback (not boot-gate/already-bound early return)
                sent = doAmStart(now, "relink");
            }
        } else if (!mConnectSent || now - mConnectProgressAt > ConnectRules.waitWindowMs(mChanReady)) {
            // v0.7.5: event-driven - do not resend CONNECT while one is in flight and making progress
            sendConnect(now, "relink");
            sent = true;
        }
        // R-3: count REAL sends only (am-start throttle / in-flight CONNECT waits no longer burn the batch)
        if (sent) mRelinkAttempts++;
        if (mRelinkAttempts >= Thresholds.RELINK_MAX_ATTEMPTS) {
            mRelinkAttempts = 0;
            mRelinkBatches++;
            if (LeftRules.relinkTerminalReached(mRelinkBatches)) {
                // v0.21.6 F2b: power rule — WATCH_LEFT without a link MUST terminate:
                // alert (if a lock is still pending) + scan off + relink idle (mRelinkNextAt=0).
                // Motion / CDM appeared wakes exactly one fresh batch (onArmMotion / enterWatchLeft reset).
                mRelinkNextAt = 0;
                stopPiScan();
                GuardLog.w("relink exhausted (" + mRelinkBatches + " batches) -> alert + scan off"
                        + " (motion/CDM wakes one fresh batch)");
                if (mFk == FactRules.FK_LEFT_OBSERVED) maybeWarnLockLeftUnreachable(now);
            } else {
                mRelinkNextAt = now + Thresholds.RELINK_GIVEUP_COOLDOWN_MS;
                GuardLog.i("relink batch done (" + Thresholds.RELINK_MAX_ATTEMPTS + " real sends) -> "
                        + (Thresholds.RELINK_GIVEUP_COOLDOWN_MS / 1000) + "s cooldown");
            }
        } else {
            mRelinkNextAt = now + Thresholds.RELINK_RETRY_MS;
        }
    }

    /** v0.21.0 D1: disabled. 3-min timeout must not wipe IN_USE (kept only as a log marker if ever called). */
    private void watchTimeout(long now) {
        GuardLog.i("watchTimeout disabled in v0.21.0 (IN_USE persists; use real LEFT evidence)");
    }

    private void onLeftConfirmed(long now, String why) {
        onLeftEvidence(now, why);
    }

    private void resolvePrelockQuery(int lock, long now, String why) {
        if (mLockQueryPurpose != 1) return;
        mLockQueryPurpose = 0;
        GuardLog.i("pre-lock LOCKSTATE -> lock=" + lock + " (" + why + ")");
        if (lock == 2) {
            GuardLog.i("auto_relock: lock already 2 -> skip 9002");
            onLockFlowLocked(now, "auto_relock (precheck lock=2)", -1);
            return;
        }
        sendLockCmd(now);
    }

    private void sendLockCmd(long now) {
        if (!LeftRules.leftLockSpeedAllowed(mLockFlowFromLeft, mCar.speedVeto(now, Thresholds.LOCK_FRESH_MS))) {
            // v0.21.3 (B): our own speed gate (NOT the MOD package, which has no speed gate):
            // speed > 2 km/h (fresh snapshot) -> skip the LEFT-flow 9002 only.
            // FK stays LEFT_OBSERVED, mLockPendingAfterLeft stays true (pending/alert path kept); unknown speed passes.
            mLockQueryPurpose = 0;
            mLockCmdPending = false;
            mLockRetryAt = 0;
            mLockFlowActive = false;
            mLockAttempts = 0;
            mLockFailReason = null;
            mLockFlowFromLeft = false;
            GuardLog.w("LEFT lock veto (speed>2 km/h, fresh car snapshot): skip 9002; FK stays "
                    + FactRules.name(mFk) + ", lock pending kept " + mCar.summary());
            persistRuntime(now);
            updateStatus(now);
            return;
        }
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

    /** Common "locked confirmed" path for LEFT lock flow vs manual button flow (v0.21.0 D5/D6). */
    private void onLockFlowLocked(long now, String why, int doorStates) {
        boolean fromLeft = mLockFlowFromLeft;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockQueryPurpose = 0;
        mLeftLockRetryPending = false;
        mLeftLockRetryUsed = false;
        mLeftLockRetryAt = 0;
        clearAlertAndTrace();
        mLastLockOkAt = now;
        mDoorWarnedForLock = false;
        mPowerWarnedForLock = false;
        if (fromLeft) {
            finishLeft(now, why, true);
            mLockPendingAfterLeft = false;
            maybePostLockWarnings(now, doorStates, false);
        } else {
            finishManualLockOk(now, why);
            maybePostLockWarnings(now, doorStates, false);
        }
    }

    private void finishManualLockOk(long now, String why) {
        mLockQueryPurpose = 0;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockFlowActive = false;
        mLockAttempts = 0;
        mLockFailReason = null;
        mLockFlowFromLeft = false;
        mDoorWarnedForLock = false;
        mPowerWarnedForLock = false;
        if (mFk == FactRules.FK_IN_USE) {
            GuardLog.i("MANUAL LOCK ok (" + why + ") -> stay IN_USE, link kept");
            persistRuntime(now);
        } else {
            // review 03:45 (二.6): manual button lock is NOT "left" -> FK unchanged, trajectory reset (farSeen=false);
            // an unlock afterwards requires a fresh far->near trajectory (prevents in-car manual lock + strong samples).
            GuardLog.i("MANUAL LOCK ok (" + why + ") -> FK unchanged (" + FactRules.name(mFk)
                    + "), approach trajectory reset, release w/o DISCONNECT");
            mApproach.reset();
            releaseLinkNoDisconnect("manual lock ok");
            stopPiScan();
            resetNearFlow();
            clearLinkWin();
            mAuthOk = false;
            mLinkLost = false;
            mState = ST_IDLE;
            clearIdleResidue();
            persistRuntime(now);
        }
        updateStatus(now);
    }

    private void resolveLockVerify(int lock, long now, String src) {
        if (mLockQueryPurpose != 2) return;
        mLockQueryPurpose = 0;
        int out = LockRules.lockVerifyOutcome(lock);
        if (out == LockRules.VERIFY_LOCKED) {
            GuardLog.i("LOCK verify LOCKSTATE -> lock=2 (" + src + ") -> locked confirmed");
            onLockFlowLocked(now, "LOCK verified lock=2", -1);
        } else if (out == LockRules.VERIFY_UNLOCKED) {
            GuardLog.w("LOCK verify LOCKSTATE -> lock=1 (" + src + ", reason=" + mLockFailReason + ") -> still unlocked -> alert + finish");
            finishLockUnconfirmed(now, LockRules.lockUnconfirmedText(mLockFailReason, true));
        } else {
            GuardLog.w("LOCK verify LOCKSTATE -> lock=" + lock + " (" + src + ", reason=" + mLockFailReason + ") -> no reply/unknown -> alert + finish");
            finishLockUnconfirmed(now, LockRules.lockUnconfirmedText(mLockFailReason, false));
        }
    }

    private void finishLockUnconfirmed(long now, String text) {
        String fr = mLockFailReason; // finishLeft clears it; keep for bounded-retry exclusion (44/66 not retried)
        mLastError = "上锁未确认";
        GuardLog.w("LOCK unconfirmed -> notify: " + text);
        LockAlert.notifyUnconfirmed(mCtx, text);
        if (mLockFlowFromLeft) {
            setLeftUnconfirmedTrace(); // v0.21.4: persistent first-screen trace until next successful lock/unlock
            finishLeft(now, "LOCK unconfirmed", false);
            mLockPendingAfterLeft = false;
            boolean excluded = LockRules.FR_GEAR_NOT_OFF.equals(fr) || LockRules.FR_CONFLICT.equals(fr);
            mLeftLockRetryUsed = false;
            mLeftLockRetryPending = !excluded;
            mLeftLockRetryAt = now + LeftRules.LOCK_RETRY_COOLDOWN_MS;
            GuardLog.w("LEFT lock unconfirmed: bounded retry "
                    + (excluded ? "disabled (failReason=" + fr + ")" : "pending (one retry, >=60s cooldown after link recovery + LOCKSTATE=1)"));
        } else {
            mLockQueryPurpose = 0;
            mLockCmdPending = false;
            mLockRetryAt = 0;
            mLockFlowActive = false;
            mLockAttempts = 0;
            mLockFailReason = null;
            mLockFlowFromLeft = false;
            persistRuntime(now);
            updateStatus(now);
        }
    }

    private void onLockResult(int result, String failReason, int doorStates, long now) {
        if (LockRules.lockResultIsSuccess(mLockCmdPending, mLockFlowActive, mLockAttempts, result)) {
            GuardLog.i("LOCK result=1 ok (pending=" + mLockCmdPending + ", flow=" + mLockFlowActive
                    + ", attempts=" + mLockAttempts + ", verify=" + (mLockQueryPurpose == 2)
                    + ", doorStates=" + doorStates + ", fromLeft=" + mLockFlowFromLeft + ")");
            onLockFlowLocked(now, "LOCK 9002 ok", doorStates);
            return;
        }
        if (result == 1 && !mLockCmdPending && !mLockFlowActive && mLockAttempts == 0) {
            // v0.21.0 D6: external 9002 (official App / other) — e.g. 21:27:34.305: record only.
            GuardLog.i("EXTERNAL 9002 result=1 (not G; official App/other) recorded only; FK unchanged ("
                    + FactRules.name(mFk) + ")");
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

    /**
     * v0.21.0 D2/D5: left/lock completion. Fact becomes LEFT_OBSERVED; link released per user decision A
     * (RSSI_STOP + unbind, NO DISCONNECT); no timeout, no re-arm flag anymore (rearm arg kept for call compatibility).
     */
    private void finishLeft(long now, String why, boolean rearm) {
        mLockQueryPurpose = 0;
        mLockCmdPending = false;
        mLockRetryAt = 0;
        mLockFlowActive = false;
        mLockAttempts = 0;
        mLockFailReason = null;
        mLockFlowFromLeft = false;
        mBackoffLevel = 0;
        mBackoffUntil = 0;
        mCdmSuppressUntil = now + CdmRules.SUPPRESS_AFTER_LEAVE_MS;
        mCdmPendingAt = 0;
        // review 03:45 (三.1): do NOT clear mCdmFailCount/mCdmPaused here (cleared only by unlock ack or real LEFT).
        if (mFk != FactRules.FK_LEFT_OBSERVED) setFk(FactRules.FK_LEFT_OBSERVED, "finishLeft: " + why, now);
        mApproach.noteFar();
        mUnlockArmed = FactRules.armedDerived(mFk);
        persistRuntime(now);
        releaseLinkNoDisconnect("left:" + why);
        stopPiScan();
        resetNearFlow();
        clearLinkWin();
        mAuthOk = false;
        mLinkLost = false;
        mState = ST_IDLE;
        clearIdleResidue();
        persistRuntime(now);
        GuardLog.i("LEFT done (" + why + ") -> fk=" + FactRules.name(mFk)
                + ", state=IDLE, armed=" + mUnlockArmed + ", link released without DISCONNECT");
        updateStatus(now);
    }

    // ---------------- lock events (v0.21.0 D6: lock != leave, lock != re-arm) ----------------

    private void onLockEvent(int lock, String src, long now) {
        onLockEvent(lock, src, null, now);
    }

    private void onLockEvent(int lock, String src, Intent it, long now) {
        if (it != null) {
            boolean has = it.hasExtra("powerGear") || it.hasExtra("readyLight") || it.hasExtra("carStatus");
            if (has) {
                mCar.powerGear = it.getIntExtra("powerGear", -1);
                mCar.readyLight = it.getIntExtra("readyLight", -1);
                mCar.carStatus = it.getIntExtra("carStatus", -1);
                mCar.speedKmh = it.getFloatExtra("speedKmh", -1f);
                String d = it.getStringExtra("desc");
                if (d != null) mCar.desc = d;
                mCar.at = now;
            } else {
                String d = it.getStringExtra("desc");
                if (d != null && d.length() > 0) {
                    mCar.desc = d;
                    mCar.at = now;
                }
            }
        }
        if (lock != 1 && lock != 2) {
            GuardLog.i("LOCK(" + src + ") unknown/placeholder ignored (lock=" + lock + ") " + mCar.summary());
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
        GuardLog.i("LOCK(" + src + ") lock=" + lock + " prev=" + prev + " " + mCar.summary());
        if (AlertRules.lockClearAlertDue(lock, prev)) clearAlertAndTrace(); // v0.21.6 B-002: real x->1 transition only (duplicate lock=1 callbacks used to swallow a pending alert)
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
        // v0.21.0 D6: lock flow cancel (car says lock=1 -> user unlocked again) returns to IN_USE, link kept.
        if (lock == 1 && prev != 1 && mLockFlowActive && mLockAttempts > 0) {
            GuardLog.w("LOCK cancel: car callback lock=1 during lock flow -> drop retries, back to IN_USE (link kept)");
            mLockCmdPending = false;
            mLockRetryAt = 0;
            mLockQueryPurpose = 0;
            mLockFlowActive = false;
            mLockAttempts = 0;
            mLockFailReason = null;
            mLockFlowFromLeft = false;
            clearAlertAndTrace();
            mLockPendingAfterLeft = false;
            setFk(FactRules.FK_IN_USE, "lock canceled (car lock=1)", now);
            mApproach.reset();
            if (mAuthOk && !mLinkLost && mState != ST_WATCH_LEFT) enterWatchLeft(now, "lock canceled -> IN_USE");
            persistRuntime(now);
            updateStatus(now);
            return;
        }
        // v0.21.0 D6: lock=2 during lock flow = success (works in any state, not only WATCH_LEFT)
        if (lock == 2 && prev != 2 && mLockFlowActive
                && (mLockCmdPending || mLockAttempts > 0 || mLockRetryAt > 0 || mLockQueryPurpose == 0)) {
            GuardLog.i("LOCK cb lock=2 during lock flow -> success (attempts=" + mLockAttempts
                    + ", pending=" + mLockCmdPending + ", src=" + src + ")");
            onLockFlowLocked(now, "LOCK cb lock=2", -1);
            return;
        }
        // LEFT observed without live link -> relink recovered (AUTH) and car still unlocked: start the pending lock flow.
        if (lock == 1 && mAuthOk && !mLinkLost && freshLockSnapshot(now)
                && mFk == FactRules.FK_LEFT_OBSERVED && mLockPendingAfterLeft
                && !mLockFlowActive && mLockQueryPurpose == 0) {
            GuardLog.i("LEFT pending lock: link recovered, lock=1 -> start lock flow");
            mLockFlowFromLeft = true;
            startLockFlow(now, "left pending lock after link recovery");
            return;
        }
        // review 03:45 (三.7a): bounded supplemental lock — previous LEFT lock failed (not 44/66), link recovered,
        // LOCKSTATE=1, >=60s cooldown, at most once per LEFT cycle.
        if (lock == 1 && mAuthOk && !mLinkLost && freshLockSnapshot(now)
                && mFk == FactRules.FK_LEFT_OBSERVED
                && LeftRules.retryLeftLockAllowed(true, mLeftLockRetryPending, mLeftLockRetryUsed,
                true, lock, mLastLeftAt, now)) {
            mLeftLockRetryUsed = true;
            GuardLog.i("LEFT bounded lock retry #1 (link recovered, lock=1, >=60s since LEFT)");
            mLockFlowFromLeft = true;
            startLockFlow(now, "bounded retry after link recovery");
            return;
        }
        // v0.21.0 06:25 fix: snapshot query response (or any LOCK callback while snapshot-blocked) -> re-evaluate
        // at once instead of waiting for the next RSSI tick (lock=2 -> unlock, lock=1 -> IN_USE no 9001).
        if (mLastUnlockBlockedAt > 0 && now - mLastUnlockBlockedAt <= 10000L
                && mAuthOk && !mLinkLost && canApproach()
                && (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_ARMED)) {
            GuardLog.i("UNLOCK snapshot refreshed (lock=" + lock + " from " + src + ") -> re-evaluate");
            onLinkNear(now, "snapshot");
            return;
        }
        // D2: official App / user manual unlock (lock=1) during a connected approach -> IN_USE without 9001.
        if (lock == 1 && prev != 1 && mAuthOk && !mLinkLost && canApproach()
                && (mState == ST_NEAR || mState == ST_LAUNCHED || mState == ST_ARMED)
                && freshLockSnapshot(now)) {
            enterInUseFromLock1(now, "lock=1 during session (" + src + ")");
            return;
        }
        // D6: automatic relock / driving lock / external lock: record only, never disarm/disconnect/change FK.
        if (lock == 2 && prev != 2) {
            GuardLog.i("LOCK cb 1->2 (" + src + ") recorded only: FK unchanged (" + FactRules.name(mFk)
                    + "), no disarm, no disconnect (auto relock/driving lock != left)");
            if (mLastLockOkAt > 0 && now - mLastLockOkAt <= 5000L && !mPowerWarnedForLock) {
                maybePostLockWarnings(now, -1, true);
            }
        }
        // D5: LEFT pending lock resolved by a later lock=2 (e.g. LOCKQ auto after reconnect).
        if (lock == 2 && mFk == FactRules.FK_LEFT_OBSERVED && mLockPendingAfterLeft) {
            GuardLog.i("LEFT pending lock resolved: car already lock=2 (" + src + ")");
            mLockPendingAfterLeft = false;
            clearAlertAndTrace();
            mApproach.noteFar();
            releaseLinkNoDisconnect("left already locked");
            stopPiScan();
            resetNearFlow();
            clearLinkWin();
            mAuthOk = false;
            mLinkLost = false;
            mState = ST_IDLE;
            persistRuntime(now);
            updateStatus(now);
        }
    }

    /** v0.21.0 D6: old manual_lock path disabled (auto relock/command lock no longer disarms/disconnects). */
    private void onManualLock(long now, int lock) {
        GuardLog.i("manual_lock deprecated (v0.21.0 D6): lock event recorded only; FK/state unchanged");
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
        // R-5 (user 06:05): no pre-gate - flow is always bg bind first, then try su fallback; if su is
        // unavailable (127 / -3 / any non-zero) RootShell caches the failure and we finish with an info tail.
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
                            mRootDetectState = RootRules.YES;
                            mSp.edit().putInt("rt_root_state", RootRules.YES).apply();
                            GuardLog.i("bg launch (" + why + "): am start-foreground-service ok (no Activity)");
                        } else {
                            // R-5: 127 / -3 / any non-zero = root unavailable -> info-only tail, state=NO hint,
                            // no lastError, this process no longer waits on su (RootShell caches the failure).
                            noteRootUnavailable(code, "fallback");
                            GuardLog.i("bg launch (" + why + "): fallback failed code=" + code + " out=" + out
                                    + " -> root unavailable (hint only; keep BYD app in background)");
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

    /** P4: returns true only when a real bind/fallback launch was issued (early returns = false). */
    private boolean doAmStart(long now, String why) {
        if (!bootReady()) {
            GuardLog.w("bg launch blocked: boot gate");
            return false;
        }
        // v0.21.6 F3: the backoff window gates EVERY launch path (all callers go through doAmStart;
        // breakStrong clears mBackoffUntil before launching, so that exemption stays by design).
        if (!LockRules.launchAllowedByBackoff(now, mBackoffUntil)) {
            GuardLog.i("bg launch held (" + why + "): backoff " + ((mBackoffUntil - now + 999) / 1000) + "s left");
            return false;
        }
        if (mBydConn != null) {
            // v0.21.6 F5: waiting on an existing binding is NOT a launch — do not burn the attempt budget.
            mLastAmStartAt = now; // caller-side 10 s spam throttle semantics unchanged
            if (mNearAmBaseAt == 0) mNearAmBaseAt = now;
            GuardLog.i("bg launch (" + why + ") attempt=" + mAmStartAttempts + "/" + Thresholds.AM_START_MAX_ATTEMPTS
                    + " round=" + mAmRounds + " +" + ((now - mNearAmBaseAt) / 1000)
                    + "s: already bound (" + (mBydBound ? "connected" : "waiting") + "), wait HELLO");
            return false;
        }
        mAmStartAttempts++;
        if (mNearAmBaseAt == 0) mNearAmBaseAt = now;
        mLastAmStartAt = now;
        GuardLog.i("bg launch (" + why + ") attempt=" + mAmStartAttempts + "/" + Thresholds.AM_START_MAX_ATTEMPTS
                + " round=" + mAmRounds + " +" + ((now - mNearAmBaseAt) / 1000) + "s -> bindService (no Activity)");
        if (!bgBind(now, why)) {
            bgForegroundServiceFallback(now, why);
        }
        return true;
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
            if (macOk) {
                mCdmLastAppearedAt = now; // v0.18.0: only matching-car appeared feeds motion catch-up/pending TTL
                mCdmPresent = true;       // v0.21.0 06:25: may stay present for minutes without disappear
            }
            // v0.21.0 03:22 B: CDM appeared is only a wake hint; no NEAR/launch unless the unlock eligibility gate is open.
            if (macOk && !armedNow()) {
                GuardLog.i("CDM appeared ignored (wake hint only; not armed: fk=" + FactRules.name(mFk)
                        + " state=" + ST_NAMES[mState] + ")");
                return;
            }
            boolean interactive = screenInteractive();
            boolean probeDue = CdmRules.pausedProbeDue(mCdmPaused, mCdmLastAttemptAt, mCdmNextTryAt, now);
            boolean pausedEff = mCdmPaused && !probeDue;
            int act = CdmRules.appearedAction(mEnabled, bootReady(), btOn(), macOk, interactive, mAuthOk,
                    mState == ST_ARMED, mState == ST_COOLDOWN, pausedEff, now, mCdmLastTriggerAt, mCdmNextTryAt,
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
                else if (mCdmPaused) why = "CDM paused after " + mCdmFailCount
                        + " failures (single probe >=3min after last attempt; nextTry in " + remain(mCdmNextTryAt, now) + "s)";
                else if (!CdmRules.motionFresh(mLastMotionAt, now)) why = "no recent motion (steps/sig-motion > "
                        + (CdmRules.MOTION_GATE_MS / 1000) + "s ago)";
                else why = "dedup <" + CdmRules.DEDUP_MS + "ms";
                GuardLog.i("CDM appeared ignored (" + why + ")");
            }
        } else {
            // v0.16: jitter is expected (10-40 s appeared/disappeared cycles) -> never leave/disconnect here.
            mCdmLastGoneAt = now;
            if (mac == null || CdmRules.macMatches(mAutoMac, mac)) mCdmPresent = false;
            GuardLog.i("CDM disappeared -> ignored for FSM (presence hint only; state=" + ST_NAMES[mState]
                    + (mCdmNear ? ", cdm flow active" : "") + ")");
        }
    }

    private void cdmTriggerNear(long now, String why) {
        if (!CdmRules.macUsable(mAutoMac)) {
            GuardLog.w("CDM trigger skipped: no autoMac yet");
            return;
        }
        if (!armedNow()) {
            GuardLog.w("CDM trigger skipped: not armed (fk=" + FactRules.name(mFk) + " state=" + ST_NAMES[mState] + ")");
            return;
        }
        if (mFk == FactRules.FK_UNKNOWN && !mApproach.isFarSeen()) {
            GuardLog.w("CDM trigger skipped: UNKNOWN without far->near trajectory (D4; open App once or approach with screen on)");
            return;
        }
        mCdmLastTriggerAt = now;
        mCdmLastAttemptAt = now;
        mCdmPendingAt = 0;
        GuardLog.i("CDM trigger (" + why + "): screen off, state=" + ST_NAMES[mState]
                + ", failures=" + mCdmFailCount + ", paused=" + mCdmPaused
                + ", nextTryIn=" + remain(mCdmNextTryAt, now) + "s -> NEAR (cdm direct)");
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
        }
        long wait = CdmRules.backoffMs(mCdmFailCount);
        mCdmNextTryAt = now + wait;
        // review 03:45 (三.1): CDM failure backoff 30/60/120/240/300/600 s (cap 10 min); NOT cleared by motion/IDLE,
        // only by unlock ack or real LEFT. While paused, a single probe is allowed >=3 min after last attempt.
        GuardLog.w("CDM failure #" + mCdmFailCount + " (" + why + ") -> next CDM attempt in " + (wait / 1000)
                + "s (paused=" + mCdmPaused + ", failCount=" + mCdmFailCount
                + "; kept across motion/IDLE, cleared by unlock ack/LEFT)");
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
                    + ("HELLO".equals(ev) ? " (nonce rotate + PING, gated)" : " (dropped)"));
            if ("HELLO".equals(ev)) {
                // v0.21.6 F4: a module restart loop spamming nonce-less HELLO used to rotate the nonce and
                // wipe mLastSeq on every hit, killing an otherwise healthy session. Accept the re-handshake
                // trigger only when the session is genuinely dead and the 30 s throttle has elapsed.
                boolean sessAlive = mLastSessAt > 0 && now - mLastSessAt < Thresholds.HB_DEAD_MS;
                long sinceSess = mLastSessAt > 0 ? now - mLastSessAt : Long.MAX_VALUE;
                long sinceRotate = mLastNoNonceHelloAt > 0 ? now - mLastNoNonceHelloAt : Long.MAX_VALUE;
                if (ConnectRules.helloNoNonceAllowed(sessAlive, sinceSess, sinceRotate)) {
                    mLastNoNonceHelloAt = now;
                    rotateNonce();
                    sendCmd("PING");
                } else {
                    GuardLog.i("EV HELLO without nonce rejected (sessionAlive=" + sessAlive
                            + " or <" + (ConnectRules.HELLO_NO_NONCE_MIN_INTERVAL_MS / 1000) + "s throttle)");
                }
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
                onLockEvent(it.getIntExtra("lock", -1), String.valueOf(it.getStringExtra("src")), it, now);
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

    /** v0.21.6 B-001: accessors for the first-screen hook-version line (MainActivity). */
    public String installedVersion() { return mInstalledVer; }
    public String hookModVer() { return mHookModVer; }
    public long hookModVerWall() { return mHookModVerWall; }

    private void onHello(Intent it, long now) {
        String modver = it.getStringExtra("modver");
        int vc = it.getIntExtra("vc", -1);
        if (modver != null) {
            mModVer = modver;
            // v0.21.6 B-001: persist the hooked version (first screen shows it even before the next HELLO);
            // mismatch against the installed G version only gets a log when the value actually changes.
            String mv = modver.trim();
            if (!mv.equals(mHookModVer == null ? "" : mHookModVer.trim())) {
                mHookModVer = mv;
                mHookModVerWall = System.currentTimeMillis();
                mSp.edit().putString("hook_modver", mv).putLong("hook_modver_wall", mHookModVerWall).apply();
                if (mInstalledVer != null && mInstalledVer.length() > 0 && !mv.equals(mInstalledVer)) {
                    GuardLog.w("MODVER mismatch: hooked=" + mv + " installed=" + mInstalledVer
                            + " (official App process not restarted yet)");
                }
            }
        }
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
        evaluateLeftGraceOnEvent(now, "hello");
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
        evaluateLeftGraceOnEvent(now, "conn_req");
        if (mConnectSent && !mAuthOk) mConnectProgressAt = now;
        if (app && !mAuthOk && (mState == ST_NEAR || mState == ST_LAUNCHED)) {
            // v0.21.0 D7 (user: 该发连接发连接，不让路): progress only, no defer and no cancelling our retry.
            GuardLog.i("official App requestConnect -> progress only, NO defer (v0.21.0 D7)");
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
        // v0.21.5: HB says rssiMon=true but no link sample for >5 s -> same watchdog kick (active states only,
        // rate-limited by mLastRssiStartAskAt so it never spams with tickWatch's stale-branch kick).
        if (mLastLinkAt > 0 && mRssiMon && now - mLastLinkAt > Thresholds.LINK_KICK_STALE_MS
                && RssiWatchdog.kickDue(mState == ST_WATCH_LEFT || mState == ST_NEAR || mState == ST_LAUNCHED,
                mLinkLost, mSessAlive, mSuccess, now - mLastLinkAt, now - mLastRssiStartAskAt)) {
            mLastRssiStartAskAt = now;
            GuardLog.w("RSSI stale " + ((now - mLastLinkAt) / 1000)
                    + "s while linked (rssiMon=true) -> RSSI_START (kick)");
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
        // P2 (reviewer 06:20): residual module/app scan failures while IDLE and not IN_USE -> info only
        if (mState == ST_IDLE && mFk != FactRules.FK_IN_USE) {
            GuardLog.i("SCAN_FAIL code=" + code + " (idle, info only)");
            return;
        }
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
        mUnlockSnapQueryAt = 0;
        mUnlockSnapQueryCount = 0;
        mLastUnlockBlockedAt = 0;
        mUnlockPhase = 0;
        mUnlockRetryAt = 0;
        mUnlockWaitLockstate = false;
        mLastUnlockAckAt = now;
        mSeenLock1AfterAck = false;
        mBackoffLevel = 0;
        mBackoffUntil = 0;
        mDoorWarnedForLock = false;
        mPowerWarnedForLock = false;
        mLockPendingAfterLeft = false;
        // review 03:45 (三.1): CDM failCount/paused cleared by unlock ack (the other clear point is real LEFT)
        if (mCdmFailCount > 0 || mCdmPaused || mCdmNextTryAt > 0) {
            GuardLog.i("CDM failure state reset by unlock ack (failCount=" + mCdmFailCount + ", paused=" + mCdmPaused + ")");
        }
        mCdmFailCount = 0;
        mCdmPaused = false;
        mCdmNextTryAt = 0;
        mCdmLastAttemptAt = 0;
        mCdmPendingAt = 0;
        mLeftLockRetryPending = false;
        mLeftLockRetryUsed = false;
        mLeftLockRetryAt = 0;
        setFk(FactRules.FK_IN_USE, "unlock ack ok (9001 result=1)", now);
        clearAlertAndTrace();
        persistRuntime(now);
        GuardLog.i("UNLOCK ack ok (9001 result=1) -> FK=IN_USE, link kept (no timeout)");
        enterWatchLeft(now, "unlock ack ok");
    }

    private void onErr(String code, long now) {
        GuardLog.w("ERR " + code);
        if ("E_UNSUPPORTED".equals(code)) {
            mUnsupported = true;
            mLastError = "该车型/钥匙类型不支持 (E_UNSUPPORTED)";
            mUnlockArmed = false;
            stopPiScan();
            resetNearFlow();
            mState = ST_IDLE;
            clearIdleResidue();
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
        sb.append("state=").append(ST_NAMES[mState]).append(armedNow() ? " ARMED" : " unarmed")
                .append(" fk=").append(FactRules.name(mFk));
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
                .append(mSeenLock1AfterAck ? " seen1" : "")
                .append("  ").append(mCar.hasAny() ? mCar.summary() : "car=unknown");
        sb.append('\n');
        sb.append("car: ").append(mCar.hasAny() ? mCar.summary() + " age=" + (mCar.at > 0 ? ((now - mCar.at) / 1000) + "s" : "-") : "unknown")
                .append("  speedBlocks=").append(mCar.speedBlocks());
        sb.append('\n');
        sb.append("anchors: U=").append(mTh.unlockFire).append(" L=").append(mTh.lockFire)
                .append(" | PULL=").append(mTh.pullAbs).append(" GATE=").append(mTh.connectGate)
                .append(" LOCK_PREP=").append(mTh.lockPrep).append(" FAST=").append(mTh.nearFast).append(" BREAK=").append(mTh.breakStrong);
        sb.append('\n');
        sb.append("mac: ").append(maskMac(mAutoMac)).append("  mod=").append(mModVer.isEmpty() ? "-" : mModVer)
                .append(" vc=").append(mAppVc).append("  nonce=").append(mNonce != null && mNonce.length() > 0 ? "set" : "-"); // v0.21.6 G13: full mask
        sb.append('\n');
        sb.append("env: bt=").append(btOn() ? "on" : "OFF").append(" loc=").append(locationOn() ? "on" : "OFF")
                .append(" root=").append(mRootDetectState == RootRules.YES ? "yes"
                        : (mRootDetectState == RootRules.NO ? "no" : (mRootDetecting ? "detecting" : "-")))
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
        sb.append(" armed=").append(armedNow() ? 1 : 0);
        sb.append(" fk=").append(FactRules.name(mFk));
        sb.append(" car=").append(mCar.powerGear).append('/').append(mCar.readyLight).append('/').append(mCar.carStatus);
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
                GuardLog.i("manual UNLOCK (user button; bypasses approach guard)");
                sendUnlock(now, "manual");
            }
        });
    }

    public void manualLock() {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                GuardLog.i("manual LOCK (9002) via lock flow (state=" + ST_NAMES[mState] + ", auth=" + mAuthOk + ")");
                if (mLockFlowActive || mLockQueryPurpose != 0 || mLockCmdPending || mLockRetryAt > 0) {
                    GuardLog.w("manual LOCK ignored: lock flow already active");
                    return;
                }
                mLockFlowFromLeft = false;
                mLockAttempts = 0;
                mLockFailReason = null;
                if (mAuthOk && !mLinkLost) {
                    mLockFlowActive = true;
                    mLockQueryPurpose = 1;
                    mLockQueryAt = now;
                    sendCmd("LOCKSTATE");
                } else {
                    mLockFlowActive = true;
                    mLockQueryPurpose = 0;
                    sendLockCmd(now);
                }
            }
        });
    }

    public void manualDisconnect() {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("manual DISCONNECT (user button; allowed to send DISCONNECT)");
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
        debugInjectLock(lock, -1, -1, -1);
    }

    public void debugInjectLock(final int lock, final int powerGear, final int readyLight, final int carStatus) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                Intent it = null;
                if (powerGear >= 0 || readyLight >= 0 || carStatus >= 0) {
                    it = new Intent();
                    it.putExtra("powerGear", powerGear);
                    it.putExtra("readyLight", readyLight);
                    it.putExtra("carStatus", carStatus);
                    it.putExtra("desc", "dbg pg=" + powerGear + " rl=" + readyLight + " cs=" + carStatus);
                }
                onLockEvent(lock, "dbg", it, now);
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
                long now = SystemClock.elapsedRealtime();
                if (armed) {
                    setFk(FactRules.FK_LEFT_OBSERVED, "debug armed=true", now);
                    mApproach.noteFar();
                } else {
                    setFk(FactRules.FK_IN_USE, "debug armed=false", now);
                }
                persistRuntime(now);
                GuardLog.i("DEBUG armed=" + armed + " -> fk=" + FactRules.name(mFk));
            }
        });
    }

    /** v0.21.0 debug: set fact state directly (0 UNKNOWN, 1 IN_USE, 2 LEFT_OBSERVED). */
    public void debugSetFk(final int fk) {
        post(new Runnable() {
            @Override
            public void run() {
                long now = SystemClock.elapsedRealtime();
                setFk(fk, "debug setFk", now);
                if (fk == FactRules.FK_LEFT_OBSERVED) mApproach.noteFar();
                persistRuntime(now);
                GuardLog.i("DEBUG fk=" + FactRules.name(mFk) + " armed=" + mUnlockArmed);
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
        debugInjectMotion(false);
    }

    public void debugInjectMotion(final boolean steps) {
        post(new Runnable() {
            @Override
            public void run() {
                GuardLog.i("DEBUG motion steps=" + steps);
                onArmMotion(steps ? "steps+debug" : "debug");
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

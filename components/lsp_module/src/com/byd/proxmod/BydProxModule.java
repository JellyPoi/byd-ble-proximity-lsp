package com.byd.proxmod;

import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Process;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * byd-ble-proximity-lsp · LSPosed module v0.4
 * E2: prove injection into official 9.19.0 (com.byd.aeri.caranywhere, SecNeo/爱加密 shell) on Android 15.
 * E3: reflectively probe the BLE-key classes/methods (v0.2, done).
 * v0.3: read-only WATCH hooks on the BLE key / RSSI pipeline (no behaviour change; logs capped per method).
 * v0.8 (A7 lock linkage):
 *   - car-condition callback (OnCarConditionStatusListener) pushes LOCK events to G (change only)
 *   - CMD lockstate -> btInquiryCarCondition() query, waits for callback <=3s (else lock=unknown)
 *   - after onRecvActionAuthSuccess: auto query car condition once (parallel with G LINK near logic)
 *   - logs thread/pid/latency/cached-before/query caller stack (for docs/13 car-side test)
 * v0.9.2: register the CMD receiver and emit HELLO(init) right after Application.onCreate returns,
 *   BEFORE probe()/installWatch() (hook install took ~3-10 s on 3T and used to sit on the
 *   am start -> valid HELLO critical path; measured cold start 11.6-21.9 s, docs/15 s7-6).
 *   Hooks are still installed immediately afterwards (well before CONNECT/AUTH can finish).
 * v0.9.1: CMD receiver is dispatched on a dedicated HandlerThread ("proxmod-ipc") so the
 *   PING/HELLO handshake does not wait for the official app's busy main thread
 *   (observed 47 s main-thread stall during cold start; docs/15 s9).
 * v0.9 IPC (docs/14 s2/s9):
 *   - CMD receiver is registered with broadcastPermission com.byd.proxmod.permission.CMD
 *     (signature-level; only same-signature G can send); every CMD must carry a nonce
 *   - every event echoes nonce + monotonically increasing seq (per nonce)
 *   - events: HELLO (init / autoMac change / PING), HB 1 Hz while G sent a CMD <=60 s ago,
 *     AUTH_OK, CONN, CONN_FAIL, SCAN_FAIL, RSSI, LOCK, CMD_RESULT (+failReason/doorStates v0.20.0), APP_CMD (v0.20.0), ERR
 *   - lockstate query ignores all-zero placeholder frames (lock=-1) and waits for a real state
 * v0.4: H3 experiment harness (all inside the official process, everything happens in this module):
 *   - more watch hooks: ChanMgr.triggerBtConnect, BtSvc.requestConnect/prepareConnect/onChannelReady/
 *     onSendBtKeyCmd/stopScanLe, FrameSendRecvWrapper.sendFrameData/onResponseSuccess (hex frames)
 *   - on-demand commands via broadcast "com.byd.proxmod.CMD" (extra "cmd"):
 *       status | connect | rssi_start | rssi_stop | rssi_read | send (int extra "id") | exp
 *   - AUTO_EXP: once per process, after BtKeyService.onRecvActionAuthSuccess (BLE key connected + authed):
 *       log status -> rssi.c.startMonitoring() -> 20 s of RSSI samples -> onSendBtKeyCmd(9001) -> 8 s -> done
 *
 * Safety rule learned from BydNearbyHook (9.19 + SecNeo):
 *   NEVER Class.forName/load target classes inside handleLoadPackage() — the shell has not
 *   finished initialising the app class loader at that point (SIGSEGV in libDexHelper).
 *   All target-class work is deferred until Instrumentation.callApplicationOnCreate() returns.
 */
public class BydProxModule implements IXposedHookLoadPackage {
    private static final String TAG = "BydProxMod: ";
    private static final String TARGET = "com.byd.aeri.caranywhere";

    private static final boolean DO_HOOKS = true;
    private static final boolean FULL_PROBE = false;   // v0.3: class/method list already dumped (docs/10)
    private static final int WATCH_CAP = 60;           // max log lines per watched method per process
    private static volatile boolean probed = false;

    // ---- v0.4 command / experiment ----
    private static final String ACTION_CMD = "com.byd.proxmod.CMD";
    private static final boolean AUTO_EXP = false;     // v0.6: OFF by default; experiments only on CMD (exp / exp_fast)
    private static final int EXP_RSSI_MS = 20000;
    private static final int EXP_CMD = 9001;           // 9001 = unlock four doors (BtKeyUtils.BT_CTRL_ITEM_UNLOCK_FOUR_DOORS)
    private static volatile boolean expDone = false;
    private static volatile boolean expFastNext = false;   // set by CMD exp_fast: after next auth success send 9001 within ~0.3 s
    private static volatile boolean expSlowNext = false;   // set by CMD exp: after next auth success run 20s RSSI then 9001
    private static Object sCarCondProxy = null;            // strong ref: weak-list in BtKeyService would drop it otherwise
    private static volatile ClassLoader sCl = null;

    // ---- v0.9 IPC / events ----
    private static final String MODVER = "0.21.6"; // v0.21.6: fix batch F1-F6 + G13 nonce mask + B-001 modver persist + B-002 alert clear (IPC/behavior unchanged from v0.21.5)
    private static final String CMD_PERM = "com.byd.proxmod.permission.CMD";
    private static final Object EV_LOCK = new Object();
    private static volatile String sNonce = null;
    private static int sEvSeq = 0;
    private static volatile long sLastGuardCmdAt = 0;
    private static volatile int sLastConnState = -1;
    private static volatile String sHelloAutoMac = null;
    private static volatile String sHookSummary = "";
    private static volatile boolean sHbStarted = false;
    private static volatile boolean sUnsupportedReported = false;
    // ---- v0.21.5 RSSI monitoring watchdog (com.byd.ble.rssi.c: isMonitoring can stay true with no onRssiRead) ----
    private static volatile long sLastRssiEvAt = 0;       // elapsedRealtime of the last onRssiRead event (0 = none this process)
    private static volatile long sRssiMonStartAt = 0;     // elapsedRealtime when monitoring was last started (module-driven)
    private static volatile long sLastRssiRestartAt = 0;  // elapsedRealtime of the last watchdog stop+start restart
    // ---- v0.10 event-driven CONNECT support (docs/14 v0.7.5) ----
    private static final ThreadLocal<Boolean> sGRequestConnect = new ThreadLocal<Boolean>();
    // v0.20.0: G-origin command marker (ThreadLocal covers onSendBtKeyCmd(int) -> onSendBtKeyCmd(boolean,int) chain)
    private static final ThreadLocal<Integer> sGuardSendingId = new ThreadLocal<Integer>();
    private static final ThreadLocal<Long> sLastAppCmdAt = new ThreadLocal<Long>();
    private static final ThreadLocal<Integer> sLastAppCmdId = new ThreadLocal<Integer>();
    private static final String BT_JNI = "com.byd.aeri.projectCore.bluetooth.btkey.codec.BtJniUtils";
    private static volatile int sGearNotOff = -2; // -2 unresolved, -1 unavailable, else value

    // ---- v0.8 lock linkage ----
    private static final String ACTION_EV = "com.byd.proxguard.EV";
    private static final String GUARD_PKG = "com.byd.proxguard";
    private static final long QUERY_TIMEOUT_MS = 3000L;
    private static volatile Context sAppCtx = null;
    private static volatile Object sCondListenerAdded = null;  // BtKeyService instance ref (per-process guard)
    private static final Object QUERY_LOCK = new Object();
    private static volatile QueryWaiter sQueryWaiter = null;
    private static volatile String sLastDesc = null;

    private static final class QueryWaiter {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile Object status;
        volatile long cbAt;
        volatile String cbThread;
        volatile boolean valid;
    }

    private static void log(String s) {
        XposedBridge.log(TAG + s);
    }

    private static void logE(String s, Throwable t) {
        XposedBridge.log(TAG + s + " -> " + t);
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || !TARGET.equals(lp.packageName)) return;
        final boolean mainProc = TARGET.equals(lp.processName);
        log("E2 injected proc=" + lp.processName + " pid=" + Process.myPid()
                + " main=" + mainProc + " lpCl=" + (lp.classLoader != null));

        if (!mainProc) { log("E3 skip non-main process " + lp.processName); return; }
        if (!DO_HOOKS) { log("E2 null-module mode: no hook installed"); return; }
        try {
            XposedBridge.hookAllMethods(Instrumentation.class, "callApplicationOnCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (probed) return;
                                probed = true;
                                Object app = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                                if (app instanceof Context) {
                                    try { sAppCtx = ((Context) app).getApplicationContext(); } catch (Throwable ts) { }
                                }
                                ClassLoader cl = null;
                                if (app != null) cl = app.getClass().getClassLoader();
                                if (cl == null) cl = lp.classLoader;
                                sCl = cl;
                                log("E2 app created: " + (app == null ? "null" : app.getClass().getName())
                                        + " cl=" + (cl == null ? "null" : cl.getClass().getName()));
                                // v0.9.2: handshake path first (receiver + HELLO), hooks afterwards
                                if (app instanceof Context) registerCmdReceiver((Context) app);
                                probe(cl);
                                installWatch(cl);
                            } catch (Throwable t) {
                                logE("after callApplicationOnCreate", t);
                            }
                        }
                    });
            log("E2 hook Instrumentation.callApplicationOnCreate installed");
        } catch (Throwable t) {
            logE("install hook", t);
        }
    }

    private void probe(ClassLoader cl) {
        if (cl == null) {
            log("E3 probe skipped: classloader null");
            return;
        }
        String[] classes = {
                "com.byd.ble.channel.btkey.connect.BtKeyService",
                "com.byd.ble.channel.btkey.connect.BtKeyService$OnCarConditionStatusListener",
                "com.byd.ble.channel.BydBleChannelManager",
                "com.byd.ble.channel.BtKeyUtils",
                "com.byd.ble.channel.btkey.btcom.BtKeyBleManger",
                "com.byd.ble.rssi.c",
                "com.byd.ble.rssi.OnRssiStateChangedListener",
                "com.byd.ble.rssi.RssiState",
                "com.byd.ble.channel.a"
        };
        for (String cn : classes) {
            try {
                Class<?> c = Class.forName(cn, false, cl);
                log("E3 class OK " + cn + " methods=" + c.getDeclaredMethods().length);
                if (FULL_PROBE && (cn.endsWith(".BtKeyService") || cn.endsWith("BydBleChannelManager")
                        || cn.endsWith("BtKeyBleManger") || cn.endsWith("BtKeyUtils")
                        || cn.endsWith("rssi.c"))) {
                    int shown = 0;
                    for (Method m : c.getDeclaredMethods()) {
                        if (shown++ >= 90) {
                            log("E3   ... (truncated)");
                            break;
                        }
                        StringBuilder sb = new StringBuilder("E3   m ");
                        sb.append(m.getName()).append('(');
                        Class<?>[] pt = m.getParameterTypes();
                        for (int i = 0; i < pt.length; i++) {
                            if (i > 0) sb.append(',');
                            sb.append(pt[i].getSimpleName());
                        }
                        sb.append(")->").append(m.getReturnType().getSimpleName());
                        log(sb.toString());
                    }
                }
            } catch (Throwable t) {
                log("E3 class FAIL " + cn + " : " + t.getClass().getSimpleName());
            }
        }
        log("E3 probe done");
    }

    // ---------------- watch hooks (read-only, logs only) ----------------

    private static String fmt(Object a) {
        try {
            if (a == null) return "null";
            if (a instanceof byte[]) {
                byte[] b = (byte[]) a;
                int n = Math.min(b.length, 64);
                StringBuilder sb = new StringBuilder("bytes[").append(b.length).append("]=");
                for (int i = 0; i < n; i++) sb.append(String.format("%02x", b[i]));
                if (b.length > n) sb.append("..");
                return sb.toString();
            }
            if (a instanceof int[]) {
                int[] b = (int[]) a;
                StringBuilder sb = new StringBuilder("int[");
                for (int i = 0; i < Math.min(b.length, 16); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(b[i]);
                }
                return sb.append(']').toString();
            }
            if (a instanceof Object[]) {
                Object[] arr = (Object[]) a;
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < Math.min(arr.length, 8); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(fmt(arr[i]));
                }
                if (arr.length > 8) sb.append(",..");
                return sb.append(']').toString();
            }
            String s = String.valueOf(a);
            if (s.length() > 100) s = s.substring(0, 100) + "...";
            return s;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void watch(ClassLoader cl, String label, String cn, String[] names, final int cap) {
        Class<?> c;
        try {
            c = Class.forName(cn, false, cl);
        } catch (Throwable t) {
            log("W class FAIL " + cn);
            return;
        }
        int ok = 0;
        for (final String mn : names) {
            try {
                boolean exists = false;
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(mn)) { exists = true; break; }
                }
                if (!exists) { log("W miss " + label + "." + mn); continue; }
                final AtomicInteger cnt = new AtomicInteger();
                XposedBridge.hookAllMethods(c, mn, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            int k = cnt.incrementAndGet();
                            if (k > cap) return;
                            StringBuilder sb = new StringBuilder("W ").append(label).append('.').append(mn).append('(');
                            if (p.args != null) {
                                for (int i = 0; i < p.args.length; i++) {
                                    if (i > 0) sb.append(',');
                                    sb.append(fmt(p.args[i]));
                                }
                            }
                            sb.append(')');
                            log(sb.toString());
                        } catch (Throwable t) {
                            // never break the app from a logging hook
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (cnt.get() > cap) return;
                            if (p.method == null || !(p.method instanceof Method)) return;
                            Class<?> rt = ((Method) p.method).getReturnType();
                            if (rt == void.class) return;
                            if (p.getThrowable() != null) {
                                log("W " + label + "." + mn + " threw " + p.getThrowable());
                                return;
                            }
                            log("W " + label + "." + mn + " -> " + fmt(p.getResult()));
                        } catch (Throwable t) {
                        }
                    }
                });
                ok++;
            } catch (Throwable t) {
                logE("W hook " + label + "." + mn, t);
            }
        }
        log("W installed " + label + " " + ok + "/" + names.length);
    }

    private void installWatch(final ClassLoader cl) {
        if (!checkSupported(cl)) return;
        try {
            // ---- official RSSI state machine: com.byd.ble.rssi.c ----
            watch(cl, "rssi", "com.byd.ble.rssi.c", new String[]{
                    "onRssiRead", "computeState", "calculateEma",
                    "notifyRssiUpdate", "notifyStateChanged",
                    "startMonitoring", "stopMonitoring", "setRssiThreshold",
                    "requestSingleRssiRead", "startRssiThread", "reset",
                    "getCurrentState", "getAverageRssi", "getThresholdEnter",
                    "getThresholdExit", "getSampleCount", "isMonitoring"
            }, WATCH_CAP);

            // ---- BLE key service: scan / connect / auth / send ----
            watch(cl, "BtSvc", "com.byd.ble.channel.btkey.connect.BtKeyService", new String[]{
                    "androidStartBleScan", "androidStopBleScan", "stopScanLe",
                    "directConnect", "doConnectOneDevice", "connectOneDevice",
                    "disconnectCurrentLink", "disconnectIfNeed", "closeBleManagerConnect",
                    "backgroundDirectConnectWithoutUpdateUI",
                    "explicitConnectWithUpdateUI", "imExplicitConnectWithoutUpdateUI",
                    "requestConnect", "prepareConnect", "onChannelReady",
                    "scanToConnect", "btMacWrapperToReport", "connectOneDevice",
                    "onSendBtKeyCmd",
                    "broadcastBtKeyConnectFail", "broadcastBtKeyScanFail",
                    "handleScanFailedByErrorCode", "callbackScanConnect",
                    "checkMacMatch", "checkCarConditionIsSatisfied",
                    "handleCmdSuccessResult", "checkAndInquiryCarCondition",
                    "btInquiryCarCondition", "onActionCarConditionStatus"
            }, WATCH_CAP);

            // ---- channel manager: entry points / state ----
            watch(cl, "ChanMgr", "com.byd.ble.channel.BydBleChannelManager", new String[]{
                    "triggerBtConnect", "triggerForegroundExplicitBtConnect",
                    "triggerBackgroundSilentBtConnect",
                    "doExplicitConnect", "doBackgroundConnect",
                    "onBtKeyConnectStateChanged", "onBtKeyConnectFail",
                    "notifyListeners", "doOnChangeCallback"
            }, WATCH_CAP);

            // ---- GATT manager: write / rssi read ----
            watch(cl, "BleMgr", "com.byd.ble.channel.btkey.btcom.BtKeyBleManger", new String[]{
                    "send", "sendV2", "readRssiPublic",
                    "setCustomMtu", "setOverrideMtu", "onDiscoverFailed"
            }, WATCH_CAP);

            // ---- frame layer: app-level frames in / out (hex) ----
            watch(cl, "Frame", "com.byd.ble.channel.btkey.DataSendRecv.FrameSendRecvWrapper", new String[]{
                    "sendFrameData", "sendFrameDataV2", "onResponseSuccess"
            }, 40);

            // ---- scan results: log every distinct BLE address seen by the app's own ScanCallback ----
            try {
                Class<?> cb = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService$g", false, cl);
                final java.util.HashMap<String, Integer> srSeen = new java.util.HashMap<String, Integer>();
                final AtomicInteger srLines = new AtomicInteger();
                XposedBridge.hookAllMethods(cb, "onScanResult", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (srLines.get() >= 80) return;
                            if (p.args == null || p.args.length < 2 || p.args[1] == null) return;
                            Object sr = p.args[1];
                            Object dev = sr.getClass().getMethod("getDevice").invoke(sr);
                            String addr = String.valueOf(dev.getClass().getMethod("getAddress").invoke(dev));
                            int rssi = ((Integer) sr.getClass().getMethod("getRssi").invoke(sr)).intValue();
                            Integer c = srSeen.get(addr);
                            if (c != null && c.intValue() >= 2) return;
                            srSeen.put(addr, c == null ? 1 : c + 1);
                            if (srLines.incrementAndGet() > 80) return;
                            String rec = "";
                            try {
                                Object srObj = sr.getClass().getMethod("getScanRecord").invoke(sr);
                                byte[] b = (byte[]) srObj.getClass().getMethod("getBytes").invoke(srObj);
                                if (b != null) {
                                    StringBuilder sb = new StringBuilder();
                                    for (int i = 0; i < Math.min(b.length, 48); i++) sb.append(String.format("%02x", b[i]));
                                    rec = " rec[" + b.length + "]=" + sb;
                                }
                            } catch (Throwable t2) { }
                            String name = "null";
                            try {
                                Object n = dev.getClass().getMethod("getName").invoke(dev);
                                if (n != null) name = String.valueOf(n);
                            } catch (Throwable t2) { }
                            log("SR addr=" + addr + " rssi=" + rssi + " name=" + name + rec);
                        } catch (Throwable t) {
                        }
                    }
                });
                log("W installed BtSvc$g.onScanResult");
            } catch (Throwable t) {
                logE("hook ScanCallback", t);
            }

            // ---- auth success: the connect + auth finished; hook for H3 experiment ----
            try {
                Class<?> svc = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                java.util.Set<XC_MethodHook.Unhook> us = XposedBridge.hookAllMethods(svc, "onRecvActionAuthSuccess", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            log("W BtSvc.onRecvActionAuthSuccess");
                            long authAt = android.os.SystemClock.elapsedRealtime();
                            try {
                                Intent ai = newEvent("AUTH_OK");
                                ai.putExtra("ts", System.currentTimeMillis());
                                sendEvent(ai);
                                log("EV AUTH_OK");
                            } catch (Throwable ta) { }
                            // v0.8: auto query car condition once (parallel with G LINK near logic)
                            try { queryCarCondition(cl, "auto"); } catch (Throwable tq) { logE("auth auto query", tq); }
                            if (expFastNext) {
                                expFastNext = false;
                                runFastExperiment(cl, authAt);
                            } else if (expSlowNext || AUTO_EXP) {
                                expSlowNext = false;
                                runExperiment(cl, "auth-success");
                            }
                        } catch (Throwable t) {
                            logE("auth success hook", t);
                        }
                    }
                });
                log("W installed BtSvc.onRecvActionAuthSuccess hooks=" + (us == null ? -1 : us.size()));
            } catch (Throwable t) {
                logE("hook onRecvActionAuthSuccess", t);
            }

            // ---- v0.8: btInquiryCarCondition caller stack (who triggers car-condition query) ----
            try {
                Class<?> svc2 = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                XposedBridge.hookAllMethods(svc2, "btInquiryCarCondition", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            StackTraceElement[] st = Thread.currentThread().getStackTrace();
                            StringBuilder sb = new StringBuilder("W BtSvc.btInquiryCarCondition CALLED thread=")
                                    .append(Thread.currentThread().getName()).append(" stack=");
                            for (int i = 2; i < Math.min(st.length, 9); i++) {
                                sb.append(st[i].getClassName()).append('.').append(st[i].getMethodName()).append(" <- ");
                            }
                            log(sb.toString());
                        } catch (Throwable t) { }
                    }
                });
            } catch (Throwable t) { logE("hook btInquiryCarCondition", t); }

            // ---- v0.9: CONN / CONN_FAIL / SCAN_FAIL / RSSI / CMD_RESULT events ----
            try {
                Class<?> chCls = Class.forName("com.byd.ble.channel.BydBleChannelManager", false, cl);
                XposedBridge.hookAllMethods(chCls, "onBtKeyConnectStateChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            int st = intArg(p.args, 0, -1);
                            int err = intArg(p.args, 1, -1);
                            int sub = intArg(p.args, 2, -1);
                            sLastConnState = st;
                            Intent i = newEvent("CONN");
                            i.putExtra("state", st);
                            i.putExtra("errNo", err);
                            i.putExtra("subErrNo", sub);
                            sendEvent(i);
                            log("EV CONN state=" + st + " errNo=" + err + " sub=" + sub);
                        } catch (Throwable t) { }
                    }
                });
                Class<?> svcCls2 = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                XposedBridge.hookAllMethods(svcCls2, "broadcastBtKeyConnectFail", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            int code = intArg(p.args, 0, -1);
                            Intent i = newEvent("CONN_FAIL");
                            i.putExtra("code", code);
                            sendEvent(i);
                            log("EV CONN_FAIL code=" + code);
                        } catch (Throwable t) { }
                    }
                });
                XposedBridge.hookAllMethods(svcCls2, "broadcastBtKeyScanFail", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            int code = intArg(p.args, 0, -1);
                            Intent i = newEvent("SCAN_FAIL");
                            i.putExtra("code", code);
                            sendEvent(i);
                            log("EV SCAN_FAIL code=" + code);
                        } catch (Throwable t) { }
                    }
                });
                log("W installed v0.9 CONN/CONN_FAIL/SCAN_FAIL hooks");
            } catch (Throwable t) { logE("hook CONN events", t); }
            // ---- v0.10: CHAN_READY (onChannelReady) + CONN_REQ (requestConnect src g/app) events ----
            try {
                Class<?> svcClsCr = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                XposedBridge.hookAllMethods(svcClsCr, "onChannelReady", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            Intent i = newEvent("CHAN_READY");
                            i.putExtra("ts", android.os.SystemClock.elapsedRealtime());
                            sendEvent(i);
                            log("EV CHAN_READY");
                        } catch (Throwable t) { }
                    }
                });
                log("W installed v0.10 CHAN_READY hook");
            } catch (Throwable t) { logE("hook CHAN_READY", t); }
            try {
                Class<?> svcClsRq = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                XposedBridge.hookAllMethods(svcClsRq, "requestConnect", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            boolean g = Boolean.TRUE.equals(sGRequestConnect.get());
                            boolean ok = false;
                            Object r = p.getResult();
                            if (r instanceof Boolean) ok = ((Boolean) r).booleanValue();
                            Intent i = newEvent("CONN_REQ");
                            i.putExtra("src", g ? "g" : "app");
                            i.putExtra("ok", ok);
                            i.putExtra("ts", android.os.SystemClock.elapsedRealtime());
                            sendEvent(i);
                            log("EV CONN_REQ src=" + (g ? "g" : "app") + " ok=" + ok);
                        } catch (Throwable t) { }
                    }
                });
                log("W installed v0.10 CONN_REQ hook");
            } catch (Throwable t) { logE("hook CONN_REQ", t); }
            try {
                final Class<?> rssiClsEv = Class.forName("com.byd.ble.rssi.c", false, cl);
                XposedBridge.hookAllMethods(rssiClsEv, "onRssiRead", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            sLastRssiEvAt = android.os.SystemClock.elapsedRealtime(); // v0.21.5 watchdog liveness
                            int rssi = intArg(p.args, 0, 0);
                            Object inst = p.thisObject;
                            float avg = 0f; int n = 0; String st = "NORMAL";
                            try {
                                if (inst != null) {
                                    avg = ((Number) rssiClsEv.getMethod("getAverageRssi").invoke(inst)).floatValue();
                                    n = ((Number) rssiClsEv.getMethod("getSampleCount").invoke(inst)).intValue();
                                    Object s = rssiClsEv.getMethod("getCurrentState").invoke(inst);
                                    if (s != null && String.valueOf(s).contains("OVER")) st = "OVER";
                                }
                            } catch (Throwable t2) { }
                            Intent i = newEvent("RSSI");
                            i.putExtra("ts", android.os.SystemClock.elapsedRealtime());
                            i.putExtra("rssi", rssi);
                            i.putExtra("avg", avg);
                            i.putExtra("state", st);
                            i.putExtra("n", n);
                            sendEvent(i);
                        } catch (Throwable t) { }
                    }
                });
                log("W installed v0.9 rssi.onRssiRead event hook");
            } catch (Throwable t) { logE("hook rssi event", t); }
            try {
                Class<?> frameCls = Class.forName("com.byd.ble.channel.btkey.DataSendRecv.FrameSendRecvWrapper", false, cl);
                XposedBridge.hookAllMethods(frameCls, "onResponseSuccess", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            byte[] b = null;
                            if (p.args != null && p.args.length > 0 && p.args[0] instanceof byte[]) b = (byte[]) p.args[0];
                            if (b == null || b.length < 8) return;
                            if ((b[0] & 0xff) != 0x24 || (b[1] & 0xff) != 0xe5) return;
                            int code = b[2] & 0xff;
                            int result = b[3] & 0xff;
                            int id = code == 0x05 ? 9001 : (code == 0x07 ? 9002 : 0);
                            if (id == 0) return;
                            String failReason = failReasonOf(cl, result); // v0.20.0 A
                            int doorStates = -1;
                            if (id == 9002 && result == 1) doorStates = parseDoorStatesOf(cl, b); // v0.20.0 B
                            Intent i = newEvent("CMD_RESULT");
                            i.putExtra("id", id);
                            i.putExtra("result", result);
                            i.putExtra("failReason", failReason);
                            if (id == 9002 && result == 1) i.putExtra("doorStates", doorStates);
                            i.putExtra("state", result == 1 ? 6 : (sLastConnState > 0 ? sLastConnState : 7));
                            i.putExtra("raw", hexOf(b, 32));
                            i.putExtra("ts", System.currentTimeMillis());
                            sendEvent(i);
                            log("EV CMD_RESULT id=" + id + " result=" + result + " failReason=" + failReason
                                    + (id == 9002 && result == 1 ? " doorStates=" + doorStates : "")
                                    + " raw=" + hexOf(b, 32));
                        } catch (Throwable t) { }
                    }
                });
                log("W installed v0.9 CMD_RESULT hook");
            } catch (Throwable t) { logE("hook CMD_RESULT", t); }

            // ---- v0.20.0 C: observe official App onSendBtKeyCmd + G-origin marking ----
            installSendCmdHook(cl);
            // ---- v0.21.0 D9: debug-only outbound frame probe (release uses no-op ModDebug stub) ----
            if (ModDebug.ENABLED) ModDebug.install(cl);

            // ---- v0.8: register car-condition listener once at startup (change -> LOCK event) ----
            ensureCarCondListener(cl, "install");

            int gearVal = resolveGearNotOff(cl); // v0.20.0 A: log actual getTroubleGearNotOFF() value for verification
            log("W gearNotOFF=" + gearVal + (gearVal < 0 ? " (unavailable)" : ""));
            sHookSummary = "installed";
            log("W all installed");
            try {
                Intent ri = newEvent("READY");
                ri.putExtra("modver", MODVER);
                ri.putExtra("hooks", sHookSummary);
                ri.putExtra("pid", Process.myPid());
                ri.putExtra("ts", android.os.SystemClock.elapsedRealtime());
                sendEvent(ri);
                log("EV READY hooks=" + sHookSummary + " modver=" + MODVER);
            } catch (Throwable tr) { logE("EV READY", tr); }
        } catch (Throwable t) {
            logE("installWatch", t);
        }
    }

    // ---------------- v0.4 H3 experiment / commands ----------------

    private static Object getSvc(ClassLoader cl) throws Throwable {
        Class<?> c = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
        return c.getMethod("getInstance").invoke(null);
    }

    private static Object getRssi(ClassLoader cl) throws Throwable {
        Class<?> c = Class.forName("com.byd.ble.rssi.c", false, cl);
        return c.getMethod("getInstance").invoke(null);
    }

    private void logStatus(ClassLoader cl, String tag) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            if (svc == null) { log(tag + " svc=null"); return; }
            boolean conn = (Boolean) svcCls.getMethod("isBleConnected").invoke(svc);
            boolean ready = (Boolean) svcCls.getMethod("isBleReady").invoke(svc);
            boolean ok = (Boolean) svcCls.getMethod("isBtKeyServiceHasSuccess").invoke(svc);
            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
            Object r = rssiCls.getMethod("getInstance").invoke(null);
            boolean mon = (Boolean) rssiCls.getMethod("isMonitoring").invoke(r);
            Object st = rssiCls.getMethod("getCurrentState").invoke(r);
            float avg = ((Number) rssiCls.getMethod("getAverageRssi").invoke(r)).floatValue();
            int cnt = (Integer) rssiCls.getMethod("getSampleCount").invoke(r);
            int te = (Integer) rssiCls.getMethod("getThresholdEnter").invoke(r);
            int tx = (Integer) rssiCls.getMethod("getThresholdExit").invoke(r);
            String autoMac = "?";
            String svcMac = "?";
            String rand = "?";
            try {
                Class<?> utilCls = Class.forName("com.byd.ble.channel.BtKeyUtils", false, cl);
                autoMac = String.valueOf(utilCls.getMethod("getAutoBtMac").invoke(null));
                rand = String.valueOf(utilCls.getMethod("isAutoSupportRandomAddress").invoke(null));
                java.lang.reflect.Field f = svcCls.getDeclaredField("mAutoBluetoothAddress");
                f.setAccessible(true);
                svcMac = String.valueOf(f.get(svc));
            } catch (Throwable t3) { }
            log(tag + " conn=" + conn + " ready=" + ready + " success=" + ok
                    + " rssiMon=" + mon + " state=" + st + " avg=" + avg + " n=" + cnt
                    + " thr=" + te + "/" + tx + " autoMac=" + autoMac + " svcMac=" + svcMac + " rand=" + rand);
        } catch (Throwable t) {
            logE(tag, t);
        }
    }

    private void startRssiMonitor(ClassLoader cl) {
        try {
            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
            Object r = rssiCls.getMethod("getInstance").invoke(null);
            boolean mon = (Boolean) rssiCls.getMethod("isMonitoring").invoke(r);
            long now = android.os.SystemClock.elapsedRealtime();
            log("H3 rssi.startMonitoring called (wasMonitoring=" + mon + ")");
            if (!mon) {
                rssiCls.getMethod("startMonitoring").invoke(r);
                sRssiMonStartAt = now;
                return;
            }
            // v0.21.5: isMonitoring=true does not prove samples are flowing. The official startMonitoring() only
            // CAS(false->true) and returns "Already monitoring" when true, so it cannot revive a stalled loop.
            // Log the official detector state for evidence, then let the watchdog stop+start at most once per 5 s.
            String st = "?";
            float avg = 0f;
            int n = -1;
            try {
                st = String.valueOf(rssiCls.getMethod("getCurrentState").invoke(r));
                avg = ((Number) rssiCls.getMethod("getAverageRssi").invoke(r)).floatValue();
                n = ((Number) rssiCls.getMethod("getSampleCount").invoke(r)).intValue();
            } catch (Throwable ts) {
            }
            if (sRssiMonStartAt <= 0) {
                // monitoring started outside this module: age it from the last sample we saw, else from now
                sRssiMonStartAt = sLastRssiEvAt > 0 ? sLastRssiEvAt : now;
            }
            long ref = sRssiMonStartAt > sLastRssiEvAt ? sRssiMonStartAt : sLastRssiEvAt;
            long noRssiFor = now - ref;
            long sinceRestart = sLastRssiRestartAt > 0 ? now - sLastRssiRestartAt : Long.MAX_VALUE;
            log("H3 rssi state while monitoring (state=" + st + " avg=" + avg + " n=" + n
                    + " noRssiFor=" + (noRssiFor / 1000) + "s)");
            if (RssiWatchdog.needRestart(mon, noRssiFor, sinceRestart)) {
                rssiCls.getMethod("stopMonitoring").invoke(r);
                rssiCls.getMethod("startMonitoring").invoke(r);
                sRssiMonStartAt = now;
                sLastRssiRestartAt = now;
                log("H3 rssi watchdog restart (wasMonitoring=true, noRssiFor=" + (noRssiFor / 1000) + "s)");
                boolean monAfter = false;
                try {
                    monAfter = (Boolean) rssiCls.getMethod("isMonitoring").invoke(r);
                } catch (Throwable t2) {
                }
                if (!monAfter) {
                    log("H3 rssi watchdog restart post-check: isMonitoring=false (BLE not connected? next RSSI_START retries)");
                }
            }
        } catch (Throwable t) {
            logE("startRssiMonitor", t);
        }
    }

    private void stopRssiMonitor(ClassLoader cl) {
        try {
            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
            Object r = rssiCls.getMethod("getInstance").invoke(null);
            rssiCls.getMethod("stopMonitoring").invoke(r);
            sRssiMonStartAt = 0;
            log("H3 rssi.stopMonitoring called");
        } catch (Throwable t) {
            logE("stopRssiMonitor", t);
        }
    }

    private void singleRssiRead(ClassLoader cl) {
        try {
            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
            Object r = rssiCls.getMethod("getInstance").invoke(null);
            rssiCls.getMethod("requestSingleRssiRead").invoke(r);
            log("H3 rssi.requestSingleRssiRead called");
        } catch (Throwable t) {
            logE("singleRssiRead", t);
        }
    }

    private void sendBtKeyCmd(ClassLoader cl, int id) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            log("H3 sendCmd onSendBtKeyCmd(" + id + ") svc=" + (svc != null));
            if (svc == null) return;
            waitHighLevelIdle(svcCls, svc, id); // v0.20.0 C: wait <=1s if official high-level control is busy
            if (ModDebug.ENABLED) ModDebug.noteGuardSend(id); // v0.21.0 D9 debug probe marker (release no-op)
            sGuardSendingId.set(Integer.valueOf(id));
            try {
                svcCls.getMethod("onSendBtKeyCmd", int.class).invoke(svc, id);
            } finally {
                sGuardSendingId.remove();
            }
        } catch (Throwable t) {
            logE("sendBtKeyCmd " + id, t);
        }
    }

    /**
     * v0.20.0 C: official blecs/d avoids the BLE channel while isHighBtControl()
     * (getCurrentForegroundOptType() != 0). Before G-driven UNLOCK/LOCK: short wait (250 ms poll, <=1 s);
     * if still busy, log "W cmd busy official high-level control" and send anyway.
     */
    private void waitHighLevelIdle(Class<?> svcCls, Object svc, int id) {
        try {
            Method gm = svcCls.getMethod("getCurrentForegroundOptType");
            for (int i = 0; i <= 4; i++) {
                Object v = gm.invoke(svc);
                int t = (v instanceof Number) ? ((Number) v).intValue() : 0;
                if (t == 0) {
                    if (i > 0) log("W cmd high-level idle after " + (i * 250) + "ms (id=" + id + ")");
                    return;
                }
                if (i == 0) log("W cmd busy official high-level control optType=" + t + " id=" + id + " -> wait <=1s");
                if (i == 4) break;
                try { Thread.sleep(250L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
            log("W cmd busy official high-level control (still busy after 1s) -> send anyway id=" + id);
        } catch (Throwable t) {
            // getCurrentForegroundOptType unavailable -> do not block command sending
        }
    }

    // ---- v0.20.0 A/B helpers (reflection into BtJniUtils, failure tolerant) ----

    private static int resolveGearNotOff(ClassLoader cl) {
        if (sGearNotOff >= -1) return sGearNotOff;
        try {
            Class<?> jni = Class.forName(BT_JNI, false, cl);
            Object v = jni.getMethod("getTroubleGearNotOFF").invoke(null);
            if (v instanceof Number) sGearNotOff = ((Number) v).intValue() & 0xff;
            else sGearNotOff = -1;
        } catch (Throwable t) {
            sGearNotOff = -1;
            log("W gearNotOFF unavailable: " + t);
        }
        return sGearNotOff;
    }

    private static String failReasonOf(ClassLoader cl, int result) {
        if (result == 1) return "ok";
        if (result == 66) return "conflict";
        if (result == 65) return "opt_fail";
        int gear = resolveGearNotOff(cl);
        if (gear >= 0 && result == gear) return "gear_not_off";
        return "fail";
    }

    private static int parseDoorStatesOf(ClassLoader cl, byte[] frame) {
        try {
            Class<?> jni = Class.forName(BT_JNI, false, cl);
            Object v = jni.getMethod("parseDoorStates", byte[].class).invoke(null, (Object) frame);
            if (v instanceof Number) return ((Number) v).intValue() & 0xff;
        } catch (Throwable t) {
            logE("parseDoorStates", t);
        }
        return -1;
    }

    /** v0.20.0 C: APP_CMD for official-App-originated onSendBtKeyCmd; G-origin marked via ThreadLocal. */
    private void installSendCmdHook(final ClassLoader cl) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            XposedBridge.hookAllMethods(svcCls, "onSendBtKeyCmd", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        int id = -1;
                        boolean intOverload = false;
                        if (p.args != null) {
                            if (p.args.length == 1 && p.args[0] instanceof Integer) {
                                id = ((Integer) p.args[0]).intValue();
                                intOverload = true;
                            } else if (p.args.length == 2 && p.args[1] instanceof Integer) {
                                id = ((Integer) p.args[1]).intValue();
                            }
                        }
                        if (id < 0) return;
                        Integer gid = sGuardSendingId.get();
                        if (gid != null && gid.intValue() == id) {
                            if (intOverload) log("W hk onSendBtKeyCmd(" + id + ") origin=g");
                            return;
                        }
                        long now = android.os.SystemClock.elapsedRealtime();
                        Long lat = sLastAppCmdAt.get();
                        Integer lid = sLastAppCmdId.get();
                        if (lat != null && lid != null && lid.intValue() == id && now - lat.longValue() < 300L) return;
                        sLastAppCmdAt.set(now);
                        sLastAppCmdId.set(id);
                        Intent ai = newEvent("APP_CMD");
                        ai.putExtra("id", id);
                        ai.putExtra("src", "app");
                        ai.putExtra("ts", System.currentTimeMillis());
                        sendEvent(ai);
                        log("EV APP_CMD id=" + id + " src=app");
                    } catch (Throwable t) {
                    }
                }
            });
            log("W installed onSendBtKeyCmd hooks (both overloads)");
        } catch (Throwable t) {
            logE("hook onSendBtKeyCmd", t);
        }
    }

    private void connectNow(ClassLoader cl) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            Class<?> bCls = Class.forName("com.byd.ble.channel.btkey.connect.b", false, cl);
            Object req = bCls.getMethod("newImExplicitConnect").invoke(null);
            Object ret;
            sGRequestConnect.set(Boolean.TRUE);
            try {
                ret = svcCls.getMethod("requestConnect", bCls).invoke(svc, req);
            } finally {
                sGRequestConnect.remove();
            }
            log("H3 connect requestConnect(newImExplicitConnect) -> " + ret);
        } catch (Throwable t) {
            logE("connectNow", t);
        }
    }

    private void connectDirect(ClassLoader cl, String mac, int rssi) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            android.bluetooth.BluetoothAdapter adp = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (adp == null) { log("H3 connectDirect adapter=null"); return; }
            Object dev = adp.getRemoteDevice(mac);
            Class<?> bCls = Class.forName("com.byd.ble.channel.btkey.connect.b", false, cl);
            Object req = bCls.getMethod("newDirectConnect", android.bluetooth.BluetoothDevice.class, boolean.class, int.class)
                    .invoke(null, dev, Boolean.TRUE, Integer.valueOf(rssi));
            Object ret;
            sGRequestConnect.set(Boolean.TRUE);
            try {
                ret = svcCls.getMethod("requestConnect", bCls).invoke(svc, req);
            } finally {
                sGRequestConnect.remove();
            }
            log("H3 connectDirect(" + mac + "," + rssi + ") requestConnect -> " + ret);
        } catch (Throwable t) {
            logE("connectDirect", t);
        }
    }

    private void runExperiment(final ClassLoader cl, final String why) {
        synchronized (BydProxModule.class) {
            if (expDone) { log("EXP skipped (already ran)"); return; }
            expDone = true;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    log("EXP start (" + why + ")");
                    logStatus(cl, "EXP t0");
                    startRssiMonitor(cl);
                    Thread.sleep(EXP_RSSI_MS);
                    logStatus(cl, "EXP t" + EXP_RSSI_MS);
                    sendBtKeyCmd(cl, EXP_CMD);
                    Thread.sleep(8000);
                    logStatus(cl, "EXP t+" + (EXP_RSSI_MS + 8000));
                    log("EXP done");
                } catch (Throwable t) {
                    logE("EXP", t);
                }
            }
        }, "proxmod-exp").start();
    }

    private void runFastExperiment(final ClassLoader cl, final long authAt) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    log("EXP_FAST start");
                    logStatus(cl, "EXP_FAST t0");
                    Thread.sleep(300);
                    sendBtKeyCmd(cl, 9001);
                    log("EXP_FAST sent 9001 dt=" + (android.os.SystemClock.elapsedRealtime() - authAt) + "ms");
                    Thread.sleep(3000);
                    logStatus(cl, "EXP_FAST t+3s");
                    readLockState(cl, "EXP_FAST lock");
                    Thread.sleep(5000);
                    logStatus(cl, "EXP_FAST t+8s");
                    readLockState(cl, "EXP_FAST lock2");
                    log("EXP_FAST done");
                } catch (Throwable t) {
                    logE("EXP_FAST", t);
                }
            }
        }, "proxmod-expfast").start();
    }

    private static String gv(Object o, String name) {
        try {
            Object v = o.getClass().getMethod(name).invoke(o);
            return String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String describeCarCondition(Object cc) {
        StringBuilder sb = new StringBuilder("lock{LF=").append(gv(cc, "getDoorLockLeftFront"))
                .append(",RF=").append(gv(cc, "getDoorLockRightFront"))
                .append(",LR=").append(gv(cc, "getDoorLockLeftRear"))
                .append(",RR=").append(gv(cc, "getDoorLockRightRear"))
                .append(",Rear=").append(gv(cc, "getDoorLockRearDoor"))
                .append("} door{LF=").append(gv(cc, "getDoorLeftFront"))
                .append(",RF=").append(gv(cc, "getDoorRightFront"))
                .append(",LR=").append(gv(cc, "getDoorLeftRear"))
                .append(",RR=").append(gv(cc, "getDoorRightRear"))
                .append(",Rear=").append(gv(cc, "getDoorRearDoor"))
                .append("} carStatus=").append(gv(cc, "getCarStatus"))
                .append(" powerGear=").append(gv(cc, "getPowerGear"))
                .append(" readyLight=").append(gv(cc, "getReadyLight"));
        return sb.toString();
    }

    private static int intOf(Object o, String name) {
        try {
            Object v = o.getClass().getMethod(name).invoke(o);
            if (v instanceof Number) return ((Number) v).intValue();
            return Integer.parseInt(String.valueOf(v));
        } catch (Throwable t) {
            return -1;
        }
    }

    /** lock: 1=UNLOCK, 2=LOCKED (four doors; rear door ignored), -1=unknown */
    private static int lockOf(Object cc) {
        if (cc == null) return -1;
        int lf = intOf(cc, "getDoorLockLeftFront");
        int rf = intOf(cc, "getDoorLockRightFront");
        int lr = intOf(cc, "getDoorLockLeftRear");
        int rr = intOf(cc, "getDoorLockRightRear");
        if (lf == 1 || rf == 1 || lr == 1 || rr == 1) return 1;
        if (lf == 2 && rf == 2 && lr == 2 && rr == 2) return 2;
        return -1;
    }

    /** broadcast LOCK event to G (package-scoped; v0.8 has no signature-permission/nonce yet) */
    private static void emitLockEvent(String src, Object cc) {
        try {
            int lock = lockOf(cc);
            Intent i = newEvent("LOCK");
            i.putExtra("lock", lock);
            i.putExtra("src", src);
            i.putExtra("ts", System.currentTimeMillis());
            if (cc != null) {
                i.putExtra("lf", intOf(cc, "getDoorLockLeftFront"));
                i.putExtra("rf", intOf(cc, "getDoorLockRightFront"));
                i.putExtra("lr", intOf(cc, "getDoorLockLeftRear"));
                i.putExtra("rr", intOf(cc, "getDoorLockRightRear"));
                i.putExtra("rear", intOf(cc, "getDoorLockRearDoor"));
                i.putExtra("door_lf", intOf(cc, "getDoorLeftFront"));
                i.putExtra("door_rf", intOf(cc, "getDoorRightFront"));
                i.putExtra("door_lr", intOf(cc, "getDoorLeftRear"));
                i.putExtra("door_rr", intOf(cc, "getDoorRightRear"));
                i.putExtra("door_rear", intOf(cc, "getDoorRearDoor"));
                i.putExtra("carStatus", intOf(cc, "getCarStatus"));
                i.putExtra("powerGear", intOf(cc, "getPowerGear"));
                i.putExtra("readyLight", intOf(cc, "getReadyLight"));
                i.putExtra("desc", describeCarCondition(cc));
            }
            sendEvent(i);
            log("EV LOCK lock=" + lock + " src=" + src + (cc == null ? " (no status)" : " " + describeCarCondition(cc)));
        } catch (Throwable t) {
            logE("emitLockEvent", t);
        }
    }

    /** register OnCarConditionStatusListener once per process; callbacks push LOCK (change only) or answer a pending query */
    private void ensureCarCondListener(ClassLoader cl, String tag) {
        try {
            final Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            final Object svc = svcCls.getMethod("getInstance").invoke(null);
            if (svc == null) { log(tag + " cond listener: svc=null"); return; }
            if (sCarCondProxy != null && svc == sCondListenerAdded) return;
            if (sCarCondProxy == null) {
                Class<?> itf = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService$OnCarConditionStatusListener", false, cl);
                sCarCondProxy = Proxy.newProxyInstance(cl, new Class<?>[]{itf}, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        try {
                            if (args != null && args.length > 0 && args[0] != null) {
                                Object cc = args[0];
                                long now = android.os.SystemClock.elapsedRealtime();
                                String desc = describeCarCondition(cc);
                                log("LOCK cb lock=" + lockOf(cc) + " t=" + now + " thread=" + Thread.currentThread().getName()
                                        + " pid=" + Process.myPid() + " " + desc);
                                int lk = lockOf(cc);
                                QueryWaiter w = sQueryWaiter;
                                if (w != null) {
                                    w.status = cc;
                                    w.cbAt = now;
                                    w.cbThread = Thread.currentThread().getName();
                                    if (lk == 1 || lk == 2) { w.valid = true; w.latch.countDown(); }
                                    // lock=-1 placeholder frame: keep waiting for the real state (docs/13 s18)
                                } else if (lk == 1 || lk == 2) {
                                    if (!desc.equals(sLastDesc)) {
                                        sLastDesc = desc;
                                        emitLockEvent("cb", cc);
                                    }
                                } else {
                                    log("LOCK cb placeholder lock=-1 ignored");
                                }
                            } else {
                                log("LOCK cb " + method.getName());
                            }
                        } catch (Throwable t) { }
                        return null;
                    }
                });
            }
            Class<?> itf = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService$OnCarConditionStatusListener", false, cl);
            svcCls.getMethod("addOnCarConditionStatusListener", itf).invoke(svc, sCarCondProxy);
            sCondListenerAdded = svc;
            log(tag + " cond listener added thread=" + Thread.currentThread().getName());
        } catch (Throwable t) {
            logE(tag + " ensureCarCondListener", t);
        }
    }

    private void queryCarCondition(final ClassLoader cl, final String src) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                doQuery(cl, src);
            }
        }, "proxmod-lockq-" + src).start();
    }

    /** v0.8: log cached status before query, call btInquiryCarCondition(), wait callback <=3s, emit LOCK (or unknown) */
    private void doQuery(ClassLoader cl, String src) {
        synchronized (QUERY_LOCK) {
            try {
                ensureCarCondListener(cl, "query");
                final Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                Object svc = svcCls.getMethod("getInstance").invoke(null);
                if (svc == null) { log("LOCKQ " + src + " svc=null"); emitLockEvent("unknown:" + src, null); return; }
                Object cached = null;
                try {
                    java.lang.reflect.Field f = svcCls.getDeclaredField("mCarConditionStatus");
                    f.setAccessible(true);
                    cached = f.get(svc);
                } catch (Throwable t) { }
                log("LOCKQ start src=" + src + " cached=" + (cached == null ? "null" : describeCarCondition(cached))
                        + " t=" + android.os.SystemClock.elapsedRealtime());
                QueryWaiter w = new QueryWaiter();
                sQueryWaiter = w;
                long t0 = android.os.SystemClock.elapsedRealtime();
                try {
                    svcCls.getMethod("btInquiryCarCondition").invoke(svc);
                } catch (Throwable t) {
                    logE("LOCKQ btInquiryCarCondition " + src, t);
                }
                boolean got = w.latch.await(QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                long dt = android.os.SystemClock.elapsedRealtime() - t0;
                sQueryWaiter = null;
                if (got && w.valid && w.status != null) {
                    String desc = describeCarCondition(w.status);
                    sLastDesc = desc;
                    log("LOCKQ done src=" + src + " dt=" + dt + "ms cbThread=" + w.cbThread + " lock=" + lockOf(w.status) + " " + desc);
                    emitLockEvent(src, w.status);
                } else {
                    log("LOCKQ timeout src=" + src + " dt=" + dt + "ms (no valid lock frame) -> lock=unknown");
                    emitLockEvent("unknown:" + src, null);
                }
            } catch (Throwable t) {
                logE("doQuery " + src, t);
            }
        }
    }

    /** kept for EXP_FAST logging: read cached status only (no query) and ensure listener */
    private void readLockState(ClassLoader cl, final String tag) {
        try {
            final Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            if (svc == null) { log(tag + " svc=null"); return; }
            Object cc = null;
            try {
                java.lang.reflect.Field f = svcCls.getDeclaredField("mCarConditionStatus");
                f.setAccessible(true);
                cc = f.get(svc);
            } catch (Throwable t) {
                logE(tag + " field", t);
            }
            log(tag + " cached=" + (cc == null ? "null" : describeCarCondition(cc)));
            ensureCarCondListener(cl, tag);
        } catch (Throwable t) {
            logE(tag, t);
        }
    }

    private void disconnectNow(ClassLoader cl) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            Method m = svcCls.getDeclaredMethod("disconnectCurrentLink");
            m.setAccessible(true);
            m.invoke(svc);
            log("H3 disconnectCurrentLink invoked");
        } catch (Throwable t) {
            logE("disconnectNow", t);
        }
    }

    private void handleCmd(String cmd, Intent intent, ClassLoader cl) {
        try {
            if ("PING".equals(cmd) || "SELFCHECK".equals(cmd)) { emitHello(cmd); return; }
            if ("UNLOCK".equals(cmd)) { sendBtKeyCmd(cl, 9001); return; }
            if ("LOCK".equals(cmd)) { sendBtKeyCmd(cl, 9002); return; }
            if ("CONNECT".equals(cmd)) {
                // v0.10: idempotent when already connected; serialize with the official App's own connect flow
                try {
                    Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                    Object svc = svcCls.getMethod("getInstance").invoke(null);
                    if (svc != null && (Boolean) svcCls.getMethod("isBtKeyServiceHasSuccess").invoke(svc)) {
                        log("CONNECT: already connected (isBtKeyServiceHasSuccess=true) -> emit AUTH_OK");
                        Intent ai = newEvent("AUTH_OK");
                        ai.putExtra("ts", System.currentTimeMillis());
                        sendEvent(ai);
                        log("EV AUTH_OK (synthetic, already connected)");
                        return;
                    }
                    // v0.21.0 D7: official-App requestConnect serialization removed; only isBtKeyServiceHasSuccess above.
                } catch (Throwable t) { logE("CONNECT precheck", t); }
                String mac = intent.getStringExtra("mac");
                if (mac != null && mac.length() >= 17) connectDirect(cl, mac, intent.getIntExtra("rssi", -70));
                else connectNow(cl);
                return;
            }
            if ("RSSI_START".equals(cmd)) { startRssiMonitor(cl); return; }
            if ("RSSI_STOP".equals(cmd)) { stopRssiMonitor(cl); return; }
            if ("LOCKSTATE".equals(cmd)) { queryCarCondition(cl, "query"); return; }
            if ("DISCONNECT".equals(cmd)) { disconnectNow(cl); return; }
            if ("status".equals(cmd)) { logStatus(cl, "CMD status"); return; }
            if ("connect".equals(cmd)) {
                String mac = intent.getStringExtra("mac");
                if (mac != null && mac.length() >= 17) connectDirect(cl, mac, intent.getIntExtra("rssi", -70));
                else connectNow(cl);
                return;
            }
            if ("rssi_start".equals(cmd)) { startRssiMonitor(cl); return; }
            if ("rssi_stop".equals(cmd)) { stopRssiMonitor(cl); return; }
            if ("rssi_read".equals(cmd)) { singleRssiRead(cl); return; }
            if ("send".equals(cmd)) { sendBtKeyCmd(cl, intent.getIntExtra("id", 9001)); return; }
            if ("exp".equals(cmd)) { expSlowNext = true; log("EXP armed (slow): next auth success -> 20s RSSI -> 9001"); return; }
            if ("exp_fast".equals(cmd)) { expFastNext = true; log("EXP armed (fast): next auth success -> 9001 in ~0.3s"); return; }
            if (ModDebug.ENABLED && ModDebug.handleCmd(cmd, intent)) return;
            if ("lockstate".equals(cmd)) { queryCarCondition(cl, "query"); return; }
            if ("disconnect".equals(cmd)) { disconnectNow(cl); return; }
            log("CMD unknown: " + cmd);
        } catch (Throwable t) {
            logE("cmd " + cmd, t);
        }
    }

    private void registerCmdReceiver(Context ctx) {
        try {
            sAppCtx = ctx.getApplicationContext();
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        String cmd = intent.getStringExtra("cmd");
                        if (cmd == null) cmd = "";
                        String nonce = intent.getStringExtra("nonce");
                        if (nonce == null || nonce.length() == 0 || nonce.length() > 64) {
                            log("IPC reject: missing/invalid nonce cmd=" + cmd);
                            return;
                        }
                        synchronized (EV_LOCK) {
                            if (!nonce.equals(sNonce)) {
                                sNonce = nonce;
                                sEvSeq = 0;
                                log("IPC nonce updated (seq reset)");
                            }
                        }
                        sLastGuardCmdAt = android.os.SystemClock.elapsedRealtime();
                        log("CMD rx: " + cmd);
                        final String fcmd = cmd;
                        final Intent fintent = intent;
                        final ClassLoader cl = sCl;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handleCmd(fcmd, fintent, cl);
                            }
                        }, "proxmod-cmd").start();
                    } catch (Throwable t) {
                        logE("cmd onReceive", t);
                    }
                }
            };
            IntentFilter f = new IntentFilter(ACTION_CMD);
            android.os.HandlerThread ipcT = new android.os.HandlerThread("proxmod-ipc");
            ipcT.start();
            android.os.Handler ipcH = new android.os.Handler(ipcT.getLooper());
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(r, f, CMD_PERM, ipcH, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(r, f, CMD_PERM, ipcH);
            }
            log("CMD receiver registered action=" + ACTION_CMD + " perm=" + CMD_PERM + " thread=proxmod-ipc");
            startHbLoop();
            emitHello("init");   // v0.9.2: immediate (no 600 ms delay), before probe/hooks
        } catch (Throwable t) {
            logE("register CMD receiver", t);
        }
    }

    // ---------------- v0.9 helpers: events / nonce / HB / capability ----------------

    /** build an event Intent: package-scoped, echoes current nonce + next seq (if a nonce exists) */
    private static Intent newEvent(String ev) {
        Intent i = new Intent(ACTION_EV);
        i.setPackage(GUARD_PKG);
        i.putExtra("ev", ev);
        synchronized (EV_LOCK) {
            String n = sNonce;
            if (n != null && n.length() > 0) {
                i.putExtra("nonce", n);
                i.putExtra("seq", ++sEvSeq);
            }
        }
        return i;
    }

    private static void sendEvent(Intent i) {
        try {
            Context ctx = sAppCtx;
            if (ctx != null) ctx.sendBroadcast(i);
            else log("EV drop (ctx null) ev=" + i.getStringExtra("ev"));
        } catch (Throwable t) {
            logE("sendEvent", t);
        }
    }

    private static String autoMac() {
        try {
            ClassLoader cl = sCl;
            if (cl == null) return "";
            Class<?> utilCls = Class.forName("com.byd.ble.channel.BtKeyUtils", false, cl);
            Object m = utilCls.getMethod("getAutoBtMac").invoke(null);
            return m == null ? "" : String.valueOf(m);
        } catch (Throwable t) {
            return "";
        }
    }

    private static int appVc() {
        try {
            Context ctx = sAppCtx;
            if (ctx == null) return -1;
            return ctx.getPackageManager().getPackageInfo(TARGET, 0).versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void emitHello(String why) {
        try {
            int vc = appVc();
            String mac = autoMac();
            Intent i = newEvent("HELLO");
            i.putExtra("vc", vc);
            i.putExtra("pid", Process.myPid());
            i.putExtra("modver", MODVER);
            i.putExtra("hooks", sHookSummary);
            i.putExtra("autoMac", mac);
            sHelloAutoMac = mac;
            sendEvent(i);
            log("EV HELLO(" + why + ") vc=" + vc + " modver=" + MODVER + " autoMac=" + mac
                    + " hooks=" + sHookSummary + " nonce=" + (sNonce != null && sNonce.length() > 0));
        } catch (Throwable t) {
            logE("emitHello", t);
        }
    }

    private static int intArg(Object[] args, int idx, int def) {
        try {
            if (args == null || idx >= args.length || args[idx] == null) return def;
            Object v = args[idx];
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        } catch (Throwable t) { }
        return def;
    }

    private static String hexOf(byte[] b, int max) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < b.length && k < max; k++) sb.append(String.format("%02x", b[k]));
        return sb.toString();
    }

    /** v0.9: verify the BLE-key entry points exist; missing -> ERR(E_UNSUPPORTED), no hooks (docs/14 s9) */
    private boolean checkSupported(ClassLoader cl) {
        try {
            Class<?> svc = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Class.forName("com.byd.ble.rssi.c", false, cl);
            Class.forName("com.byd.ble.channel.btkey.connect.b", false, cl);
            boolean hasSend = false, hasReq = false;
            for (Method m : svc.getDeclaredMethods()) {
                if (m.getName().equals("onSendBtKeyCmd")) hasSend = true;
                if (m.getName().equals("requestConnect")) hasReq = true;
            }
            if (!hasSend || !hasReq) throw new Throwable("BtKeyService methods missing send=" + hasSend + " req=" + hasReq);
            return true;
        } catch (Throwable t) {
            log("E_UNSUPPORTED: " + t);
            if (!sUnsupportedReported) {
                sUnsupportedReported = true;
                try {
                    Intent i = newEvent("ERR");
                    i.putExtra("code", "E_UNSUPPORTED");
                    i.putExtra("detail", String.valueOf(t));
                    sendEvent(i);
                } catch (Throwable t2) { }
            }
            return false;
        }
    }

    /** HB 1 Hz only while G sent a CMD within the last 60 s; also re-reports HELLO when autoMac changes */
    private static void startHbLoop() {
        if (sHbStarted) return;
        sHbStarted = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(1000L);
                    } catch (Throwable te) { return; }
                    try {
                        ClassLoader cl = sCl;
                        if (cl == null) continue;
                        String mac = autoMac();
                        if (!mac.equals(sHelloAutoMac)) emitHello("autoMac change");
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (sLastGuardCmdAt <= 0 || now - sLastGuardCmdAt > 60000L) continue;
                        boolean conn = false, ready = false, ok = false, mon = false;
                        float avg = 0f; int n = 0;
                        try {
                            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
                            Object svc = svcCls.getMethod("getInstance").invoke(null);
                            if (svc != null) {
                                conn = (Boolean) svcCls.getMethod("isBleConnected").invoke(svc);
                                ready = (Boolean) svcCls.getMethod("isBleReady").invoke(svc);
                                ok = (Boolean) svcCls.getMethod("isBtKeyServiceHasSuccess").invoke(svc);
                            }
                            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
                            Object r = rssiCls.getMethod("getInstance").invoke(null);
                            if (r != null) {
                                mon = (Boolean) rssiCls.getMethod("isMonitoring").invoke(r);
                                avg = ((Number) rssiCls.getMethod("getAverageRssi").invoke(r)).floatValue();
                                n = ((Number) rssiCls.getMethod("getSampleCount").invoke(r)).intValue();
                            }
                        } catch (Throwable t2) { }
                        Intent i = newEvent("HB");
                        i.putExtra("conn", conn);
                        i.putExtra("ready", ready);
                        i.putExtra("success", ok);
                        i.putExtra("rssiMon", mon);
                        i.putExtra("avg", avg);
                        i.putExtra("n", n);
                        i.putExtra("ts", System.currentTimeMillis());
                        sendEvent(i);
                    } catch (Throwable t3) { }
                }
            }
        }, "proxmod-hb");
        t.setDaemon(true);
        t.start();
    }
}

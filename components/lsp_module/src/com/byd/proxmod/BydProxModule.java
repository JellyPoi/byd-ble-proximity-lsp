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
                                probe(cl);
                                installWatch(cl);
                                if (app instanceof Context) registerCmdReceiver((Context) app);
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

            // ---- v0.8: register car-condition listener once at startup (change -> LOCK event) ----
            ensureCarCondListener(cl, "install");

            log("W all installed");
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
            log("H3 rssi.startMonitoring called (wasMonitoring=" + mon + ")");
            if (!mon) rssiCls.getMethod("startMonitoring").invoke(r);
        } catch (Throwable t) {
            logE("startRssiMonitor", t);
        }
    }

    private void stopRssiMonitor(ClassLoader cl) {
        try {
            Class<?> rssiCls = Class.forName("com.byd.ble.rssi.c", false, cl);
            Object r = rssiCls.getMethod("getInstance").invoke(null);
            rssiCls.getMethod("stopMonitoring").invoke(r);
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
            if (svc != null) svcCls.getMethod("onSendBtKeyCmd", int.class).invoke(svc, id);
        } catch (Throwable t) {
            logE("sendBtKeyCmd " + id, t);
        }
    }

    private void connectNow(ClassLoader cl) {
        try {
            Class<?> svcCls = Class.forName("com.byd.ble.channel.btkey.connect.BtKeyService", false, cl);
            Object svc = svcCls.getMethod("getInstance").invoke(null);
            Class<?> bCls = Class.forName("com.byd.ble.channel.btkey.connect.b", false, cl);
            Object req = bCls.getMethod("newImExplicitConnect").invoke(null);
            Object ret = svcCls.getMethod("requestConnect", bCls).invoke(svc, req);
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
            Object ret = svcCls.getMethod("requestConnect", bCls).invoke(svc, req);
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
            Intent i = new Intent(ACTION_EV);
            i.setPackage(GUARD_PKG);
            i.putExtra("ev", "LOCK");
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
            Context ctx = sAppCtx;
            if (ctx != null) ctx.sendBroadcast(i);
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
                                QueryWaiter w = sQueryWaiter;
                                if (w != null) {
                                    w.status = cc;
                                    w.cbAt = now;
                                    w.cbThread = Thread.currentThread().getName();
                                    w.latch.countDown();
                                } else if (!desc.equals(sLastDesc)) {
                                    sLastDesc = desc;
                                    emitLockEvent("cb", cc);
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
                if (got && w.status != null) {
                    String desc = describeCarCondition(w.status);
                    sLastDesc = desc;
                    log("LOCKQ done src=" + src + " dt=" + dt + "ms cbThread=" + w.cbThread + " lock=" + lockOf(w.status) + " " + desc);
                    emitLockEvent(src, w.status);
                } else {
                    log("LOCKQ timeout src=" + src + " dt=" + dt + "ms -> lock=unknown");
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
                        log("CMD rx: " + cmd + " id=" + intent.getIntExtra("id", 0));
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
            try {
                Method m = Context.class.getMethod("registerReceiver",
                        BroadcastReceiver.class, IntentFilter.class, int.class);
                m.invoke(ctx, r, f, 0x2 /* RECEIVER_EXPORTED */);
            } catch (NoSuchMethodException e) {
                ctx.registerReceiver(r, f);
            }
            log("CMD receiver registered action=" + ACTION_CMD);
        } catch (Throwable t) {
            logE("register CMD receiver", t);
        }
    }
}

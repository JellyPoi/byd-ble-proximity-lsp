package com.byd.proxmod;

import android.app.Instrumentation;
import android.os.Process;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * byd-ble-proximity-lsp · LSPosed module v0.3
 * E2: prove injection into official 9.19.0 (com.byd.aeri.caranywhere, SecNeo/爱加密 shell) on Android 15.
 * E3: reflectively probe the BLE-key classes/methods (v0.2, done).
 * v0.3: read-only WATCH hooks on the BLE key / RSSI pipeline (no behaviour change; logs capped per method).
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
                                ClassLoader cl = null;
                                if (app != null) cl = app.getClass().getClassLoader();
                                if (cl == null) cl = lp.classLoader;
                                log("E2 app created: " + (app == null ? "null" : app.getClass().getName())
                                        + " cl=" + (cl == null ? "null" : cl.getClass().getName()));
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

    // ---------------- v0.3 watch hooks (read-only) ----------------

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

    private void installWatch(ClassLoader cl) {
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

            // ---- BLE key service: scan / connect / disconnect ----
            watch(cl, "BtSvc", "com.byd.ble.channel.btkey.connect.BtKeyService", new String[]{
                    "androidStartBleScan", "androidStopBleScan",
                    "directConnect", "doConnectOneDevice", "connectOneDevice",
                    "disconnectCurrentLink", "disconnectIfNeed", "closeBleManagerConnect",
                    "triggerBtConnect", "backgroundDirectConnectWithoutUpdateUI",
                    "explicitConnectWithUpdateUI", "imExplicitConnectWithoutUpdateUI",
                    "broadcastBtKeyConnectFail", "broadcastBtKeyScanFail",
                    "handleScanFailedByErrorCode", "callbackScanConnect",
                    "checkMacMatch", "checkCarConditionIsSatisfied"
            }, WATCH_CAP);

            // ---- channel manager: entry points / state ----
            watch(cl, "ChanMgr", "com.byd.ble.channel.BydBleChannelManager", new String[]{
                    "triggerForegroundExplicitBtConnect", "triggerBackgroundSilentBtConnect",
                    "doExplicitConnect", "doBackgroundConnect",
                    "onBtKeyConnectStateChanged", "onBtKeyConnectFail",
                    "notifyListeners", "doOnChangeCallback"
            }, WATCH_CAP);

            // ---- GATT manager: write / rssi read ----
            watch(cl, "BleMgr", "com.byd.ble.channel.btkey.btcom.BtKeyBleManger", new String[]{
                    "send", "sendV2", "readRssiPublic",
                    "setCustomMtu", "setOverrideMtu", "onDiscoverFailed"
            }, WATCH_CAP);

            log("W all installed");
        } catch (Throwable t) {
            logE("installWatch", t);
        }
    }
}

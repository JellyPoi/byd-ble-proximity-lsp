package com.byd.proxmod;

import android.app.Instrumentation;
import android.os.Process;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.lang.reflect.Method;

/**
 * byd-ble-proximity-lsp · LSPosed module v0.1
 * E2: prove injection into official 9.19.0 (com.byd.aeri.caranywhere, SecNeo/爱加密 shell).
 * E3: reflectively probe the BLE-key classes/methods the old bridge (GuardBridge R14) used.
 *
 * Safety rule learned from BydNearbyHook (9.19 + SecNeo):
 *   NEVER Class.forName/load target classes inside handleLoadPackage() — the shell has not
 *   finished initialising the app class loader at that point (SIGSEGV in libDexHelper).
 *   All target-class work is deferred until Instrumentation.callApplicationOnCreate() returns.
 *
 * v0.1 only does Class.forName(name, false, cl) + list declared methods (no invocation of
 * target code), so it cannot change app behaviour.
 */
public class BydProxModule implements IXposedHookLoadPackage {
    private static final String TAG = "BydProxMod: ";
    private static final String TARGET = "com.byd.aeri.caranywhere";

    private static final boolean DO_HOOKS = true; // 0.2: hook Instrumentation.callApplicationOnCreate and probe BLE classes (main process only)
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
                if (cn.endsWith(".BtKeyService") || cn.endsWith("BydBleChannelManager")
                        || cn.endsWith("BtKeyBleManger") || cn.endsWith("BtKeyUtils")
                        || cn.endsWith("rssi.c")) {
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
}

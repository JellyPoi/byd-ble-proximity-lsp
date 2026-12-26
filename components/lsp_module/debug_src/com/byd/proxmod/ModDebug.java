package com.byd.proxmod;

import android.os.SystemClock;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * v0.21.0 D9 debug-only outbound frame probe (compiled ONLY with GUARD_DEBUG=1; release uses no-op stub).
 * Default OFF; enable via: am broadcast -a com.byd.proxmod.CMD --es cmd dbg_send_probe --ez on true
 * Hooks BleMgr.send / sendV2, logs origin=g|app, frame bytes and caller stack (first 9 frames).
 * Reason: 21:27:34.173 official lock went through BleKeyUtils -> BleMgr.send(5bb5...) and never
 * called BtKeyService.onSendBtKeyCmd, so APP_CMD stayed 0. This probe confirms the official lock path.
 */
public final class ModDebug {
    public static final boolean ENABLED = true;
    private static volatile boolean sProbe = false;
    private static volatile long sGuardMarkAt = 0L;

    private ModDebug() { }

    private static void log(String s) {
        try {
            XposedBridge.log("BydProxMod: DBG " + s);
        } catch (Throwable t) {
        }
    }

    public static void install(final ClassLoader cl) {
        try {
            Class<?> mgr = Class.forName("com.byd.ble.channel.btkey.btcom.BtKeyBleManger", false, cl);
            hookOne(mgr, "send");
            hookOne(mgr, "sendV2");
            log("installed BleMgr send probe hook (default OFF; CMD dbg_send_probe on)");
        } catch (Throwable t) {
            log("install probe FAILED " + t);
        }
    }

    private static void hookOne(Class<?> mgr, final String name) {
        try {
            boolean exists = false;
            for (java.lang.reflect.Method m : mgr.getDeclaredMethods()) {
                if (m.getName().equals(name)) { exists = true; break; }
            }
            if (!exists) return;
            XposedBridge.hookAllMethods(mgr, name, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!sProbe) return;
                    try {
                        byte[] b = null;
                        if (p.args != null && p.args.length > 0 && p.args[0] instanceof byte[]) b = (byte[]) p.args[0];
                        long now = SystemClock.elapsedRealtime();
                        boolean g = sGuardMarkAt > 0 && now - sGuardMarkAt <= 1200L;
                        StringBuilder st = new StringBuilder();
                        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                        for (int i = 2; i < Math.min(stack.length, 11); i++) {
                            st.append(stack[i].getClassName()).append('.').append(stack[i].getMethodName()).append("<-");
                        }
                        log("BleMgr." + name + " origin=" + (g ? "g" : "app") + " bytes=" + hex(b)
                                + " caller=" + st);
                    } catch (Throwable t) {
                    }
                }
            });
        } catch (Throwable t) {
            log("hook " + name + " failed " + t);
        }
    }

    public static boolean handleCmd(String cmd, android.content.Intent intent) {
        if ("dbg_send_probe".equals(cmd)) {
            setProbe(intent == null || intent.getBooleanExtra("on", true));
            return true;
        }
        return false;
    }

    public static void setProbe(boolean on) {
        sProbe = on;
        log("send probe " + (on ? "ON" : "OFF"));
    }

    public static void noteGuardSend(int id) {
        sGuardMarkAt = SystemClock.elapsedRealtime();
    }

    private static String hex(byte[] b) {
        if (b == null) return "null";
        StringBuilder sb = new StringBuilder("bytes[").append(b.length).append("]=");
        for (int i = 0; i < Math.min(b.length, 32); i++) sb.append(String.format("%02x", b[i]));
        if (b.length > 32) sb.append("..");
        return sb.toString();
    }
}

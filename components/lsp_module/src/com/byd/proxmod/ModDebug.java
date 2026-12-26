package com.byd.proxmod;

/**
 * v0.21.0 D9 release stub: NO debug hook, NO logging strings.
 * Debug builds replace this file with components/lsp_module/debug_src/com/byd/proxmod/ModDebug.java
 * (build.sh / build_v021.py exclude this stub when GUARD_DEBUG=1).
 */
public final class ModDebug {
    public static final boolean ENABLED = false;

    private ModDebug() { }

    public static void install(ClassLoader cl) { }

    public static void setProbe(boolean on) { }

    public static void noteGuardSend(int id) { }
}

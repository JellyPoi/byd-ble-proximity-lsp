package com.byd.proxmod;

/**
 * v0.21.0 D9 release stub: NO debug hook and NO debug command strings (review 03:45 R2: the
 * dbg_send_probe literal lives only in debug_src/ModDebug.java so release dex does not contain it).
 * Debug builds replace this file with components/lsp_module/debug_src/com/byd/proxmod/ModDebug.java.
 */
public final class ModDebug {
    public static final boolean ENABLED = false;

    private ModDebug() { }

    public static void install(ClassLoader cl) { }

    public static void noteGuardSend(int id) { }

    public static boolean handleCmd(String cmd, android.content.Intent intent) {
        return false;
    }
}

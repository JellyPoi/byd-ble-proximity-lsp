package com.byd.proxguard;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * v0.21.0 UI round (R-2): runtime root probe (replaces the manual "no-root cold start" switch).
 *  - first checks whether an su binary exists at all (avoid a pointless root-manager prompt);
 *  - then runs `su -c id` with a hard 2 s timeout (RootRules.PROBE_TIMEOUT_MS);
 *  - callers run this off the main thread and post the result back.
 * All errors are "no root", never an exception to the user.
 */
public final class RootDetect {
    public static final class Result {
        public final int state;
        public final String detail;
        public Result(int state, String detail) { this.state = state; this.detail = detail; }
    }

    private RootDetect() { }

    private static boolean hasSuBinary() {
        try {
            String[] fixed = {
                    "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
                    "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/magisk/su", "/data/adb/ap/bin/su"
            };
            for (String p : fixed) {
                try {
                    if (new File(p).exists()) return true;
                } catch (Throwable t) {
                }
            }
            String path = System.getenv("PATH");
            if (path != null) {
                for (String d : path.split(":")) {
                    if (d == null || d.length() == 0) continue;
                    try {
                        if (new File(d, "su").exists()) return true;
                    } catch (Throwable t) {
                    }
                }
            }
        } catch (Throwable t) {
        }
        return false;
    }

    /** Blocking probe; call from a worker thread. Never throws. */
    public static Result detect() {
        try {
            if (!hasSuBinary()) {
                return new Result(RootRules.NO, "su binary not found");
            }
            Process p = null;
            try {
                ProcessBuilder pb = new ProcessBuilder("su", "-c", "id");
                pb.redirectErrorStream(true);
                p = pb.start();
                final Process fp = p;
                final StringBuilder sb = new StringBuilder();
                Thread rd = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            BufferedReader br = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                            String l;
                            while ((l = br.readLine()) != null) {
                                if (sb.length() < 512) sb.append(l).append('\n');
                            }
                        } catch (Throwable t) {
                        }
                    }
                });
                rd.setDaemon(true);
                rd.start();
                boolean done = p.waitFor(RootRules.PROBE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (!done) {
                    try { p.destroy(); } catch (Throwable t) { }
                    return new Result(RootRules.NO, "su id timed out after " + RootRules.PROBE_TIMEOUT_MS + "ms (no grant?)");
                }
                rd.join(200);
                String out = sb.toString().trim();
                int code = -1;
                try { code = p.exitValue(); } catch (Throwable t) {
                }
                int st = RootRules.fromProbe(true, false, code, out);
                return new Result(st, st == RootRules.YES ? "uid=0" : ("su id exit=" + code + " out=" + out));
            } catch (Throwable t) {
                if (p != null) {
                    try { p.destroy(); } catch (Throwable t2) { }
                }
                return new Result(RootRules.NO, "su exec failed: " + t);
            }
        } catch (Throwable t) {
            return new Result(RootRules.NO, "probe error: " + t);
        }
    }
}

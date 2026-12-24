package com.byd.proxguard;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Root command channel: "su -M -c <cmd>" (Magisk global mount namespace), fallback "su -c <cmd>".
 * All commands run on one background thread; callbacks are invoked on that thread
 * (callers must post back to their own handler).
 */
public final class RootShell {
    public interface Cb {
        void onDone(int code, String out);
    }

    private static final ExecutorService EX = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "guard-root");
            t.setDaemon(true);
            return t;
        }
    });

    private static volatile String[] sSu = null;   // prefix args, null = not probed yet
    private static volatile boolean sProbed = false;

    private RootShell() { }

    public static void exec(final String cmd, final Cb cb) {
        EX.execute(new Runnable() {
            @Override
            public void run() {
                Result r = runCmd(cmd);
                try {
                    cb.onDone(r.code, r.out);
                } catch (Throwable t) {
                }
            }
        });
    }

    private static final class Result {
        final int code;
        final String out;
        Result(int c, String o) { code = c; out = o; }
    }

    private static synchronized String[] probe() {
        if (sProbed) return sSu;
        sProbed = true;
        String[][] cands = {{"su", "-M", "-c"}, {"su", "-c"}};
        for (String[] c : cands) {
            Result r = execRaw(c, "id");
            if (r.code == 0 && r.out != null && r.out.contains("uid=0")) {
                sSu = c;
                return sSu;
            }
        }
        sSu = null;
        return null;
    }

    private static Result runCmd(String cmd) {
        String[] su = probe();
        if (su == null) return new Result(127, "su unavailable or denied");
        return execRaw(su, cmd);
    }

    private static Result execRaw(String[] prefix, String cmd) {
        Process p = null;
        try {
            String[] args = new String[prefix.length + 1];
            System.arraycopy(prefix, 0, args, 0, prefix.length);
            args[prefix.length] = cmd;
            ProcessBuilder pb = new ProcessBuilder(args);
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
                            if (sb.length() < 4000) sb.append(l).append('\n');
                        }
                    } catch (Throwable t) {
                    }
                }
            });
            rd.setDaemon(true);
            rd.start();
            boolean done = p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                try { p.destroy(); } catch (Throwable t) { }
                return new Result(-3, "timeout: " + cmd);
            }
            rd.join(300);
            return new Result(p.exitValue(), sb.toString().trim());
        } catch (Throwable t) {
            if (p != null) {
                try { p.destroy(); } catch (Throwable t2) { }
            }
            return new Result(-1, String.valueOf(t));
        }
    }
}

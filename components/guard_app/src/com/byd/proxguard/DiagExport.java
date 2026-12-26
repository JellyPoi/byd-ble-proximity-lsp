package com.byd.proxguard;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * v0.21.0 D10: diagnostic package export (zip):
 *   info.txt (version/anchor/derived/flags/status, MAC masked)
 *   guard.log + guard-*.log shards (segmented, redacted)
 *   usage/usage-yyyyMMdd.log (full 7-day logs, redacted)
 *   module_logcat.txt / lsposed_log.txt (best-effort via root; empty if unavailable)
 * Redaction: MAC -> last 4 hex digits, IPv4 -> x.x.x.x.
 */
public final class DiagExport {
    public static final String AUTHORITY = "com.byd.proxguard.diag";
    public static final String DIR_NAME = "diag";

    private DiagExport() { }

    public static File create(Context ctx) throws Exception {
        File dir = new File(ctx.getCacheDir(), DIR_NAME);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) throw new Exception("mkdir diag failed");
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File zip = new File(dir, "ProxGuard-diag-" + stamp + ".zip");
        ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zip)));
        try {
            putText(zos, "info.txt", buildInfo(ctx));
            File files = ctx.getFilesDir();
            File[] fs = files.listFiles();
            if (fs != null) {
                ArrayList<File> guards = new ArrayList<File>();
                for (File f : fs) {
                    String n = f.getName();
                    if (f.isFile() && (n.equals("guard.log") || (n.startsWith("guard-") && n.endsWith(".log")))) {
                        guards.add(f);
                    }
                }
                Collections.sort(guards, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(a.lastModified(), b.lastModified());
                    }
                });
                for (File f : guards) copySanitized(zos, f, f.getName());
            }
            File usageDir = new File(files, "usage");
            File[] us = usageDir.listFiles();
            if (us != null) {
                ArrayList<File> usage = new ArrayList<File>();
                for (File f : us) {
                    if (f.isFile() && f.getName().startsWith("usage-") && f.getName().endsWith(".log")) usage.add(f);
                }
                Collections.sort(usage, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return a.getName().compareTo(b.getName());
                    }
                });
                // review 03:45 (三.6): export only the most recent 3 days of usage (4.5 MB/day -> 7 days too large
                // to share); the device itself still keeps the full 7 days.
                String[] unames = new String[usage.size()];
                for (int i = 0; i < usage.size(); i++) unames[i] = usage.get(i).getName();
                java.util.List<String> older = UsageFormat.toDelete(unames, System.currentTimeMillis(), 3);
                for (File f : usage) {
                    if (older.contains(f.getName())) continue;
                    copySanitized(zos, f, "usage/" + f.getName());
                }
            }
            // Best-effort module logs (require root; the LSPosed module logs via XposedBridge/VectorLegacyBridge).
            // v0.21.0 UI R-2: only attempt su when the runtime probe found root (avoid a root-manager prompt).
            boolean rootOk = false;
            try { rootOk = RootRules.useRoot(GuardEngine.get(ctx).rootState()); } catch (Throwable t) { }
            if (rootOk) {
                String mod = runSu("logcat -d -t 4000 | grep -E 'BydProxMod|ProxGuard' | tail -n 1200");
                if (mod != null && mod.length() > 0) putText(zos, "module_logcat.txt", mod);
                // LSPosed log may contain other apps/modules -> only keep lines from our module tag (BydProxMod)
                String lsp = runSu("for f in $(ls -t /data/adb/lspd/log/* 2>/dev/null | head -3); do grep -h BydProxMod \"$f\"; done | tail -n 1500");
                if (lsp != null && lsp.length() > 0) putText(zos, "lsposed_log_tail.txt", lsp);
            } else {
                putText(zos, "module_logcat.txt", "(root=false: module logcat/LSPosed log not collected)\n");
            }
        } finally {
            try { zos.close(); } catch (Throwable t) { }
        }
        return zip;
    }

    private static String buildInfo(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("ProxGuard diagnostic package\n");
        sb.append("package=").append(ctx.getPackageName()).append('\n');
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            sb.append("versionName=").append(pi.versionName).append('\n');
            sb.append("versionCode=").append(pi.versionCode).append('\n');
        } catch (Throwable t) {
            sb.append("version=? ").append(t).append('\n');
        }
        sb.append("exportTime=").append(new Date()).append('\n');
        SharedPreferences sp = ctx.getSharedPreferences("guard", Context.MODE_PRIVATE);
        int u = sp.getInt("unlock_fire", Thresholds.DEFAULT_UNLOCK_FIRE);
        int l = sp.getInt("lock_fire", Thresholds.DEFAULT_LOCK_FIRE);
        sb.append("anchors_unlock_fire=").append(u).append('\n');
        sb.append("anchors_lock_fire=").append(l).append('\n');
        sb.append("derived=").append(Thresholds.derivedText(Thresholds.of(u, l))).append('\n');
        sb.append("enabled=").append(sp.getBoolean("enabled", false)).append('\n');
        int rootSt = RootRules.UNKNOWN;
        try { rootSt = GuardEngine.get(ctx).rootState(); } catch (Throwable t) { }
        sb.append("root_detect=").append(rootSt == RootRules.YES ? "yes" : (rootSt == RootRules.NO ? "no" : "unknown"))
                .append(" (auto-detected at runtime; no manual no-root switch since v0.21.0 UI round)\n");
        sb.append("log_level=").append(sp.getInt("log_level", LogRules.DEFAULT_LEVEL))
                .append(" (").append(LogRules.levelName(sp.getInt("log_level", LogRules.DEFAULT_LEVEL))).append(")\n");
        sb.append("usage_included_days=3 (full 7 days kept on device)\n");
        sb.append("anchor_preheat=").append(sp.getBoolean("anchor_preheat", false)).append('\n');
        sb.append("fgs_window_on_pull=").append(sp.getBoolean("fgs_window_on_pull", false)).append('\n');
        sb.append("pi_near_fallback=").append(sp.getBoolean("pi_near_fallback", true)).append('\n');
        String mac = sp.getString("auto_mac", "");
        sb.append("auto_mac(masked)=").append(mac.length() >= 5 ? DiagRules.maskMac(mac) : "-").append('\n');
        try {
            sb.append("status:\n").append(GuardEngine.get(ctx).statusText()).append('\n');
        } catch (Throwable t) {
            sb.append("status err ").append(t).append('\n');
        }
        return sb.toString();
    }

    private static void putText(ZipOutputStream zos, String name, String text) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        OutputStreamWriter w = new OutputStreamWriter(zos, "UTF-8");
        w.write(DiagRules.sanitize(text));
        w.flush();
        zos.closeEntry();
    }

    private static void copySanitized(ZipOutputStream zos, File f, String entry) throws Exception {
        zos.putNextEntry(new ZipEntry(entry));
        OutputStreamWriter w = new OutputStreamWriter(zos, "UTF-8");
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                w.write(DiagRules.sanitize(line));
                w.write('\n');
            }
        } finally {
            br.close();
        }
        w.flush();
        zos.closeEntry();
    }

    private static String runSu(String cmd) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-M", "-c", cmd);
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
                            if (sb.length() < 600 * 1024) sb.append(l).append('\n');
                        }
                    } catch (Throwable t) {
                    }
                }
            });
            rd.setDaemon(true);
            rd.start();
            boolean done = p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                try { p.destroy(); } catch (Throwable t) { }
                return null;
            }
            rd.join(500);
            return sb.toString();
        } catch (Throwable t) {
            if (p != null) {
                try { p.destroy(); } catch (Throwable t2) { }
            }
            return null;
        }
    }
}

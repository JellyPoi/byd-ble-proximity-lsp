package com.byd.proxguard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v0.21.0 D10: diagnostic export redaction helpers (pure Java, host-testable).
 * MAC keeps only the last 4 hex digits (same shape as GuardEngine.maskMac: **:**:**:**:D6:F2);
 * IPv4 is masked; no VIN/account/phone is ever written by G logs, but regexes still sanitize.
 */
public final class DiagRules {
    private static final Pattern MAC = Pattern.compile("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b");
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    private DiagRules() { }

    public static String maskMac(String mac) {
        if (mac == null || mac.length() < 5) return String.valueOf(mac);
        return "**:**:**:" + mac.substring(mac.length() - 5).toUpperCase(java.util.Locale.US);
    }

    public static String redactMacs(String s) {
        if (s == null || s.length() == 0) return s;
        Matcher m = MAC.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(maskMac(m.group())));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String redactIps(String s) {
        if (s == null || s.length() == 0) return s;
        return IPV4.matcher(s).replaceAll("x.x.x.x");
    }

    /** Redact MAC + IPv4 line by line. */
    public static String sanitize(String s) {
        return redactIps(redactMacs(s));
    }
}

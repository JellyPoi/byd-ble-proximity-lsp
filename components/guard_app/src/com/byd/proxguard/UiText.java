package com.byd.proxguard;

/**
 * v0.21.0 UI round (R-1/R-2/R-3/R-5): user-facing Chinese copy helpers (pure Java, host-testable).
 * No internal identifiers (armed / FK / st= / derived / raw keys) may leak through these helpers.
 */
public final class UiText {
    // mirrors of GuardEngine state values (kept local so host tests don't need Android classes)
    public static final int UI_ST_IDLE = 0;
    public static final int UI_ST_ARMED = 1;
    public static final int UI_ST_NEAR = 2;
    public static final int UI_ST_LAUNCHED = 3;
    public static final int UI_ST_WATCH_LEFT = 4;
    public static final int UI_ST_COOLDOWN = 5;

    // CDM association kinds
    public static final int CDM_OS = 0;
    public static final int CDM_UNAVAILABLE = 1;
    public static final int CDM_NONE = 2;
    public static final int CDM_OK = 3;

    private UiText() { }

    /** Top-of-screen Chinese summary: "未启用" / "已启用 · 待命中" / "已启用 · 用车中" ... */
    public static String friendlyStatus(boolean enabled, boolean unsupported, int state, int fk, boolean linkLost) {
        if (!enabled) return "未启用";
        if (unsupported) return "已启用 · 当前设备不受支持";
        if (state == UI_ST_WATCH_LEFT) {
            return linkLost ? "已启用 · 用车中（正在重连）" : "已启用 · 用车中";
        }
        if (state == UI_ST_NEAR || state == UI_ST_LAUNCHED) return "已启用 · 连接中";
        if (state == UI_ST_COOLDOWN) return "已启用 · 稍后重试";
        if (state == UI_ST_ARMED) return "已启用 · 待命中";
        // IDLE
        if (fk == FactRules.FK_IN_USE) return "已启用 · 用车中";
        if (fk == FactRules.FK_LEFT_OBSERVED) return "已启用 · 已离开";
        return "已启用 · 待命中";
    }

    /** Root environment line under the master switch. */
    public static String rootEnv(int state, boolean detecting) {
        if (detecting) return "运行环境：正在检测 root…";
        if (state == RootRules.YES) return "运行环境：已检测到 root（冷启动 BYD App 可用）";
        if (state == RootRules.NO) {
            return "运行环境：未检测到 root —— HyperOS 息屏冷启动可能失败；请保持 BYD App 在后台并加锁，不要划掉/清理后台";
        }
        return "运行环境：尚未检测（启用守候或点「重新检测」时自动检测）";
    }

    /** Short CDM state without prefix: 未关联 / 已关联（name）/ 需 Android 12 及以上系统 / 系统不支持设备关联. */
    public static String cdmState(int kind, String name) {
        switch (kind) {
            case CDM_OS: return "需 Android 12 及以上系统";
            case CDM_UNAVAILABLE: return "系统不支持设备关联";
            case CDM_OK:
                if (name != null && name.trim().length() > 0) return "已关联（" + name.trim() + "）";
                return "已关联";
            default: return "未关联";
        }
    }

    /** Full CDM line used in diagnostics/status: "车辆关联：未关联". */
    public static String cdmFull(int kind, String name) {
        return "车辆关联：" + cdmState(kind, name);
    }

    /** "开始使用前" checklist permission line. */
    public static String permLine(int granted, int total) {
        if (granted >= total) return "① 系统权限（" + total + " 项）：已完成 ✓";
        return "① 系统权限（" + total + " 项）：未完成（已授权 " + granted + "/" + total + "）";
    }

    /** R-8.1: single "app settings" shortcut hint (the old battery-optimization list button was useless). */
    public static final String KEEP_ALIVE_HINT = "在「应用设置」里可把省电策略设为「无限制」，并设置权限、自启动/后台弹出界面";

    /** Keepalive line: detectable items (battery unrestricted / notifications) + manual items reminder. */
    public static String keepAliveLine(boolean batteryOk, boolean notifOk) {
        String manual = "自启动/后台弹出界面需在「应用设置」中确认";
        if (batteryOk && notifOk) {
            return "③ 后台保活：可检测项通过 ✓（省电策略：无限制；通知：已开启）；" + manual;
        }
        StringBuilder sb = new StringBuilder("③ 后台保活：未完成 —— ");
        if (!batteryOk) sb.append("省电策略未设为「无限制」");
        if (!batteryOk && !notifOk) sb.append("；");
        if (!notifOk) sb.append("通知权限未开启");
        sb.append("；").append(manual);
        return sb.toString();
    }

    /** R-8 confirm #1: shown when the OS has no CompanionDeviceManager (enable still allowed). */
    public static final String CDM_UNSUPPORTED_NOTE = "系统不支持车辆关联：仍可启用，但息屏后自动靠近/离开可能无法触发";

    /** R-8.3: threshold hints (direction matters: lower dBm = stronger signal = farther reach). */
    public static final String HINT_UNLOCK = "靠近解锁（dBm）：数值越负（如 -85）越灵敏——离车更远就解锁；越接近 0（如 -60）越保守——要走得更近才解锁。";
    public static final String HINT_LOCK = "离开上锁（dBm）：数值越接近 0（如 -75）越早锁——离车稍远就上锁；越负（如 -90）越晚锁——要走得更远才上锁。";
    public static final String HINT_DIFF = "上锁值比解锁值低 7～17（常用 8～10；差 15 也可以）。";

    /** Checklist heading with completed count out of 3. */
    public static String checklistTitle(int done, int total) {
        if (done >= total) return "开始使用前 · 必做项已完成 ✓";
        return "开始使用前 · 还有 " + (total - done) + " 项未完成";
    }

    /** Log level dialog descriptions (indexed by LogRules level: DETAIL=0, DAILY=1, COMPACT=2). */
    public static String logLevelTitle(int level) {
        if (level == LogRules.LEVEL_DETAIL) return "详细";
        if (level == LogRules.LEVEL_COMPACT) return "精简";
        return "标准（推荐）";
    }

    public static String logLevelDesc(int level) {
        if (level == LogRules.LEVEL_DETAIL) {
            return "在标准基础上记录每条 RSSI / PI 样本与心跳；最占空间，排查信号/距离后建议切回标准";
        }
        if (level == LogRules.LEVEL_COMPACT) {
            return "只保留警告/错误，以及解锁、上锁、离开、连接失败等关键事件；最省空间";
        }
        return "关键事件 + 状态变化 + 警告/错误；不含逐条信号样本，够日常排查";
    }

    public static String logLevelToast(int level) {
        if (level == LogRules.LEVEL_DETAIL) return "日志级别已切换为：详细（会记录每条信号样本，最占空间）";
        if (level == LogRules.LEVEL_COMPACT) return "日志级别已切换为：精简（仅警告/错误与关键事件）";
        return "日志级别已切换为：标准（关键事件与警告/错误）";
    }

    /**
     * R-7: short, actionable inline error for the threshold inputs (main UI). null when valid.
     * Wording uses 大于/小于 instead of math symbols; derived values are NOT shown on the main screen.
     */
    public static String anchorErrorShort(int u, int l) {
        if (u < Thresholds.MIN_RSSI || u > Thresholds.MAX_RSSI || l < Thresholds.MIN_RSSI || l > Thresholds.MAX_RSSI) {
            return "两个值都需在 -100 到 -30 之间（未应用）";
        }
        if (l > u - Thresholds.OFFSET_LOCK_PREP || l < u - Thresholds.OFFSET_PULL_ABS) {
            int lo = u - Thresholds.OFFSET_PULL_ABS;
            int hi = u - Thresholds.OFFSET_LOCK_PREP;
            return "上锁阈值应比解锁阈值低 7～17：当前解锁 " + u + "，上锁应在 " + lo + " 到 " + hi + " 之间（未应用）";
        }
        return null;
    }

    /**
     * v0.21.6 B-001: first-screen hook-version line.
     * hooked blank -> not connected yet; equal -> OK line; different -> action hint (kill + reopen BYD App).
     */
    public static String hookVerLine(String installed, String hooked) {
        String in = installed == null ? "" : installed.trim();
        String hk = hooked == null ? "" : hooked.trim();
        if (hk.length() == 0) return "模块版本：尚未连接";
        if (hk.equals(in)) return "模块版本：" + in + "（官方 App 内已生效）";
        return "模块版本不一致：官方 App 内仍是 " + hk + "，已安装 " + in
                + "\n新版本还没生效。请手动结束 BYD App 进程后重新打开（最近任务里划掉，或重启手机），再靠近车辆即生效。";
    }

    /** v0.21.6 B-001: true when both versions are known and differ. */
    public static boolean verMismatch(String installed, String hooked) {
        String in = installed == null ? "" : installed.trim();
        String hk = hooked == null ? "" : hooked.trim();
        return in.length() > 0 && hk.length() > 0 && !in.equals(hk);
    }
}

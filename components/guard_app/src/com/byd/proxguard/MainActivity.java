package com.byd.proxguard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.bluetooth.le.ScanFilter;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * v0.21.0 UI round (user 04:05/04:13 + reviewer R-1..R-7):
 *  首屏 = 中文状态摘要 + 唯一主开关（启用守候）+ 运行环境（root 自动检测）+ 开始使用前清单（权限 / 关联车辆(必须) / 后台保活）；
 *  阈值只保留两个用户能决策的锚点（无派生值/公式/内部键）；高级（实验性）折叠；
 *  诊断与日志单独一区（日志级别单选对话框、导出/复制/清空、调试信息折叠——公式与派生值只在这里和日志/docs）。
 */
public class MainActivity extends Activity {
    private GuardEngine mEng;
    private static final int REQ_CDM_ASSOC = 2001;
    private static final String[] NEED_PERMS = new String[]{
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.POST_NOTIFICATIONS
    };
    private static final int COLOR_DESC = 0xFF808080;
    private static final int COLOR_HINT = 0xFFB26A00;
    private static final int COLOR_ERROR = 0xFFC62828;
    private static final int COLOR_CARD = 0x0D000000;
    private static final int COLOR_BANNER = 0x33FFC107;

    private TextView mStatusSummary, mStatusHint, mUnconfirmedTrace, mBannerText, mRootEnv, mChecklistTitle;
    private TextView mHookVer; // v0.21.6 B-001: hook version staleness line (grey OK / amber mismatch)
    private TextView mPermState, mCdmState, mKeepState, mAnchorRule, mLogLevelValue, mLogs, mDebugText;
    private TextView mAdvancedToggle, mDebugToggle, mCdmDiag;
    private LinearLayout mBannerRow, mAdvancedBox;
    private View mDebugBox;
    private Button mPermBtn, mCdmBtn;
    private Switch mEnable, mPiNear;
    private EditText mUnlockFire, mLockFire;
    private ScrollView mLogScroll;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private boolean mRefreshing = false;
    private boolean mAdvancedOpen = false;
    private boolean mDebugOpen = false;
    private int mLastCdmKind = -2;
    private volatile boolean mExporting = false;

    private final Runnable mRefresh = new Runnable() {
        @Override
        public void run() {
            refresh();
            mUi.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mEng = GuardEngine.get(this);
        requestNeededPermissions(false);
        setContentView(buildViews());
        mUi.post(mRefresh);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v0.7.6: whenever the UI is visible and the guard is enabled, make sure the persistent FGS runs.
        if (mEng != null && mEng.isEnabled()) GuardKeepService.start(this);
        observeExistingAssociations(); // v0.13: ensure CDM presence callbacks are subscribed after restart
        // v0.21.0 UI R-2: foreground re-probe of root (<= 2 s, cached; no root is only an info log)
        if (mEng != null) mEng.detectRootAuto("foreground");
        refresh();
    }

    @Override
    protected void onDestroy() {
        mUi.removeCallbacks(mRefresh);
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
        // R-8.2: after a request, if something is still missing AND the system will no longer show a
        // prompt (permanently denied), explain it and offer the app-settings shortcut.
        checkPermanentlyDeniedPermissions();
    }

    /**
     * R-8.2: automatic request only once on the very first launch (pref perm_auto_asked);
     * later the checklist "去授权" button (manual=true) requests only the missing permissions.
     */
    private void requestNeededPermissions(boolean manual) {
        List<String> missing = new ArrayList<String>();
        for (String p : NEED_PERMS) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (missing.isEmpty()) {
            if (manual) Toast.makeText(this, "权限已全部授予", Toast.LENGTH_SHORT).show();
            return;
        }
        android.content.SharedPreferences sp = getSharedPreferences("guard", MODE_PRIVATE);
        boolean requestedOnce = sp.getBoolean("perm_requested_once", false);
        if (!manual) {
            if (sp.getBoolean("perm_auto_asked", false)) return; // auto popup only on very first launch
            sp.edit().putBoolean("perm_auto_asked", true).putBoolean("perm_requested_once", true).apply();
            doRequestPermissions(missing);
            return;
        }
        List<String> permanentlyDenied = new ArrayList<String>();
        List<String> requestable = new ArrayList<String>();
        for (String p : missing) {
            boolean permanent;
            try {
                permanent = requestedOnce && !shouldShowRequestPermissionRationale(p);
            } catch (Throwable t) {
                permanent = false;
            }
            if (permanent) permanentlyDenied.add(p); else requestable.add(p);
        }
        if (!permanentlyDenied.isEmpty() && requestable.isEmpty()) {
            GuardLog.w("UI permissions permanently denied: " + permanentlyDenied);
            showPermissionSettingsDialog();
            return;
        }
        sp.edit().putBoolean("perm_requested_once", true).apply();
        if (!requestable.isEmpty()) doRequestPermissions(requestable);
    }

    private void doRequestPermissions(List<String> req) {
        try {
            requestPermissions(req.toArray(new String[0]), 100);
        } catch (Throwable t) {
            GuardLog.w("requestPermissions ex " + t);
        }
    }

    private List<String> missingPermissions() {
        List<String> missing = new ArrayList<String>();
        for (String p : NEED_PERMS) {
            try {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
            } catch (Throwable t) {
                missing.add(p);
            }
        }
        return missing;
    }

    private boolean anyPermanentlyDenied(List<String> missing) {
        boolean requestedOnce = getSharedPreferences("guard", MODE_PRIVATE).getBoolean("perm_requested_once", false);
        if (!requestedOnce) return false;
        for (String p : missing) {
            try {
                if (!shouldShowRequestPermissionRationale(p)) return true;
            } catch (Throwable t) {
            }
        }
        return false;
    }

    private void checkPermanentlyDeniedPermissions() {
        List<String> missing = missingPermissions();
        if (!missing.isEmpty() && anyPermanentlyDenied(missing)) {
            GuardLog.w("UI permissions permanently denied (after request): " + missing);
            showPermissionSettingsDialog();
        }
    }

    private void showPermissionSettingsDialog() {
        new AlertDialog.Builder(this)
                .setTitle("需要手动允许权限")
                .setMessage("权限已被拒绝且不再弹窗，请点「应用设置」手动允许（蓝牙扫描/连接、定位、身体活动/计步、通知）。")
                .setPositiveButton("打开应用设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openAppSettings();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int grantedCount() {
        int n = 0;
        for (String p : NEED_PERMS) {
            try {
                if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) n++;
            } catch (Throwable t) {
            }
        }
        return n;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /** Two-line setting text: bold title + one-line gray smaller description. */
    private SpannableString twoLine(String title, String desc) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(title);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (desc != null && desc.length() > 0) {
            sb.append("\n");
            int s = sb.length();
            sb.append(desc);
            sb.setSpan(new RelativeSizeSpan(0.85f), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(COLOR_DESC), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return new SpannableString(sb);
    }

    private TextView sectionTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(18), 0, dp(4));
        return t;
    }

    private TextView descText(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextColor(COLOR_DESC);
        t.setPadding(0, dp(2), 0, dp(4));
        return t;
    }

    private void clickableBg(View v) {
        try {
            TypedValue out = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, out, true);
            v.setBackgroundResource(out.resourceId);
        } catch (Throwable t) {
        }
    }

    private TextView addSettingRow(LinearLayout parent, String title, String value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), dp(6), dp(12));
        row.setClickable(true);
        clickableBg(row);
        if (click != null) row.setOnClickListener(click);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTextColor(COLOR_DESC);
        v.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(8);
        row.addView(v, lp);
        parent.addView(row);
        return v;
    }

    private View buildViews() {
        ScrollView root = new ScrollView(this);
        root.setFillViewport(true);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(14), dp(14), dp(28));
        root.addView(ll, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("BYD Beacon");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        ll.addView(title);
        TextView sub = new TextView(this);
        sub.setText("比亚迪蓝牙钥匙 · 靠近解锁 / 离开上锁（非官方个人研究）");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(COLOR_DESC);
        ll.addView(sub);

        // ---- association-lost banner (hidden by default; R-3) ----
        mBannerRow = new LinearLayout(this);
        mBannerRow.setOrientation(LinearLayout.HORIZONTAL);
        mBannerRow.setGravity(Gravity.CENTER_VERTICAL);
        mBannerRow.setBackgroundColor(COLOR_BANNER);
        mBannerRow.setPadding(dp(10), dp(8), dp(6), dp(8));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        mBannerText = new TextView(this);
        mBannerText.setText("车辆关联已失效，靠近/离开可能不触发");
        mBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mBannerText.setTypeface(Typeface.DEFAULT_BOLD);
        mBannerRow.addView(mBannerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button rebind = new Button(this);
        rebind.setText("重新关联");
        rebind.setAllCaps(false);
        rebind.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        rebind.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCdmAssociate();
            }
        });
        mBannerRow.addView(rebind);
        mBannerRow.setVisibility(View.GONE);
        ll.addView(mBannerRow, blp);

        // ---- status (R-5: Chinese summary; raw state only in debug block / logs) ----
        mStatusSummary = new TextView(this);
        mStatusSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        mStatusSummary.setTypeface(Typeface.DEFAULT_BOLD);
        mStatusSummary.setPadding(0, dp(12), 0, dp(2));
        mStatusSummary.setText("—");
        ll.addView(mStatusSummary);
        mStatusHint = new TextView(this);
        mStatusHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mStatusHint.setTextColor(COLOR_HINT);
        mStatusHint.setVisibility(View.GONE);
        ll.addView(mStatusHint);
        // v0.21.6 B-001: persistent hook-version line under the status summary (no popup, no sound, R-5 style)
        mHookVer = new TextView(this);
        mHookVer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mHookVer.setTextColor(COLOR_DESC);
        mHookVer.setVisibility(View.GONE);
        ll.addView(mHookVer);
        // v0.21.4: persistent first-screen trace after a left-unconfirmed-lock alert (cleared on next lock/unlock)
        mUnconfirmedTrace = new TextView(this);
        mUnconfirmedTrace.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mUnconfirmedTrace.setTypeface(Typeface.DEFAULT_BOLD);
        mUnconfirmedTrace.setTextColor(COLOR_ERROR);
        mUnconfirmedTrace.setBackgroundColor(COLOR_BANNER);
        mUnconfirmedTrace.setPadding(dp(8), dp(6), dp(8), dp(6));
        mUnconfirmedTrace.setVisibility(View.GONE);
        LinearLayout.LayoutParams utlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        utlp.topMargin = dp(6);
        ll.addView(mUnconfirmedTrace, utlp);

        // ---- master switch (R-1: two-line, no internal words) ----
        mEnable = new Switch(this);
        mEnable.setText(twoLine("启用守候", "锁屏后在后台监测靠近/离开，自动解锁/上锁"));
        mEnable.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mEnable.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mRefreshing) return;
                if (isChecked) {
                    // R-3 gating: vehicle association (CDM) is a mandatory step before enabling
                    if (cdmAvailable() && cdmKind() != UiText.CDM_OK) {
                        mRefreshing = true;
                        mEnable.setChecked(false);
                        mRefreshing = false;
                        showNeedAssociateDialog();
                        return;
                    }
                    // v0.7.6: FGS must be started from this visible UI (Android 15 rejects background FGS start).
                    GuardKeepService.start(MainActivity.this);
                    mEng.setEnabled(true);
                    mEng.detectRoot("enable");
                } else {
                    mEng.setEnabled(false);
                }
                mUi.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refresh();
                    }
                }, 250L);
            }
        });
        ll.addView(mEnable);

        // ---- runtime environment: root auto-detection (R-2, replaces the "no-root cold start" switch) ----
        LinearLayout rootRow = new LinearLayout(this);
        rootRow.setOrientation(LinearLayout.HORIZONTAL);
        rootRow.setGravity(Gravity.CENTER_VERTICAL);
        rootRow.setPadding(0, dp(4), 0, dp(4));
        mRootEnv = new TextView(this);
        mRootEnv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mRootEnv.setText(UiText.rootEnv(RootRules.UNKNOWN, false));
        rootRow.addView(mRootEnv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button redetect = new Button(this);
        redetect.setText("重新检测");
        redetect.setAllCaps(false);
        redetect.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        redetect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mEng.detectRoot("manual");
                Toast.makeText(MainActivity.this, "正在检测 root…", Toast.LENGTH_SHORT).show();
                refresh();
            }
        });
        rootRow.addView(redetect);
        ll.addView(rootRow);

        // ---- "开始使用前" checklist card (R-3) ----
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(COLOR_CARD);
        card.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        mChecklistTitle = new TextView(this);
        mChecklistTitle.setText(UiText.checklistTitle(0, 3));
        mChecklistTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mChecklistTitle.setTypeface(Typeface.DEFAULT_BOLD);
        mChecklistTitle.setPadding(0, 0, 0, dp(4));
        card.addView(mChecklistTitle);

        // ① runtime permissions
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        mPermState = new TextView(this);
        mPermState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mPermState.setText(UiText.permLine(grantedCount(), NEED_PERMS.length));
        r1.addView(mPermState, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mPermBtn = new Button(this);
        mPermBtn.setText("去授权");
        mPermBtn.setAllCaps(false);
        mPermBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mPermBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestNeededPermissions(true);
                refresh();
            }
        });
        r1.addView(mPermBtn);
        card.addView(r1);

        // ② associate vehicle (mandatory)
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        mCdmState = new TextView(this);
        mCdmState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mCdmState.setText("② 关联车辆（必须）：未关联（未完成）");
        r2.addView(mCdmState, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mCdmBtn = new Button(this);
        mCdmBtn.setText("去关联");
        mCdmBtn.setAllCaps(false);
        mCdmBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mCdmBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCdmAssociate();
            }
        });
        r2.addView(mCdmBtn);
        card.addView(r2);
        TextView cdmHint = descText("在系统弹窗里选比亚迪 BLE 车辆，用于息屏时发现车辆（息屏发现依赖它，必须关联）");
        card.addView(cdmHint);

        // ③ background keep-alive
        mKeepState = new TextView(this);
        mKeepState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mKeepState.setPadding(0, dp(6), 0, dp(2));
        mKeepState.setText(UiText.keepAliveLine(false, false));
        card.addView(mKeepState);
        // R-8.1: only "应用设置" remains (the system battery-optimization list shortcut was useless)
        card.addView(descText(UiText.KEEP_ALIVE_HINT));
        Button appBtn = new Button(this);
        appBtn.setText("应用设置");
        appBtn.setAllCaps(false);
        appBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        appBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAppSettings();
            }
        });
        card.addView(appBtn);
        ll.addView(card, clp);

        // ---- thresholds (R-7: only the two user-decidable anchors; no derived values / formulas on main UI) ----
        ll.addView(sectionTitle("解锁/上锁阈值（灵敏度）"));
        LinearLayout rowA = new LinearLayout(this);
        rowA.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout colU = new LinearLayout(this);
        colU.setOrientation(LinearLayout.VERTICAL);
        TextView labelU = new TextView(this);
        labelU.setText("靠近解锁（dBm）");
        labelU.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        colU.addView(labelU);
        mUnlockFire = new EditText(this);
        mUnlockFire.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        mUnlockFire.setHint("推荐 -75");
        mUnlockFire.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        colU.addView(mUnlockFire);
        LinearLayout colL = new LinearLayout(this);
        colL.setOrientation(LinearLayout.VERTICAL);
        TextView labelL = new TextView(this);
        labelL.setText("离开上锁（dBm）");
        labelL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        colL.addView(labelL);
        mLockFire = new EditText(this);
        mLockFire.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        mLockFire.setHint("推荐 -85");
        mLockFire.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        colL.addView(mLockFire);
        rowA.addView(colU, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = dp(10);
        rowA.addView(colL, half2);
        ll.addView(rowA);
        // inline error (R-7): only visible when invalid, wraps to multiple lines, disappears once fixed
        mAnchorRule = new TextView(this);
        mAnchorRule.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mAnchorRule.setTextColor(COLOR_ERROR);
        mAnchorRule.setPadding(0, dp(4), 0, 0);
        mAnchorRule.setVisibility(View.GONE);
        ll.addView(mAnchorRule);
        LinearLayout rowA2 = new LinearLayout(this);
        rowA2.setOrientation(LinearLayout.HORIZONTAL);
        Button apply = new Button(this);
        apply.setText("应用");
        apply.setAllCaps(false);
        apply.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        apply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyAnchorsFromUi();
            }
        });
        rowA2.addView(apply, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button restore = new Button(this);
        restore.setText("恢复推荐值");
        restore.setAllCaps(false);
        restore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        restore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restoreRecommendedAnchors();
            }
        });
        rowA2.addView(restore, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ll.addView(rowA2);
        // R-8.3: correct direction per field (lower dBm = stronger signal = farther reach), plus diff range
        TextView hintU = descText(UiText.HINT_UNLOCK);
        ll.addView(hintU);
        TextView hintL = descText(UiText.HINT_LOCK);
        ll.addView(hintL);
        TextView hintD = descText(UiText.HINT_DIFF);
        ll.addView(hintD);
        ll.addView(descText("建议先保持推荐值（解锁 -75 / 上锁 -85）。"));
        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { updateAnchorPreview(); }
        };
        mUnlockFire.addTextChangedListener(tw);
        mLockFire.addTextChangedListener(tw);

        // ---- manual control ----
        ll.addView(sectionTitle("手动控制"));
        ll.addView(descText("需要官方 App 已登录、模块已注入且会话可用。"));
        LinearLayout rowB = new LinearLayout(this);
        rowB.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"连接", "解锁", "上锁", "断开连接", "查询锁态"};
        View.OnClickListener[] acts = {
                new View.OnClickListener() { public void onClick(View v) { mEng.manualConnect(); } },
                new View.OnClickListener() { public void onClick(View v) { mEng.manualUnlock(); } },
                new View.OnClickListener() { public void onClick(View v) { mEng.manualLock(); } },
                new View.OnClickListener() { public void onClick(View v) { mEng.manualDisconnect(); } },
                new View.OnClickListener() { public void onClick(View v) { mEng.manualLockState(); } }
        };
        for (int i = 0; i < names.length; i++) {
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            b.setPadding(0, 0, 0, 0);
            b.setOnClickListener(acts[i]);
            rowB.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        ll.addView(rowB);

        // ---- advanced (experimental), collapsed by default (R-5) ----
        mAdvancedToggle = new TextView(this);
        mAdvancedToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mAdvancedToggle.setTypeface(Typeface.DEFAULT_BOLD);
        mAdvancedToggle.setPadding(0, dp(16), 0, dp(10));
        mAdvancedToggle.setClickable(true);
        clickableBg(mAdvancedToggle);
        mAdvancedToggle.setText("高级（实验性）　展开 ▸");
        mAdvancedToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAdvancedOpen = !mAdvancedOpen;
                mAdvancedBox.setVisibility(mAdvancedOpen ? View.VISIBLE : View.GONE);
                mAdvancedToggle.setText("高级（实验性）　" + (mAdvancedOpen ? "收起 ▾" : "展开 ▸"));
            }
        });
        ll.addView(mAdvancedToggle);

        mAdvancedBox = new LinearLayout(this);
        mAdvancedBox.setOrientation(LinearLayout.VERTICAL);
        mAdvancedBox.setVisibility(View.GONE);
        mPiNear = new Switch(this);
        mPiNear.setText(twoLine("PI 兜底", "LINK 断时 2 条近场样本兜底；默认开"));
        mPiNear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mPiNear.setPadding(0, dp(6), 0, dp(6));
        mAdvancedBox.addView(mPiNear);
        CompoundButton.OnCheckedChangeListener sw = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mRefreshing) return;
                pushConfigToEngine();
            }
        };
        mPiNear.setOnCheckedChangeListener(sw);
        ll.addView(mAdvancedBox);

        // ---- diagnostics & logs (separate section; R-4 / R-5) ----
        ll.addView(sectionTitle("诊断与日志"));
        mLogLevelValue = addSettingRow(ll, "日志级别", LogRules.levelName(GuardLog.getLevel()) + " ›",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showLogLevelDialog();
                    }
                });
        ll.addView(descText("日志级别只影响 guard.log 与屏幕预览；使用记录（usage）始终全量写入并保留 7 天。"));
        LinearLayout rowL2 = new LinearLayout(this);
        rowL2.setOrientation(LinearLayout.HORIZONTAL);
        Button export = new Button(this);
        export.setText("导出诊断包");
        export.setAllCaps(false);
        export.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        export.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportDiagnostics();
            }
        });
        rowL2.addView(export, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button copy = new Button(this);
        copy.setText("复制日志");
        copy.setAllCaps(false);
        copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("BYD Beacon", GuardLog.recent()));
                    Toast.makeText(MainActivity.this, "已复制当前屏幕预览的日志", Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "复制失败", Toast.LENGTH_SHORT).show();
                }
            }
        });
        rowL2.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clear = new Button(this);
        clear.setText("清空日志");
        clear.setAllCaps(false);
        clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearLogs();
            }
        });
        rowL2.addView(clear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ll.addView(rowL2);
        ll.addView(descText("诊断包含日志、使用记录（默认最近 3 天）、配置与版本，自动隐藏 MAC 与 IP。"));
        mCdmDiag = descText("车辆关联：—");
        ll.addView(mCdmDiag);

        mLogScroll = new ScrollView(this);
        mLogs = new TextView(this);
        mLogs.setTypeface(Typeface.MONOSPACE);
        mLogs.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        mLogScroll.addView(mLogs);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(280));
        lp.topMargin = dp(6);
        ll.addView(mLogScroll, lp);

        mDebugToggle = new TextView(this);
        mDebugToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mDebugToggle.setPadding(0, dp(12), 0, dp(8));
        mDebugToggle.setClickable(true);
        clickableBg(mDebugToggle);
        mDebugToggle.setText("调试信息（原始状态）　展开 ▸");
        mDebugToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mDebugOpen = !mDebugOpen;
                mDebugBox.setVisibility(mDebugOpen ? View.VISIBLE : View.GONE);
                mDebugToggle.setText("调试信息（原始状态）　" + (mDebugOpen ? "收起 ▾" : "展开 ▸"));
                if (mDebugOpen) mDebugText.setText(buildDebugText());
            }
        });
        ll.addView(mDebugToggle);
        mDebugText = new TextView(this);
        mDebugText.setTypeface(Typeface.MONOSPACE);
        mDebugText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        mDebugText.setBackgroundColor(COLOR_CARD);
        mDebugText.setPadding(dp(6), dp(6), dp(6), dp(6));
        mDebugText.setVisibility(View.GONE);
        mDebugBox = mDebugText;
        ll.addView(mDebugText);

        return root;
    }

    /** Raw status + threshold formula/derived values: only shown inside the collapsed debug block (R-7). */
    private String buildDebugText() {
        return "阈值规则：U/L∈[-100,-30]；L∈[U-17,U-7]（如 U=-70 → L∈[-87,-77]）\n"
                + "派生阈值：" + Thresholds.derivedText(mEng.thresholds()) + "\n" + mEng.statusText();
    }

    // ---------------- dialogs (R-3 / R-4 / R-5) ----------------

    private void showNeedAssociateDialog() {
        new AlertDialog.Builder(this)
                .setTitle("需要先关联车辆")
                .setMessage("息屏后的靠近/离开发现依赖系统的伴车（CDM）唤醒；未关联时息屏可能完全不触发。")
                .setPositiveButton("去关联", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startCdmAssociate();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLogLevelDialog() {
        final int cur = GuardLog.getLevel();
        final int[] order = {LogRules.LEVEL_DAILY, LogRules.LEVEL_DETAIL, LogRules.LEVEL_COMPACT};
        int pad = dp(18);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(6), pad, dp(2));
        final RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.VERTICAL);
        final int[] ids = new int[3];
        for (int lv : order) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(twoLine(UiText.logLevelTitle(lv), UiText.logLevelDesc(lv)));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            rb.setPadding(0, dp(6), 0, dp(6));
            rg.addView(rb);
            ids[lv] = rb.getId();
            if (lv == cur) rg.check(rb.getId());
        }
        box.addView(rg);
        TextView foot = new TextView(this);
        foot.setText("日志内容始终全量写入 usage 并保留 7 天（含 5 秒快照），不受级别影响。");
        foot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        foot.setTextColor(COLOR_DESC);
        foot.setPadding(0, dp(10), 0, 0);
        box.addView(foot);
        new AlertDialog.Builder(this)
                .setTitle("日志级别")
                .setView(box)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int checked = rg.getCheckedRadioButtonId();
                        int sel = cur;
                        for (int lv : order) {
                            if (ids[lv] == checked) sel = lv;
                        }
                        if (sel != cur) {
                            mEng.setLogLevel(sel);
                            Toast.makeText(MainActivity.this, UiText.logLevelToast(sel), Toast.LENGTH_LONG).show();
                        }
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClearLogs() {
        new AlertDialog.Builder(this)
                .setTitle("清空日志？")
                .setMessage("将清空当前屏幕预览与 guard.log 当前段；已归档的分片和使用记录（usage）不会被删除。")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        GuardLog.clear();
                        Toast.makeText(MainActivity.this, "已清空当前日志", Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- CDM state helpers (Chinese labels; no full MAC shown) ----------------

    private boolean cdmAvailable() {
        if (Build.VERSION.SDK_INT < 31) return false;
        try {
            return getSystemService(Context.COMPANION_DEVICE_SERVICE) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private int cdmKind() {
        if (Build.VERSION.SDK_INT < 31) return UiText.CDM_OS;
        try {
            CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return UiText.CDM_UNAVAILABLE;
            List<AssociationInfo> list = cdm.getMyAssociations();
            if (list == null || list.isEmpty()) return UiText.CDM_NONE;
            return UiText.CDM_OK;
        } catch (Throwable t) {
            return UiText.CDM_UNAVAILABLE;
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private String cdmName() {
        if (Build.VERSION.SDK_INT < 31) return "";
        try {
            CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return "";
            List<AssociationInfo> list = cdm.getMyAssociations();
            if (list == null || list.isEmpty()) return "";
            AssociationInfo a = list.get(0);
            String n = null;
            try {
                CharSequence cs = a.getDisplayName();
                if (cs != null) n = cs.toString();
            } catch (Throwable t) {
            }
            if (n == null || n.trim().length() == 0) n = "车辆 #" + a.getId();
            return n;
        } catch (Throwable t) {
            return "";
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开系统设置", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------- thresholds (R-7) ----------------

    private boolean parseAnchors(int[] out) {
        try {
            out[0] = Integer.parseInt(mUnlockFire.getText().toString().trim());
            out[1] = Integer.parseInt(mLockFire.getText().toString().trim());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Live inline validation: error line visible only while the pair is invalid; hidden when valid. */
    private void updateAnchorPreview() {
        try {
            if (mAnchorRule == null) return;
            String uTxt = mUnlockFire.getText().toString().trim();
            String lTxt = mLockFire.getText().toString().trim();
            if (uTxt.length() == 0 || lTxt.length() == 0) {
                mAnchorRule.setVisibility(View.GONE);
                return;
            }
            int[] ul = new int[2];
            if (!parseAnchors(ul)) {
                mAnchorRule.setText("请输入整数（未应用）");
                mAnchorRule.setVisibility(View.VISIBLE);
                return;
            }
            String shortErr = UiText.anchorErrorShort(ul[0], ul[1]);
            if (shortErr != null) {
                mAnchorRule.setText(shortErr);
                mAnchorRule.setVisibility(View.VISIBLE);
            } else {
                mAnchorRule.setVisibility(View.GONE);
            }
        } catch (Throwable t) {
        }
    }

    private void applyAnchorsFromUi() {
        try {
            int[] ul = new int[2];
            if (!parseAnchors(ul)) {
                mAnchorRule.setText("请输入整数（未应用）");
                mAnchorRule.setVisibility(View.VISIBLE);
                return;
            }
            String err = Thresholds.anchorError(ul[0], ul[1]); // v0.21.0 D11: reject, never silently fallback
            if (err != null) {
                GuardLog.w("UI anchors rejected (" + ul[0] + "/" + ul[1] + "): " + err);
                mAnchorRule.setText(UiText.anchorErrorShort(ul[0], ul[1]));
                mAnchorRule.setVisibility(View.VISIBLE);
                return;
            }
            mEng.applyConfig(ul[0], ul[1], mPiNear.isChecked());
            mAnchorRule.setVisibility(View.GONE);
            Toast.makeText(this, "已应用：靠近解锁 " + ul[0] + " / 离开上锁 " + ul[1], Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            mAnchorRule.setText("请输入整数（未应用）");
            mAnchorRule.setVisibility(View.VISIBLE);
        }
    }

    private void restoreRecommendedAnchors() {
        mUnlockFire.setText(String.valueOf(Thresholds.DEFAULT_UNLOCK_FIRE));
        mLockFire.setText(String.valueOf(Thresholds.DEFAULT_LOCK_FIRE));
        mEng.applyConfig(Thresholds.DEFAULT_UNLOCK_FIRE, Thresholds.DEFAULT_LOCK_FIRE, mPiNear.isChecked());
        mAnchorRule.setVisibility(View.GONE);
        Toast.makeText(this, "已恢复推荐值：-75 / -85", Toast.LENGTH_SHORT).show();
    }

    private void pushConfigToEngine() {
        Thresholds cur = mEng.thresholds();
        int u = cur.unlockFire, l = cur.lockFire;
        int[] ul = new int[2];
        if (parseAnchors(ul) && Thresholds.anchorError(ul[0], ul[1]) == null) {
            u = ul[0];
            l = ul[1];
        }
        mEng.applyConfig(u, l, mPiNear.isChecked());
    }

    private void exportDiagnostics() {
        if (mExporting) {
            Toast.makeText(this, "正在导出…", Toast.LENGTH_SHORT).show();
            return;
        }
        mExporting = true;
        Toast.makeText(this, "正在打包诊断信息（含使用记录与模块日志，可能需几秒）…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.io.File f;
                try {
                    f = DiagExport.create(MainActivity.this);
                } catch (Throwable t) {
                    mExporting = false;
                    final String msg = "诊断包导出失败：" + t;
                    mUi.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                        }
                    });
                    GuardLog.w(msg);
                    return;
                }
                mExporting = false;
                mUi.post(new Runnable() {
                    @Override
                    public void run() {
                        GuardLog.i("diag export ok: " + f.getAbsolutePath() + " (" + f.length() + " bytes)");
                        Toast.makeText(MainActivity.this, "已生成：" + f.getName(), Toast.LENGTH_LONG).show();
                        try {
                            Uri uri = new Uri.Builder().scheme("content")
                                    .authority(DiagProvider.AUTHORITY).appendPath(f.getName()).build();
                            Intent send = new Intent(Intent.ACTION_SEND);
                            send.setType("application/zip");
                            send.putExtra(Intent.EXTRA_STREAM, uri);
                            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(send, "分享诊断包"));
                        } catch (Throwable t) {
                            Toast.makeText(MainActivity.this, "分享不可用；文件在：" + f.getAbsolutePath(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "guard-diag").start();
    }

    // ---------------- refresh loop ----------------

    private void refresh() {
        try {
            mRefreshing = true;
            mStatusSummary.setText(mEng.statusSummary());
            String err = mEng.lastError();
            if (err != null && err.length() > 0) {
                mStatusHint.setText("提示：" + err);
                mStatusHint.setVisibility(View.VISIBLE);
            } else {
                mStatusHint.setVisibility(View.GONE);
            }
            String hkv = UiText.hookVerLine(mEng.installedVersion(), mEng.hookModVer());
            mHookVer.setText(hkv);
            mHookVer.setVisibility(View.VISIBLE);
            if (UiText.verMismatch(mEng.installedVersion(), mEng.hookModVer())) {
                mHookVer.setTextColor(COLOR_HINT);
                mHookVer.setBackgroundColor(COLOR_BANNER);
                mHookVer.setPadding(dp(8), dp(6), dp(8), dp(6));
            } else {
                mHookVer.setTextColor(COLOR_DESC);
                mHookVer.setBackgroundColor(0x00000000);
                mHookVer.setPadding(0, 0, 0, 0);
            }
            String ut = AlertRules.traceText(mEng.leftUnconfirmedWall());
            if (ut != null) {
                mUnconfirmedTrace.setText(ut);
                mUnconfirmedTrace.setVisibility(View.VISIBLE);
            } else {
                mUnconfirmedTrace.setVisibility(View.GONE);
            }
            boolean en = mEng.isEnabled();
            if (mEnable.isChecked() != en) mEnable.setChecked(en);
            mRootEnv.setText(UiText.rootEnv(mEng.rootState(), mEng.rootDetecting()));

            // checklist (R-3)
            int granted = grantedCount();
            mPermState.setText(UiText.permLine(granted, NEED_PERMS.length));
            mPermBtn.setVisibility(granted >= NEED_PERMS.length ? View.GONE : View.VISIBLE);
            int ck = cdmKind();
            String cn = cdmName();
            if (ck == UiText.CDM_OK) {
                mCdmState.setText("② 关联车辆（必须）：" + UiText.cdmState(ck, cn) + " ✓");
                mCdmBtn.setText("重新关联");
                mCdmBtn.setVisibility(View.VISIBLE);
            } else if (ck == UiText.CDM_NONE) {
                mCdmState.setText("② 关联车辆（必须）：未关联（未完成）");
                mCdmBtn.setText("去关联");
                mCdmBtn.setVisibility(View.VISIBLE);
            } else {
                mCdmState.setText("② 关联车辆（必须）：" + UiText.cdmState(ck, cn) + "（" + UiText.CDM_UNSUPPORTED_NOTE + "）");
                mCdmBtn.setVisibility(View.GONE);
            }
            boolean batt = mEng.batteryIgnoredNow();
            boolean notif = mEng.notificationsGranted();
            mKeepState.setText(UiText.keepAliveLine(batt, notif));
            int done = (granted >= NEED_PERMS.length ? 1 : 0) + (ck == UiText.CDM_OK ? 1 : 0) + ((batt && notif) ? 1 : 0);
            mChecklistTitle.setText(UiText.checklistTitle(done, 3));
            boolean showBanner = en && ck == UiText.CDM_NONE && cdmAvailable();
            if (showBanner && mLastCdmKind == UiText.CDM_OK) {
                GuardLog.w("UI: CDM association lost while enabled -> banner shown");
            }
            mLastCdmKind = ck;
            mBannerRow.setVisibility(showBanner ? View.VISIBLE : View.GONE);
            if (mCdmDiag != null) mCdmDiag.setText(UiText.cdmFull(ck, cn));

            // thresholds (R-7: no derived values on main UI; fill fields once when empty)
            Thresholds th = mEng.thresholds();
            if (mUnlockFire.getText().length() == 0) mUnlockFire.setText(String.valueOf(th.unlockFire));
            if (mLockFire.getText().length() == 0) mLockFire.setText(String.valueOf(th.lockFire));
            updateAnchorPreview();

            // log level row
            String lvText = LogRules.levelName(GuardLog.getLevel()) + " ›";
            if (mLogLevelValue != null && !lvText.contentEquals(mLogLevelValue.getText())) mLogLevelValue.setText(lvText);

            syncSwitch(mPiNear, "pi_near_fallback", true);

            String logs = GuardLog.recent();
            if (!logs.contentEquals(mLogs.getText())) {
                mLogs.setText(logs);
                mLogScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        mLogScroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
            if (mDebugOpen && mDebugText != null) {
                String st = buildDebugText();
                if (!st.contentEquals(mDebugText.getText())) mDebugText.setText(st);
            }
        } catch (Throwable t) {
        } finally {
            mRefreshing = false;
        }
    }

    // ---------------- CDM association (CompanionDeviceManager) ----------------

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CDM_ASSOC) {
            GuardLog.i("CDM chooser result code=" + resultCode);
            observeExistingAssociations();
            refresh();
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private void startCdmAssociate() {
        try {
            if (Build.VERSION.SDK_INT < 31) {
                Toast.makeText(this, "需要 Android 12 及以上系统", Toast.LENGTH_SHORT).show();
                return;
            }
            final CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) {
                Toast.makeText(this, "系统不支持设备关联（CompanionDeviceManager 不可用）", Toast.LENGTH_LONG).show();
                return;
            }
            AssociationRequest req = buildCdmRequest();
            GuardLog.i("CDM associate requested (deviceProfile=watch, filter=serviceUuid " + BleScan.SERVICE_UUID + ")");
            cdm.associate(req, new CompanionDeviceManager.Callback() {
                @Override
                public void onDeviceFound(final IntentSender chooserLauncher) {
                    launchCdmChooser(chooserLauncher);
                }

                @Override
                public void onAssociationPending(final IntentSender chooserLauncher) {
                    launchCdmChooser(chooserLauncher);
                }

                @Override
                public void onFailure(CharSequence error) {
                    GuardLog.w("CDM associate failed: " + error);
                    Toast.makeText(MainActivity.this, "车辆关联失败：" + error, Toast.LENGTH_LONG).show();
                }

                @Override
                public void onAssociationCreated(AssociationInfo info) {
                    GuardLog.i("CDM association created: " + info);
                    startObserving(info);
                    refresh();
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            GuardLog.w("CDM associate ex " + t);
            Toast.makeText(this, "车辆关联异常：" + t, Toast.LENGTH_LONG).show();
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private AssociationRequest buildCdmRequest() throws Exception {
        ScanFilter sf = new ScanFilter.Builder()
                .setServiceUuid(new android.os.ParcelUuid(UUID.fromString(BleScan.SERVICE_UUID)))
                .build();
        BluetoothLeDeviceFilter df = new BluetoothLeDeviceFilter.Builder()
                .setScanFilter(sf)
                .build();
        return new AssociationRequest.Builder()
                .setSingleDevice(true)
                .setDeviceProfile(AssociationRequest.DEVICE_PROFILE_WATCH)
                .setDisplayName("BYD Car")
                .addDeviceFilter(df)
                .build();
    }

    private void launchCdmChooser(final IntentSender chooserLauncher) {
        try {
            GuardLog.i("CDM chooser launching");
            startIntentSenderForResult(chooserLauncher, REQ_CDM_ASSOC, null, 0, 0, 0);
        } catch (Throwable t) {
            GuardLog.w("CDM chooser launch failed: " + t);
            Toast.makeText(this, "无法打开系统车辆选择窗口：" + t, Toast.LENGTH_LONG).show();
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private void startObserving(AssociationInfo info) {
        try {
            if (Build.VERSION.SDK_INT < 31 || info == null) return;
            CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return;
            String mac = String.valueOf(info.getDeviceMacAddress()).toUpperCase(Locale.US);
            if (mac.length() < 17) {
                GuardLog.w("CDM startObserving skipped: no mac " + info);
                return;
            }
            cdm.startObservingDevicePresence(mac);
            GuardLog.i("CDM startObservingDevicePresence ok mac=" + mac + " info=" + info);
        } catch (Throwable t) {
            GuardLog.w("CDM startObservingDevicePresence failed: " + t);
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private void observeExistingAssociations() {
        try {
            if (Build.VERSION.SDK_INT < 31) return;
            CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return;
            List<AssociationInfo> list = cdm.getMyAssociations();
            if (list == null) return;
            for (AssociationInfo a : list) {
                String mac = String.valueOf(a.getDeviceMacAddress()).toUpperCase(Locale.US);
                if (mac.length() >= 17) {
                    cdm.startObservingDevicePresence(mac);
                    GuardLog.i("CDM observeExisting ok mac=" + mac);
                }
            }
        } catch (Throwable t) {
            GuardLog.w("CDM observeExisting failed: " + t);
        }
    }

    private void syncSwitch(Switch sw, String key, boolean def) {
        boolean v = getSharedPreferences("guard", MODE_PRIVATE).getBoolean(key, def);
        if (sw.isChecked() != v) sw.setChecked(v);
    }
}

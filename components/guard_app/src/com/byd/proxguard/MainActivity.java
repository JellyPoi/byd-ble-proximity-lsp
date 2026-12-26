package com.byd.proxguard;

import android.Manifest;
import android.app.Activity;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.bluetooth.le.ScanFilter;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Single-Activity minimal UI (docs/14 s11): enable switch, anchors, switches, status, logs (200 lines), manual buttons. */
public class MainActivity extends Activity {
    private GuardEngine mEng;
    private TextView mStatus, mDerived, mLogs, mCdm, mAnchorRule;
    private static final int REQ_CDM_ASSOC = 2001;
    private Switch mEnable, mPreheat, mFgs, mPiNear, mNoRoot;
    private Button mLogLevel;
    private volatile boolean mExporting = false;
    private EditText mUnlockFire, mLockFire;
    private ScrollView mLogScroll;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private boolean mRefreshing = false;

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
        requestNeededPermissions();
        setContentView(buildViews());
        mUi.post(mRefresh);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v0.7.6: whenever the UI is visible and the guard is enabled, make sure the persistent FGS runs.
        if (mEng != null && mEng.isEnabled()) GuardKeepService.start(this);
        observeExistingAssociations(); // v0.13: ensure CDM presence callbacks are subscribed after restart
    }

    @Override
    protected void onDestroy() {
        mUi.removeCallbacks(mRefresh);
        super.onDestroy();
    }

    private void requestNeededPermissions() {
        List<String> req = new ArrayList<String>();
        String[] ps = new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACTIVITY_RECOGNITION,
                Manifest.permission.POST_NOTIFICATIONS};
        for (String p : ps) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) req.add(p);
        }
        if (!req.isEmpty()) {
            try {
                requestPermissions(req.toArray(new String[0]), 100);
            } catch (Throwable t) {
                GuardLog.w("requestPermissions ex " + t);
            }
        }
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setPadding(0, dp(6), 0, dp(2));
        return t;
    }

    private View buildViews() {
        ScrollView root = new ScrollView(this);
        root.setFillViewport(true);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(12), dp(12), dp(12), dp(24));
        root.addView(ll, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("ProxGuard · byd-ble-proximity-lsp");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        ll.addView(title);

        // status
        mStatus = new TextView(this);
        mStatus.setTypeface(Typeface.MONOSPACE);
        mStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mStatus.setBackgroundColor(Color.parseColor("#22000000"));
        mStatus.setPadding(dp(6), dp(6), dp(6), dp(6));
        mStatus.setText("—");
        ll.addView(mStatus);

        // enable
        mEnable = new Switch(this);
        mEnable.setText("启用守候（事实态派生 armed；扫描/拉起 App 需 root + 开机 ≥40 s + ro.build.type=user）");
        mEnable.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mEnable.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mRefreshing) return;
                // v0.7.6: FGS must be started from this visible UI (Android 15 rejects background FGS start).
                if (isChecked) GuardKeepService.start(MainActivity.this);
                mEng.setEnabled(isChecked);
            }
        });
        ll.addView(mEnable);

        // anchors
        ll.addView(label("阈值锚点（只暴露 UNLOCK_FIRE / LOCK_FIRE；其余自动派生）"));
        LinearLayout rowA = new LinearLayout(this);
        rowA.setOrientation(LinearLayout.HORIZONTAL);
        mUnlockFire = new EditText(this);
        mUnlockFire.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        mUnlockFire.setHint("UNLOCK_FIRE (-75)");
        mUnlockFire.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mLockFire = new EditText(this);
        mLockFire.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        mLockFire.setHint("LOCK_FIRE (-85)");
        mLockFire.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        rowA.addView(mUnlockFire, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowA.addView(mLockFire, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button apply = new Button(this);
        apply.setText("应用锚点");
        apply.setAllCaps(false);
        apply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyAnchorsFromUi();
            }
        });
        rowA.addView(apply);
        ll.addView(rowA);
        mDerived = new TextView(this);
        mDerived.setTypeface(Typeface.MONOSPACE);
        mDerived.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mDerived.setText("derived: —");
        ll.addView(mDerived);
        // v0.21.0 D11: anchor rule + live preview (hard validation on apply; never silently reset)
        mAnchorRule = new TextView(this);
        mAnchorRule.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mAnchorRule.setText("锚点规则：U/L∈[-100,-30]；L∈[U-17,U-7]（例 U=-70 → L∈[-87,-77]）");
        ll.addView(mAnchorRule);
        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { updateAnchorPreview(); }
        };
        mUnlockFire.addTextChangedListener(tw);
        mLockFire.addTextChangedListener(tw);

        // feature switches
        mPreheat = new Switch(this);
        mPreheat.setText("anchor_preheat（定位锚点 150 m + motion 预热；默认关）");
        mPreheat.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ll.addView(mPreheat);
        mFgs = new Switch(this);
        mFgs.setText("fgs_window_on_pull（FGS 提速窗 ≤2 min；默认关，耗电未测）");
        mFgs.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ll.addView(mFgs);
        mPiNear = new Switch(this);
        mPiNear.setText("pi_near_fallback（LINK 断时 PI 2 条 ≥ UNLOCK_FIRE 兜底；默认开）");
        mPiNear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        ll.addView(mPiNear);
        CompoundButton.OnCheckedChangeListener sw = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mRefreshing) return;
                pushConfigToEngine();
            }
        };
        mPreheat.setOnCheckedChangeListener(sw);
        mFgs.setOnCheckedChangeListener(sw);
        mPiNear.setOnCheckedChangeListener(sw);

        // v0.21.0 D12: no-root cold-start switch (default off; only skips su fallback/pidof)
        mNoRoot = new Switch(this);
        mNoRoot.setText("无 root 冷启动（不调用 su；默认关；需 root，或 BYD App 可后台拉起时才可用）");
        mNoRoot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mNoRoot.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mRefreshing) return;
                mEng.setNoRootFallback(isChecked);
            }
        });
        ll.addView(mNoRoot);

        // manual buttons
        ll.addView(label("手动（需模块已注入且会话可用）"));
        LinearLayout rowB = new LinearLayout(this);
        rowB.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"连接", "解锁", "上锁", "断开", "读锁态"};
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
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            b.setPadding(0, 0, 0, 0);
            b.setOnClickListener(acts[i]);
            rowB.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        ll.addView(rowB);

        // v0.12 CDM experiment (E7 / HyperOS): CompanionDeviceManager association
        ll.addView(label("CompanionDeviceManager 实验（v0.12，E7 息屏设备出现测试）"));
        LinearLayout rowC = new LinearLayout(this);
        rowC.setOrientation(LinearLayout.HORIZONTAL);
        Button cdmAssoc = new Button(this);
        cdmAssoc.setText("关联车辆（CDM 系统弹窗选车）");
        cdmAssoc.setAllCaps(false);
        cdmAssoc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cdmAssoc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCdmAssociate();
            }
        });
        rowC.addView(cdmAssoc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ll.addView(rowC);
        mCdm = new TextView(this);
        mCdm.setTypeface(Typeface.MONOSPACE);
        mCdm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        mCdm.setText("CDM: —");
        ll.addView(mCdm);

        // logs
        LinearLayout rowL = new LinearLayout(this);
        rowL.setOrientation(LinearLayout.HORIZONTAL);
        TextView lh = label("日志（最近 200 行）");
        rowL.addView(lh, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clear = new Button(this);
        clear.setText("清空");
        clear.setAllCaps(false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                GuardLog.clear();
                refresh();
            }
        });
        rowL.addView(clear);
        Button copy = new Button(this);
        copy.setText("复制");
        copy.setAllCaps(false);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("ProxGuard", GuardLog.recent()));
                    Toast.makeText(MainActivity.this, "日志已复制", Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                }
            }
        });
        rowL.addView(copy);
        ll.addView(rowL);

        // v0.21.0 D10: diagnostic export + log level
        LinearLayout rowL2 = new LinearLayout(this);
        rowL2.setOrientation(LinearLayout.HORIZONTAL);
        Button export = new Button(this);
        export.setText("导出诊断包（zip）");
        export.setAllCaps(false);
        export.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        export.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportDiagnostics();
            }
        });
        rowL2.addView(export, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mLogLevel = new Button(this);
        mLogLevel.setText("日志级别：日常");
        mLogLevel.setAllCaps(false);
        mLogLevel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mLogLevel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (GuardLog.getLevel() + 1) % 3;
                mEng.setLogLevel(next);
                Toast.makeText(MainActivity.this, "日志级别：" + LogRules.levelName(next)
                        + "（全量仍写入 usage，保留 7 天）", Toast.LENGTH_SHORT).show();
                refresh();
            }
        });
        rowL2.addView(mLogLevel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ll.addView(rowL2);

        mLogScroll = new ScrollView(this);
        mLogs = new TextView(this);
        mLogs.setTypeface(Typeface.MONOSPACE);
        mLogs.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        mLogScroll.addView(mLogs);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        ll.addView(mLogScroll, lp);

        return root;
    }

    private boolean parseAnchors(int[] out) {
        try {
            out[0] = Integer.parseInt(mUnlockFire.getText().toString().trim());
            out[1] = Integer.parseInt(mLockFire.getText().toString().trim());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void updateAnchorPreview() {
        try {
            if (mAnchorRule == null) return;
            int[] ul = new int[2];
            if (!parseAnchors(ul)) {
                mAnchorRule.setText("锚点规则：U/L∈[-100,-30]；L∈[U-17,U-7]；当前输入无效（需整数）");
                return;
            }
            String err = Thresholds.anchorError(ul[0], ul[1]);
            if (err != null) {
                mAnchorRule.setText("锚点规则：U/L∈[-100,-30]；L∈[U-17,U-7]（" + Thresholds.validLockRangeText(ul[0])
                        + "）；拒绝应用：" + err);
            } else {
                Thresholds t = Thresholds.of(ul[0], ul[1]);
                mAnchorRule.setText("锚点规则：U/L∈[-100,-30]；L∈[U-17,U-7]（" + Thresholds.validLockRangeText(ul[0])
                        + "）；将应用派生：" + Thresholds.derivedText(t));
            }
        } catch (Throwable t) {
        }
    }

    private void applyAnchorsFromUi() {
        try {
            int[] ul = new int[2];
            if (!parseAnchors(ul)) {
                Toast.makeText(this, "输入无效：U/L 需为整数", Toast.LENGTH_LONG).show();
                return;
            }
            String err = Thresholds.anchorError(ul[0], ul[1]); // v0.21.0 D11: reject, never silently fallback
            if (err != null) {
                GuardLog.w("UI anchors rejected (" + ul[0] + "/" + ul[1] + "): " + err);
                Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                updateAnchorPreview();
                return;
            }
            mEng.applyConfig(ul[0], ul[1], mPreheat.isChecked(), mFgs.isChecked(), mPiNear.isChecked());
            Toast.makeText(this, "已应用锚点：" + Thresholds.derivedText(Thresholds.of(ul[0], ul[1])), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "输入无效", Toast.LENGTH_SHORT).show();
        }
    }

    private void pushConfigToEngine() {
        Thresholds cur = mEng.thresholds();
        int u = cur.unlockFire, l = cur.lockFire;
        int[] ul = new int[2];
        if (parseAnchors(ul) && Thresholds.anchorError(ul[0], ul[1]) == null) {
            u = ul[0];
            l = ul[1];
        }
        mEng.applyConfig(u, l, mPreheat.isChecked(), mFgs.isChecked(), mPiNear.isChecked());
    }

    private void exportDiagnostics() {
        if (mExporting) {
            Toast.makeText(this, "正在导出…", Toast.LENGTH_SHORT).show();
            return;
        }
        mExporting = true;
        Toast.makeText(this, "正在打包诊断信息（含 usage/模块日志，可能需几秒）…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.io.File f;
                final String err;
                try {
                    f = DiagExport.create(MainActivity.this);
                    err = null;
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

    private void refresh() {
        try {
            mRefreshing = true;
            mStatus.setText(mEng.statusText());
            Thresholds th = mEng.thresholds();
            mDerived.setText("derived: " + Thresholds.derivedText(th));
            boolean en = mEng.isEnabled();
            if (mEnable.isChecked() != en) mEnable.setChecked(en);
            if (mNoRoot != null && mNoRoot.isChecked() != mEng.noRootFallback()) {
                mNoRoot.setChecked(mEng.noRootFallback());
            }
            if (mLogLevel != null) {
                String lv = "日志级别：" + LogRules.levelName(GuardLog.getLevel());
                if (!lv.contentEquals(mLogLevel.getText())) mLogLevel.setText(lv);
            }
            updateAnchorPreview();
            if (mUnlockFire.getText().length() == 0 || !mUnlockFire.hasFocus()) {
                if (mUnlockFire.getText().length() == 0) mUnlockFire.setText(String.valueOf(th.unlockFire));
            }
            if (mLockFire.getText().length() == 0) mLockFire.setText(String.valueOf(th.lockFire));
            syncSwitch(mPreheat, "anchor_preheat", false);
            syncSwitch(mFgs, "fgs_window_on_pull", false);
            syncSwitch(mPiNear, "pi_near_fallback", true);
            if (mCdm != null) mCdm.setText(cdmSummary());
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
        } catch (Throwable t) {
        } finally {
            mRefreshing = false;
        }
    }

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
                Toast.makeText(this, "需要 Android 12+", Toast.LENGTH_SHORT).show();
                return;
            }
            final CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) {
                Toast.makeText(this, "CompanionDeviceManager 不可用", Toast.LENGTH_SHORT).show();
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
                    Toast.makeText(MainActivity.this, "CDM 关联失败: " + error, Toast.LENGTH_LONG).show();
                }

                @Override
                public void onAssociationCreated(AssociationInfo info) {
                    GuardLog.i("CDM association created: " + info);
                    startObserving(info);
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            GuardLog.w("CDM associate ex " + t);
            Toast.makeText(this, "CDM 异常: " + t, Toast.LENGTH_LONG).show();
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
            Toast.makeText(MainActivity.this, "CDM 选择器打开失败: " + t, Toast.LENGTH_LONG).show();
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

    @android.annotation.SuppressLint("NewApi")
    private String cdmSummary() {
        try {
            if (Build.VERSION.SDK_INT < 31) return "CDM: requires Android 12+";
            CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return "CDM: unavailable";
            List<AssociationInfo> list = cdm.getMyAssociations();
            if (list == null || list.isEmpty()) return "CDM: 未关联";
            StringBuilder sb = new StringBuilder("CDM 已关联: ");
            for (AssociationInfo a : list) {
                sb.append(a.getDeviceMacAddress()).append("(id=").append(a.getId()).append(") ");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "CDM: err " + t;
        }
    }

    private void syncSwitch(Switch sw, String key, boolean def) {
        boolean v = getSharedPreferences("guard", MODE_PRIVATE).getBoolean(key, def);
        if (sw.isChecked() != v) sw.setChecked(v);
    }
}

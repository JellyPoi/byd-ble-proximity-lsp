# 10 · 3T 刷 Android 15（LineageOS 22.2）后 E2/E3 一次通过

> 2026-12-24 23:50 → 12-25 00:05。承接 `docs/09`（Android 9 上四代 Xposed 全被壳杀、ZN 原生补丁过关率仅 20–30%）。
> 用户 23:56 报告「安卓15装好了，magisk什么的都装好了」；本文件记录验收结果。

## 1. 设备现状（只读核对）

| 项 | 值 |
|---|---|
| ROM | LineageOS 22.2-20261130-UNOFFICIAL-oneplus3，Android **15**（API 35，`BP1A.250505.005`） |
| 设备 | OnePlus3T（`ro.product.device=OnePlus3T`），SELinux **Enforcing**，`ro.boot.verifiedbootstate=orange`、`flash.locked=0` |
| Root | Magisk 30.7（30700），模块：`zygisksu` 1.5.3（880）运行中（zn-daemon）、`zygisk_lsposed` 2.2.3（7982）`System server: connected`、`zn_magisk_compat` 带 `disable` |
| 无 | Vector（已不在屏上）、`byd_shell_patch`（未装）、`service.d` 只有 `.zn_cleanup.sh`（**没有** `fix_dex2oat_flags.sh` —— A15 不再有那个坑） |
| BYD | `com.byd.aeri.caranywhere` 9.19.0 vc590 已装（23:48），**未登录**（launcher 解析为 `SuperLaunchActivity`，首页底部「立即登录」） |
| LSPosed 配置库 | `/data/adb/lspd/config/modules_config.db` 初始为空（0 modules） |

## 2. 这一轮走过的坑（下次重刷照抄）

### 2.1 重刷后 `su` 被拒（`su: request rejected (2000)`）
- 现象：`adb shell su -c id` → `Permission denied`（rc=13），logcat：`Magisk : su: request rejected (2000)`；Magisk App 的「超级用户」页里 `[SharedUID] Shell / com.android.shell` 开关是**关**的。
- 处置：点亮/解锁屏幕（`input keyevent KEYCODE_WAKEUP` + 上滑；该机无锁屏密码）→ 开 Magisk App（`.ui.MainActivity`）→ 底部「超级用户」→ 点开 Shell 右侧开关（截图坐标 1080×1920 → 实际 tap `933 348`）→ `su -c id` 得 `uid=0(root)`。
- 结论：重刷后 Magisk 的 Shell 授权会丢，**第一件事就是去把 Shell 开关打开**。

### 2.2 装模块 + 无 UI 启用（LSPosed 2.2.3）
1. `adb push BydProxModule-v0.2.apk /data/local/tmp/proxmod-v02.apk` → `su -c 'pm install -r /data/local/tmp/proxmod-v02.apk'`
   - codePath：`/data/app/~~lIVtXKYZBIads88KwAtitA==/com.byd.proxmod-LLsxo5JAZFNuoV20FJNNKQ==/base.apk`
   - ⚠️ APK 里 versionName 仍显示 0.1（build.sh 的版本参数没写进 manifest；代码是 v0.2：`DO_HOOKS=true`）
2. 拉 `/data/adb/lspd/config/modules_config.db`（4KB，需连 `-wal`/`-shm` 一起拉，chmod 644 后才能 pull）→ 本机 sqlite 写：

```sql
insert or replace into modules(module_pkg_name,apk_path) values('com.byd.proxmod','/data/app/~~lIVtXKYZBIads88KwAtitA==/com.byd.proxmod-LLsxo5JAZFNuoV20FJNNKQ==/base.apk');
insert or replace into modules_state(module_pkg_name,user_id,enabled,scope_request_blocked) values('com.byd.proxmod',0,1,0);
insert or replace into scope(module_pkg_name,app_pkg_name,user_id) values('com.byd.proxmod','com.byd.aeri.caranywhere',0);
PRAGMA wal_checkpoint(TRUNCATE);
```
3. 推回：`rm -f modules_config.db-wal modules_config.db-shm` → `cp` 覆盖 `modules_config.db` → `chown 0:0; chmod 600` → **reboot**（不重启的话 lspd 不会认新配置 —— 试过直接 force-stop + 启动，无注入日志）。
4. 副作用：安装时 lspd 的 dex2oat service 试编译 proxmod 失败（`art_exec` 报 `Failed to execute dex2oat32 ... Permission denied`，生成 `tombstone_01`）——**不影响模块加载**。

## 3. 结果：E2 注入成功 + E3 探测完成（Android 15 上壳不杀）

2026-12-25 00:00:47 启动 `SuperLaunchActivity` 后（pid 7583，主进程；:tools pid 7840），logcat / lspd verbose：

```
00:00:47.467 BydProxMod: E2 injected proc=com.byd.aeri.caranywhere pid=7583 main=true lpCl=true
00:00:47.476 BydProxMod: E2 hook Instrumentation.callApplicationOnCreate installed
00:00:49.217 BydProxMod: E2 app created: com.byd.aeri.caranywhere.MyApplication cl=dalvik.system.PathClassLoader
00:00:49.228 BydProxMod: E3 class OK com.byd.ble.channel.btkey.connect.BtKeyService methods=271
   ...（8 个类，见 §4）
00:00:49.761 BydProxMod: E3 probe done
00:01:02.401 BydProxMod: E2 injected proc=com.byd.aeri.caranywhere:tools pid=7840 main=false lpCl=true
00:01:02.402 BydProxMod: E3 skip non-main process com.byd.aeri.caranywhere:tools
```

- 进程状态（启动 20 s 后、00:01 之后仍在）：主 `7583`（+`7608` 伴生）、`:tools` `7840`（+`7957`），全部 S 状态睡眠；**没有 BYD 相关 tombstone**（`/data/tombstones` 里只有 23:48 / 23:56 两次安装期的 art_exec dex2oat 失败）。
- 界面：正常进入首页（未登录，公告弹窗 `com.byd.flutter.DiFlutterDialogActivity`）。
- 对照 Android 9（docs/04–09）：同一份 9.19.0 + 同一份模块 v0.2，A9 上注入即 `0x88c` 崩，A15 上完全无反应 → **实锤：壳的 Xposed 检测只在旧 ART 上触发（SDK 门控），换 ROM 到 A15 直接绕开**。

## 4. E3 探测结果（9.19.0 的 BLE 类清单）

| 类 | 方法数 | 备注 |
|---|---|---|
| `com.byd.ble.channel.btkey.connect.BtKeyService` | 271（日志只打前 90 个，模块里有 90 上限） | 连接/扫描/直连全在这 |
| `BtKeyService$OnCarConditionStatusListener` | 1 | 车况回调 |
| `com.byd.ble.channel.BydBleChannelManager` | 53 | 通道管理（显式/后台连接入口） |
| `com.byd.ble.channel.BtKeyUtils` | 76 | 工具（MAC、帧构造、状态查询） |
| `com.byd.ble.channel.btkey.btcom.BtKeyBleManger` | 39 | GATT 收发（send/sendV2/readRssiPublic/setCustomMtu） |
| `com.byd.ble.rssi.c` | 45 | **官方 RSSI 判定/滤波** |
| `com.byd.ble.rssi.OnRssiStateChangedListener` | 2 | RSSI 状态回调 |
| `com.byd.ble.rssi.RssiState` | 3 | 枚举 |
| `com.byd.ble.channel.a` | 30 | 未打印（probe 条件之外） |

完整 dump：`<TOOLS>/znmod/e3_probe.log`（logcat 抓的 319 行）与 `/data/adb/lspd/log/verbose_*.log`；按类整理 `<TOOLS>/znmod/e3_methods.txt`。

### 4.1 可读方法摘录（重点）

**`com.byd.ble.rssi.c`**（官方 RSSI 状态机 —— 与前身 guard 的判定最相关）：
`getInstance`、`startRssiThread`、`readRssiRecursive`、`onRssiRead`、`requestSingleRssiRead`、`calculateEma`、`computeState`、`notifyRssiUpdate`、`notifyStateChanged`、`getCurrentState`、`getAverageRssi`、`getMaxRssi`、`getMinRssi`、`getSampleCount`、`getThresholdEnter`、`getThresholdExit`、`setRssiThreshold`、`isMonitoring`、`reset`、`addOnStateChangedListener`、`removeOnStateChangedListener`、`clearListeners`

**`BtKeyService`**（前 90 个里的可读项）：
`androidStartBleScan` / `androidStopBleScan`、`directConnect`、`doConnectOneDevice`、`connectOneDevice`、`disconnectCurrentLink`、`disconnectIfNeed`、`backgroundDirectConnectWithoutUpdateUI`、`explicitConnectWithUpdateUI`、`imExplicitConnectWithoutUpdateUI`、`triggerBtConnect`、`callbackScanConnect`、`checkMacMatch`、`checkCarConditionIsSatisfied`、`checkAndInquiryCarCondition`、`broadcastBtKeyConnectFail`、`broadcastBtKeyScanFail`、`handleScanFailedByErrorCode`、`closeBleManagerConnect`、`checkBackgroundBtKeyStateValid`、`getLockSuccessDoorOpenTips`、`saveVehicleBtDKeys`

**`BydBleChannelManager`**：
`getInstance`、`initBtKeyService`、`triggerForegroundExplicitBtConnect`、`triggerBackgroundSilentBtConnect`、`doExplicitConnect`、`doBackgroundConnect`、`notifyListeners`、`doOnChangeCallback`、`bydBleChannelImplGet`、`bydBleChannelRequestImplGet`、`bydBleChannelUtilsImplGet`、`bydBleKeyAuthSyncImplGet`

**`BtKeyBleManger`**：
`send`、`sendV2`、`readRssiPublic`、`setCustomMtu`、`setOverrideMtu`、`getGattCallback`、`runWriteRequestTimer`、`trackPendingWrite`/`untrackPendingWrite`、`onDiscoverFailed`、`armSelfHeal`、`getServiceDiscoveryDelay`

**`BtKeyUtils`**：
`getAutoBtMac`、`getAutoState`、`getCarConditionInquiryFrame`、`getCurrentBtKeyKeyNo`、`getControlBtFixeds`、`functionId2BtFrameArray`、`getCurrentAutoBtDkData`、`isAuthExpire`、`isAuthTotalSwitchOpen`、`getAutoInfoList`、`changeUserInfoNoticeBtDisconnect`

## 5. 下一步（待用户登录后）

1. **用户手动登录**官方 App（首页「立即登录」）——登录后 launcher 才会变 `SeaLaunchActivity`；蓝牙钥匙激活也走这一步。
2. 登录后做 E3 后续：把模块 v0.2 的 probe 升级为 **hook 观察**（先只读）：
   - hook `com.byd.ble.rssi.c` 的 `notifyRssiUpdate` / `notifyStateChanged` / `onRssiRead` / `computeState` / `setRssiThreshold` → 看官方 RSSI 阈值/EMA 实际值与回调时序；
   - hook `BtKeyService.androidStartBleScan` / `directConnect` / `disconnectCurrentLink`、`BtKeyBleManger.readRssiPublic` / `send` / `sendV2` → 看扫描、连接、收发的调用链与帧内容（9001/9002 指令）。
3. 若官方「蓝牙无感」被服务端开关拦住（方法不被调用），再走 H9（独立 App 侧自实现 + 模块补能力）。
4. `BydProxModule` 的 probe 打印上限 90 条是故意限流（否则 logcat 会爆）；需要 BtKeyService 余下 181 个方法时可临时去掉上限重编。

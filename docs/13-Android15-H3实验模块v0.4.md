# 13 · Android 15 上 H3 实验（BydProxMod v0.4）：命令通道 + 自动 RSSI/9001 试跑

> 2026-12-25 01:50–02:05。承接 docs/12 §6 第 1–3 步（看 watch 日志 → 车边实测 → 补全方法清单）。
> 本轮只动 LSPosed 模块（`components/lsp_module`，v0.4）；**没有写脚本、没有改系统文件**（沿用设备上已有的 ezme-nodebug Magisk 模块）。

## 1. 先读 9.19 反编译源码得到的结论（`approach_unlock_20261223/decomp/jadx_parts`）

### 1.1 官方 RSSI 状态机 `com.byd.ble.rssi.c`（45 方法）
- 单例 `getInstance()`；构造时 `setRssiThreshold(-65)` → 阈值 enter=-65，exit=enter+5=-60（实测 `thr=-65/-60`）。
- EMA：`avg = avg*0.8 + rssi*0.2`；`computeState`：NORMAL 时 avg<thresholdEnter → OVER_THRESHOLD；否则 avg>thresholdExit → NORMAL。
- `startMonitoring()`：要求 `BtKeyService.isBleConnected()` 且 `getBleManager()!=null`，否则直接回退（log「Bluetooth not connected, cannot start monitoring」）。
- 采样循环：`startRssiThread` → HandlerThread "RssiCollector" → `readRssiPublic()`（BtKeyBleManger/nordicsemi）→ 回调 `onRssiRead(rssi)` → 1 s 后下一次；3 s 无回调→主动重发；连续失败 >10 次 → stopMonitoring；断开 → stopMonitoring。
- 另有 `requestSingleRssiRead()`（要求 isMonitoring），`addOnStateChangedListener(OnRssiStateChangedListener)`：`onRssiRead(int rssi, float avg)`、`onRssiStateChanged(RssiState, int rssi, float avg)`。
- 唯一调用 `c.startMonitoring()` 的官方业务方是 `com.byd.rpa.RssiDistanceManager`（RPA/NAVP 白名单逻辑；白名单默认关），**与「蓝牙无感」blecs 无关**。

### 1.2 BtKeyService（271 方法）里 H3 要用的入口（9.19 仍都在）
| 入口 | 说明 |
|---|---|
| `getInstance()` / `isBleConnected()` / `isBleReady()` / `isBtKeyServiceHasSuccess()` | `isBtKeyServiceHasSuccess` = state==CONNECT_SUCCESS（在 `onRecvActionAuthSuccess()` 里置位） |
| `onSendBtKeyCmd(int)` | → `BtKeyUtils.functionId2BtFrameArray(id)` → `FrameSendRecvWrapper.sendFrameData(TYPE_CTRL_CMD, frame, false)`。9001=解锁四门（`BT_CTRL_ITEM_UNLOCK_FOUR_DOORS`），9002=闭锁（`BT_CTRL_ITEM_LOCK`） |
| `requestConnect(b)` | `b.newImExplicitConnect()` / `newExplicitConnect(z,z2)` / `newDirectConnect(device, bool, rssi)` / `newReturnForegroundConnect()`；会 lazy init、`isBtKeyServiceHasSuccess` 为真时忽略（除非写通道疑似 Wedged） |
| `onChannelReady()` | GATT 就绪（开始鉴权 `mAuthInstance.startAuthOpt()`） |
| `onRecvActionAuthSuccess()` | 鉴权成功 → state=CONNECT_SUCCESS → `BydBleChannelManager.onBtKeyConnectStateChanged(5)` |
| `triggerBtConnect(Activity,boolean,boolean)` | **在 `BydBleChannelManager` 里，不在 BtKeyService** → v0.3 的 `W miss BtSvc.triggerBtConnect` 解释 |
- UI 解锁路径（`HomeAiCarFragment.onBtControlItemClick`）：`rpa.b.handleUnlockCommand()` → `startControlRequest()` → `btKeyService.onSendBtKeyCmd(9001)`；闭锁 9002 前多一道 `rpa.b.shouldAllowLockCommand()`（RPA/NAVP 距离守卫，白名单默认关 → 放行）。
- 官方「无感」解锁（`com.byd.aeri.nfc.blecs.d.doUserRanging`）最终也只是 `BtKeyService.getInstance().onSendBtKeyCmd(9001)`。
- 扫描失败码 **10 = scan timeout**（`handler msg.what==1`；没扫到车时必然出现，01:11 日志里反复 `broadcastBtKeyScanFail(10)` 就是这个）。
- 后台静默连接 `BydBleChannelManager.triggerBackgroundSilentBtConnect(activity)` 会被拦：未登录 / 蓝牙关 / 定位关 / 不可自动连接。

## 2. v0.4 模块改了什么（`components/lsp_module`，已装并生效）
- `BtKeyService.onRecvActionAuthSuccess` 的 hook 单独安装并在日志里打计数（实测 `W installed BtSvc.onRecvActionAuthSuccess hooks=1`，02:04 重编译安装后确认）。
- watch 增补：`ChanMgr.triggerBtConnect`、`BtSvc.requestConnect/prepareConnect/onChannelReady/onSendBtKeyCmd/stopScanLe`、`Frame = FrameSendRecvWrapper.sendFrameData/sendFrameDataV2/onResponseSuccess`（打字节 hex）。安装结果：`rssi 17/17 · BtSvc 22/22 · ChanMgr 9/9 · BleMgr 6/6 · Frame 3/3`。
- **命令通道**：模块在官方进程里动态注册广播接收器 `com.byd.proxmod.CMD`（`RECEIVER_EXPORTED`），extra `cmd`：
  `status | connect | rssi_start | rssi_stop | rssi_read | send (int extra id) | exp`。
  用法：`adb shell am broadcast -a com.byd.proxmod.CMD --es cmd status`（`--ei id 9002`）。
  反射调用官方 `BtKeyService` / `rssi.c` 的方法，结果打 `CMD …` / `H3 …` 日志。
- **AUTO_EXP**（一次/进程）：hook `BtKeyService.onRecvActionAuthSuccess` after → `EXP start` → `logStatus t0` → `rssi.c.startMonitoring()` → 20 s（watch 记录 RSSI 序列）→ `onSendBtKeyCmd(9001)` → 8 s → `EXP done`。

## 3. 本轮实测（02:00，非车边——车不在范围内）
```
E2 injected … main=true → E3 probe done → W installed rssi 17/17 BtSvc 22/22 ChanMgr 9/9 BleMgr 6/6 Frame 3/3
CMD receiver registered action=com.byd.proxmod.CMD
CMD rx: status → CMD status conn=false ready=false success=false rssiMon=false state=NORMAL avg=0.0 n=0 thr=-65/-60
CMD rx: rssi_start → H3 rssi.startMonitoring called (wasMonitoring=false)  （官方回退：蓝牙未连）
CMD rx: connect → H3 connect requestConnect(newImExplicitConnect) -> true
   → W BtSvc.requestConnect(BtKeyConnectRequest{mTriggerSceneType=TRIGGER_SCENE_IMEXPLICIT_CONNECT…}) -> true
   → W BtSvc.imExplicitConnectWithoutUpdateUI → callbackScanConnect → stopScanLe → androidStartBleScan -> true …
```
主进程 3912 全程存活。→ 模块在官方进程内 **反射取状态 / 调连接 / 调 startMonitoring 的链路已打通**（E4 的基础能力）。

## 4. 车边验证步骤（H3 实测，需要人带手机到车旁）
前提：手机蓝牙开、定位开（已核实：`bluetooth_on=1`、`location_mode=3`；BYD 的 BLUETOOTH_SCAN/CONNECT、FINE/COARSE_LOCATION 都已授予；ACCESS_BACKGROUND_LOCATION 未给，不影响前台）。
1. 车旁打开 BYD（或 `am start -n com.byd.aeri.caranywhere/com.byd.aeri.splash.module_splash.activity.SeaLaunchActivity`）。
2. 等 App 自己走 `triggerBackgroundSilentBtConnect → … → onRecvActionAuthSuccess`（日志 `W BtSvc.onRecvActionAuthSuccess`）。
3. 模块自动（AUTO_EXP）：`EXP start` → `rssi.startMonitoring` → 约 20 s 的 `W rssi.onRssiRead(n)` / `computeState` / `notifyRssiUpdate` → `W BtSvc.onSendBtKeyCmd(9001)` → `W Frame.sendFrameData(bytes=…)` → `W BleMgr.send(...)` → `W Frame.onResponseSuccess -> bytes[…]` → `EXP done`。
4. 观察：车是否解锁；日志里 `EXP t20000` 的 `conn/ready/success` 是否全 true。
5. 回来取日志：`adb logcat -d | grep BydProxMod` 或 `/data/adb/lspd/log/verbose_*.log`。

失败分支：扫描仍 10 超时 → 车不在广播/手机蓝牙/定位；能扫到但连不上 → 看 `W ChanMgr.onBtKeyConnectStateChanged(1, code, …)` 的 code；连上后 `rssi.*` 无日志 → 看 `rssi.startMonitoring` 是否报未连接或 `readRssiPublic` 调用。

## 5. 设备改动台账（回滚）
| 项 | 回滚 |
|---|---|
| `com.byd.proxmod` 0.3→0.4（`pm install -r`，包路径 `~~emRAjcM6ED_AJvLuYT8mSw==/com.byd.proxmod-XVe7FRVkdl2suHvqk8zbrg==`，LSPosed 自动更新 apk_path，仍 enabled+scope） | `pm install -r` 旧 apk 或 `pm uninstall com.byd.proxmod` |
| 临时文件 `/data/local/tmp/{proxmod-v04.apk, mc5.db*}` | 可删 |
| 重启 1 次 | — |
| 代码备份：`BydProxModule.java.bak-v03`；构建：`bash build.sh 0.4` → `build/BydProxModule-v0.4.apk` | — |

## 6. 下一步
1. **车边 H3 实测**（§4）——拿到 `rssi.onRssiRead` 序列与 9001 发送/响应日志后，H3 从「部分」转「已验证」。
2. 若 9001 成功：把 `AUTO_EXP` 改成由守候端触发（E4 正式 IPC，带校验，不再用裸广播），进入 E5 判定 FSM 移植。
3. 若连接/鉴权卡住：按 `onBtKeyConnectStateChanged` 错误码与 `onBtKeyConnectFail` 查；必要时试 `newExplicitConnect` / `newDirectConnect(device,…)` 路径。

## 7. 02:03 事故：启动过早 → 「不安全环境」复现 + 登录失效（非隐藏失效）

- 现象：02:07 用户报「又提示不安全环境了，然后跳成了登录失败」（界面弹「登录失效，请重新登录」）。
- 原因（实锤）：02:04 那轮刷完 v0.4 重启后，**我在 `sys.boot_completed=1` 后 2 秒（02:03:20）就 `am start` 了 BYD**。
  - logcat 起点 02:03:18；`Start proc 3763 … SeaLaunchActivity` 在 **02:03:20.551**（logcat `lc_0207.txt` 第 424 行）。
  - `ezme-nodebug/service.sh` 末尾是 `sleep 30` 才 `resetprop -n --file system.prop` → 开机前 ~35–40 s 内 `ro.build.type` 仍是 `userdebug`、`ro.build.tags` 仍是 `test-keys`。
  - App 在这一窗口内跑 bouncy root 检测 → `SafetyCheckUtil` 调 `rootWhiteValidate`（服务端 root 白名单）→ 非白名单 → 弹「当前为不安全环境，即将关闭APP」→ 用户关闭后 App 退出 → 02:06:27 重开时弹「登录失效，请重新登录」。
  - 现在属性已是 `user / release-keys`（02:18 核对），弹窗原因本身已消除；登录态需用户手动重新登录（模块只 hook BLE 类，不碰账号逻辑；登录失效是这次 unsafe 弹窗/退出的连带后果，不是模块造成）。
- 规则（以后照做）：**开机后等 ≥40 s（或先 `getprop ro.build.type` 确认=`user`）再启动 BYD**；`ezme-nodebug` 的 sleep 30 窗口期内手动开 BYD 同样会触发。
- 附带线索：App 自带日志在 `files/applog/*.2nd`（加密二进制，不可直接读）；`SafetyCheckUtil` 的 `rootWhiteValidate` 走 `getRootWhiteList` 接口，白名单命中才放行 rooted 设备（`rootCheckResult==0`），否则 `bouncy_root_close`。

## 8. 02:38 车边首测：「没有任何反应」的原因（模块 v0.5 诊断）

- 现场：用户带手机到车旁站 ~1 分钟。日志显示 **02:38:08 App 回前台触发 `requestConnect(TRIGGER_SCENE_APP_RETURN_FOREGROUND_CONNECT)`** → 反复 `androidStartBleScan → 20 s → broadcastBtKeyScanFail(10)`（约每 20 s 一轮，02:38–02:41 共约 10 轮）。**从未出现 `onRecvActionAuthSuccess`，也没有任何 connect 动作** → AUTO_EXP 没有触发。
- v0.5 模块新增：`BtKeyService$g.onScanResult` 回调逐地址打印（`SR addr=… rssi=… name=… rec[..]=hex`）、watch `scanToConnect/prepareConnect/btMacWrapperToReport/connectOneDevice`、CMD `status` 追加 `autoMac/svcMac/rand`。
- 诊断结果（02:48 无线 adb，家里，非车边）：
  - `CMD status … autoMac=<CAR_MAC> svcMac=<CAR_MAC> rand=false`：App 的 `mAutoBluetoothAddress` 就是车 MAC，且是**静态地址匹配**模式（`isAutoSupportRandomAddress=false`，`scanToConnect` 只认 `device.address == mAutoBluetoothAddress`）。
  - `SR` 能收到周围 5~6 个 BLE 设备（笔记本/手环等）→ **手机 BLE 扫描（含我们的 hook）本身工作正常**；`scanToConnect` 对这些地址都被过滤。
  - ⇒ 车边那分钟里**车广播（地址 <CAR_MAC>）没有出现在扫描结果里**（当时 v0.5 还没装、没有 SR 记录，但 App 没进 connect 也印证没匹配到）。
- 下一步（再次车边）：到车旁**先拉一下门把手/按微动开关让车唤醒**（车可能处于深度睡眠停广播），再打开 BYD App 等 30 s；看 `SR addr=<CAR_MAC> …` 是否出现。若仍无 → 需查车端广播（是否只有车钥匙近场/车辆唤醒后才广播）。
- 无线 adb：`adb pair`（mDNS 的 `_adb-tls-pairing` 端口）+ `adb connect <PHONE_IP>:<PORT>`（connect 端口看 `adb mdns services` 的 `_adb-tls-connect._tcp`）；v0.5 走 `pm install -r` + `am force-stop`/`am start` 即生效，**无需重启**（省掉 ezme-nodebug 的 30 s 窗口坑）。

## 9. 设计原则（用户 02:46 追加）：省电为一等约束

- 旧线 guard v3 有 `use_pending_scan`（PendingIntent 扫描）开关但默认 false（callback 模式），因开发问题未采用；新路线**从设计之初就把低功耗放进来**。
- 方向（待随 E4/E5 落地）：守候端自己用 **PendingIntent scan**（系统代收、扫到才唤醒、无常驻进程、无 FGS）做「靠近」一级判定（低占空比、设备地址过滤）；满足「接近」后才 root 拉起官方 App 做 BLE key 连接/鉴权/读 RSSI/发 9001；离开/闭锁后释放官方 App（壳不常驻）；模块仅在官方进程存活期存在、正式版关闭 watch 日志；FSM 事件驱动、无轮询、无长 wakelock、超时退避。代码要求严谨（规格先行、仿真回归、异常/线程边界清晰）。

## 10. 02:49 第二趟车边：扫到车了 → 连接因信号弱失败（302）

- 02:49:12 起，日志（`lc_0256.txt`）：
  - `W BtSvc.prepareConnect(XX:XX:XX:XX:XX:XX,-102,0)`（4 次：-102/-105/-101/-99）
  - `W BtSvc.connectOneDevice(XX:XX:XX:XX:XX:XX,<CAR_MAC>)` → `W BtSvc.doConnectOneDevice(…,6478)`
  - `D/BluetoothGatt: connect() - device: XX:XX:XX:XX:XX:XX, auto: false` → `btif_gattc_open_impl: Transport=BT_TRANSPORT_LE, address type=1, phy=1`
  - 02:49:14.176 `on_connection_complete: Le connection completed to device:xx:xx:xx:xx:xx:xx` → **0.3 s 后** `btm_ble_read_remote_features_complete: Failed to read remote features status:HCI_ERR_CONN_FAILED_ESTABLISHMENT` → `gatt_cleanup_upon_disc: Connection timeout … reason:GATT_CONN_FAILED_ESTABLISHMENT`
  - → `W BtSvc.broadcastBtKeyConnectFail(302)`，同一模式 4 次全部失败。
- 结论：**手机扫描、hook、连接发起都正常**；失败原因是 **RSSI -99~-105 dBm 太弱**（BLE 连接维持不住；广播能收到但 GATT 建不起来）。不是 App/模块问题。
- 02:57 我在中间位置又发了一次 `CMD connect`：**连车广播都扫不到了**（每 10 s `broadcastBtKeyScanFail(10)`，没有 prepareConnect）→ 车在用户离开后似乎停广播/休眠了。
- 下次（不再让用户反复跑）：把手机放到车边（贴门把手/车内）；守候端未建前可由我通过无线 adb 远端触发 `am start` / `CMD connect` 并读日志；`onRecvActionAuthSuccess` 后 AUTO_EXP 自动跑（RSSI 20 s → 9001）。

## 11. 旧线为什么不用 PendingIntent 扫描（查证结论，供新设计避坑）

来源：`REVIEW-plan-v2.md`、`REFACTOR-HANDOFF.md`（旧线 review/交接）、旧 guard `BleWatcher.java` / `ScanResultReceiver.java`。
1. 旧线 `use_pending_scan` 默认 false；REFACTOR-HANDOFF 实测：**重装后 25 s 内 0 条样本（同位置 callback 正常），原因当时未定**（疑重装后接收器状态异常）；另一条记录「PendingIntent 模式不常驻前台服务——已证伪（扫描结果收不到）」。
2. 旧实现本身有硬伤（REVIEW-plan-v2 已点名）：
   - `ScanResultReceiver` 只在 `BleWatcher.INSTANCE != null` 时处理，否则 `BLE: scan receiver no watcher` 直接丢 —— **进程被杀/重建后，系统把结果送来也没人接**（pending 模式最大价值被抵消）。
   - 批量模式没有 `onScanFailed` 回调，错误只在 `ERROR_CODE` extra 里且被 `return` 忽略；5/10/20 s 退避与 60 s 看门狗在 pending 模式下状态失配。
   - `exported=false` 的接收器能否收到系统投递，当时只是推断并未实测。
3. 平台本身不是问题：9.19 官方 `com.byd.aeri.nfc.blecs.proximity` 在 Android 12+ 也用 `startScan(null, settings, PendingIntent)`（`ProximityScanReceiver.scanPendingIntent`）。新设计要用对，必须：静态 receiver（不依赖内存单例）、onReceive 内自己拉起服务/初始化状态机、处理 ERROR_CODE、进程重建后能重新注册扫描、开机/蓝牙开关后重新 arm、不与 callback 扫描同时开；并在 A15 ROM 上实测（息屏/杀进程后能否唤醒）。

## 12. 「模块零常驻」是什么意思 / PendingIntent 能唤醒谁

- LSPosed 模块**没有自己的进程**：代码只注入到官方 App（`com.byd.aeri.caranywhere`）的进程里运行。官方 App 被杀/退出，模块就不存在了——这不是取舍，是 LSPosed 模块的机制。
- **PendingIntent 扫描由「守候端 App」自己注册**（它自己的 manifest receiver）；系统收到广播后拉起的是**守候端 App**，不是模块。它不能把 LSPosed 模块叫醒。
- 流程：`PendingIntent 扫描唤醒守候端 → 守候端判接近 → root am start 官方 App → 系统起官方进程时 LSPosed 注入模块 → 连接/鉴权/读 RSSI/发 9001 → 用完 force-stop 官方 App（模块随进程消失）`。
- 所以「模块零常驻」与「PendingIntent 能唤醒」不冲突：被唤醒的是守候端自身。

## 13. 03:08 H3 全链路跑通（亮屏 + CMD connect 触发）

前置发现（03:04–03:06）：
- 03:04 `dumpsys power` → `mWakefulness=Dozing`（息屏锁屏）；`dumpsys bluetooth_manager` GATT Scanner Map：BYD 的扫描 `Suspended Time: 10048 ms / Active Time: 6 ms / 0 results`（`12-25 02:57:30 - 10054ms 0 results (1) CB Regular Scan`，config `ScanMode=LOW_LATENCY, callbackType=ALL_MATCHES`）→ **息屏把扫描挂起了**（同时 02:58 后 BYD 主进程 16774 已死）。与旧线 `2026-11-29-session-log.md`「屏幕 Dozing 时扫描 0 条结果，唤醒即恢复；熄屏同时冻住 WiFi 与 BLE 扫描」一致。
- 03:06 唤醒解锁（`input keyevent KEYCODE_WAKEUP` + 上滑 + `wm dismiss-keyguard`）→ 屏幕 Awake；`am start` 冷启动 BYD（新 pid 20546）→ 冷启动后 App 自己**没有**发 requestConnect；用模块 `CMD connect`（`am broadcast -a com.byd.proxmod.CMD --es cmd connect`）触发。
- 03:07~ 扫到车：`SR addr=<CAR_MAC> rssi=-86 name=BYD BLE3 rec[62]=02010611069ecadc240ee5a9e04f54554120445942…07ff<CAR_MAC_HEX>…`（**车广播的 manufacturer data 里带 MAC `<CAR_MAC_HEX>`**）→ `prepareConnect(-86)` → `doConnectOneDevice` → `onChannelReady` → 帧 `TYPE_NEW_BT_KEY_RANDOM_EXCHANGE`(20B)→`onResponseSuccess`(16B) → 帧 `TYPE_NEW_BT_KEY_AUTH`(20B)→`onResponseSuccess`(16B) → `onBtKeyConnectStateChanged(5)` → `onRecvActionAuthSuccess`。
- **AUTO_EXP 自动执行**：
  - `EXP start (auth-success)` → `EXP t0 conn=true ready=true success=true rssiMon=false state=NORMAL avg=0.0 n=0 thr=-65/-60`
  - `H3 rssi.startMonitoring called` → `rssi.startMonitoring` → `startRssiThread` → 每 ~1 s `readRssiPublic()` → `onRssiRead(-92/-88/...)` 20 个样本
  - `EXP t20000 conn=true ready=true success=true rssiMon=true state=OVER_THRESHOLD avg=-88.74 n=20 thr=-65/-60`
  - `H3 sendCmd onSendBtKeyCmd(9001)` → `W BtSvc.onSendBtKeyCmd(9001)` → `Frame.sendFrameData(TYPE_CTRL_CMD, bytes[20]=…)` → `BleMgr.send(...)` → `Frame.onResponseSuccess(...)` → `ChanMgr.onBtKeyConnectStateChanged(6)`（= onSendResponseSuccess）→ 后续多帧 `3d…` 响应
  - `EXP t+28000 … avg=-85.89 n=27` → `EXP done`
  - 03:08:33 `CMD status conn=true ready=true success=true rssiMon=true state=OVER_THRESHOLD avg=-87.01 n=52`；`dumpsys bluetooth_manager` GATT Client Map entries=1（连接处于活跃）。
- 结论：**H3 打通**——模块在官方进程内可以 连接（偶需 -86 dBm 级信号）→ 鉴权 → `rssi.c` 周期采样 → `onSendBtKeyCmd(9001)` 发出并收到成功响应。车端实际是否解锁待用户确认（9001 响应成功）。
- 附带事实：车连接态下官方（及我们）停扫；`dumpsys` 可看 GATT Client Map entries=1 判断是否连接态。息屏 → 扫描 Suspended（AOSP 行为，A15 实测）。

## 14. 待复核（用户 03:04 要求）

- 旧线「pending 扫描 0 样本（原因未定）」需要自己重测/复核（怀疑受「息屏挂起 + receiver 依赖内存单例」混合影响）；不能直接采纳旧结论。
- 旧线「连接态车机停广播」已被本机日志与旧线文档双向印证（02:49 连接前能扫到；连上后扫不到是预期）。
- 屏幕/锁屏状态对扫描的影响（AOSP/LineageOS 15 实测 Dozing→Suspended；氢 OS 差异待对比）。
- 前端界面：需要（阈值/开关/日志查看）；方案：**守候端 App 自带进程 + 设置/日志界面**；LSPosed 模块保持无独立进程（注入件），PendingIntent 唤醒的是守候端本身。

## 15. 03:26–03:28 验证闭环：9001 解码 / 锁态 / 快路径 / 离群 / 多档数据 / 待测判据

### 15.1 9001 回包与车锁状态（H3 判定依据）
- 9001 回包 `24e5050100c68c5319dfa66c32f8bfd8`（16B）。App 代码：`FrameSendRecvWrapper` CTRL 分支 → `BtJniUtils.parseCtrlCmdResult(bArr)`；`BtKeyService.lambda$onActionCtrlCmd$12`：**result != 1 → handleCmdFailureResult；== 1 → handleCmdSuccessResult** → `handleCmdSuccessResultOld` 末尾 `onBtKeyConnectStateChanged(6)`。
- 日志实测：`onResponseSuccess(24e5…)` 紧跟 `ChanMgr.onBtKeyConnectStateChanged(6)`（无 7/失败）→ **result=1，成功**。
- 独立佐证（车自己上报）：`CMD lockstate` 后回调 `LOCKSTATE cb lock{LF=1,RF=1,LR=1,RR=1,Rear=2} door{LF=1,RF=1,LR=1,RR=1,Rear=1} carStatus=0 powerGear=1 readyLight=0`；`CarDoorLockStatus`：0=INVALID、1=UNLOCK、2=LOCKED → **四门解锁、后备箱仍锁**。→ 车确实解锁（不是只信回包）。解锁后 20–30 s 不拉门会自动回锁，不代表我们发过 9002。

### 15.2 快路径（auth 成功 → 1 s 内发 9001）
- `CMD exp_fast`（武装）→ `CMD disconnect`（`disconnectCurrentLink()` 反射）→ 官方自动重连（`requestConnect(TRIGGER_SCENE_IMEXPLICIT_CONNECT)`）→ `onBtKeyConnectStateChanged(5)` → `onRecvActionAuthSuccess` → **`EXP_FAST sent 9001 dt=331ms`** → 回包同样 `24e5…` → `onBtKeyConnectStateChanged(6)` → LOCKSTATE 四门=1。**快路径成功**。

### 15.3 离群样本与 guard_v3 的离群处理
- 实测 20 样本：avg=-88.74，最低 -92，**最高 -58**（单点离群，比均值高 ~30 dB）。
- guard_v3：`BleWatcher` 用 3 样本环形窗 `rssiWin[3]`（样本入窗限速 500 ms）+ `median()` 三数中值作为判定值 `rssiValue()`；"强信号快速"路径要求 `lastRssi` 与 `median` 同时 ≥ UNLOCK_FIRE+3 且持续 1 s。**没有显式离群门**（单点 -58 会被中值挡掉，但 `lastRssi` 仍被用于 strong 路径，存在被单点拉快的风险）。
- 新 FSM 需补：显式离群门（如 |sample−median| > 12 dB 丢弃/需连续 2 次确认）+ median-of-3/5。
- 官方 rssi.c 是 EMA(0.8/0.2)：-58 会把 avg 拉高约 +6 dB → 官方阈值 -65 下可能误判近。

### 15.4 多档位 RSSI 连接成功率（目前数据）
| 档 | 样本 | 结果 |
|---|---|---|
| -99 ~ -105 dBm | 4 次 connect 尝试（02:49） | 0/4 成功（LE 连接建立后 ~1.7 s `HCI_ERR_CONN_FAILED_ESTABLISHMENT`） |
| -86 ~ -92 dBm | 03:07 连接成功 1 次；03:25 自动重连成功；03:26 disconnect 后重连成功；连接态持续 725 样本 / ~12 min 未断 | 成功 |
| 结论（暂） | 门槛在 -95 ~ -99 之间；`PULL_ABS=-92` 作为提前拉起阈值仍合理（在能连的 -86 之上留 6 dB 余量） | 需补 -90/-95/-100 档 |

### 15.5 息屏 / Doze 待测判据（先写后测）
1. PendingIntent 扫描（守候端）息屏 10 min：判据 = ① 守候端日志 `SCAN_RESULT` 条数 > 0 且出现车 MAC 广播；② `dumpsys bluetooth_manager` 该包扫描 `Active Time` 增长、`Suspended Time` 不≈全程；③ 同条件 callback 扫描（对照组）0 条且 Suspended≈全程。
2. 已连接时息屏 10 min：判据 = 链路 RSSI 采样持续（`rssi.onRssiRead` 条数 ≈ 10 min/1 s）；链路不断。
3. 息屏时 WiFi adb 是否仍通（旧线记录：与扫描同源同时失效）。

### 15.6 冷启动 connect 路径
- 03:06 冷启动（`am start`）后 20 s 内无 `requestConnect`；03:24 `am force-stop`+`am start` 后 App 自行连上（03:25:27 `requestConnect` 返回 false 是因 `isBtKeyServiceHasSuccess()==true` 被忽略）。
- 结论：不依赖冷启动自发；守候端路径 = root `am start` 官方 App → 模块加载 → `CMD connect` → `BtKeyService.requestConnect(b.newImExplicitConnect())`（02:57 / 03:07 实测 true → 扫→连→鉴权）。

### 15.7 文档同步（03:28）
- `STATE.md` 顶部 → 03:28 版；`README.md` v0.4→**v0.6**；`docs/01`、`docs/12`、`NEXT_SESSION_PROMPT` 阈值统一为 guard_v3 `Thresholds.java`（UNLOCK_FIRE=-75 / LOCK_FIRE=-85 → 派生 -85/-92/-78/-92）。
- 模块 v0.6：`AUTO_EXP=false` 默认；新增 CMD `lockstate`（读 `mCarConditionStatus` + 注册 `OnCarConditionStatusListener` 代理）、`disconnect`、`exp_fast`。

## 16. 03:45 补测 9002（解锁后 ~4 s 发 9002）

- 基线：`CMD lockstate` → `lock{LF=2,RF=2,LR=2,RR=2,Rear=2}`（全部 LOCKED）。
- `CMD send id=9001` → 回包 `24e5050100c68c5319dfa66c32f8bfd8` → `stateChanged(6)` → LOCK 事件 `{1,1,1,2}`→`{1,1,1,1}`（四门 UNLOCK）。
- 约 4 s 后 `CMD send id=9002` → 帧 `TYPE_CTRL_CMD` → 回包 `24e507010000c68c5319dfa66c32f8ca` → `stateChanged(6)`（result=1）→ LOCK 事件 `{2,2,1,2}`→`{2,2,2,2}` → `CMD lockstate` = `lock{2,2,2,2,2}`（四门 LOCKED）。
- 回包格式对照：9001 回包 `24e5 05 01 …`、9002 回包 `24e5 07 01 …`（byte2 = 控制码 0x05/0x07；byte3 = result 0x01=成功；与 `parseCtrlCmdResult==1` 的判定一致）。
- 另：`CMD send id=9001` 时 `exp_fast` 未武装也能直接发（`send` 命令路径），但**要求 conn/ready/success=true**（未连时发会静默失败）。

## 17. 第 0 步（最小壳）：息屏三关开跑（04:40–）

**准备**：模块 **v0.7**（`CONNECT` 带 `mac`/`rssi` extras → `newDirectConnect(adapter.getRemoteDevice(mac), true, rssi)`）；新装守候端**探针** `components/guard_app`（包 `com.byd.proxguard`，无 UI；`CTL` 广播控制 PendingIntent 扫描 / callback 扫描，`SCAN_RESULT` 收结果并打 `ProxGuard` 日志；权限 BLUETOOTH_SCAN/CONNECT + 定位 已 `pm grant`）。

### T-D4（息屏 Doze：am start → CONNECT(newImExplicitConnect) → 能否 AUTH_OK）— **失败（预期）**
- 04:40 屏 `Dozing`；`am start SeaLaunchActivity`（进程起，v0.7 加载）；`CMD connect`（无 mac）→ `requestConnect -> true` → `imExplicitConnectWithoutUpdateUI` → `androidStartBleScan -> true` → **`broadcastBtKeyScanFail(10)`**（10 s 超时）→ 循环重试，**无 `scanToConnect`/`prepareConnect`/`AUTH` 日志**。
- 结论：Doze 下 App 的 callback 扫描被挂起（dumpsys Suspended~全程），`newImExplicitConnect` 这条「先扫后连」的路径息屏走不通。**T-D4 = FAIL**。

### T-H3-2（息屏 Doze：`newDirectConnect(mac,true,rssi)` 免扫描直连）— **成功**
- 同样 `Dozing` 状态下：`am broadcast -a com.byd.proxmod.CMD --es cmd connect --es mac <CAR_MAC> --ei rssi -86`
- 日志：`H3 connectDirect(<CAR_MAC>,-86) requestConnect -> true` → `doConnectOneDevice(…<CAR_MAC>,374)` → **`onChannelReady()`** → **`onRecvActionAuthSuccess`**。
- 结论：**息屏直连可行**（不依赖扫描）；T-H3-2 = PASS。配合 T-D1（G 用 PendingIntent 扫描发现车广播，拿到 RSSI/时刻）→ 息屏靠近解锁链路成立（前提 T-D1 过）。

### T-D2（已连接态息屏 10 min：RSSI 采样是否持续）— **PASS**
- 04:27→04:37（全程 `mWakefulness=Dozing`）：`CMD status conn=true ready=true success=true rssiMon=true … n=591`（≈1 样本/s）、`avg -85.7`、`GATT Client Map entries=1` 全程未断。→ Doze 下已连接链路的 RSSI 采样正常持续。

### T-D1（Doze 下 PendingIntent 扫描能否收到车广播）— **初测 FAIL（默认/白名单+LOW_POWER 变体都被挂起）**
- 探针（com.byd.proxguard）踩到/修掉的几个坑：
  1. 新装 App 处于 stopped 状态 → 需 `am broadcast --include-stopped-packages`；自定义 action 的 manifest receiver 对隐式广播不生效（API 26+ 限制）→ `am broadcast -n com.byd.proxguard/.CtlReceiver`，PendingIntent 也改为**显式 Intent**（`new Intent(ctx, ScanResultReceiver.class)`）。
  2. `BLUETOOTH_SCAN` 未标 `neverForLocation` 时，后台扫描要 `ACCESS_FINE_LOCATION`（appops=foreground → 后台被拒：`BluetoothUtils: Permission denial: Need ACCESS_FINE_LOCATION permission to get scan results`）→ manifest 给 BLUETOOTH_SCAN 加 `android:usesPermissionFlags="neverForLocation"` 后屏亮扫描即正常（CB/PI 都能收到：`PI rssi=-82 … name=BYD BLE3 rec=…07ff<CAR_MAC_HEX>… latMs=12`，PI 唤醒延迟 ~7-21 ms 屏亮时）。
- Doze（`mWakefulness=Dozing`，未充电）：
  - 默认（LOW_LATENCY，非白名单）：PI 扫描 dumpsys 显示 `Suspended Time:141711ms / Active Time:13887ms`，息屏后 90 s+ logcat 里 `ProxGuard: PI` 计数 = 0；`dumpsys deviceidle` mState=INACTIVE mLightState=INACTIVE（轻睡）。
  - V2（`dumpsys deviceidle whitelist +com.byd.proxguard`（忽略电池优化）+ `SCAN_MODE_LOW_POWER`，stop/start 后 35 s）：仍 0 条。
  - → 该 ROM（LineageOS 22.2）Doze 会把 PendingIntent 扫描也挂起（与官方 App 的 callback 扫描一致）。**下一步试 FGS 窗口变体（B2）/短唤醒**。
- 备注：测试中给 `com.byd.proxguard` 加过 deviceidle 白名单（设备改动，回滚：`dumpsys deviceidle whitelist -com.byd.proxguard`）。

### T-D1 复测（带 filter，v2 判据先写）— 05:05 起

**线索（用户 05:01）**：AOSP `ScanManager.requiresScreenOn()` = `!isOpportunistic && !isFiltered` → 只挂起**无过滤**扫描；带非空 `ScanFilter` 的扫描息屏照常（8.1 起；A14+ 同）。探针之前一直是 `startScan(null, …)` → T-D1 FAIL 很可能是**假阴性**。息屏后台扫描会被降级到 `SCAN_MODE_SCREEN_OFF`（窗口 512 ms/周期 10240 ms ≈5%），发现延迟 0–10 s；带 FGS 的 LOW_LATENCY 或可保速（待测）。
**旧仓印证**：旧 guard `BleWatcher.buildFilters()` 就用 `setServiceUuid(ParcelUuid(UUID.fromString(SERVICE_UUID)))`，`SERVICE_UUID = "42594420-4155-544f-e0a9-e50e24dcca9e"`（= 广告里 16 字节 UUID `9e ca dc 24 0e e5 a9 e0 4f 54 55 41 20 44 59 42` 的反序）；GuardBridge R14 注释「仍属 filtered scan（息屏不挂起）」。旧 docs/02：「息屏下过滤扫描仍活跃；非过滤/全量可能被系统挂起（8004 改过滤的原因）」。
**纠正一个假设**：广告 `07 ff <CAR_MAC_BYTES>` 里的 `07` 是 AD length、`ff` 是 AD type(0xFF)，payload 6 字节是 MAC —— **不存在 manufacturerId 0x07FF**。按 Android 解析，manufacturerId = <MFR_ID>(=MAC[0..1])、data = MAC[2..5]（<MFR_DATA>，与旧 `KeyAddress` 推演一致）。探针实测：`setManufacturerData(<MFR_ID>, <MFR_DATA>, null)` 能匹配车（`PI rssi=-83 … BYD BLE3`）；`setManufacturerData(0x07FF,…)` 匹配不到（空/全匹配）。**产品用 service UUID 过滤（与 MAC 无关）最稳**，manufacturerData 由 MAC 派生只作备选。

**判据（10 min，Dozing，不充电，变体 a：PI + service-UUID filter，无 FGS）**：
1. 息屏 10 min 内 `ProxGuard: PI` 条数 ≥1（预期每分钟若干条 → 量级 ~几十条）；
2. `dumpsys bluetooth_manager` 该 scan 结果计数递增、不再 `Suspended` 占满（或有 Active Time 增长）；记录 `Scan Config` 的 ScanMode；
3. 记录发现延迟 `latMs`＝`onReceive`/回调时刻 − `ScanResult.timestampNanos`（已有日志字段）分布（中位/p95/max）。
**变体**：b) callback + filter（无 FGS）；c) FGS + LOW_LATENCY + filter。

### T-D1 复测结果（带 filter）— **PASS（三变体全过，3T / LOS 22.2）**

| 变体 | 配置（均 Dozing、不充电） | 结果 |
|---|---|---|
| **a** PendingIntent + filter（无 FGS） | service UUID `42594420-4155-544f-e0a9-e50e24dcca9e`；10 min | **63 条**（>0，仅 BYD BLE3）；`dumpsys` Ongoing 带 filter、**无 Suspended 行**、ScanMode=LOW_LATENCY；延迟 latMs min 5 / 中位 **18** / p95 23 / max 25；`deviceidle` mState=INACTIVE mLightState=INACTIVE |
| **b** callback + filter（无 FGS） | 同上；~2.8 min | 20 条；Ongoing Filter 20 results、无 Suspended、LOW_LATENCY |
| **c** FGS(connectedDevice) + callback + filter | `fgs_start`（Background started FGS: Allowed, uidState: RCVR）；~2.8 min | **83 条**（≈29/min，明显高于 a/b 的 ~7/min）→ FGS 保持了更高占空比 |
| 对照（去白名单） | 移除 `deviceidle whitelist` 后：仅 a（PI+filter）70 s | 10 条、无 Suspended → **filter 本身就够**，不需要忽略电池优化 |

**结论**：T-D1 **PASS**（v1 FAIL 确为 `startScan(null,…)` 空过滤造成的假阴性）。**息屏三关（3T/LOS22.2）齐活**：T-D1(PI+UUID filter) + T-H3-2(directConnect) + T-D2(连接态息屏 RSSI 持续)。
**旧仓印证**：旧 guard `BleWatcher.buildFilters()` 即 `setServiceUuid(ParcelUuid(UUID.fromString(SERVICE_UUID)))`（`SERVICE_UUID="42594420-4155-544f-e0a9-e50e24dcca9e"`，为广告 16B UUID `9ecadc24…` 的反序）；GuardBridge R14 注释「仍属 filtered scan（息屏不挂起）」；失败 fallback `new ScanFilter.Builder().build()` + 客户端按 MAC 比对。**可沿用**：SERVICE_UUID 常量、buildFilters/fallback 结构、按服务 UUID 过滤（与 MAC 无关，rand 车型也适用）。
**注意/待办**：本次 `deviceidle` 是 INACTIVE（只是熄屏锁屏，未进深睡）→ 已补 T-D1-IDLE 真深睡复测（下）；FGS 占空比更高但耗电未测；`manufacturerData` 由 MAC 派生（id=<MFR_ID>,data=<MFR_DATA>，已实测匹配车）仅作备选；0x07FF 不是 manufacturerId（07=AD len、ff=AD type，用户已确认误读，以 service UUID filter 为准）。

### T-D1-IDLE 真深睡复测（`force-idle` → `mState=IDLE`，变体 a）— **PASS**

- 背景：上面三变体均在 `mState=INACTIVE`（仅熄屏锁屏、未进深睡）下测得；05:38–05:48 用 `adb shell dumpsys deviceidle force-idle` 进入真 IDLE（`mForceIdle=true`、`mState=IDLE mLightState=OVERRIDE`、`mWakefulness=Dozing`、不充电 82%→81%）重测变体 a（PI + service-UUID filter，无 FGS，无白名单）。
- 结果：**66 条 / 10 min**（均值 9.2 s/条；latMs min 12 / 中位 20 / p95 24.8 / max 25 ms）；`dumpsys bluetooth_manager`（com.byd.proxguard）：scans 15→16，active 1,549,763→2,163,060 ms（+613 s），**suspend 2,410,572→2,410,572（+0）**，results 538→606（+68）；全程 `mState=IDLE`；无线 adb 全程未断。
- 簇/间隔（影响新 FSM 参数）：44 簇（1 条 24 / 2 条 18 / 3 条 2，簇内间隔 0.2–2 s）；相邻样本间隔中位 8.9 s、均值 9.2 s、**max 31.6 s**（>15 s 16 次、>20 s 6 次、>25 s 4 次；31.6 s 那次两端 RSSI 都是 -83）→ 采样上限据此定：docs/14 v0.7 的 `PI_NO_SAMPLE_GAP`(60 s，**只清窗/日志，不算「人已离开」、不 re-arm**)；静默重武装 ≥100 s；PI 去重按簇（<2 s 取最大）。
- 恢复：`scan_pending_stop` → `dumpsys deviceidle unforce`（`mForceIdle=false`；静止+熄屏下 `mState` 仍 IDLE 属正常 Doze 行为）→ whitelist 无 `com.byd.proxguard` → 删 `/data/local/tmp/td1_idle_unforce.log`。
- 证据：`docs/evidence/td1_idle_a_summary.md`、`docs/evidence/td1_idle_a.log`。
- 结论：**T-D1 在真深睡下同样成立**（3T / LOS 22.2，单次 10 min）；**息屏三关齐活（含真 IDLE）**：T-D1（INACTIVE + 真 IDLE）+ T-H3-2 + T-D2。

## 18. 车边锁态实测（v0.8 / A7 需求）— **已完成（2026-12-25 06:59–07:01，3T）**

**结论速览**（模块 v0.8，main 进程 pid 16006；原始模块日志 `<LOCAL>/evidence/td_lockquery_raw_20261225.log`，脱敏摘要 `docs/evidence/td_lockquery_summary.md`）：

1. **锁态回包延迟**：`AUTH_OK` 自动查询 07:00:19.916 发出 → 首帧回调 07:00:21.773（`dt=1858ms`，但该帧是全 0 占位 `lock=-1`）→ 真实锁态 `lock=2` 于 07:00:21.887 到（查询后 ~1.97 s）；`CMD lockstate` 查询 `dt=1132ms`。均 ≤3 s。
2. **查询前 `mCarConditionStatus` 缓存**：AUTH_OK 后首次查询前 `cached=null`（此前无缓存）；之后 `CMD lockstate` 时 `cached=lock{LF=2,...,Rear=2}`（已有缓存值）。
3. **回调线程 / 进程**：`LOCK cb … thread=main pid=16006` —— 主线程（`Rx3Scheduler.main()` 调度）、主进程内（模块只注入 main 进程）。`addOnCarConditionStatusListener` 会把当前缓存值立刻异步回放一次（首次注册时缓存 null 无回放；日志里的 `LOCK cb toString` 是 `checkListenerExist` 对代理调 `toString`，忽略）。
4. **lock 取值确认**：`1=UNLOCK`、`2=LOCKED`。9001 前为 `lock{2,2,2,2,Rear=2}`；9001 回包后车端主动推多帧 `3d000101…` 车况帧 → `lock{1,1,1,1,Rear=2}` → `lock=1`（**Rear 解锁后仍=2，故 `lock` 只看四门 LF/RF/LR/RR，不看 Rear**）。另：车况帧里会出现全 0 过渡帧（`lock{LF=0,…}` → `lock=-1` unknown），**G 必须把 `lock=-1` 按 unknown 处理（不触发 `skip:already_unlocked` / `manual_lock`）**。
5. **9001 之后官方是否自己查车况**：**否**。9001 回包 `24e50501…` 后 `W BtSvc.handleCmdSuccessResult(false,5,null)`（`isSupportVehicleStatusQuery=true` 走旧分支，未进「新RKE查询车况」分支），日志中无 `checkAndInquiryCarCondition`、无 `btInquiryCarCondition CALLED`（全程仅两次：auto 查询与 lockstate 查询）；但车端会主动推车况帧更新 `mCarConditionStatus` → 回调拿到 lock=1。
6. 解锁后 ~17 s 旧进程 16006 被杀（**未解释**，查证记录）：
   - `dumpsys activity exit-info com.byd.aeri.caranywhere`：pid 16006 @ 07:00:58.276 `reason=2 (SIGNALED) subreason=0 (UNKNOWN) status=9`、importance=300、state=empty、trace=null → **SIGKILL**；`logcat -b events` 在 07:00:58 无对应 `am_kill`（仅 07:01:44 我方 force-stop 的 3 条 am_kill），也无 lmkd/低内存记录 → **发 SIGKILL 者未知**。
   - 此前 07:00:49.398 有一个 phantom 子进程 **pid 16030**（cmdline 同 `com.byd.aeri.caranywhere`、父 16006、约 06:59:21 起）SIGSEGV（`tombstone_02`：pc=0x6ac / sp=0 / lr=0，x1=0xb6a286af、x2=0xfff；同进程其他线程栈有 `libDexHelper.so` 的 `usleep/nanosleep`）；~9 s 后主进程 16006 被 SIGKILL；07:00:58.255 `xcrash_dumper`(16717，主进程的 phantom 子进程) ptrace 失败后 2 ms 主进程死亡。`tombstone_00/01` 是安装 com.byd.proxmod 时 `art_exec/dex2oat` 的 SIGABRT（与 App 无关）。
   - 推测与壳（libDexHelper）子进程崩溃/自保护有关，但无直接证据 → **记为未解释**；待有 G 守卫（App 常驻）时复测是否仍发生。
   - 07:01:08 pushservice 拉起新进程 16805（模块重新注入）；BLE 链路随旧进程断开 —— 与 G 的 `WATCH_LEFT` 断链重连场景一致。

**执行时间线（2026-12-25 CST）**

| 时间 | 事件 |
|---|---|
| 06:58:53 | 安装 `BydProxModule-v0.8.apk`；force-stop BYD |
| 06:59:22–27 | `am start SeaLaunchActivity` → 注入 pid 16006；`W installed BtSvc 29/29`；`install cond listener added thread=main` |
| 06:59:53 | `CMD status` → `conn=false … autoMac=<CAR_MAC> rand=false` |
| 06:59:5x | `CMD connect mac <CAR_MAC> rssi -80` → directConnect → onChannelReady → RANDOM_EXCHANGE → AUTH |
| 07:00:19.879 | `W BtSvc.onRecvActionAuthSuccess` |
| 07:00:19.916 | `LOCKQ start src=auto cached=null t=17860224`；`btInquiryCarCondition CALLED thread=proxmod-lockq-auto stack=…BydProxModule$5.beforeHookedMethod…`；发查询帧 `5bb5da05e0df…` |
| 07:00:21.773 | `LOCK cb lock=-1 t=17862072 thread=main pid=16006 lock{LF=0,RF=0,LR=0,RR=0,Rear=0} …`（首帧全 0） |
| 07:00:21.776 | `LOCKQ done src=auto dt=1858ms cbThread=main lock=-1`；`EV LOCK lock=-1 src=auto` |
| 07:00:21.887 | `LOCK cb lock=2 t=17862185 thread=main … lock{LF=2,RF=2,LR=2,RR=2,Rear=2}` → `EV LOCK lock=2 src=cb` |
| 07:00:32.303 | `CMD lockstate` → `LOCKQ start src=query cached=lock{LF=2,…,Rear=2}… t=17872609`；`btInquiryCarCondition CALLED thread=proxmod-lockq-query` |
| 07:00:33.437 | `LOCK cb lock=2 …` → `LOCKQ done src=query dt=1132ms cbThread=main lock=2` → `EV LOCK lock=2 src=query` |
| 07:00:40.417 | `CMD send id=9001` → `onSendBtKeyCmd(9001)` → 帧 `5bb54926…` |
| 07:00:40.912 | 回包 `24e5050100c68c5319dfa66c32f8bfd8`（result=1） |
| 07:00:40.924 | `W BtSvc.handleCmdSuccessResult(false,5,null)`（无「新RKE查询车况」、无 `checkAndInquiryCarCondition`、无 `btInquiryCarCondition CALLED`） |
| 07:00:41.179 | `LOCK cb lock=-1 … lock{0,0,0,0,Rear=0}`（过渡帧） |
| 07:00:41.513 | `LOCK cb lock=2 …`（车端推的过渡帧，尚未解锁） |
| 07:00:41.609 | `LOCK cb lock=1 … lock{LF=1,RF=1,LR=1,RR=1,Rear=2}` → `EV LOCK lock=1 src=cb`（**锁已开**） |
| 07:00:41.8x | 后续 `LOCK cb lock=1` 若干（值不变 → 不重复发 `EV LOCK`，变化才发） |
| 07:00:58.257 | `am_proc_died 16006`（后台被杀；无 tombstone） |
| 07:01:08–16 | `pushservice` 拉起 16805 → `W all installed` → `CMD receiver registered` |
| 07:01:2x | 清理：`am force-stop com.byd.aeri.caranywhere`（无 BYD 进程）；探针扫描未启动（stop 已确认） |

**回答 B 的 5 个问题**：
① 锁态多久回：auto 首帧 1858 ms（全 0 占位）/ 真实锁态 ~1.97 s；`LOCKSTATE` 1132 ms。
② 查询前缓存：首次 `null`；有缓存后为上次车况 `lock{2,2,2,2,Rear=2}`。
③ 回调线程/进程：`main` 线程、主进程（pid 16006）。
④ lock 值：1=UNLOCK（LF..RR=1）、2=LOCKED（LF..RR=2）；Rear 在解锁时仍为 2，不参与判定。
⑤ 9001 后官方不自查：`handleCmdSuccessResult(false,5,null)` 后无 `btInquiryCarCondition` 调用（仅车端主动推帧更新锁态）。

**附**：本机 3T 的无线 adb 于 06:37–06:54 失联，经查明是 05:37 `force-idle` 深睡测试遗留的 Doze IDLE 状态（`device_idle_off_phase net`）所致，非 WiFi 设置问题；开屏解锁后 `device_idle [0, unlocked]` 即恢复（`device_idle` events 佐证；`wifi_sleep_policy=2` 已是「永不休眠」）。

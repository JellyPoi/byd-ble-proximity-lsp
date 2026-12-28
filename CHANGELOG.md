# Changelog

版本号规则（自 v0.17.0 起）：`versionName = major.minor.patch`，`versionCode = major*10000 + minor*100 + patch`；模块版本随 APK 同步。自 2026-12-27 06:55 起：**每次行为/代码改动的构建都升 patch 版本**（0.21.0 → 0.21.1 → 0.21.2 …），versionCode 与模块版本同步；CHANGELOG 逐版记录；**只有通过单测 + 实车验证的版本才发布 GitHub Release**。

## v0.21.6 — 2026-12-29（未发布，待实车；基于 v0.21.5）

> **状态：待实车验收**。审计批次 1 F1–F6 + 隐私 G13 + 待办 B-001/B-002 全修；host 单测 **746 PASS / 0 FAIL**（699+47）。版本 0.21.6 / 2106 / MODVER 0.21.6。

- **F1** PI gap 块拆「一次性日志门（`!mGapLogged`）/ absence 每拍评估（`LeftRules.absenceEvalDue`）」：站定 ≥5 min 后才走开的漏判路径闭合。
- **F2a** `startLockFlow` 无链分支补写 `mLinkLostAt/mLinkLostWeakBefore/mLastPiRawAt/mGapLogged/mRelinkBatches`（此前回 IN_USE 后离开证据链 (a) 永久失效）。
- **F2b** WATCH_LEFT 无链 relink 终态（省电第一）：`Thresholds.RELINK_MAX_BATCHES=4` 批后 → 告警 + stopPiScan + 停重排（日志 `relink exhausted`）；tickWatch 加 `mRelinkNextAt>0` 守卫；motion 唤醒一批新预算（日志 `motion wakes exhausted WATCH_LEFT`）；5 处批次复位。
- **F2c** `startLockFlow` 撞车静默丢弃改为带原因 w 日志（`LockRules.lockFlowBusy` 四条件）。
- **F3** `doAmStart` 入口挂 backoff 门（`LockRules.launchAllowedByBackoff`，日志 `bg launch held`；breakStrong 清门豁免不变）。
- **F4** 无 nonce HELLO 门控（`ConnectRules.helloNoNonceAllowed`：会话真死 HB_DEAD + 30 s 节流，日志 `EV HELLO without nonce rejected`）：模块重启风暴不再清 nonce/mLastSeq。
- **F5** 已绑定早退不再递增 `mAmStartAttempts`（等待 HELLO 不烧 5 次预算）。
- **F6** init Runnable 分段 try-catch：BT 注册失败置 null 可重试、保活/root 检测/PING 各自兜底、ticker 必起。
- **G13** 状态面板 nonce 全掩码 `set/-`（原前 6 位明文泄露）。
- **B-002** `onLockEvent` 清告警改 `AlertRules.lockClearAlertDue(lock, prev)`——重复 lock=1 回调不再吞掉 pending 告警（12-28 23:55 通知仅存活 57 ms 问题）。
- **B-001** HELLO modver 持久化 prefs `hook_modver/hook_modver_wall` + `MODVER mismatch` 日志 + `installedVersion()/hookModVer()/hookModVerWall()` getter；MainActivity 首屏常驻「模块版本」行（一致=灰、不一致=琥珀条+操作指引，不弹窗不响铃）；`UiText.hookVerLine/verMismatch` 纯函数。
- 新增单测 47 条（前缀 `v0216 `）：F1×6 / F2a×4 / F2b×7 / F2c×5 / F3×3 / F4×6 / F5×2 / B-002×4 / B-001×10。
- 已知：本批编辑期间部分文件属主为 Administrators 触发写权限事故，纯函数曾暂存 LeftRules，已在 ACL 恢复后迁回原类（F2 系 relink 规则留在 LeftRules 属本域）。

## v0.21.5 — 2026-12-28（已发布 2026-12-29；基于 v0.21.4）

> **状态：已发布**（2026-12-29，GitHub Release v0.21.5：tag `v0.21.5` → 实车记录 commit，asset `ProxGuard-v0.21.5.apk` 127,441 B `sha256 a4f9e37c…9939`；2026-12-28 03:35 / 22:13–00:05 小米 13 实车通过；0.21.5 新逻辑未在实车触发，仅单测 + 审阅覆盖）。修「官方 RSSI 监控假死 → 模块合成 AUTH_OK 空转」：2026-12-27 23:22:28 最后一帧 RSSI 后官方 `com.byd.ble.rssi.c` 停止回调，但 `isMonitoring()` 一直为 true；模块 `startRssiMonitor` 只在 `!isMonitoring()` 时才调 `startMonitoring()`，于是每次 `RSSI_START` 都只记 `wasMonitoring=true`，guard 每 ~13 s 一轮 `CONNECT → 合成 AUTH_OK → RSSI_START` 空转 29 次（23:22:40–23:32:20），RSSI 断档 23:22:28→23:49:46（21 min）；23:32:07 真断链后 `LEFT` 判定与高优先级告警/清除正常。本版只修 RSSI 监控自愈，不改解锁/离开/9001/9002 判定、文案、阈值默认值。

### 现象与证据（2026-12-27，小米 13，0.21.4-release；`<LOCAL>/mi13_guard_1227_evening.log`、`<LOCAL>/mi13_module_1226_1227big.log`（仅 2026-12-27 段））

- 23:20:05.113 `AUTH_OK` → `UNLOCK guard ok (fast) snapshotAge=708ms` → 23:20:07.240 9001 ok → IN_USE；23:22:28.057 最后一帧 RSSI（-58，n=141）。
- 23:22:34.058 `LINK_STALE (5s without RSSI)` → 23:22:38.080 `WATCH_LEFT link lost (RSSI stale 10s)` → 23:22:40.097 `CONNECT (relink) attempt=1 ... rssi=-127`。
- 模块 23:22:40.607 `CONNECT: already connected (isBtKeyServiceHasSuccess=true) -> emit AUTH_OK`、`EV AUTH_OK (synthetic, already connected)`；guard `AUTH_OK -> RSSI_START (session reset; fk=IN_USE)`；模块 `CMD rx: RSSI_START` → 23:22:41.119 `H3 rssi.startMonitoring called (wasMonitoring=true)`（未重启）。
- 23:22:40–23:32:20 共 29 次合成 AUTH_OK / 29 次 `wasMonitoring=true`（~13 s 一轮），RSSI 一帧未回。
- 23:32:07.512 官方 `ChanMgr.onBtKeyConnectStateChanged(3)` 真断链 → 23:32:08.512 官方 `rssi.stopMonitoring()`；23:32:22.518 `LEFT evidence (link lost grace 15s expired + steps motion (relink tick)) ... linkLost=true auth=false` → `LEFT_OBSERVED/LEFT_CONFIRMED`；23:32:37.586 高优先级告警（id=3, proxguard_alert_v2）+ `left-unconfirmed trace set`；23:32–23:49 relink 均 `CONN_FAIL 302`。
- 23:49:45.523 `CHAN_READY` → 23:49:46.884 `CONN state=5` / `AUTH_OK` → 模块 23:49:46.942 `startMonitoring (wasMonitoring=false)` → 23:49:46.971 RSSI 恢复；23:49:47.773 `lock=2` → `LEFT pending lock resolved` → 告警与首屏留痕清除。

### 官方语义（反编译 `com.byd.ble.rssi.c`，9.19.0 vc590；`approach_unlock_20261223/decomp/jadx_parts/part02/sources/com/byd/ble/rssi/c.java`）

- `isMonitoring` 为 `AtomicBoolean`，只在 `startMonitoring()`（CAS false→true；`BtKeyService`/`bleManager` 为空或 `isBleConnected()`=false 时回滚 false）与 `stopMonitoring()`（CAS true→false、清 handler 回调、`quitSafely` 并置空 `rssiThread/rssiHandler`）中翻转；采样停掉不会自动清 false。
- 采样循环：`startMonitoring` → 新 `HandlerThread("RssiCollector")` → `readRssiRecursive`（`postDelayed(timeout,3000)` + `bleManager.readRssiPublic().with(RssiCallback).fail(FailCallback).enqueue()`）→ 回调 `onRssiRead(i)` 后 `postDelayed(下一个 readRssiRecursive, 1000)`；3 s 超时重发；连续 `FailCallback` >10 次才 `stopMonitoring()`。
- 因此 `isMonitoring()==true` 不代表还有回调：若循环在「读请求/回调/超时重发」某一环停住而其线程未调用 `stopMonitoring()`，再次 `startMonitoring()` 只会在 CAS 处 `Already monitoring` 返回（不重启）。本次未采集官方 `Rog` 日志（模块日志只含 `BydProxMod:`），无法判定链条具体卡在哪一环；无论哪一环，外部 `stopMonitoring()+startMonitoring()` 都比重启前更可靠：
  - `stopMonitoring()`：CAS true→false，清空 `rssiHandler` 消息队列，`quitSafely()` 退出采集线程，置空字段。
  - `startMonitoring()`：CAS false→true；`BtKeyService` 非空且 `isBleConnected()`（= `BtKeyBleManger.isConnected()`）为真才重置统计（`sampleCount=0/average=0/state=NORMAL`）并新建采集线程重新开始；若此刻未连接则回滚 `isMonitoring=false`（安全失败，guard 的 `mRssiMon=false → RSSI_START` / 下一轮 `RSSI_START` 可再试）。
  - 风险（已知、可接受）：旧在途回调若在重启后到达，会在新 handler 上再排一条 1 s 续读（最多短暂双链、采样更密，不崩溃）；与官方自身 `stopMonitoring` 无共同锁（官方只在断链/白名单场景调用），模块侧限频 ≥5 s。
- `requestSingleRssiRead()`：要求 `isMonitoring=true` 且 `BtKeyService.isBleConnected()` 且 `bleManager.isConnected()`，成功回调走 `onRssiRead(i)` 通知监听者并记 `Single RSSI read: ...`，但不排下一次递归采样 → 只能作一次性探活，不能复活采样循环；若底层读请求队列本身卡住，它也会卡。**结论：用作探活兜底价值有限，本版未采用**。

### 改动

- **模块 `BydProxModule`（核心修，`MODVER="0.21.5"`）**：`onRssiRead` 事件 hook 记 `sLastRssiEvAt = elapsedRealtime()`；新增 `sRssiMonStartAt`（模块调用 `startMonitoring` 时记，`RSSI_STOP` 清 0）、`sLastRssiRestartAt`；`startRssiMonitor` 当 `isMonitoring()==true` 时先记 `H3 rssi state while monitoring (state=... avg=... n=... noRssiFor=Ns)`（取证），再按 `RssiWatchdog.needRestart(mon, noRssiFor, sinceRestart)` 判定（>5 s 无 RSSI 且距上次重启 >5 s）→ `stopMonitoring()` + `startMonitoring()`，日志 `H3 rssi watchdog restart (wasMonitoring=true, noRssiFor=Ns)`，随后复查 `isMonitoring()`，若为 false 记 `H3 rssi watchdog restart post-check: isMonitoring=false (BLE not connected? next RSSI_START retries)`；`noRssiFor` 基准 `max(sRssiMonStartAt, sLastRssiEvAt)`（从未收到 RSSI 则从本次启动时刻算）；正常 `!mon → startMonitoring()` 路径、`RSSI_STOP`/`stopRssiMonitor`/`DISCONNECT` 其余逻辑不动。
- **纯函数 `RssiWatchdog`（module 包，host 可测）**：`needRestart(boolean monitoring, long msSinceLastRssi, long msSinceLastRestart)`（monitoring=false→false；true 且两者均 >5000 ms→true）；`kickDue(boolean activeState, boolean linkLost, boolean sessAlive, boolean success, long msSinceLastLink, long msSinceLastAsk)`（仅活跃会话、未断链、会话在、success=true、>5 s 无链路 RSSI、距上次 RSSI_START >5 s）；常量 `STALE_MS / RESTART_MIN_INTERVAL_MS / KICK_MIN_INTERVAL_MS = 5000`。
- **Guard `GuardEngine`（配套）**：`Thresholds.LINK_KICK_STALE_MS = 5000L`；`tickWatch` 的 `LINK_STALE (5s without RSSI)` 分支发一次 `RSSI_START`（`RSSI stale 5s while linked -> RSSI_START (kick)`），`onHb` 增加 `mSuccess && mRssiMon && mLastLinkAt>0 && now-mLastLinkAt > 阈值` 同样发（`RSSI stale Ns while linked (rssiMon=true) -> RSSI_START (kick)`）；两处均经 `RssiWatchdog.kickDue`，仅 `WATCH_LEFT/NEAR/LAUNCHED` 且 `mSessAlive && mSuccess && !mLinkLost`，共用 `mLastRssiStartAskAt` 限频（≥5 s）；保留现有 `mRssiMon==false → RSSI_START`。不新增行驶门禁等行为规则；不改 unlock/left/9001/9002 判定、文案、阈值默认值。
- **未动**：离开上锁/解锁规则、断链宽限、LOCKSTATE 预检/复核、快照刷新链、CDM、告警/通知、UI、README 与 GitHub Release v0.21.4。

### 回放与单测（699 PASS / 0 FAIL）

- 新增 28 条：`needRestart` 6 条（monitoring=false；恰好 5 s 不重启；>5 s 且从未重启→重启；距上次重启 5.0 s 限频；5.001 s 重启；1 s 前重启不重启）；`kickDue` 8 条（非活跃状态/断链/无会话/success=false 均不踢；stale 5.000 s 不踢、5.001 s 踢；距上次 ask 5.0 s 限频、5.001 s 踢）；23:22 时间线 8 条（AUTH_OK 后 5.504 s `LINK_STALE` 踢 #1；HB 1 Hz `rssiMon=true` 5 s 内不再踢；10.0 s 仍限频；10.516 s 断链不踢；下一轮 AUTH_OK 重置 ask 后允许；`needRestart` 5.504 s/从未重启→重启；重启后 3 s 不重启、5.5 s 可再重启）；30 s 持续 stale 100 ms 步进限频仿真 1 条（5 次踢，间隔均 >5 s）；阈值对齐 5 条（`Thresholds.LINK_KICK_STALE_MS == RssiWatchdog.STALE_MS`、`KICK_MIN_INTERVAL_MS == Thresholds.PING_KEEPALIVE_MS` 等）。
- 既有 671 条全过。

### 版本与验证

- 版本：`0.21.5` / `versionCode 2105` / `MODVER="0.21.5"`（AndroidManifest、build.sh 默认、`<LOCAL>/build_v021.py`、BydProxModule）；`0.21.4` 已发布（Release v0.21.4）；`0.21.5` 实车通过、已发布（Release v0.21.5）。
- 构建：debug `<LOCAL>/ProxGuard-v0.21.5-dbg.apk` 127,441 B `sha256 7131f46708699327fe9dcdb09e05bfdb875b3c67dc6782266bc957750352f7fd`；release `<LOCAL>/ProxGuard-v0.21.5-release.apk` 127,441 B `sha256 a4f9e37c987da298fcffceea7990c27bba38fb5b993b42e34dc79c7cca719939`（`<LOCAL>/ProxGuard-v0.21.5.apk`、`<WORKSPACE>/ProxGuard-v0.21.5.apk` 同文件；同源码两次构建哈希一致）；`aapt2` 2105/0.21.5；release dex：含 `0.21.5`、`H3 rssi watchdog restart (wasMonitoring=true, noRssiFor=`、`H3 rssi state while monitoring (state=`、`RSSI stale 5s while linked -> RSSI_START (kick)`、`while linked (rssiMon=true) -> RSSI_START (kick)`、`watchdog restart post-check`、`UNLOCK wait snapshot`、`engine init v=`、`proxguard_alert_v2`；无 `dropRef=`/`peak=`/`base=`/`dbg_send_probe`/`CTL(debug)`/`force-stop`/`am start -n`/`SeaLaunchActivity`/`useRoot`/`anchor_preheat`/`no_root_fallback`/`BleMgr.`/`send probe`/`BydProxMod: DBG`；debug 含探针串；hygiene 0。
- 安装：小米 13 装 0.21.5-release（`versionName=0.21.5 versionCode=2105`，01:22:58 `engine init v=0.21.5 enabled=true fk=LEFT_OBSERVED armed=false state=IDLE lastLock=2`）；一加 3T 装 0.21.5-dbg（`versionName=0.21.5 versionCode=2105`，01:22:59 `engine init v=0.21.5 ... lastLock=2`）。
- **实车验证（2026-12-28 03:35 / 22:13–00:05，小米 13，0.21.5 / versionCode 2105；日志 `<LOCAL>/mi13_guard_1228_2212.log`、`<LOCAL>/mi13_guard_1229_0150.log`、`<LOCAL>/mi13_module_1228_1229.log`；评审已核）：① 自动解锁 + 离开上锁 PASS；② IN_USE（lock=1 不发 9001）/ 离开上锁 PASS**。① 03:35:20.367 `UNLOCK wait snapshot -> LOCKSTATE (1/4) kind=normal ... lock=2 snapshotAge=68s` → 03:35:21.777 `UNLOCK snapshot refreshed (lock=2 from query) -> re-evaluate` → 03:35:21.778 `UNLOCK guard ok (snapshot) ... snapshotAge=0ms` → `UNLOCK send (snapshot)` → 03:35:22.469 9001 result=1 → `FK LEFT_OBSERVED -> IN_USE` → WATCH_LEFT；03:35:48.823 `LEFT evidence (weak+steps-after-ack (med=-84 weak=6 stepsAge=14s dwell=5s quietUntilPassed))` → LOCKSTATE pre-check（lock=1）→ 03:35:50.008 `LOCK send (9002) attempt=1` → 03:35:50.698 9002 result=1 doorStates=0 → `RSSI_STOP only, NO DISCONNECT` → `LEFT done (LOCK 9002 ok)` → 03:35:50.942 `LOCK(cb) lock=2 prev=1 car{powerGear=1,...}`。② 22:14:07 `HELLO modver=0.21.5` → 22:14:09 `CONN_FAIL 302` 重试 → 22:14:12 `AUTH_OK`（RSSI -87..-75 未达 -72 未解锁）；23:51:10.534 `UNLOCK wait snapshot -> LOCKSTATE (1/4) kind=fast ... lock=1 snapshotAge=17s` → 23:51:11.681 `LOCK(query) lock=1` → 23:51:11.683 `already unlocked (lock=1) -> IN_USE, no 9001` → `FK LEFT_OBSERVED -> IN_USE` → WATCH_LEFT；23:55:38.435 `LEFT evidence (weak+steps-after-ack (med=-82 weak=6 stepsAge=3s dwell=5s quietUntilPassed))` → 23:55:39.614 `LOCK send (9002) attempt=1` → 23:55:40.494 9002 result=1 ok → 23:55:40.505 `LEFT done (LOCK 9002 ok)` → 23:55:40.620 `LOCK(cb) lock=2 prev=1`；00:01:20 下电、00:05:39 IDLE。模块确为 0.21.5：guard `HELLO modver=0.21.5`（03:35:27.351 / 22:14 起 / 23:47 起）；模块日志 18:46:25.191 `EV HELLO(init) ... modver=0.21.5`（115 条，无旧版本）。**0.21.5 新逻辑未在实车触发（概率事件）**：模块日志 `wasMonitoring=true`=0、`watchdog restart`=0、`synthetic AUTH_OK`=0；guard 无 `RSSI stale ... kick`、无 `LINK_STALE`；新逻辑仅由单测（699 PASS）与审阅覆盖，如实标注未复现。
- **已知问题 B-002（旧缺陷，非 0.21.5 引入；本版不修，`<LOCAL>/待办_后续版本.md` B-002，0.21.6 修）**：12-28 23:55:40.509 `LOCK warnings: doorOpen=false (doorStates=0) stillPowered=true car{powerGear=3,readyLight=1,carStatus=2}` → 23:55:40.558 `LOCK alert posted (id=3, channel=proxguard_alert_v2, importance=high) title=ProxGuard：已上锁，车辆仍在上电 ...` → 23:55:40.602 `LOCK(cb) lock=1 prev=1 ...` → 23:55:40.615 `LOCK alert cleared (id=3)`（`onLockEvent` 的 `if (lock == 1) clearAlertAndTrace()` 对 `prev=1` 重复回调也清；`mPowerWarnedForLock` 已 true，23:55:40.620 `lock=2 prev=1` 不重发）→ 「仍在上电」提醒仅存活 57 ms；修复方向为仅 `lock == 1 && prev != 1` 才清（或该告警不被随后车况回调清），下版加单测与实车/注入验证。
- 未覆盖：RSSI 假死真实复现（概率事件）、重启后旧回调双链采样变密（短时）、`isBleConnected()==false` 时 post-check 路径；沿用的已知限制不变。

## v0.21.4 — 2026-12-27

> **状态：已发布**（2026-12-27 18:50 CST，GitHub Release v0.21.4：tag `v0.21.4` → commit `fd09c98`，asset `ProxGuard-v0.21.4.apk` 127,441 B `sha256 2863cc1e…1085`；18:33–18:36 小米 13 实车通过：快照刷新链 + 离开上锁（弱+步数））。修「上锁类警报不弹横幅、用户漏看」：三次「离开没上锁」告警（05:34:19 / 05:52:04 / 07:07:16）guard.log 均 `LOCK alert posted (id=3, channel=proxguard_alert)`，POST_NOTIFICATIONS 已授权、numBlocked=0，但旧渠道是 `IMPORTANCE_DEFAULT`（builder 的 `PRIORITY_HIGH` 在 Android 8.0+ 无效），不弹横幅。按用户 08:37 明确要求：**所有上锁类警报（上锁未确认/无法自动上锁、车门未关、仍在上电、组合警告）统一走高优先级新渠道**。**0.21.3 尚未实车/发布，被本版取代**（用户只测 0.21.4 一次）。

### 改动

- **新渠道 `proxguard_alert_v2`（IMPORTANCE_HIGH）**：Android 渠道建成后改 importance 会被忽略，必须换 id。`LockAlert.ensureChannel`：`IMPORTANCE_HIGH` + 默认提示音（`RingtoneManager.getDefaultUri(TYPE_NOTIFICATION)` + `USAGE_NOTIFICATION_EVENT`）+ 震动（`enableVibration(true)` + pattern `[0,300,150,300]`）+ `setLockscreenVisibility(VISIBILITY_PUBLIC)` + 角标 `setShowBadge(true)`；名称/描述沿用「ProxGuard 警报」「上锁未确认/车门未关/仍在上电等重要警报」；建完后 `deleteNotificationChannel("proxguard_alert")` 删旧渠道（设置里不重复）。
- **LockAlert 全部走新渠道**：4 类文案（`TITLE` 上锁未确认/无法自动上锁、`TITLE_DOOR_OPEN` 车门未关、`TITLE_STILL_POWERED` 仍在上电、组合警告）统一由 `post()` 用 `proxguard_alert_v2` 发出；`NOTIF_ID=3`、`autoCancel`、点击打开 MainActivity、一次 LEFT 一条（`mLeftAlertAt` 去重）、`clear()` 不变；通知级 `setVisibility(VISIBILITY_PUBLIC)`；日志 `LOCK alert posted (id=3, channel=proxguard_alert_v2, importance=high) ...`。
- **首屏持久留痕**：新增 prefs `left_unconfirmed_wall`（wall ms）；在「离开后无法自动上锁」（`maybeWarnLockLeftUnreachable`）与「LEFT 上锁未确认」（`finishLockUnconfirmed` 且 `mLockFlowFromLeft`）两类告警时写入（日志 `left-unconfirmed trace set`）；首屏状态摘要下方显示红色提示 `上次离开未确认上锁（MM-dd HH:mm）——请查看车锁状态；下次成功上锁或解锁后自动清除`（`AlertRules.traceText`，每秒刷新）；在下次成功上锁/解锁事件（`onLockFlowLocked`、`onLockEvent lock==1`、锁流程取消、`lock=2` 已锁解决、`onUnlockAck`）随 `LockAlert.clear` 一起清除（`clearAlertAndTrace`，日志 `left-unconfirmed trace cleared`）。手动锁未确认不写留痕（不属于「离开」）。
- **常量抽离**：新增纯 Java `AlertRules`（渠道 id / 旧渠道 id / 名称 / 描述 / 标题 / 文案 / 震动 pattern / `traceText`），`LockAlert` 引用，便于 host 单测。
- **未动**：离开/解锁判定、快照刷新链、断链宽限、LOCKSTATE 预检/复核、CDM、diag/日志分级/UI 其余部分。

### 回放与单测（671 PASS / 0 FAIL）

- 新增 17 条：渠道 id `proxguard_alert_v2` ≠ 旧 `proxguard_alert`、`NOTIF_ID` 仍 3、名称「ProxGuard 警报」、描述含「上锁未确认/车门未关」、震动 pattern 非空且以 0 开头、3 个标题互异且带 `ProxGuard：` 前缀、`TEXT_UNREACHABLE` / `TEXT_STILL_POWERED` / `doorOpenText` / `doorAndPoweredText` 关键内容、`traceText(0)=null`、`traceText(wall)` 前缀「上次离开未确认上锁（」+ `MM-dd HH:mm` + 「自动清除」。
- 既有 654 条不变（07:06→07:06:22.5、05:50→05:50:49、05:33→05:33:27、21:58/车内/23:22/车速门禁等）。

### 版本与验证

- 版本：`0.21.4` / `versionCode 2104` / 模块 `0.21.4`（`MODVER="0.21.4"`，模块代码不变）；`0.21.3` 未发布被取代。
- APK：debug `<LOCAL>/ProxGuard-v0.21.4-dbg.apk` 127,441 B `sha256 dd5d363ea53192db3dde5a3d69715b32261d832ea19ec3ecd6ffdfe877215679`；release `<LOCAL>/ProxGuard-v0.21.4-release.apk` 127,441 B `sha256 2863cc1e17c78c38c5c0b0d5e5a90ee99211abe7f43c50e2ff68eb9517ca1085`（`<LOCAL>/ProxGuard-v0.21.4.apk`、`<WORKSPACE>/ProxGuard-v0.21.4.apk` 同文件）。release dex：无 `dbg_send_probe`/`CTL(debug)`/`force-stop`/`am start -n`/`SeaLaunchActivity`/`useRoot`/`anchor_preheat`/`no_root_fallback` 及 `BleMgr.`/`send probe`/`BydProxMod: DBG`；含 `proxguard_alert_v2`、`proxguard_alert`（仅用于删除旧渠道）、`importance=high`、`上次离开未确认上锁`、`UNLOCK wait snapshot`、`engine init v=`、`0.21.4`；`dropRef=`/`peak=` false。
- 安装：小米 13 08:01:48 装 0.21.4-release（`versionName=0.21.4 versionCode=2104`，`engine init v=0.21.4 enabled=true fk=LEFT_OBSERVED armed=false state=IDLE lastLock=1`）；一加 3T 08:01:52 装 0.21.4-dbg（`... lastLock=2`）。
- 3T 渠道验证（08:02，0.21.4-dbg，证据 `<LOCAL>/three_t_guard_0803_v0214_alert.log`）：`disable → enable → fk IN_USE → state WATCH_LEFT → debug LEFT（无链路）` → 15 s 后 `LEFT pending lock but no live link after 15s -> alert: possible unlocked` → `left-unconfirmed trace set` → `LOCK alert posted (id=3, channel=proxguard_alert_v2, importance=high): 已离开车辆，但蓝牙未连接，无法自动上锁，请手动确认车锁`；`dumpsys notification`：`mId='proxguard_alert_v2' mImportance=4 mSound=content://settings/system/notification_sound mVibrationPattern=[0, 300, 150, 300] mVibrationEnabled=true mShowBadge=true mDeleted=false`，旧渠道 `mId='proxguard_alert' mDeleted=true`，通知记录 `id=3 ... channel=proxguard_alert_v2 ... vis=PUBLIC`；`guard.xml left_unconfirmed_wall=1798329749156`；随后 `lock=2` 事件 → `LEFT pending lock resolved` → `LOCK alert cleared (id=3)` → `left-unconfirmed trace cleared`（prefs 字段移除）。注：3T（LineageOS 22.2 / Android 15）上渠道级 `mLockscreenVisibility` 仍显示 `-1000`（系统未保留该覆盖），但通知级 `vis=PUBLIC` 已生效，锁屏显示不受影响。
- **实车验证（2026-12-27 18:33–18:36，小米 13，0.21.4 / versionCode 2104，日志 `<LOCAL>/mi13_guard_1840.log`；评审已核）：快照刷新链 + 离开上锁（弱+步数）均通过**。① 快照刷新：`AUTH_OK`（18:33:47.859）→ `LOCK(auto) lock=2`（18:33:48.527）→ 18:34:24.678 `UNLOCK wait snapshot -> LOCKSTATE (1/4) kind=fast ... lock=2 snapshotAge=36s` → `CMD -> LOCKSTATE` → `UNLOCK veto (fast) ... queries=1/4` → `LOCK(query) lock=2`（18:34:25.791）→ `UNLOCK snapshot refreshed (lock=2 from query) -> re-evaluate` → `UNLOCK guard ok (snapshot) ... snapshotAge=0ms` → `UNLOCK send (snapshot)` → 18:34:26.451 9001 result=1 → `FK LEFT_OBSERVED -> IN_USE` → WATCH_LEFT；② 离开上锁：18:34:50.176 `LEFT evidence (weak+steps-after-ack (med=-85 weak=6 stepsAge=4s dwell=5s quietUntilPassed))`（无 dropRef/peak）→ FK LEFT_OBSERVED → LOCKSTATE pre-check → 18:34:51.287 `LOCK(query) lock=1` → `LOCK send (9002) attempt=1 (LOCK_MIN_AFTER_UNLOCK 24837ms)` → 18:34:51.970 9002 result=1 doorStates=0 → `LOCK result=1 ok (fromLeft=true)` → `release link ... RSSI_STOP only, NO DISCONNECT` → `LEFT done (LOCK 9002 ok)` → 18:34:52.156 `LOCK(cb) lock=2 prev=1 car{powerGear=1,...}`；prefs `rt_fk=2 rt_state=0 rt_last_lock=2 rt_last_lock_cmd_wall=1798367691304`、无 `left_unconfirmed_wall`。未触发/未覆盖（已知限制/后续）：高优先级横幅通知 + 首屏留痕（本次无告警；渠道已由 3T `mImportance=4` + 注入触发验证）、关 root 的 no-root tail、实机 UI 走查 8 条、CarCondition getter / 官方锁来源 / 耗电 A/B。

## v0.21.3 — 2026-12-27（未发布，被 v0.21.4 取代）

> 本版从未发布 GitHub Release（B 改动全部并入 v0.21.4，以下保留作过程档案）。

> **状态：待实车验证，未发布**（GitHub Releases 仍为 v0.20.0）。本版按用户/评审 08:00 决定做 **B（做减法）**：删掉离开判定里被 07:30 复盘认定为过度设计的「相对基线下降」整条（DEBT-1 关闭），weak 路径只留绝对线 + dwell 5 s + quiet 20 s + steps-after-ack；并把我们自己的低车速约束（>2 km/h 不锁，仅 LEFT 流、只挡发锁、未知放行）前置到 LEFT 上锁流程。**不再等 0.21.2 实车；0.21.2 从未发布，被本版取代**（0.21.2 的 dropRef 修改与 07:03 实车记录见下节，作过程档案）。v0.21.2 的其它改动（事实账本 FK、解锁快照刷新、CDM 退避、断链宽限、LOCKSTATE 预检/复核/告警、diag/日志分级/UI 等）全部沿用、未动。**参考归属更正（08:20）：此前把独立项目 BYDAutoStart 误称为 MOD 对照的表述已全部撤回；真实 MOD 包 `com.alamri.proximity` 没有相对基线下降、没有车速门禁、没有上电门禁（详见下「参考归属更正」与 docs/14 BB5）。**

### 改动（B：做减法，DEBT-1 关闭）

- **删除相对基线**：移除 `LeftRules.dropDb / nextPeakMed / dropRef`；`weakLeftAllowed(weakStreak, linkMed, weakSinceAt, now, stepsMotionAfterAck, quietUntil, th)` 去掉 dropRef 参数；`GuardEngine` 删除 `mLinkBaseline / mInUsePeakMed` 字段（doSetEnabled / onAuthOk 重置、onRssiEvent 赋值/更新）及日志/调试/证据串里的 `drop` / `dropRef` / `baseline` / `peak` / `base` 字段；`AUTH_OK -> RSSI_START (session reset; fk=...)`。weak 证据串改为 `weak+steps-after-ack (med=... weak=... stepsAge=...s dwell=...s quietUntilPassed)`；`LEFT evidence (...): fk=... linkMed=... weak=... motionAge=... linkLost=... auth=...`。
- **weak 离开路径（仅剩）**：绝对线（`weakStreak >= 3` 且 3 帧中位 `linkMed <= LOCK_FIRE`）+ 弱持续 `dwell >= 5 s` + `quiet 20 s`（max(解锁 ack, 鉴权) 之后）+ 解锁 ack 之后且新鲜的步数型运动（≤120 s）；**`steps-after-ack` 保留**（挡「到门口解锁后坐下口袋遮挡」这类最常见的误判；05:33 / 05:50 / 07:06 三次现场 ack 后都有步数，不受影响）。
- **23:22 设计依据更正**：此前「23:22 车内弱信号 -82~-91 持续 3 分钟」系误读（复查 `<LOCAL>/mi13_guard_1226_1227.log`：23:21:39 上一会话 WATCH_LEFT 3min timeout 断开；23:22:32 CDM trigger（ARMED、无 PI 样本）→ 23:22:34 AUTH_OK → RSSI -82~-91 约 2 分钟 → 23:24:35 LAUNCHED release（hold 120s）；全程未解锁、LOCK 仍 =2，旧版无 powerGear 字段；用户确认当时在店头吃饭、手机拿手上、人在车周围而非车内）。FK 从未成为 IN_USE，weak 离开规则（只在 IN_USE 时评估）根本不适用；「车内稳定弱」无实测依据，DEBT-1 的设计依据撤回并关闭。
- **接受 P1（用户 06:22 已接受）**：弱路径去掉相对线后，车内「强信号 → 口袋遮挡弱信号（≤LOCK_FIRE 持续 ≥5 s）+ 解锁后步数」在 quiet 20 s 后可能判 LEFT（车内拉内把手可机械解锁；上电时 9002 可能返回 44 → 未确认告警并禁用有界重试，或被锁上；5 min 内 `newLeftCycleAllowed` 不成立可能漏锁一次）。**不加**上电门禁（守用户 02:47「上电不是条件、上电也锁并提醒」）。
- **车速门禁前置到 LEFT 发锁（本项目自有规则，非 MOD）**：新增 `LeftRules.leftLockSpeedAllowed(leftFlow, speedVeto)`；`GuardEngine.sendLockCmd` 在 `mLockFlowFromLeft` 时查 `mCar.speedVeto(now, LOCK_FRESH_MS)`（新鲜车况快照 ≤10 s 且 `speedKmh > 2`），命中则**只跳过 9002**：复位 lock flow 标志、FK 仍 LEFT_OBSERVED、`mLockPendingAfterLeft` 保留（pending / 告警路径不变），日志 `LEFT lock veto (speed>2 km/h, fresh car snapshot): skip 9002; FK stays ... lock pending kept ...`；手动上锁不受限；速度未知（-1）/陈旧快照放行。模块目前未上报 `speedKmh`，**当前行为零变化**；模块上报另开任务。2 km/h 阈值是我们自己的参数（不是 MOD 默认；MOD 包没有车速门禁）。
- **参考归属更正（08:20 用户纠错）**：此前把 **BYDAutoStart**（独立 GPL-3.0 项目，仅用于了解 BYD 官方 App 加壳检测现象，**不是本项目功能设计参考**）误称为「MOD 对照」并引用其 exit=enter−10 / quiet 30 s / 车速>2 / 上电 pg=3 等——全部撤回。**真实 MOD 包**（魔改 BYD 官方 App 内的第三方模块 `com.alamri.proximity`）：near/far 双阈值默认 -75/-88、3 帧中位滤波、多帧 dwell（NEAR_DWELL 1.5 s / 3 帧、强 near +3 dB / 1 s、FAR_DWELL 3 s / 3 帧）、COOLDOWN 10 s、COMMAND_TTL 12 s、STALE 15 s、ABSENCE_ARM 60 s、`visitedNear` 才允许自动上锁、`DepartureStore` 持久化；**没有**相对基线下降、没有 quiet-after-unlock、没有车速门禁、没有上电门禁。同步清理代码注释（`LeftRules.java`、`GuardEngine.java`、`CarCondition.java`、`GuardLogicTest.java`——逻辑不变）、docs/14、docs/15、docs/99 第 19 行；README 中英新增「参考与借鉴 / References & Acknowledgements」与「许可证 / License」小节；新增根目录 `NOTICE`；Release 正文模板就绪（发布时插入同一节）。
- **未动**：断链 15 s / 30 s 宽限、`(c)` 5 min 缺样、LOCKSTATE 预检 / 复核、告警文案、解锁快照刷新链（WAIT_SNAPSHOT→LOCKSTATE→refreshed）、CDM 退避、diag / 日志 / UI。

### 回放与单测（654 PASS / 0 FAIL）

- 07:06 现场：无 baseline/drop 仍 **07:06:22.516** 判 LEFT（med -85，weak 6，dwell 5.157 s，quiet 已过，stepsAge 7.865 s），距断链 07:06:45.302 余 22.8 s；19.429 / 20.455 / 21.492 各帧 dwell 不足不判；只有 ack 前步数 → 不判。
- 05:50 → 05:50:49、05:33 → 05:33:27（quiet 20 s 门槛，不变）。
- 21:58 车内（med -68 > LOCK_FIRE -77）不判；07:03 实车车内 1–2 分钟（med -44~-70）不判；23:22 改为「CDM 远场弱 + 未解锁 → 非 IN_USE 不参与离开判定」；R-1 口袋遮挡（ack 前步数）不判；新增「ack 后步数 + 口袋弱 → LEFT」的已接受 P1 用例。
- 车速门禁：LEFT 流 + 未知速度 → 允许；LEFT 流 + 新鲜 10 km/h → 跳过 9002；陈旧 / 2 km/h 边界（2 不挡、2.01 挡）；手动锁流 + 10 km/h → 允许。
- 单测 662 → **654 PASS / 0 FAIL**（删除 dropDb / nextPeakMed / dropRef / 旧 23:22 用例共 13 条，新增车速门禁与 B 回放用例）。

### 版本与验证

- 版本：`0.21.3` / `versionCode 2103` / 模块 `0.21.3`（`MODVER="0.21.3"`，模块代码相对 0.21.1 无变化）；`0.21.2` 从未发布、被本版取代。
- APK：debug `<LOCAL>/ProxGuard-v0.21.3-dbg.apk` 127,441 B `sha256 ecba2b04d0eb6b09c7bf215e53623cd3d5cf710566b0549f5982f19cfeabf79c`；release `<LOCAL>/ProxGuard-v0.21.3-release.apk` 123,345 B `sha256 a5ff717162423da70ca169e269503cffc58a80457d3721c596052902db52a2e1`（`<LOCAL>/ProxGuard-v0.21.3.apk`、`<WORKSPACE>/ProxGuard-v0.21.3.apk` 同文件）。release dex：`dropRef=` / `nextPeakMed` / `dropDb` / `peak=` / `base=` 全 false；含 `weak+steps-after-ack`、`LEFT lock veto (speed>2 km/h`、`UNLOCK wait snapshot`、`engine init v=`、`0.21.3`；敏感/探针串全 0。
- 安装（归属注释修正后重打的最终构建）：小米 13 07:39:55 装 0.21.3-release（`versionName=0.21.3 versionCode=2103`，`engine init v=0.21.3 enabled=true fk=LEFT_OBSERVED armed=false state=IDLE lastLock=1`）；一加 3T 07:40:00 装 0.21.3-dbg（`engine init v=0.21.3 ... lastLock=2`）。
- 3T CTL 注入（最终构建 07:40 复跑，0.21.3-dbg，29 PASS / 0 FAIL，证据 `<LOCAL>/three_t_guard_0740_v0213.log`）：① 快照刷新链 PASS：`AUTH_OK -> RSSI_START (session reset; fk=UNKNOWN)` → `LOCK(dbg) lock=2` → 12 s keepalive → 近场 -62/-61 → `UNLOCK wait snapshot -> LOCKSTATE (1/4) kind=fast ... snapshotAge=15s` → `CMD -> LOCKSTATE` → lock=2 回执 → `UNLOCK snapshot refreshed (lock=2 from dbg) -> re-evaluate` → `UNLOCK guard ok (snapshot): ... snapshotAge=0ms speed=unknown/ok` → `UNLOCK send (snapshot)` → 9001 result=1 → `UNLOCK ack ok (9001 result=1) -> FK=IN_USE` → `-> WATCH_LEFT (unlock ack ok)`；② 弱离开链 PASS：auth 后 -87/-55/-53/-60/-59 → steps → keepalive -62/-64 → 弱 -78/-79/-77/-85/-85 → 07:40:54.770 `LEFT evidence (weak+steps-after-ack (med=-85 weak=5 stepsAge=15s dwell=5s quietUntilPassed)): fk=IN_USE linkMed=-85 weak=5 motionAge=15s linkLost=false auth=true`（无 dropRef/peak 字段）→ `FK IN_USE -> LEFT_OBSERVED` → `LEFT_CONFIRMED ... -> LOCKSTATE pre-check` → lock=1 → `LOCK send (9002) attempt=1` → 9002 result=1 → `LOCK result=1 ok (... fromLeft=true)` → `release link (left:LOCK 9002 ok): RSSI_STOP only, NO DISCONNECT` → 07:40:56.097 `LEFT done (LOCK 9002 ok)`；prefs `rt_fk=2 rt_state=0 rt_last_lock=2`；anchors 恢复 -75/-85。
- 待实车（用户择日一趟）：慢走版解锁快照（远处多等 15–20 s 再走到门口 → WAIT_SNAPSHOT → LOCKSTATE → refreshed → guard ok (snapshot)）+ 离开上锁（解锁 → 车边站约 10 s → 走远 → 断链前 `LEFT evidence (weak+steps-after-ack (med=.. weak=.. stepsAge=..s dwell=..s quietUntilPassed))` → LOCKSTATE pre-check → 9002 → `rt_last_lock=2`）；车内坐 1–2 分钟不判 LEFT；可选关 root 看 no-root tail；实机 UI 走查 8 条；全过后发 v0.21.3 Release。

## v0.21.2 — 2026-12-27（未发布，被 v0.21.3 取代）

> 本版从未发布 GitHub Release（dropRef = max(baseline, IN_USE peak linkMed) 的 07:12 最小改动已随 0.21.3 的 B 删除相对线整体移除），以下保留作过程档案。

> **状态：待实车验证，未发布**（GitHub Releases 仍为 v0.20.0）。修 0.21.1 在 07:03–07:07 实车暴露的阻塞级 #2：离开上锁的 drop 参考钉在 AUTH 后第一帧（-87），走远时永远够不到 `-96`，链路存活时判不出 LEFT，断链后只能 relink（302）→ 未上锁。

### 修复

- **drop 参考改为本次会话 IN_USE 期间的最高 linkMed**：`dropRef = max(会话基线, IN_USE 峰值 linkMed)`。新增 `LeftRules.nextPeakMed(peakMed, med)` / `LeftRules.dropRef(baseline, peakMed)`；`GuardEngine` 新增字段 `mInUsePeakMed`（AUTH_OK 与总开关时重置为 -127；只在 `FK == IN_USE` 的 LINK 样本上用 `med` 更新；`weakLeftAllowed` 的参数语义由 baseline 改为 dropRef）。其余离开条件一律不动：weakStreak ≥3、med ≤ `LOCK_FIRE`、`dropRef - med ≥ dropDb(U,L)`、弱持续 ≥5 s、quiet 20 s（max(解锁 ack, 鉴权) 之后）、解锁 ack 之后且新鲜的步数型运动（≤120 s）、断链宽限与 (c) 规则均不变。
- **根因**：07:03:39.698 AUTH（CDM 提前触发，AUTH 落在半路，首帧 RSSI -87）→ 07:03:49.575 解锁成功进 IN_USE，车内 med 峰值 -55；`weakLeftAllowed` 要求 `baseline - med ≥ dropDb(9)`（07:03 实车锚点 U=-70 / L=-77），baseline=-87 需 med ≤ -96，实际最低只到 -92 → 07:06:17 起的弱段永不成立；07:06:45.302 断链 → 07:07:01.220 15 s 宽限到期按 `pre-loss weak` 判 LEFT，但已无链路 → relink 302 → 07:07:16 告警，未锁（`rt_fk=2`、`rt_last_lock=1`、`rt_last_lock_cmd_wall=0`）。与 06:25「AUTH 太早→快照过期」对称（「AUTH 太早→baseline 太弱」）。
- **回放（host 单测）**：① 07:06 现场：dropRef = max(-87, -55) = -55，弱自 07:06:17.359 起，步数 07:06:14.651 → **07:06:22.516**（med -85，dwell 5.16 s，drop 30 ≥ 9，quiet 已过，stepsAge 7.9 s）判 LEFT 并发 9002，距断链（07:06:45.302）余 22.8 s；旧规则（baseline -87）即使到最低 med -92（drop 5 < 9）也永不成立；② 05:50 仍 05:50:49（dropRef -54，quiet 门槛不变）；③ 05:33 仍 05:33:27（dropRef -60）；④ 23:22 车内（全程弱 -85，峰值 = 基线 -85，drop 2 < 10）不判；⑤ 21:58 车内（-62~-70，peak -62，drop 6 < 10 且 med > LOCK_FIRE 不形成弱段）不判。
- **已知行为（P1 影响面扩大，06:22 已接受为不阻塞）**：drop 参考变高后，车内「强信号峰值 → 口袋遮挡弱信号（≤ LOCK_FIRE 且相对峰值下降 ≥ dropDb）+ 解锁后步数」更易满足弱段条件；锁车后车内拉内把手可机械解锁，非安全事故（连续弱段需 ≥5 s、quiet 20 s，且 5 分钟内不开启新 LEFT 周期）。是否收紧（例如要求弱段在峰值后 N 秒才开始、或峰值回落后再计入）留给后续版本；本轮按最小改动执行。
- **日志**：`LEFT evidence (...): ... baseline=... peak=... dropRef=...`；weak 证据串带 `dropRef=... baseline=... peak=... med=...`；调试信息加 `base=... peak=...`。

### 0.21.1 实测记录（2026-12-27 07:03–07:07，小米 13，`<LOCAL>/mi13_guard_0706.log`）

- 解锁：07:03:24 `bindService` false → 07:03:25 `am start-foreground-service ok`（root 兜底 OK）；07:03:39.698 AUTH；07:03:48.910 `UNLOCK guard ok (fast) snapshotAge=8590ms` → 9001 result=1 → 07:03:49.575 IN_USE。**`UNLOCK wait snapshot` 0 条：主修（WAIT_SNAPSHOT→LOCKSTATE 刷新）本次未被触发，仍需实车（远处多等 15–20 s 再到门口，确保 snapshotAge > 10 s）。**
- 车内 1–2 分钟（07:04:04–07:06:04 `powerGear=3` 上电、172 样本、med 峰值 -55）、车内 -44~-70 始终未误判 LEFT。
- 离开：07:06:14.651 steps+10 → 07:06:17.359 起弱信号（-78 → -92）→ 07:06:45.302 断链 → 07:07:01.220 LEFT（无链路）→ relink 302 → 07:07:16.321 告警，未上锁（根因见上）。
- 模块：07:06:54/59 `HELLO modver=0.21.1`（BYD 进程已自然重启换新模块）；07:03:24–25 的 root 兜底成功。

### 版本与验证

- 版本：`0.21.2` / `versionCode 2102` / 模块 `0.21.2`（`MODVER="0.21.2"`，模块代码相对 0.21.1 无变化）。
- 单测：host **662 PASS / 0 FAIL**（639 → +23：`nextPeakMed`/`dropRef` 规则 + 07:06 现场回放 ①–⑤ + 05:50/05:33 新 dropRef 回放）；hygiene 0。
- APK：debug `<LOCAL>/ProxGuard-v0.21.2-dbg.apk` 127,441 B `sha256 a2082a9a19bf176013f6c8d886b12aedcb55b79426f26e38992027a78c3b2aaa`；release `<LOCAL>/ProxGuard-v0.21.2-release.apk` 123,345 B `sha256 c63e82ca480d238919afed39f1f3d08636045e5cb3690eb587353508dc34d4a4`（`<LOCAL>/ProxGuard-v0.21.2.apk`、`<WORKSPACE>/ProxGuard-v0.21.2.apk` 同文件）。release dex 无 `dbg_send_probe`/`CTL(debug)`/`force-stop`/`am start -n`/`SeaLaunchActivity`/`no_root_fallback`/`anchor_preheat`/`fgs_window_on_pull`/`GuardFgsService`/`useRoot` 与 debug 探针串，含 `UNLOCK wait snapshot`、`engine init v=`、`dropRef=`、`peak=`、`0.21.2`。
- 安装：小米 13 0.21.2-release（`versionCode=2102 versionName=0.21.2`，`engine init v=0.21.2 enabled=true fk=LEFT_OBSERVED armed=false state=IDLE lastLock=1`）；一加 3T 0.21.2-dbg（`versionCode=2102 versionName=0.21.2`，`engine init v=0.21.2 ... fk=LEFT_OBSERVED ... lastLock=1`）。
- 待实车（发版前必须）：a) 离开上锁全链：解锁→车内→走远 5–10 s 后应见 `LEFT evidence (weak+drop(XXdB>=9)+steps-after-ack (dropRef=... baseline=... peak=... med=...))` → 9002 result=1 → `rt_last_lock=2`，且无新 DISCONNECT（link 仍活时发出）；b) 解锁快照主修：远处多等 15–20 s 再到门口 → `UNLOCK wait snapshot -> LOCKSTATE (1/4)` → `LOCK` 回执 → `UNLOCK snapshot refreshed (lock=2 ...) -> re-evaluate` → `UNLOCK guard ok (snapshot)`；c) 车内坐 1–2 分钟不判 LEFT；d) 可选关 root 看 no-root tail；实机 UI 走查 8 条；车边/耗电/CarCondition/官方锁来源；全过后发 v0.21.2 Release。

### 设计债记录（07:30 评审 + 用户复盘；文档记录，无代码改动）

- **DEBT-1「离开判定的相对基线下降」**（`dropDb` + `mLinkBaseline` + 本版 `mInUsePeakMed/dropRef`）：weak 路径 5 层判据里的相对线，是评审 v4 为 23:22 单一场景所加（该场景后复查为误读：人在车外、手机在手上、从未解锁 → FK 非 IN_USE，「车内稳定弱」无实测依据），属单反例过拟合，且基准会随 AUTH 时机漂移（07:03 的 -87 即阻塞级 #2 的根因）。对照对象（真实 MOD 包 `com.alamri.proximity`：near/far 双阈值 + 3 帧中位 + 多帧 dwell + COOLDOWN/TTL/visitedNear/DepartureStore）并无 baseline/相对下降；此处原先「MOD 只 absolute exit + 短趋势 + quiet 30 s + 车速/上电门禁」的表述系把 BYDAutoStart 误作 MOD（已于 v0.21.3 归属更正，见该版「参考归属更正」）。本版（A）按 07:12 修改件只把 drop 参考改为 `max(baseline, IN_USE peak linkMed)`、**不叠新条件**；下一版 **B（0.21.3）**删除整条相对线（weak 只留绝对线 + dwell 5 s + quiet 20 s + steps-after-ack，接受 P1）。详见 docs/14 §0.4 / docs/15 §5.30 十五。今后每加一个判据先问：**现有条件能否覆盖？有没有更简单的先例？**

## v0.21.1 — 2026-12-27

> **状态：待实车验证，未发布**（GitHub Releases 仍为 v0.20.0）。本版 = 原 v0.21.0 的未发布内容（v0.21.0 从未发布，被本版取代）+ 06:25 解锁快照修复 + P2–P4，即 `07340fc` 的完整状态；版本号补齐轮只改版本显示/校验与 `engine init` 日志的 `v=` 字段，**代码逻辑不变**。

### 行为变化（请先读）

- **事实态 FK**：`UNKNOWN / IN_USE / LEFT_OBSERVED`，持久化到 `rt_fk`（旧版升级/新装默认 `UNKNOWN`）。解锁成功或连接后见 `lock=1` → `IN_USE`；真实离开证据 → `LEFT_OBSERVED`；**3 分钟超时、100 秒静默、无样本、自动回锁/行驶落锁都不会改变事实态或重新武装**（删除 silence re-arm 与 `LEFT_PI` 重武装）。
- **解锁守卫**：必须满足事实态可接近 + 先有「远→近」轨迹（弱样本/链路丢失后，连续 ≥2 条 PI 样本达到 `CONNECT_GATE`，或 LINK 快/普通档多帧）+ 当前会话的新鲜车况/锁态快照 + `lock==2`；`lock==1` 直接进入 `IN_USE` 不再发 9001。单条强样本（含 `BREAK_STRONG`）不再直接触发解锁/拉起。**不把「未上电」作为解锁条件**。
- **解锁快照刷新（06:25 阻塞修复）**：AUTH 后 `LOCK(auto)` 只在 ~40 ms 来一次，若到门口晚于 AUTH+10 s 旧逻辑 `ACT_WAIT_SNAPSHOT` 静默死等。现在 `WAIT_SNAPSHOT`/`LOCK_UNKNOWN` 时限频（1.8 s 间隔、每次接近最多 4 次）主动发 `LOCKSTATE`，回执刷新快照后立即复判（lock=2 → 9001；lock=1 → 直接进 IN_USE 不发 9001）；已发 9001 后不再查询；日志 `UNLOCK wait snapshot -> LOCKSTATE (n/4) ...` / `UNLOCK snapshot refreshed ...`。LAUNCHED 120 s hold 若近 15 s 因快照阻塞则续期（最多 2×60 s）。CDM 仍 present 但 appeared 超 120 s 时，motion 可重触发一次（冷却 90 s）。
- **离开判定（不依赖上电；06:05 收尾修正）**：① IN_USE 链路断开给 15 s 重连宽限（引擎重启恢复 30 s；重连成功取消 LEFT 保持 IN_USE）；宽限后无断链前弱趋势时要求**步数型运动**（行驶中 sig-motion 不算离开）；② 链路连续 3 帧 ≤ `LOCK_FIRE` + 相对同一链路基线下降 ≥ `max(8, |U-L|+2)` dB + 弱持续 ≥5 s + **解锁/鉴权后静默 20 秒**（原 60 秒会等到断链之后才判定，锁指令发不出去）+ **解锁 ack 之后出现且仍新鲜（≤120 秒）的步数型运动**；满足即**在链路存活时当场判定并发送 9002**；断链路径与弱信号路径共用同一静默期；③ 无样本 ≥5 分钟 + 步数型运动 + 存在在场记忆（`IN_USE`），仅非重启场景；车内弱信号或仅接近时步数不算离开。`LEFT_OBSERVED` 后在任何状态都可发起上锁（含引擎重启恢复的 `IN_USE`）。
- **连接与链路**：解锁后保持链路；**除用户手动「断开」/总开关外，不再自动发送 DISCONNECT**（上锁成功/释放只发 `RSSI_STOP` 并解绑）；删除 G 的 10 秒让路与模块的 10 秒 `requestConnect` 串行化跳过；连接失败不再进入 30 秒 COOLDOWN，退避只节流重试、不阻塞解锁/上锁。
- **上锁与车况**：手动「上锁」按钮在非 IN_USE 时**不改变事实态**（并清空接近轨迹）；自动回锁/行驶落锁/实体钥匙锁车只记录，不再触发 `manual_lock`；官方 App 发送的 9002 回执只记录不改事实态；手动「上锁」按钮走完整锁流程并处理回执。成功上锁后若车况显示仍在上电/未熄火（`powerGear=3` 或 `readyLight>0` 且 `powerGear` 未知），通过 `proxguard_alert` 通知提醒手动下电；**不自动下电**。`gear_not_off(44)`/`conflict(66)`/`doorStates` 提醒沿用 v0.20.0。
- **CDM**：`onDeviceAppeared` 只作唤醒提示；未武装（非 `LEFT_OBSERVED` / 无轨迹 / `IN_USE`）时仅记日志，不进入 NEAR、不拉起官方 App。CDM 失败计数/退避不因 motion/IDLE 清零（仅解锁成功或真实离开清零）：退避 30/60/120/240/300/600 s（上限 10 分钟），连续失败后暂停、仅允许距上次尝试 ≥3 分钟的单次运动探测，抑制居家白拉起。
- **省电空闲**：`ARMED` 且无 link/session 时连续 90 秒（60–120 s 窗口）无 PI 样本 → 停扫回 `IDLE`（仅省电，不改事实态、不判离开；下次 motion 再唤醒）；`IDLE` 时 `armed` 恒为 false，空闲时清除 backoff/lock/unlock/pending 等运行时残留。
- **版本号规则（2026-12-27 06:55 起）**：每次行为/代码改动的构建都升 patch 版本（0.21.0 → 0.21.1 → 0.21.2 …），`versionCode = major*10000 + minor*100 + patch` 同步（2101、2102…），模块 `MODVER` 同步；CHANGELOG 逐版记录；**只有通过单测 + 实车验证的版本才发布 GitHub Release**，未通过不发布。

### UI / 交互（R-1~R-8）

- **首屏结构**：中文状态摘要（未启用 / 已启用 · 待命中 / 用车中 / 用车中（正在重连）/ 连接中 / 已离开 / 稍后重试）+ 唯一主开关「启用守候」（两行式）+ 运行环境行（root 自动检测结果 +「重新检测」）；内部词（armed / FK / derived / raw 键）撤出主界面，原始状态只在「调试信息（原始状态）」折叠和日志里。
- **开始使用前清单（3 步）**：① 系统权限（5 项，已授权 n/5 或已完成 ✓ +「去授权」）；② 关联车辆（必须，未完成时点「启用守候」会弹「需要先关联车辆」并保持关闭；已启用后若系统关联丢失，顶部黄色横幅提示 +「重新关联」）；③ 后台保活（可检测项状态 +「应用设置」按钮；自启动/后台弹出界面无法自动检测）。权限自动申请只在首次启动弹一次，「去授权」只申请缺失项，永久拒绝时引导到应用设置；CDM 状态文案全中文且不显示完整 MAC；系统不支持 CDM 时注明。
- **诊断与日志单独一区**：日志级别设置行点开 radio 单选对话框（标准（推荐）/详细/精简 + 脚注 usage 7 天全量）；导出诊断包 / 复制日志 / 清空日志（带确认）；调试信息折叠。
- **高级（实验性）折叠**（默认收起）：只保留 PI 兜底；旧的预热与提速窗开关及其引擎/服务/扫描代码整链删除（移除 `GuardFgsService`、`FGS_WINDOW_MS` 等）；手动控制按钮改名「连接 / 解锁 / 上锁 / 断开连接 / 查询锁态」。
- **阈值区**：主界面只保留「靠近解锁（dBm）」「离开上锁（dBm）」两个输入 + 两行方向说明（靠近解锁：越负越灵敏；离开上锁：越接近 0 越早锁）+ 差值 7～17（常用 8～10；差 15 也可以）+ 内联短错误（如「上锁阈值应比解锁阈值低 7～17：当前解锁 -70，上锁应在 -87 到 -77 之间（未应用）」）+「应用」「恢复推荐值」按钮；不显示派生值/公式/内部键。
- **root 自动探测节流与只提示流程**：自动探测（init/回到前台）30 秒冷却；上次结果为无 root/拒绝/超时后不再自动重试，只在「重新检测」或启用守候时再探测。**检测结果不决定是否使用 root 方式**：先后台绑定官方服务（无需 root），失败再尝试 root 执行 `am start-foreground-service` 或 `pidof` 诊断；`su` 超时 2 秒、单候选 `su -c id`、失败结果本进程缓存、「重新检测」清缓存；root 不可用统一按「无 root」收尾（只记 info、不写 lastError、`state=NO` 仅作提示）；`pidof` 退出码 1 仍按「进程未运行」正常处理。旧手动 root 开关与 `no_root_fallback` 不再读取也不迁移。

### 新增与改进

- **车况读取**：读取模块 `LOCK` 事件 extras（`powerGear/readyLight/carStatus/desc`，可选 `speedKmh` 预留接口）并写入日志/状态；车速 >2 km/h 时禁止解锁（取不到速度时未知放行）。
- **日志**：三级切换（标准（默认/推荐）/ 详细 / 精简，Radio 单选对话框；`usage-yyyyMMdd.log` 始终保留 7 天全量事件+5 秒快照）；`guard.log` 改为 512 KB 分片滚动（保留最近 7 片）；解锁否决原因、FK 转换证据、离开证据快照、上锁提醒原因均写入日志；`engine init` 行加应用版本（`engine init v=0.21.1 enabled=...`）。
- **诊断包导出**：App 内一键生成 zip（版本/锚点/派生值/开关/状态、`guard*.log`、usage、尽力读取的模块 logcat/LSPosed 日志尾部），MAC 仅保留尾 4 位、IPv4 打码，通过系统分享面板导出；默认只打包最近 3 天 usage（设备内保留 7 天全量）。
- **有界补锁**：离开后上锁未确认（非电源挡位/冲突原因）且链路恢复、锁态仍为未锁时，允许 1 次补锁（≥60 秒冷却）；距上次离开 ≥5 分钟的新离开证据可开启新一轮离开+上锁。
- **模块**：版本 `0.21.1`（`MODVER="0.21.1"`）；移除官方 App `requestConnect` 串行化跳过；debug 构建独有只读出站帧探针（`BleMgr.send/sendV2`，默认关，`CMD dbg_send_probe` 开关；release 构建不含 `dbg_send_probe`/探针日志字符串与钩子，仅保留空 no-op stub 类型）。BYD App 进程未重启前 `HELLO` 仍可能显示旧 `modver`（不 force-stop 官方 App）。

### 06:20 复核小项（P1–P4）

- **P1（已知行为，不阻塞发版，维持现状）**：`stepsMotionAfterAck` 认「解锁 ack 之后且 ≤120 s」的步数运动，因此解锁后在车内挪动（拉内把手等）可能先留下步数、再被弱信号判为 LEFT；锁车后车内拉内把手可机械解锁，非安全事故（5 分钟内 `newLeftCycleAllowed` 不成立，可能漏锁一次）。评审 06:22 明确**不改** `stepsMotionAfterAck`（改成「弱段开始之后的步数」会使 05:33 判出推迟到 05:33:40、距断链仅 6.8 s，更脆）；可选优化仅在用户明确要求时做。docs/14 X1 的护栏表述已按事实改写。
- **P2**：`SESSION LOST` 与 `onScanFail` 在 `state==IDLE && fk!=IN_USE` 时降为 info（`(idle, info only)`），消除重装后 ~30 s 一次的 W 噪声。
- **P3**：仅显式 `detectRoot`（manual/enable）清 `RootShell` 失败缓存；`detectRootAuto`（init/前台 30 s 冷却重探）不清。
- **P4**：`doAmStart` 返回 boolean（早退=false），`relinkStep` 用返回值计真实发送次数。

### 版本与验证

- 版本：`0.21.1` / `versionCode 2101` / 模块 `0.21.1`（`AndroidManifest`、`build.sh` 默认、`<LOCAL>/build_v021.py`、`BydProxModule.MODVER` 同步）。
- 单测：host **639 PASS / 0 FAIL**（含五场日志回放、03:22 追加回归、03:45/03:59 复核、UI 文案、root 检测、R-8、06:05 收尾与 06:25 解锁快照回放）；`hygiene_check.sh` 0 hits。
- APK：debug `<LOCAL>/ProxGuard-v0.21.1-dbg.apk` 127,441 B `sha256 1bbba0d8920f342ead05ca55fef6e197e532ed0ba92ae0e2de4f178c9f731f7d`；release `<LOCAL>/ProxGuard-v0.21.1-release.apk` 123,345 B `sha256 db20853981210fb5e8501c65cf4d8f9cfbe11f5e8d64e464c87030c6dc96582f`（`<LOCAL>/ProxGuard-v0.21.1.apk`、`<WORKSPACE>/ProxGuard-v0.21.1.apk` 同文件）。release dex 无 `dbg_send_probe`/`CTL(debug)`/`force-stop`/`am start -n`/`SeaLaunchActivity`/`no_root_fallback`/`anchor_preheat`/`fgs_window_on_pull`/`GuardFgsService`/`useRoot` 与 debug 探针串，含 `UNLOCK wait snapshot`、`engine init v=`、`0.21.1`。
- 安装：小米 13 已装 0.21.1-release（versionCode 2101 / versionName 0.21.1，`engine init v=0.21.1 enabled=true fk=LEFT_OBSERVED armed=false state=IDLE lastLock=2`）；一加 3T 已装 0.21.1-dbg（versionCode 2101 / versionName 0.21.1，`engine init v=0.21.1 ... fk=LEFT_OBSERVED ... lastLock=1`）。
- 待实车复测（发版前必须）：a) 走动中触发连接、过 10 s 到门口 → `UNLOCK wait snapshot -> LOCKSTATE (1/4)` → `LOCK` 回执 → `UNLOCK snapshot refreshed` → `UNLOCK guard ok (snapshot)` → 9001；b) 到门口正好 AUTH → 直接 `UNLOCK guard ok (fast)` 不查询；c) 离开上锁 quiet 20 s；d) 车内坐 1–2 分钟不判 LEFT；e) 可选关 root 看 no-root tail。另：实机 UI 走查 8 条、车边/耗电/CarCondition/官方锁来源。

## v0.21.0 — 2026-12-27（未发布，被 v0.21.1 取代）

> 本版从未发布 GitHub Release；其全部改动已并入 v0.21.1（见上节），以下为当时的逐条记录，保留作过程档案。

以「事实账本」替换旧的 armed/超时模型，修复 2026-12-26 晚车边/房间内日志暴露的误解锁、离开不上锁、白拉起与主动断链问题；同版补齐日志/诊断/锚点校验等交付项。

### 行为变化（请先读）

- **事实态 FK**：`UNKNOWN / IN_USE / LEFT_OBSERVED`，持久化到 `rt_fk`（旧版升级/新装默认 `UNKNOWN`）。解锁成功或连接后见 `lock=1` → `IN_USE`；真实离开证据 → `LEFT_OBSERVED`；**3 分钟超时、100 秒静默、无样本、自动回锁/行驶落锁都不会改变事实态或重新武装**（删除 silence re-arm 与 `LEFT_PI` 重武装）。
- **解锁守卫**：必须满足事实态可接近 + 先有「远→近」轨迹（弱样本/链路丢失后，连续 ≥2 条 PI 样本达到 `CONNECT_GATE`，或 LINK 快/普通档多帧）+ 当前会话的新鲜车况/锁态快照 + `lock==2`；`lock==1` 直接进入 `IN_USE` 不再发 9001。单条强样本（含 `BREAK_STRONG`）不再直接触发解锁/拉起。**不把「未上电」作为解锁条件**（车辆上电且已锁时，符合轨迹与锁态仍可解锁）。
- **解锁快照刷新（06:25 阻塞修复）**：AUTH 后 `LOCK(auto)` 只在 ~40 ms 来一次，若到门口晚于 AUTH+10 s 旧逻辑 `ACT_WAIT_SNAPSHOT` 静默死等。现在 `WAIT_SNAPSHOT`/`LOCK_UNKNOWN` 时限频（1.8 s 间隔、每次接近最多 4 次）主动发 `LOCKSTATE`，回执刷新快照后立即复判（lock=2 → 9001；lock=1 → 直接进 IN_USE 不发 9001）；已发 9001 后不再查询；日志 `UNLOCK wait snapshot -> LOCKSTATE (n/4) ...` / `UNLOCK snapshot refreshed ...`。LAUNCHED 120 s hold 若近 15 s 因快照阻塞则续期（最多 2×60 s）。CDM 仍 present 但 appeared 超 120 s 时，motion 可重触发一次（冷却 90 s）。
- **离开判定（不依赖上电；06:05 收尾修正）**：① IN_USE 链路断开给 15 s 重连宽限（引擎重启恢复 30 s；重连成功取消 LEFT 保持 IN_USE）；宽限后无断链前弱趋势时要求**步数型运动**（行驶中 sig-motion 不算离开）；② 链路连续 3 帧 ≤ `LOCK_FIRE` + 相对同一链路基线下降 ≥ `max(8, |U-L|+2)` dB + 弱持续 ≥5 s + **解锁/鉴权后静默 20 秒**（原 60 秒会等到断链之后才判定，锁指令发不出去）+ **解锁 ack 之后出现且仍新鲜（≤120 秒）的步数型运动**（防解锁后坐进车内口袋遮挡误锁）；满足即**在链路存活时当场判定并发送 9002**；断链路径与弱信号路径共用同一静默期（解锁后 15 秒内电梯/地库断链不误判）；③ 无样本 ≥5 分钟 + 步数型运动 + 存在在场记忆（`IN_USE`），仅非重启场景；车内弱信号（同一链路刚建立、下降不足）或仅接近时步数不算离开。`LEFT_OBSERVED` 后在任何状态都可发起上锁（含引擎重启恢复的 `IN_USE`）。
- **连接与链路**：解锁后保持链路；**除用户手动「断开」/总开关外，不再自动发送 DISCONNECT**（上锁成功/释放只发 `RSSI_STOP` 并解绑）；删除 G 的 10 秒让路与模块的 10 秒 `requestConnect` 串行化跳过；连接失败不再进入 30 秒 COOLDOWN，退避只节流重试、不阻塞解锁/上锁。
- **上锁与车况**：手动「上锁」按钮在非 IN_USE 时**不改变事实态**（并清空接近轨迹）；自动回锁/行驶落锁/实体钥匙锁车只记录，不再触发 `manual_lock`（不再断链/清状态）；官方 App 发送的 9002 回执只记录不改事实态；手动「上锁」按钮走完整锁流程并处理回执。成功上锁后若车况显示仍在上电/未熄火（`powerGear=3` 或 `readyLight>0` 且 `powerGear` 未知），通过 `proxguard_alert` 通知提醒手动下电；**不自动下电**。`gear_not_off(44)`/`conflict(66)`/`doorStates` 提醒沿用 v0.20.0。
- **CDM**：`onDeviceAppeared` 只作唤醒提示；未武装（非 `LEFT_OBSERVED` / 无轨迹 / `IN_USE`）时仅记日志，不进入 NEAR、不拉起官方 App。CDM 失败计数/退避不因 motion/IDLE 清零（仅解锁成功或真实离开清零）：退避 30/60/120/240/300/600 s（上限 10 分钟），连续失败后暂停、仅允许距上次尝试 ≥3 分钟的单次运动探测，抑制居家白拉起。
- **省电空闲**：`ARMED` 且无 link/session 时连续 90 秒（60–120 s 窗口）无 PI 样本 → 停扫回 `IDLE`（仅省电，不改事实态、不判离开；下次 motion 再唤醒）；`IDLE` 时 `armed` 恒为 false，空闲时清除 backoff/lock/unlock/pending 等运行时残留。

### UI / 交互（04:05 / 04:13 整改 R-1~R-7，并入本版）

- **首屏结构**：中文状态摘要（未启用 / 已启用 · 待命中 / 用车中 / 用车中（正在重连）/ 连接中 / 已离开 / 稍后重试）+ 唯一主开关「启用守候」（两行式：锁屏后在后台监测靠近/离开，自动解锁/上锁）+ 运行环境行（root 自动检测结果 +「重新检测」）；内部词（armed / FK / st= / derived / raw 键）全部撤出主界面，原始状态只在「调试信息（原始状态）」折叠和日志里。
- **开始使用前清单（3 步）**：① 系统权限（5 项，显示已授权 n/5 或已完成 ✓ +「去授权」）；② 关联车辆（必须，未完成时点「启用守候」会弹「需要先关联车辆」并保持关闭；已启用后若系统关联丢失，顶部出现黄色横幅「车辆关联已失效，靠近/离开可能不触发」+「重新关联」）；③ 后台保活（可检测的省电策略/通知显示状态 +「应用设置」按钮，提示在应用设置里改省电策略/自启动/后台弹出界面；自启动/后台弹出界面无法自动检测）；权限自动申请只在首次启动弹一次，「去授权」只申请缺失项，永久拒绝时弹「需要手动允许权限」+「打开应用设置」；CDM 状态文案全部中文且不显示完整 MAC；系统不支持 CDM 时清单注明「仍可启用，但息屏后自动靠近/离开可能无法触发」。
- **诊断与日志单独一区**：日志级别设置行点开 radio 单选对话框（标准（推荐）/详细/精简 + 脚注 usage 7 天全量）；导出诊断包 / 复制日志 / 清空日志（带确认对话框）；调试信息折叠（阈值公式 + 派生阈值 + 原始状态）。
- **高级（实验性）折叠**（默认收起）：只保留 PI 兜底（LINK 断时 2 条近场样本兜底；默认开）；旧的预热与提速窗开关及其引擎/服务/扫描代码整链删除（移除 `GuardFgsService`、`FGS_WINDOW_MS`、相关 prefs 与日志）；手动控制按钮改名「连接 / 解锁 / 上锁 / 断开连接 / 查询锁态」。
- **阈值区**：见上「阈值简化 + 硬校验」；主界面不再出现 UNLOCK_FIRE / LOCK_FIRE / derived / ∈ / U-17；两个字段方向说明分开写清（靠近解锁：越负越灵敏/越远解锁；离开上锁：越接近 0 越早锁/越负越晚锁），差值范围「低 7～17（常用 8～10；差 15 也可以）」。
- **root 自动探测节流**：自动探测（init/回到前台）30 秒冷却；上次结果为无 root/拒绝/超时后不再自动重试（避免反复弹 root 授权框），只在「重新检测」按钮或启用守候时再探测。

### 新增与改进

- **车况读取**：读取模块 `LOCK` 事件 extras（`powerGear/readyLight/carStatus/desc`，可选 `speedKmh` 预留接口）并写入日志/状态；车速 >2 km/h 时禁止解锁（取不到速度时未知放行）。
- **日志**：三级切换（**标准（默认/推荐）/ 详细 / 精简**；设置行点开为单选对话框，每项有独立说明并注明 usage 始终全量写入并保留 7 天；`usage-yyyyMMdd.log` 始终保留 7 天全量事件+5 秒快照）；`guard.log` 改为 512 KB 分片滚动（保留最近 7 片，不再整删）；解锁否决原因、FK 转换证据、离开证据快照、上锁提醒原因均写入日志。
- **诊断包导出**：App 内一键生成 zip（版本/锚点/派生值/开关/状态、`guard*.log`、7 天 usage、尽力读取的模块 logcat/LSPosed 日志尾部），MAC 仅保留尾 4 位、IPv4 打码，通过系统分享面板导出；默认只打包最近 3 天 usage（设备内保留 7 天全量）。
- **有界补锁**：离开后上锁未确认（非电源挡位/冲突原因）且链路恢复、锁态仍为未锁时，允许 1 次补锁（≥60 秒冷却）；距上次离开 ≥5 分钟的新离开证据可开启新一轮离开+上锁。
- **阈值简化 + 硬校验**：主界面只保留「靠近解锁（dBm）」「离开上锁（dBm）」两个输入与两行短说明，**不显示派生阈值/公式/内部键**；输入非法时在输入框下方内联短提示并拒绝应用（越界「两个值都需在 -100 到 -30 之间」；比例不对「上锁阈值应比解锁阈值低 7～17：当前解锁 -70，上锁应在 -87 到 -77 之间」），旧值保留；成功只弹短 Toast「已应用：靠近解锁 -70 / 离开上锁 -78」；新增「恢复推荐值」按钮；派生值与规则只保留在调试信息折叠、日志与 docs。
- **root 检测只作提示 + 统一流程**：启用守候、回到前台（30 秒冷却）或点「重新检测」时探测 `su -c id`（≤2 秒）并在开关下方显示「运行环境」提示（保持 BYD App 在后台/不要划掉）；**检测结果不决定是否使用 root 方式**：流程固定为先后台绑定官方服务（无需 root），失败再尝试用 root 执行 `am start-foreground-service` 或 `pidof` 诊断；`su` 超时 6→2 秒、单候选 `su -c id`、失败结果在本进程缓存（之后 0 等待）、「重新检测」清缓存重探；root 不可用（127/超时/其他非 0）统一按「无 root」收尾：只记 info、不写 lastError、`state=NO` 仅作提示；`pidof` 退出码 1 仍按「进程未运行」正常处理。旧的手动 root 开关与 `no_root_fallback` 设置不再读取也不迁移。
- **模块**：版本 0.21.0；移除官方 App `requestConnect` 串行化跳过；debug 构建独有只读出站帧探针（`BleMgr.send/sendV2`，默认关，`CMD dbg_send_probe` 开关；release 构建不含 `dbg_send_probe`/探针日志字符串与钩子，仅保留空的 no-op stub 类型）。
- **错误/提示文案**：root 未授权/不可用不再作为错误弹给用户——运行环境行给出中文提示，日志只记 `root auto-detect: root=false (...)` 与 `root=false (auto): skip ...`；su 回退中途被拒（127）时自动降级为无 root 并记录 info。
- 版本：`0.21.0` / `versionCode 2100` / 模块 `0.21.0`；单测 639 PASS（含五场日志回放、03:22 追加回归、03:45/03:59 复核用例、UI 文案、root 检测、R-8、06:05 收尾与 06:25 解锁快照回放用例）。

### 已知边界

- 首次启用或升级后事实态为 `UNKNOWN`：需要一次「远离→靠近」轨迹（或手动解锁一次）建立资格；屏幕熄灭的首次 CDM 靠近不会自动解锁。
- 车况字段语义仅确认 `powerGear=3` 上电 / `1` 下电；`readyLight/carStatus` 仅记录，不作为解锁/上锁门槛。速度字段当前模块未暴露（按未知放行）。
- 上电状态下 9002 是否被车端以 44（电源挡位未关闭）拒绝需车边实测；两种结果都已兼容。
- 离开判定（断开宽限后无断链前弱趋势）只认步数型运动：骑车/无步数离开且断链前无明显弱趋势时可能漏锁（宁漏不误，待车速/车门事件增强后补）；速度 veto 仅在车况快照 ≤10 s 新鲜时生效（当前模块尚未暴露 speed）。
- **离开上锁依赖链路存活**：判定须在断链前完成（当前 20 s 静默 + 解锁后步数型运动）；若链路已断，重连（relink）成功率低（远处 GATT 常见 302），只会发「已离开车辆，但蓝牙未连接，无法自动上锁，请手动确认车锁」提醒，不会循环重试到锁上（每批 8 次真实发送后 20 秒冷却）。
- 06:05 收尾：relink 批次按真实发送计数（不再把被节流的等待算作发送），WATCH_LEFT 重连 CONNECT 每次记 attempt=1（不再出现 attempt=13 max=3）；断链宽限除 1 秒 tick 外另在 grace 到期时投递定时检查，并在 relink 节拍、HELLO、CONN_REQ 等事件到达时立即补判（屏幕熄灭 CPU 休眠时系统定时器仍可能被推迟，首个到达事件会立即评估）。
- 06:20 复核小项（P2–P4，随 06:25 修复一并）：IDLE 且非 IN_USE 时 `SESSION LOST`/`SCAN_FAIL` 降为 info；仅手动「重新检测」/启用守候清 RootShell 失败缓存（自动 30 s 重探不清）；`doAmStart` 返回 boolean，relink 仅真实发出启动才计数。P1（弱信号段步数护栏）按评审 06:22 更正维持现状未改。
- 首次真实车边/息屏场景仍待验证（房间内/无车注入回归已通过）。

## v0.20.0 — 2026-12-26

- 指令失败码细分（`failReason`：ok/conflict 66/opt_fail 65/gear_not_off 44/fail）与解锁/上锁处理、通知文案。
- 9002 回执车门未关位掩码（`doorStates & 0x3F`）提醒。
- 官方 App `onSendBtKeyCmd` 观测（`APP_CMD`，仅记录）与高阶车控互斥等待。
- 修复/完善 v0.19.0 上锁策略：最多 2 发 9002 + `LOCKSTATE` 复核 + `proxguard_alert` 通知。

## v0.19.0 — 2026-12-26

- 最终上锁策略：9002 最多 2 次（每次等 3 s，间隔 1 s）→ 无回执发 `LOCKSTATE` 复核；复核仍未锁上/超时/断链时通过独立通知渠道 `proxguard_alert` 提醒手动确认；新增 `LockAlert`。

## v0.18.0 — 2026-12-26

- CDM 运动补触发（修复 30 秒延迟）；上锁重试理顺（3 秒超时、迟到 result 计成功、回调 lock=2 成功、lock=1 取消）。
- 版本号改为三段式（0.18.0 / 1800）。

## v0.17.0 — 2026-12-26

- CDM 误触发缓解：近 120 秒运动门槛 + CDM 失败递增退避/连续失败暂停；可选扫描恢复策略；三段版本号规则确立。

## v0.16 — 2026-12-26

- CDM 设备出现事件触发已知车 MAC 直连（息屏无扫描路径）；失败沿用 backoff/cooldown；`disappeared` 只记日志。

## v0.15 — 2026-12-26

- CompanionDeviceManager observe 权限与关联恢复；息屏设备出现事件首次生效。

## v0.11 – v0.14 — 2026-12-25/26

- 合包单 APK（守候端 + LSPosed 模块，同签名）；CDM 关联（WATCH profile）与权限修复；脱敏与防泄漏闸门。

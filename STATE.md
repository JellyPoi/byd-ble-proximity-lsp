# STATE — byd-ble-proximity-lsp（路线二，探索中）

## ★ 当前状态（2026-12-25 05:55 更新，详见 docs/13 §13–17、docs/14 v0.6）

- **18:30 离群门 A 案设备注入回归 PASS + 冷/热启耗时实测（docs/15 §5.3/§5.6/§7-6）**：3T 回网后重装含 `PiGate` 的 G 0.2-dbg，4 项全过：① 恢复不触发（-96×3→-70 `OUTLIER dropped hold=true lastRejected=-70`→-88 `OUTLIER recover … (window only, no trigger)`；-88≥PULL 但无 NEAR）；② 跃迁可触发（→-65 `OUTLIER level-shift … (may trigger)` → BREAK_STRONG → `-> NEAR (am start)`）；③ 反向不跃迁（-70→-110→-70 三帧全 `OUTLIER dropped` lastRejected 依次 -70/-110/-70、窗仍 med=-96 n=3）；④ SC-31 重跑（u=-70/l=-85 + 真会话等 60 s → gateTimeout/force-stop/backoff 30s L1；-85/-80/-75 不清；-70 `BREAK_STRONG … cleared` → `-> NEAR`）。冷/热启（屏熄；冷启 3 成功+1 ANR，热启 3 次）：am start→`E2 injected` 3.67/10.00/5.86 s；→`CMD receiver registered` 10.53/20.68/16.50 s；→G 收 `EV HELLO(init)` **11.60/21.93/17.19 s（中位 17.2 s）**；PING→`HELLO(PING)` 1.04–1.67 s；全链路会话有效 run1≈13.3 s / run4≈18.2 s；**1/4 次冷启 startup ANR**（`am_anr … failed to complete startup` @+22.92 s，无 HELLO）；热启 `wm_resume_activity` 39–62 ms（不重新注入）。→ v0.6 的 6.6 s 偏乐观，**17 s 为常态（11.6–21.9 s）+ ANR 风险**；G 现有 ~30 s 预算无余量 → **待用户拍板按 20–35 s 重算 docs/14 解锁预算**。现状：G=含 PiGate 0.2-dbg；模块 v0.9.1；待车边实测（含 +17 s 进程被杀复测）。
- **18:05 评审拍板：离群门改方案 A（docs/14 v0.7.1）已实现**：`docs/14` 标题 v0.7.1 + 修订记录 B1 + §4.2 离群门新规则（≥3 条且 |x−piMed|>12 丢弃记 lastRejected 进 hold；hold 中 a) |x−旧窗 piMed|≤12 → 恢复只入窗不触发（恢复门 ±6→±12）；b) 仍>12 且与 lastRejected 在旧 med 同侧 → 电平跃迁（清窗入窗、可触发）；c) 反向 → 丢弃并更新 lastRejected）；§4.0 旧口径「±OUTLIER_RECOVER_DB(6)」标旧口径保留、不留冲突。代码：新增纯 Java `PiGate`（ACT_DROP/ACCEPT/RECOVER/SHIFT），`GuardEngine.acceptPi` 接入（删旧 mPiWin/mOutlierHold/piMed/addPiWin）；`GuardLogicTest` 补离群门 A 案用例，**单测 117 PASS / 0 FAIL**；G 发布版+调试版重新构建（`ProxGuard-v0.2.apk` / `ProxGuard-v0.2-dbg.apk`）。**设备注入回归（SC-31 重跑 + 离群门恢复/跃迁/反向）尚未跑**：18:00 检查 3T 不可达（`adb mdns services` 无记录、ping <PHONE_IP> 254 ms 无响应）→ 回网后按 docs/15 §5.6 命令执行并回填 §5.3。另据评审要求，车边实测新增两项必录：① `am start → 模块 init HELLO` 耗时（docs/15 §7-6 观测约 17 s vs v0.6 6.6 s；若常态 17 s → 重算 14–25 s 解锁预算）；② 带 G 守卫复测「解锁后 ~17 s 进程被杀」并记 `am_kill` reason（docs/15 §8-1）。
- **07:56 注入回归完成（docs/15 §5.3–5.5，模块升 v0.9.1）**：3T 无线 adb 07:25:50–07:41:46 失联原因=**WiFi 短暂断开 → Android `AdbDebuggingManager: Network disconnected. Disabling adbwifi.` 自动关闭无线调试**（未重启、未改任何设置；用户 07:41:46 在设置里重开）。回归（G 0.2-dbg，`scan_off`+CTL 注入）：**SC-33 PASS**（`skip:already_unlocked` fresh 582 ms）；**SC-32 PASS**（ack 后 +0.30 s 的 `1→2` 过渡 lock=2 不触发 manual_lock；ack 后 7.38 s 的 1→2 触发 → IDLE/unarmed；随后 `pi -75` 仅 `near ignored (unlock not armed)`，3 条 ≤ -78 → `LEFT_PI` → armed=true）；**SC-31 PASS**（`config u=-70 l=-85` 派生 PREP -80/PULL -87/GATE -80/LOCK_PREP -78/FAST -67/BREAK -70；NEAR 等 60 s 无 gate 样本 → gateTimeout → force-stop → `backoff 30s L1`；-85/-80/-75 不清退避；`pi -70`=BREAK → `BREAK_STRONG … (cleared backoff/cooldown)` → 2 ms 后 `-> NEAR (am start)`）；**SC-34 PASS**（bogus autoMac 屏蔽真车样本：60 s → `PI_NO_SAMPLE_GAP` 只清窗、仍 unarmed；100 s → `silence re-arm` armed=true）；离群门：-90×3 后直跳 -70 被 OUTLIER 丢弃，渐进 -85→-80→-75→-70 全接纳。**模块 v0.9.1**：CMD 接收器改在独立 `HandlerThread(proxmod-ipc)` 分发（原主线程分发在 BYD 冷启忙时把 PING 压 47 s；修后冷启实测 100 ms：45.534→45.634）。🔴 **待拍板**：docs/14 §4.2 离群门恢复条件「下一帧须落在 piMed ±6 内」在**快速靠近**（单步 >12 dB 后持续偏离旧 med）时会逐帧丢弃直到 60 s 清窗 → 解锁最坏延迟 ~60 s；docs/15 §7-5 给了修正建议（hold 时记 lastRejected，同侧且与 lastRejected 差 ≤6 dB → 视为跃迁清窗接纳），等用户确认再改。设备现状：模块 v0.9.1 已装；G 0.2-dbg 已 `pm clear`（enabled=false、默认锚点）并重新 pm grant 5 项权限；BYD/G 已 force-stop，无扫描；Magisk policy（G uid allow）保留。
- **07:30 第 1 步已开写：G 正式实现 v0.2 + 模块 v0.9（见 docs/15）**：模块 v0.9 = 签名权限 CMD 广播（signature + `registerReceiver(broadcastPermission)` API33/旧分支）+ nonce/seq + 全事件集（HELLO/HB 1Hz/AUTH_OK/CONN/CONN_FAIL/SCAN_FAIL/RSSI/CMD_RESULT/ERR）+ LOCKSTATE 跳过全 0 占位帧 + E_UNSUPPORTED 检查。G v0.2（`components/guard_app/src/com/byd/proxguard/`，13 类）：GuardEngine（fsm 单线程，PI 去重/离群、PULL、CONNECT 门、退避 30→300、LINK 快速/普通+滞回、PI_NEAR 兜底、UNLOCK 前置/超时→LOCKSTATE、WATCH_LEFT 3min、LEFT_LINK→LOCKSTATE→9002、断链重连 2s×8+20s、manual_lock 四条件、lock=-1 不更新 lastKnownLock、loiter/ArmGate/silence 100s）、BleScan（PI UUID filter LOW_POWER / 可选 FGS 窗）、ArmGate、RootShell（`su -M -c`）、UI 单 Activity、GuardLog 200 行、CtlReceiver 仅 DEBUG 构建。主机单测 59 PASS（`components/guard_app/test/run.sh`：锚点派生/validAnchors/median/manual_lock 正反例/skip/退避/am start 重试）。3T 实测（07:12–07:25，模块 v0.9 + G 0.2-dbg）：签名权限 granted=true；冷 HELLO→nonce 轮换+PING→HELLO(nonce) 握手成功；HB/seq 校验 OK；PI 扫描+UUID filter 收到车广播（-90~-94），autoMac 由 HELLO 学到并 mfr 校验通过；PULL→NEAR→am start（Magisk policy 放行 G 的 uid 后 `su -M -c` 可执行，之前 code=127）；3 弱样本→NEAR cancel+backoff 30s；ArmGate 3T 无 TYPE_SIGNIFICANT_MOTION、步数计需 ACTIVITY_RECOGNITION（已加，registered=true）。**未完成**：07:25:30 起 3T 无线 adb 失联（旧端口 <PHONE_IP>:<PORT> refused、ping 通但延迟 ~190ms）→ 完整 am start→CONNECT→AUTH_OK→LINK→9001→WATCH_LEFT→9002 实机链路与 SC-31..35/26..28 注入回归待设备重连（docs/15 §8 有注入命令清单与步骤）。APK 未入库：`build/BydProxModule-v0.9.apk`、`build/ProxGuard-v0.2-dbg.apk`、`build/ProxGuard-v0.2.apk`。
- **07:05 评审修正已落 docs/14 §8.1（提交 044d9d4）**：`manual_lock` 改为四条件同时成立 —— ① 位置（NEAR/LAUNCHED/WATCH_LEFT 或最近 PI 样本 ≥ `UNLOCK_PREP`）② **上一已知锁态 `lastKnownLock` 1→2**（只由 `lock∈{1,2}` 更新，`lock=-1` 忽略不更新）③ 距本机最近 9001 ack ≥ `MANUAL_LOCK_MIN_AFTER_UNLOCK_MS`(5 s) **或**已见过 `lock=1` 之后 ④ 非本机 ±10 s 内 9002（防 9001 回包 +0.6 s 车端推过渡 lock=2 被误判）。20–30 s 自动回锁同路径不区分（§8 已对齐，区分只能另加时间窗且不做行为分支）。docs/13 §18 第 6 条：解锁后 ~17 s 旧进程 16006 被杀记为**未解释**（exit-info SIGKILL reason=2/status=9、无 am_kill、phantom 子进程 16030 SIGSEGV，待有 G 守卫时复测）。**下一步：开写 G（第 1 步守候端正式 App）**。
- **06:45 历史清理**：全历史已重写（`git filter-repo`：旧口令/MAC/序列号/IP/用户名/本机路径 → 占位符，历史中的 7 张截图、td1_v2_a.txt、构建产物、.bak-v0x 已剔除；提交消息同步替换）；`git log --all -S` 各敏感串 = 0；HEAD 工作树与重写前一致（tree 未变）；备份在 `<TOOLS>/proximity-lsp-backup-20261225/`；已强推 `origin/main`。
- **06:40 最新（docs/14 v0.7 + 模块 v0.8）**：A1–A9 已并入（用词「人已离开」、认车 service UUID+autoMac、单条 PULL、全锚点化 §4.0、§4.6 门边优先打断、无样本 60 s 只清窗不 re-arm、§8.1 锁态联动、默认开关、SC-31..SC-35）。模块 **v0.8** 已构建（`components/lsp_module/build/BydProxModule-v0.8.apk`：车况回调变化推 LOCK / LOCKSTATE 调 btInquiryCarCondition ≤3 s / AUTH_OK 自动查一次）。**车边锁态实测已完成（07:00–07:01，docs/13 §18）**：AUTH_OK 自动查询首帧 1858 ms（全 0 占位 lock=-1）→ 真实 lock=2 约 1.97 s；LOCKSTATE 1132 ms（cached 为上次车况）；回调在 main 线程主进程；9001 后官方不自查（车端推帧 → lock=1）；lock 1=UNLOCK、2=LOCKED（Rear 不参与）。v0.8 评审修正（lockstate 走线程 / LOCK 事件补 door_*/carStatus/powerGear/readyLight / sAppCtx 提前）已并入并重装。无线 adb 失联根因=05:37 force-idle 深睡遗留 IDLE（`device_idle_off_phase net`），开屏解锁即恢复；非 WiFi 设置问题（`wifi_sleep_policy=2`=永不休眠）。
- 3T = **LineageOS 22.2-20261130（Android 15 / API 35）**；Magisk 30.7 + ZN 1.5.3 + LSPosed 2.2.3 + **ezme-nodebug**；BYD 9.19.0 已登录（海豹06 DM-i）；SELinux Enforcing。**无线 adb**：`<PHONE_IP>:<PORT>`（端口会变，用 `adb mdns services` 查 `_adb-tls-connect._tcp`）。
- **第 0 步（最小壳）已完成（docs/13 §17）**：模块 v0.7 + 探针 `com.byd.proxguard` v0.1-step5。
  - **T-D4 FAIL**（Doze 下 App callback 扫描被挂起 → 隐式 connect 扫不到车）；**T-H3-2 PASS**（`newDirectConnect(mac,true,rssi)` 息屏免扫描直连 → onChannelReady → auth 成功）；**T-D2 PASS**（连接态息屏 10 min：RSSI 591 样本、链路未断）。
  - **T-D1 PASS**（初测 FAIL 是**空 filter 假阴性**；带 service-UUID filter：变体 a PI+filter 63 条/10 min、latMs 中位 18 ms、无 Suspended；b callback+filter 20 条/2.8 min；c FGS+LOW_LATENCY 83 条/2.8 min；去白名单仍行）→ **息屏三关（3T/LOS22.2）齐活**。
  - **T-D1-IDLE PASS（真深睡，05:38–05:48）**：`force-idle` → `mState=IDLE` 下变体 a 10 min **66 条**、latMs 中位 20 ms / p95 24.8、dumpsys suspend 增量 0 / active +613 s；实测样本间隔最大 31.6 s → 采样上限 `PI_NO_SAMPLE_GAP`(60 s，v0.7；只清窗/日志，不算人已离开)；已 `unforce` 复原。证据 `docs/evidence/td1_idle_a_summary.md` / `td1_idle_a.log`。
- **docs/14 升 v0.6（05:55）**：① §4.1–4.4 新采样节奏参数重算（PI ~9.5 s/条 → PI 只做唤醒+粗判；解锁近判交给连接后 LINK RSSI 1 Hz：快速 2 条 ≥-72 / 普通 3 条 ≥-75）；② §4.5 驻留/徘徊 loiter（ArmGate type17+type19 / 60 s tick / 静止 10 min→停扫 IDLE；unlockArmed 解锁 ack→false，仅判远确认或静默 ≥100 s 重新武装；COOLDOWN 60 s / NEAR_COOLDOWN 10 s / ABORT_SUPPRESS 30 s / 重连退避 2 s×8 + 20 s 批间冷却；WATCH_LEFT 3 min 超时保持 unarmed）；③ 验收补 SC-26..SC-30；④ `0x07FF` 误读纠正（07=AD len、ff=AD type；manufacturerId=<MFR_ID>=MAC[0..1]，随 MAC 变）→ service UUID filter 为准。
- 阈值以 guard_v3 `Thresholds.java` 为准（锚点 `UNLOCK_FIRE=-75` / `LOCK_FIRE=-85`；派生 `UNLOCK_PREP=-85`、`UNLOCK_DROP=-92`、`LOCK_PREP=-78`、`PULL_ABS=-92`）。
- **坑（重要）**：① 息屏 Doze 只挂起**无过滤**扫描（空 filter），带非空 ScanFilter 的 PI/callback 不挂起；② 连接态车停广播；③ 开机 40 s 内开 BYD → bouncy「不安全环境」；④ 解锁后 20–30 s 不拉门自动回锁（≠ 9002）；⑤ 无线 adb 在 force-idle 下 10 min 未断（T-D1-IDLE 实测）。
- **未决/下一步**：ArmGate 在 Doze 下的唤醒/耗电待实测（SC-30）；FGS 提速窗（变体 c ≈2 s/条）耗电未测（默认关）；小米 13（A17/HyperOS）E7 重测三关；**第 1 步** = G UI + FSM（按 docs/14 §4.1–4.5）+ §9 签名 IPC + 模块 v0.8。
- 证据落盘新规（用户 05:39）：产出统一进仓库；结论性证据在 `docs/evidence/`（raw 大日志留 `<TOOLS>/znmod/`，见 `docs/evidence/README.md`）；`独立评审角色_交接_20261225.md` 已在 `.gitignore` 排除。

**12-25 03:28 追加（docs/13 §13–15）**：H3 跑通（03:08：扫到 -86 → connect → auth → rssi 20 样本 → 9001 → result=1 → 车况 lock 四门=1 解锁）；v0.6 加 `lockstate/disconnect/exp_fast`、AUTO_EXP 关；9001 回包 `24e5050100c68c5319dfa66c32f8bfd8` → `onBtKeyConnectStateChanged(6)`（成功分支）；快路径 331 ms 成功；离线样本 -58 属离群（guard_v3 用 3 样本中值兜底，新 FSM 要显式离群门）；阈值统一按 guard_v3 代码。

**12-25 02:05 追加（docs/13，H3 实验模块 v0.4）**：
- 读 9.19 反编译源码：`rssi.c` 阈值默认 -65/+5(→-60)、EMA 0.8/0.2、1 s 采样、3 s 超时重发、10 次失败停；`startMonitoring` 需 BLE 已连。`BtKeyService` 里 `onSendBtKeyCmd(int)`（9001 解锁/9002 闭锁）→ `FrameSendRecvWrapper.sendFrameData(TYPE_CTRL_CMD, …)`；`requestConnect(b.newImExplicitConnect())` 可用；`triggerBtConnect` 在 `BydBleChannelManager`（v0.3 的 miss 解释）；扫描失败码 10 = scan timeout。
- BydProxMod **v0.4** 已装并生效（02:00 实测）：watch 扩到 `BtSvc 22/22 · ChanMgr 9/9 · rssi 17/17 · BleMgr 6/6 · Frame 3/3`；模块内注册广播 `com.byd.proxmod.CMD`（`status/connect/rssi_start/rssi_stop/rssi_read/send(id)/exp`）→ 实测 `status` 返回 `conn=false ready=false success=false rssiMon=false thr=-65/-60`；`connect` → `requestConnect -> true` → 进扫描；探活正常。
- `AUTO_EXP`（一次/进程）：`onRecvActionAuthSuccess` 后自动 `startMonitoring` → 20 s RSSI → `onSendBtKeyCmd(9001)` → 8 s → done。**待车边实测**（步骤见 docs/13 §4）。
- 设备改动仅：装 v0.4（LSPosed 自动更新 apk_path）、`/data/local/tmp` 临时文件、重启 1 次。未写脚本、未改系统文件。

**12-25 02:18 事故记录（docs/13 §7）**：02:03 重启后 **2 秒就 am start BYD**（boot 02:03:18，Start proc 3763 @02:03:20.551）→ ezme-nodebug 的 `sleep 30` 还没跑，属性仍 userdebug/test-keys → bouncy 再弹「不安全环境」→ 用户关掉App → 02:06 重开显示「登录失效，请重新登录」（需用户手动重新登录）。**规则：开机后 ≥40 s 或确认 ro.build.type=user 再开 BYD**（ezme 有此窗口）。非隐藏失效、非模块改动引起。

> 更新时间：2026-12-25 04:35

## 当前阶段
**E1 闪退已定位并修复（04:56）**，9.19 可正常启动；用户已登录（05:13）→ 登录后 launcher Activity 变为 `SeaLaunchActivity`。
**E2 受阻（05:42）**：模块 v0.1 已建/装/可启用，但只要 BYD 进程被 LSPosed/Vector 框架注入 → 壳立刻 `0x88c` 自杀（另一条寄存器签名；空模块也崩；**官方 LSPosed 2.2.3 与 Vector 2.2 一样**；ZN memory-type 匿名/默认一样）。**ZN 本层注入（无模块作用域）时 9.19 正常**。详见 `docs/04`、`docs/05`。
**设备现状**：Vector 2.2 (3080) 运行中、Enabled Modules 0（模块 disabled，scope 行在）；ZN 注入开、memory_type=anonymous；fix_dex2oat_flags 脚本照常；9.19 正常。下一步见 docs/05 §5（优先：小米13 上验 `BydProxModule-v0.1a.apk` 作用域勾 BYD 是否崩）。
**05:47 追加（docs/06）**：旧 LSPosed 1.9.2 也试了 → 一样崩（三代框架全崩 → 非版本问题）。子代理独立分析 + 本地复核：`libDexHelper.so` 含 `android::art::ArtMethod::isHooked` / `g_sdkVer_forhook` / `wrapHook` 等符号 → 壳有 SDK 门控的 ART hook 检测（Android 9 上才触发，解释"只有 3T 崩"）。**建议主线迁小米 13（Android 17 + Vector）；3T 若必须做只能走 ZN 原生模块绕过 isHooked（高成本）。**
**07:20 追加（docs/09，老 Xposed 结果 + ZN 原生补丁进行中）**：
- **EdXposed 也崩**：Riru v26.1.7 只收 API24+ 新协议；降级 Riru v23.9（旧布局 `/data/adb/riru/modules/<id>` + `/system/lib64/libriru_<id>.so`）后 EdXposed 0.5.2.2 正常载入、注入 BYD、空模块 `E2 injected main=true` → 仍 **0x88c 同签名崩**（x14=0xb9）。→ 所有 Xposed 实现（LSPosed 1.9.2/2.2.3、Vector 2.2、EdXposed 0.5.2.2）在 3T 上全灭。Riru/EdXposed 已清理。
- **拿到 libDexHelper 解密镜像**（正常 app /proc/pid/mem dump）：磁盘文本加密（SMC），内存为明文。反汇编定位：kill_fn=0x32cf0（`(w0=category,w1=magic,w2=0xfff)`，cat 0x80=xposed → magic 0xb6a2888d → 0x88c）；core check 0x338a0（≈sub_432774，调用者 0x33868/0x3455c/0x53bbc/0x644fc/0x64538/0x645e0）；isHooked 0x3380c；批检 0x34144 内含 FORTIFY strlen 陷阱 0x341bc。
- **ZN 原生模块 `byd_shell_patch` v0.1**（`components/zn_shell_patch/`；源码 `components/zn_shell_patch/shellpatch.cpp`）：postAppSpecialize 起 watcher（⚠️pre 阶段起线程会弄坏 ZN `setns` → zygote setcontext EPERM → SIGABRT），等 libDexHelper 解密（首字 d107c3ff）后 mprotect 写补丁：0x32cf0→ret、0x3380c/10、0x338a0/a4→mov w0,#0; ret；进程名前缀匹配含 :tools/:pushservice。
- **结果（07:11 开机后）**：主进程 Vector 加载 + `BydProxMod: E2 injected ... main=true` → **存活 ≥90s、ResumedActivity=TabManager**（E2 首次跑通）；:pushservice 存活；但 :tools 多次崩、且主进程概率性崩（补丁后 16–70ms，libDexHelper+0x7b308/0x7b358，壳 ELF/maps 解析函数，x19 count 被写成指针低 32 位）。旧 FORTIFY(0x341c4) 在加 wait-decrypt 后未再见。
- **设备现状**：ZN 启用、Vector 启用（proxmod enabled+scope）、byd_shell_patch 已装；Riru/EdXposed 已删；frida-server 已 kill（二进制在 /data/local/tmp）。残留：EdXposedManager app、/data/adb/edxp、/data/misc/edxp_*。
- **下一步**：稳定化（0x7b308 崩溃：疑自检或时机竞争 → 试延迟/少打/跳过该函数）；稳定后 DO_HOOKS=true 做 E3；备选小米 13。

**14:05 追加（docs/09 §6）**：主进程确能长期存活（07:11 的 pid 4642 活到 13:47 以后、>6.5h，前台 TabManager，带 Vector+BydProxMod），但启动过关率仅 ~20–30%。kill_fn 加日志跳板后看到 `KILL cat=0x80 magic=0xb6a2888d` 被成功拦截，但还有**不走 kill_fn 的处置路径**：① 主线程补丁后 10–60ms 崩在 libDexHelper+0x7b438/0x7b358（规则/路径字符串解析+容器插入，局部 vector 未初始化，fault 0x6fd…）；② worker 线程在拦截后 ~2.4s 跳到非法地址（GOT 槽 0x101d40 被改成 0x3018dc9d40）；③ 偶发补丁前窗口内 0x88c。BydProxModule v0.2（DO_HOOKS=true、主进程 hook Instrumentation + 探测 BLE）5 次尝试全未过关（hook 安装日志可见，~40ms 后崩）→ E3 未执行到。**设备已回干净基线**：Vector、byd_shell_patch 带 `disable`，ZN 启用，BYD 正常启动存活（pid 3938）。模块 v0.2 已装（Vector 内 enabled+scope，但因 Vector 禁用不生效）。

> **新 APP 叫法**：用户 03:19 定——中文暂时就叫「守候端」（新方案的这个），新英文项目名 `byd-ble-proximity-lsp`，APP 正式名字以后再说，不必过度纠结。

**12-25 00:05 追加（docs/10，Android 15 上 E2/E3 一次通过）**：
- 3T 已刷 **LineageOS 22.2-20261130（Android 15 / API 35）**；Magisk 30.7 + Zygisk Next 1.5.3 + LSPosed 2.2.3（system server connected）；无 Vector、无 byd_shell_patch、无 service.d 旧脚本；SELinux Enforcing；9.19.0 vc590 已装（未登录）。
- 重刷坑：Magisk 的 Shell 超级用户开关默认关 → `su: request rejected (2000)`；点亮解锁屏幕 → Magisk App → 超级用户 → 开 `[SharedUID] Shell` 开关 → su 恢复。
- 装 `BydProxModule-v0.2.apk`（pm install -r）→ 改 `/data/adb/lspd/config/modules_config.db` 三表（modules / modules_state enabled=1 / scope BYD）→ checkpoint 覆盖 + 删 wal/shm → **重启**生效。
- **结果（00:00:47，pid 7583）**：`BydProxMod: E2 injected proc=com.byd.aeri.caranywhere pid=7583 main=true lpCl=true` → `E2 hook Instrumentation.callApplicationOnCreate installed` → `E2 app created: MyApplication` → 9 个 BLE 类全部 `E3 class OK` → `E3 probe done`；`:tools` 子进程也注入且 `E3 skip non-main`；主进程 + :tools 存活无 tombstone，界面正常（首页 + DiFlutterDialogActivity 弹窗，未登录）。
- E3 结果：BtKeyService(271) / BydBleChannelManager(53) / BtKeyUtils(76) / BtKeyBleManger(39) / rssi.c(45) / channel.a(30 未打印) 等 9 类；关键可读方法：`androidStartBleScan/androidStopBleScan`、`directConnect/disconnectCurrentLink`、`backgroundDirectConnectWithoutUpdateUI`、`explicitConnectWithUpdateUI`、`imExplicitConnectWithoutUpdateUI`、`BtKeyBleManger.send/sendV2/readRssiPublic/setCustomMtu`、`rssi.c` 的 `computeState/notifyRssiUpdate/notifyStateChanged/calculateEma/getThresholdEnter/getThresholdExit/setRssiThreshold/isMonitoring`。
- 结论：**A9 上四代 Xposed 全灭的壳检测在 A15 不触发**（同一份 9.19 + 同一模块，A9 注入即 0x88c，A15 正常跑）→ SDK 门控确认。
- 下一步：用户登录 → 模块升 v0.3（hook rssi.c + BtKeyService + BtKeyBleManger 观察调用/帧）。详见 docs/10。

**12-25 00:22 追加（docs/11，Android 15 登录后「非安全环境」弹窗 — 已解决）**（⚠️ 00:28 后已改用现成模块 ezme-nodebug，自写脚本撤下，见 docs/11 §7）：
- 现象：登录后主页弹「当前为不安全环境，即将关闭APP，如有疑问请致电热线」。文案在 resources.arsc 命中 `string/bouncy_root_close`（同组还有 bouncy_root_check / bouncy_hook_check_tip / bouncy_integrity_check_tip）→ 梆梆安全（Bangcle）检测 SDK（logcat 有 `bangcle-tag`）。
- 排除：maps/mountinfo 无 magisk/zygisk/lspd 痕迹（ZN just_umount 生效）；Magisk App 包名不可见；DenyList 含 BYD 10 进程（共 20 条两套写法）；ZN 配置同 A9。
- 对照：① 仅 resetprop boot 状态（verifiedbootstate=green / flash.locked=1 / vbmeta.device_state=locked）→ 弹窗仍在；② 再加 build 属性（ro.build.type=user、ro.build.tags=release-keys、ro.debuggable=0、flavor/display.id 与 product/system/system_ext/vendor/vendor_dlkm/odm 的 build.type/tags）→ **弹窗消失、主页正常**。→ 触发点 = LineageOS userdebug/test-keys/debuggable 构建属性。
- 持久化：`/data/adb/service.d/byd_env_spoof.sh`（0755，源 `components/env_spoof/byd_env_spoof.sh`；回滚 rm + 重启）。重启后验证属性 user/release-keys/0/green/1/locked、无弹窗、BydProxMod v0.3 hooks 正常（rssi 17/17, BtSvc 17/18 triggerBtConnect 报 miss, ChanMgr 8/8, BleMgr 6/6）。
- 小米 13 三模块（用户问）：Play Integrity Fork=Google Play Integrity 判定伪造（BYD 不用）；RClone=云盘 rclone 挂载（无关）；TEESimulator=KeyStore/KeyMint attestation 重定向（查 TEE 的强完整性检测才用；本次没动 TEE 弹窗就消失，用不上）。都不是 3T 这个弹窗的解。

## 决策记录
- 2026-12-24：**旧线 `byd-ble-proximity-guard` 冻结**（maintenance-only，最终守候端 b53 已同步到旧仓 `4b93071` 并标冻结；只修 bug 兜底，不再加功能；旧线在 3T 上的桥接/重签包将被替换）。
- 2026-12-24：新线 = **独立守候端 App + LSPosed 模块注入官方原签 9.19 包**（不改包 / 不重签名 / 不用桥接 APK / 不用 9 个 so）；**保留 root**（放弃的是无 root 方案）；3T 先行，小米 13 最后验。
- 用户明确：判定算法自己实现（不实际用官方「蓝牙无感」算法）；官方 BLE 钥匙能力能调则调，不行 / 被省电压制时再放到独立 App 侧自实现。方案要留余地，**不要把话说死**，多留假设。
- 用户还明确：本会话（旧线）之后只做维护；新线的开发在**新会话**继续，以 `NEXT_SESSION_PROMPT.md` 为开场。

## 已确认事实
- 官方 9.19.0 vc590 原包：`minSdk=24`、`targetSdk=35`、`arm64-v8a` → 一加 3T（Android 9 / API 28）**可以装**（APK 路径：`<WORKSPACE>/approach_unlock_20261223/apk/byd_official_9.19.0_vc590.apk`）。
- 3T 当前：Android 9、arm64-v8a、Magisk root（非 KernelSU）；当前装着旧线 mod 改造包（9.16.1 + 桥接 R14）和 guard b53 —— 新线开始时要换装官方原签 9.19，旧线在 3T 退场。
- 旧线守候端 b53 已同步到旧仓：commit `4b93071`（含 `docs/04-仿真审计与b53修复.md`、`prebuilt/BydGuard-v12b53.apk`、README 冻结声明 + 新仓链接）。
- 旧仓：https://github.com/JellyPoi/byd-ble-proximity-guard （已 push）。
- 新仓：https://github.com/JellyPoi/byd-ble-proximity-lsp → ✅ 2026-12-24 03:23 已建并 push（含 docs/02 回填；origin/main 同步）。⚠️ 2026-12-25 已重写全历史（敏感串脱敏/大证据剔除），**此前所有旧提交哈希均已失效**。
- 3T root/LSPosed/隐藏环境：✅ 已由子代理（root-env-3t）完成并验证（2026-12-24 03:17）。**最终方案：Magisk 30.7(30700) 保持不动（App 已随机包名 mvgj.uuz） + Zygisk Next 1.5.3（内置 Zygisk 关、denylist=0） + LSPosed 2.2.3 (7982, API 102, 寄生管理器无独立包) + ZN 隐藏（enforce-denylist just_umount / memory-type anonymous / linker builtin / denylist-policy default）+ /data/adb/service.d/shamiko_props.sh（verifiedbootstate=green/flash.locked=1）**；Shamiko 1.2.5 与 Magisk 30.7 不兼容已禁；DenyList 表 10 条 BYD 进程保持；探针 com.android.egg 测 0 痕迹。备份在 `<TOOLS>/3t_backup/`（data_adb_before.tgz md5 26447675…）；完整报告 `<TOOLS>/3t_root_env_report.md`；已回填 `docs/02`。**尚未装 LSPosed 模块、尚未换原签 9.19。**
- **E1 换包执行记录（2026-12-24 03:48–03:52，用户授权后执行）**：
  - 备份：`<TOOLS>/3t_backup/byd_mod_9.16.1_vc561_base.apk`（373,573,280 B，md5 `ba89cac875e41ec1188316864b3f69b1`；设备原包与本地 build 任何一份都不等长，这是唯一备份）；`<TOOLS>/3t_backup/byd_mod_data_20261224.tgz`（69,339,314 B，md5 `855e2c2a1c95df0ee03e99690326c6a8`；/data/data 下 176 MB 目录的 root tar.gz）。
  - 卸载旧包（9.16.1 vc561，签名 `ee74c870`）→ 安装 `byd_official_9.19.0_vc590.apk`（md5 已核 `a332b78bb58bdf438274ebdbc1795441`）成功。现版：9.19.0 / vc590 / minSdk 24 / targetSdk 35 / uid **10209** / codePath `/data/app/com.byd.aeri.caranywhere-8ta1rCLTLEn9-JQnSYYAIg==` / 签名 `eb087db9` / firstInstallTime 2026-12-24 03:50:44。
  - ⚠️ **坑：卸载包会让 Magisk 自动清掉该包的全部 DenyList 条目**（卸载后 `denylist` 表 = 0 条）。已用 `magisk --denylist add` 逐条补回 10 条（主进程 + `:lite` `:lite1`~`:lite5` `:push` `:pushservice` `:tools`；9.19 清单 `android:process` 核对与 9.16.1 一致），`magisk --denylist ls` 10/10。**以后每次卸/装该包都要复查这一项。**
  - 装完无 BYD 进程自启；crash buffer 无任何 byd/caranywhere 记录（唯一一条是 03:45 的 `com.android.shell BugreportWarningActivity` NPE，LSPosed 管理器拉起残留，与 9.19 无关）。
- **E1 闪退根因与修复（2026-12-24 04:17–04:56，详见 `docs/03`）**：
  - 现象：启动 ~0.4 s 崩，`SIGSEGV code 1 fault addr 0x88c`，壳 worker 线程 `sp=0 lr=0 pc=0x88c`，寄存器逐字节一致；主线程在 `libDexHelper.so+0x3e28c` memcpy 281MB classes.dex；tombstone 内存转储可见 `dex2oat-flags` / `m.dex2oat-flags` 字符串。
  - 对照结论：**凡 lspd 在跑就崩，lspd 不跑就不崩**（与 zygisk 注入、SELinux permissive、denylist、boot prop 伪装无关；杀 lspd 无效）。
  - **根因**：LSPosed 2.2.3 的 lspd 在 Android 9（API<29）开机时 `resetprop` 设 `dalvik.vm.dex2oat-flags=--inline-max-code-units=0`（日志 `LSPosedDex2Oat set dex2oat flags`；源码 Dex2OatService PROP_NAME/PROP_VALUE），爱加密壳读到该属性即自杀。
  - 双向验证：可运行配置里 `resetprop -n dalvik.vm.dex2oat-flags --inline-max-code-units=0` → 崩 0x88c；`resetprop -d` → 正常；完整配置（ZN zygisk ON + LSPosed 启用 + just_umount）同样成立。
  - **修复**：`/data/adb/service.d/fix_dex2oat_flags.sh`（0755）每 5 s 检查并 `/sbin/resetprop -d dalvik.vm.dex2oat-flags`；备份 `<TOOLS>/3t_e1_crash/fix_dex2oat_flags.sh`、`<TOOLS>/3t_backup/fix_dex2oat_flags.sh`。重启后验证：lspd 04:56:35 写属性 → 脚本已删 → 9.19 启动正常（pid 4185 存活前台、maps 0 痕迹）。
  - 代价/待观察：删属性使 LSPosed 不能禁止 dex2oat 内联，个别方法可能 hook 不到（E2/E3 实测再看）。
  - 实验期间临时改过又复原的项：`zygisk_lsposed/disable`、`zygisksu/disable`、`zygisksu/zygisk_disabled`（现为 0=注入开）、`ro.boot.selinux` resetprop、`denylist` 设置 1↔0（**现 denylist=0 Enforce off，表 10 条；zygiskd 配置 2/0/1/1 未变**）、`shamiko_props.sh` 曾改名 `.off`（已改回原名，生效中）。曾卸载/重装过 mod 9.16.1 与 9.19（现装 9.19 官方原签，uid 10211，数据全新）。
- **E2 模块与注入被壳检测（2026-12-24 05:18–05:35，详见 `docs/04`）**：
  - 模块工程：`components/lsp_module/`（`BydProxModule`，legacy Xposed API；`build.sh`：javac+d8+aapt2+zipalign+apksigner；密钥 `<TOOLS>/proxmod_keys/bydprox.p12` alias `bydprox` / 口令不记录（环境变量 `BYDPROX_KEYPASS`；2026-12-25 已轮换），密钥库不进仓库；产出 `components/lsp_module/build/BydProxModule-v0.1.apk`、`v0.1a`（空模块））。
  - 启用方法（无 UI）：改 `/data/adb/lspd/config/modules_config.db`：`modules_state(com.byd.proxmod,0,enabled=1,0)` + `scope(com.byd.proxmod, com.byd.aeri.caranywhere, 0)`；重启生效（`lspctl status` → 1 installed, 1 enabled）。禁用=`enabled=0`。
  - **结果**：模块启用+作用域勾 BYD → 9.19 启动 ~0.5s 崩 `0x88c`（**新寄存器签名**：x1=0xb6a2888d, x3=0xffc303d1fb4b00f9, x4=0x9100005820021fd6, x7=0x1fffff, x13=4, x14=0xc5…；与 dex2oat-flags 那条 x3=0x64 不同）；**空模块 v0.1a（只打一条日志、无 hook 无探测）同样崩、同签名** → 是 LSPosed 注入本身被壳检测，不是模块代码。
  - 证据：启用后 tombstone 只多两块**匿名可执行 ELF 映射**（`r-x` 0x1da000 ≈1.94MB、`r-x` 0xc6000 ≈0.81MB，带 guard/rw 相邻页）；maps 无 lsposed/zygisk 字样；主线程仍 libDexHelper+0x3e28c memcpy；无 BydProxMod 日志落盘。
  - 当前：`com.byd.proxmod` 已装（v0.1a），LSPosed 里**已登记但 disabled**（enabled=0，scope 行保留），重启后 9.19 正常（pid 4348，前台 SeaLaunchActivity）。
  - 登录后启动 Activity 变为 `SeaLaunchActivity`（`SuperLaunchActivity` 不再响应 am start — launcher 解析变化；用 `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER com.byd.aeri.caranywhere` 查得）。
- **E2 续：Vector 2.2 / memory-type 对照（05:36–05:42，详见 `docs/05`）**：
  - 换 Vector 2.2 (3080, `zygisk_vector`，自带 cli：`/data/adb/modules/zygisk_vector/cli status|modules ls/enable/disable|scope ls/add|log|db`，配置库仍是 `/data/adb/lspd/config/modules_config.db`)：`cli modules enable com.byd.proxmod` 后，注入的子进程（`:tools`/`:pushservice`）与重新 fork 的主进程全部 `0x88c` 崩（日志 `BydProxMod: E2 injected proc=com.byd.aeri.caranywhere pid=8403 main=true`）；一次没崩的主进程是启用前预载的 embryo（未注入）→ **崩 ⇔ 进程被注入**；官方 LSPosed 2.2.3 与 Vector 2.2 结果相同。
  - ZN `memory-type default`：注入物变成带路径映射（`/data/adb/modules/zygisk_vector/zygisk/arm64-v8a.so` r-x 0x128000、`/data/adb/modules/zygisksu/lib64/libzygisk.so` r-x 0xc6000），照样崩 → 壳不只看「匿名可执行段」；也说明匿名模式下 0x1da000 段=框架 lib、0xc6000 段=ZN libzygisk.so。
  - 结论：与 Magisk 版本无关（进程内检测）；「隐藏不够彻底」解释不了（名字藏没了一样死）；ZN 本层注入 + 无模块作用域时 9.19 正常（04:56–05:14、05:41 复验）。剩 Android 9 vs 17 实现差异 / 小米13 是否从未给 BYD 勾过作用域 两种可能待验。

## 假设状态（全部未验证 unverified，详见 docs/01）
| # | 假设 | 状态 |
|---|---|---|
| H1 | 官方 9.19 能装 3T | ✅ 已装并**能正常启动运行**（2026-12-24 04:56，9.19.0 vc590，uid 10211；修好 dex2oat-flags 后 pid 存活、前台）；登录/激活未验（用户手动） |
| H0 | 3T root/Zygisk/LSPosed/隐藏环境就绪 | ✅ **已完成**（子代理 03:17）：Magisk 30.7 不动 + Zygisk Next 1.5.3 + LSPosed 2.2.3(7982) + ZN 隐藏(just_umount/anonymous/linker)+prop 伪装；DenyList 10 条 BYD 进程；探针验证 0 痕迹。详见 docs/02 与 <TOOLS>/3t_root_env_report.md |
| H2 | LSPosed 模块可注入原签 9.19 且不被检测 | ⚠️ **部分**：LSPosed 启用 + ZN 注入下 9.19 可启动（依赖 service.d 删 dex2oat-flags 属性）；但**只要有模块对 BYD 生效（LSPosed 注入进进程），壳立即 0x88c 自杀**（空模块也崩；tombstone 见两块匿名可执行 ELF）。未过关 → 见 docs/04 §5 ；**✅ 2026-12-25：刷 Android 15 后已通过（E2 injected + E3 probe done，见 docs/10）** |
| H3 | 官方进程内可调 BLE 能力（连接/RSSI/9001/9002）且不依赖蓝牙无感开关 | 未验证 |
| H4 | 独立守候端 ↔ 模块通信 + 官方进程被杀后自愈 | 未验证 |
| H5 | guard_v3 判定逻辑移植 | 未验证（前身源码可读） |
| H6-H9 | 见 docs/01 | 未验证 |

## 待办（按序）
1. ~~新建远程仓库并 push~~ ✅ 已完成（远程空仓由用户网页创建，`git push -u origin main` 成功；旧提交哈希因 2026-12-25 历史重写已失效）。
2. ~~回填 3T root/LSP/隐藏环境报告 → docs/02~~ ✅ 已回填（03:22）。
3. ~~备份旧线改造包 APK；卸旧 mod 包 → 装官方原签 9.19~~ ✅ 03:50；~~排查启动闪退~~ ✅ 04:56 根因= LSPosed 设 `dalvik.vm.dex2oat-flags`，已加 `service.d/fix_dex2oat_flags.sh` 修复（docs/03）。**待做：用户在手机上打开 9.19 → 登录 → 蓝牙钥匙激活**（E1 收尾）。
4. E2/E3：~~建模块 v0.1 / 启用 / 注入~~ → 注入即被壳检测（docs/04）。**下一步候选**：① 换注入实现（Vector 2.2 / LSPosed 1.9.2）；② LSPosed「为列表中的应用禁用内联钩子」试一下；③ ZN 原生模块路线（ZN 注入未被壳拦）；④ 反 libDexHelper 找检查点；⑤ 提前上小米 13（Vector）验。
5. 逐步验证 H3 → 决定架构：模块当"桥接代理"（通信复用旧线广播 / 或 Binder），守候端逻辑可移植 guard_v3 FSM。

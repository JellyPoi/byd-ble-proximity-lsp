# 比亚迪蓝牙钥匙「靠近解锁 / 离开上锁」— 路线二：官方原签包 + LSPosed 模块（探索中）

> **归档说明（v0.20.0 对外文档轮）**：这是旧版开发向 README 的归档（已脱敏，保留占位符风格与历史状态块，内容已过时）。面向使用者的说明见根 [README.md](../README.md) / [README.en.md](../README.en.md)；开发笔记索引见 [README.md](README.md)。

> **状态：第 1 步实现中（2026-12-26 03:45）：守候端与 LSPosed 模块已合包为单一 APK `com.byd.proxguard` **v0.11**（versionCode 11；G + BydProxMod，`xposed_init`/MODVER=0.11，签名 bydprox.p12；docs/14 v0.8.0）。主机单测 236 PASS；3T 已换装合并版并冒烟 PASS（注入 HELLO modver=0.11/hooks=ready、后台 bindService 无 Activity、SC-42+44/47/49 等价/58①②③ 注入、usage/rt_state 正常，G 保持 enabled 长采）；用户可拿 `<WORKSPACE>\ProxGuard-v0.11.apk`（release）；**小米 13（E7）待用户安装后做六关验证**。详见 `STATE.md` 顶部、`docs/14` v0.8.0、`docs/15` §5.10–5.18。**（UI 轮 v0.8.1 待做：省电适配「忽略电池优化」弹窗 + 手动设置引导页；多方法自动探测仅记提案暂不做；小米 13 电池优化白名单已含本包、standby bucket=5 ACTIVE，但 HyperOS 息屏仍 suspend 扫描待 UI 轮处理） **（2026-12-26 06:00 追加：小米 13/HyperOS 适配事实——息屏 MiuiScanManager 停第三方扫描、WakePathChecker 自启动拦冷 bindService；CDM 已迭代到 v0.20.0：v0.16 将 `onDeviceAppeared` 接入 FSM；v0.17.0 采纳 C=A+B；**06:28 车边全链成功**；v0.18.0 motion 补触发（06:47 实测 motion→UNLOCK 12.78 s、上锁 1 次 9002 成功）；v0.19.0 上锁改版（最多 2 发 9002 + VERIFY_LOCK 复核 + proxguard_alert 未确认通知）；v0.20.0 第一批扩展：指令失败码细分（failReason ok/conflict 66/opt_fail 65/gear_not_off 44/fail，9002 遇 gear/conflict 跳过第 2 发直进复核、9001 opt_fail 重试一次、冲突/挡位未关冷却带原因）、9002 回执车门未关位掩码（doorStates & 0x3F 非 0 仍成功 + 「ProxGuard：已上锁，有车门未关」提醒，-1 不误报）、官方 App onSendBtKeyCmd 观测（APP_CMD 仅记录+usage）与高阶车控互斥（等待 ≤1s）；0.20.0 / vc 2000 / MODVER 0.20.0；单测 351 PASS、3T 注入回归 PASS；小米 13 已装 0.20.0-release（新模块待 BYD 进程重启生效）；`<LOCAL>/ProxGuard-v0.20.0-release.apk`（用户可拿 `<WORKSPACE>/ProxGuard-v0.20.0.apk`）；自启动开后 bindService 仍被 WakePathChecker 拒、root FGS 回退为常态）**
> 性质：非官方个人技术研究；仅在自有车辆/自有设备上测试。

## 与前身方案的区别

本仓库（路线二）与前身仓库 `byd-ble-proximity-guard`（已冻结的旧方案）是两套不同方案：

| | 前身 `byd-ble-proximity-guard`（已冻结） | **本仓库 `byd-ble-proximity-lsp`（探索中）** |
|---|---|---|
| 官方包 | **重打包**官方 9.16.1（vc561）原包（同包名、开发者自签），内嵌 `GuardBridge` 桥接（显式广播接收器 + 前台服务 `BridgeFgService`），需 9 个 native so 底包 | **官方原签 9.19.0 原包（vc590，`com.byd.aeri.caranywhere`）原样使用**：不改包、不重签、不重打包；无桥接 APK、无 9 个 so |
| 官方进程内如何执行命令 | 桥接广播 `com.byd.guard.CMD` → `GuardBridge` 反射调官方 `BtKeyService` | **LSPosed 模块 `BydProxMod` 注入官方进程，hook / 反射调用官方内部 BLE 钥匙类**（`BtKeyService`、`BtKeyBleManger`、`com.byd.ble.rssi.c` 等；类名方法按 9.19 重新核对） |
| 独立守候端 | `com.byd.guard`（guard_v3，最终 b53） | **`com.byd.proxguard` v0.2**（正式实现：单 Activity UI + FSM（`GuardEngine`）+ PI 扫描 / optional FGS 窗 + ArmGate + 签名权限 IPC；见 `docs/15`；探针 v0.1-step5 已被替换） |
| root | 需要（Magisk；守候端用 root `am` 拉起官方 App） | **需要**（Magisk / KernelSU + Zygisk Next + LSPosed；**不是「无 root 桥接方案」**） |
| 隐藏要求 | 需要 root 隐藏 | 需要 root / LSPosed 隐藏（官方 App 的 SecNeo 壳会检测；另需处理其 SDK 的构建属性检测） |

前身仓库（已冻结，维护模式）：<https://github.com/JellyPoi/byd-ble-proximity-guard>（最终冻结版守候端 b53 / 桥接 R14）。

## 目标

在**不改官方包、不重签名、不重打包、不再依赖桥接 APK 与 9 个 native so** 的前提下，用 LSPosed 模块挂在**官方原签 9.19.0 包（vc590，`com.byd.aeri.caranywhere`）**上，配合**一个独立的守候端 App**（负责扫描、RSSI 判定、状态机、阈值、省电/拉起释放官方 App）实现蓝牙靠近解锁与离车上锁。

- 判定算法：**自己实现**（复用/移植前身 guard_v3 的阈值与 FSM 判定逻辑），**不实际使用**官方「蓝牙无感」（blecs 尝鲜功能）的算法；若能顺带调起官方 App 内部 BLE 钥匙能力（连接、读链路 RSSI、发 9001/9002）最好——这是待验证假设，**不假设一定能调通**。
- 官方 App 有 SecNeo 加固壳、不受控时会自己耗电（壳保护线程等）；所以官方 App **不能常驻**，需要由独立守候端按需在**后台**拉起/唤醒：**不得把官方 App 拉到前台**（v0.7.6 红线：G 用 `bindService` 绑定 BYD 导出服务 `BleICCEService` 拉起/唤醒，失败才回退 `am start-foreground-service`，均不启动 Activity、不影响用户当前前台 App）；**守候端不 force-stop 官方 App**（v0.7.5 红线：释放只发 `RSSI_STOP` → 250 ms `DISCONNECT` + `unbind`，App 后台/冻结/回收交系统省电策略）。守候端启用期间起常驻 connectedDevice FGS（`GuardKeepService`）以保证 ArmGate 步数计在后台/息屏有 `sensor access`；如果官方能力在被省电压制时不可用/调不到，则该功能降级或放到独立 App 侧自行实现。
- 必须 root（Magisk 或 KernelSU + Zygisk Next + LSPosed）。**放弃的是「无 root 方案」，不是 root。** 还必须做好 root/LSPosed 隐藏（官方 App 检测到 root/注入会崩溃或提示风险）。

## 设备与当前进展（2026-12-26 03:45）

- 先行测试机 **一加 3T**：已刷 **LineageOS 22.2（Android 15 / API 35，`ro.build.type=userdebug`）**；Magisk 30.7 + Zygisk Next 1.5.3 + LSPosed 2.2.3。官方原签 **9.19.0 vc590 已安装并登录**（海豹 06 DM-i）。
  - 在 Android 9 上试过并失败：LSPosed 1.9.2 / 2.2.3、Vector 2.2、EdXposed 0.5.2.2 注入官方 9.19 全部被壳的 Xposed 检测杀掉（`0x88c`）；自写 ZN 原生补丁 `byd_shell_patch` 过关率仅 20–30%（docs/09）。
  - 换 Android 15 后，同一份 9.19 + 同一份模块注入**不触发**壳检测（E2 注入、E3 探到 9 个 BLE 类，docs/10）。
  - 「非安全环境」弹窗（梆梆 SDK root 检测）：触发点是 LineageOS 的 `userdebug`/`test-keys` 构建属性，用现成 Magisk 模块 **`ezme-nodebug`（Hide UserDebug, Test-Keys and LineageOS）** 解决（docs/11）。
  - **BydProxMod v0.10**（docs/15）：signature 权限 `com.byd.proxmod.permission.CMD` 保护的 CMD 通道（nonce/seq）+ 事件集 HELLO/HB/AUTH_OK/CONN/CONN_FAIL/SCAN_FAIL/RSSI/LOCK/CMD_RESULT/ERR + 锁态回调变化推送 + `LOCKSTATE` 查询（跳过全 0 占位帧）+ AUTH_OK 自动查车况；v0.9.1 CMD 接收器独立线程（冷启 PING→rx 100 ms）；v0.9.2 先注册接收器并立即 `HELLO(init)`（hooks 移出冷启关键路径，`am start→HELLO(init)` 9.0–19.5 s）；**v0.10 新增 `READY`/`CHAN_READY`/`CONN_REQ` 事件、`CONNECT` 幂等（已 success → 合成 `AUTH_OK`）、官方 App `requestConnect` 10 s 内跳过（串行化）**。**车边 H3 / 锁态实测已通过**（docs/13 §13–18：connect→auth→rssi→9001/9002、lock 1=UNLOCK 2=LOCKED）。
  - **第 0 步「息屏三关」在 3T / LineageOS 22.2 齐活**（docs/13 §17）：**T-D1 PASS**（PendingIntent + service-UUID filter 扫描：Dozing/INACTIVE 63 条/10 min；真深睡 `mState=IDLE`（force-idle）66 条/10 min，latMs 中位 20 ms，dumpsys Suspend 增量 0；空 filter 才会被挂起——初测 FAIL 是假阴性）；**T-H3-2 PASS**（息屏下 `newDirectConnect(mac,true,rssi)` 直连→auth 成功；T-D4 隐式扫描连接 FAIL）；**T-D2 PASS**（连接态息屏 10 min，RSSI 591 样本）。
  - **`docs/14` v0.7.6**：用词「人已离开」、认车 service UUID 必须 + autoMac manufacturer data、全锚点化阈值（只暴露 `UNLOCK_FIRE`/`LOCK_FIRE`）、离群门 A 案（v0.7.1）、实测解锁预算（v0.7.2）、PULL 确认门方案 A（v0.7.3）、§4.6 门边优先（v0.7.4 强信号打断对 PI 与 LINK 同等生效；unlock-fail 冷却限频）、§8.1 锁态联动（`manual_lock` 四条件）、§4.7 使用记录（5 s 快照 / 按天滚动）、v0.7.5 不杀 App 红线 / 事件驱动 CONNECT / §4.6.1 30 s 冷却说明、**v0.7.6 不得把官方 App 拉到前台（后台 `bindService` 拉起/唤醒，无 Activity）+ 常驻 FGS 修 ArmGate 后台无传感器 + §6.2 方案对比实测 + SC-53/SC-54**、**v0.7.7 壳线程 CPU 根因 / 绑定看门狗 / LAUNCHED 会话丢失恢复与释放 + SC-55..SC-57**、**v0.7.8 鉴权态释放统一覆盖 ARMED/NEAR/LAUNCHED + SC-58（代码 + 单测；真机复测待做）**、SC-31..SC-58。
  - **`docs/15`**：第 1 步实现记录（G v0.2 类结构 20 类 / FSM 对照 / 模块 v0.9–v0.10 事件与权限 / 主机单测 236 PASS / 3T 实测记录（含 §5.10 20:53 真实场景、§5.11 21:12 失败原因、§5.12 v0.7.4 回归、§5.13 v0.7.5 回归、§5.14 v0.7.6 后台绑定 + 常驻 FGS 回归、§5.15 v0.7.7 真车回归、§5.16 v0.7.8 装机 + SC-58 真机注入回归 PASS + SC-55 模拟 PASS + 无线 adb/captive portal/NUD 核查 + 还原命令、§5.17 v0.7.9 02:11 解锁灵敏度记录（含原始日志）+ rt_state 持久化修复/验证、§5.18 v0.8.0 合包 v0.11 + 3T 冒烟 + 小米 13 装机要点、§5.19 HyperOS 适配事实 + CDM 实验 v0.12、§5.20 v0.13 CDM 自管关联修复 + 脱敏与防泄漏闸门、§5.21 v0.14 device profile WATCH、§5.22 v0.15 observe 权限 + `CDM onDeviceAppeared` 首次出现、§5.23 v0.16 CDM→直连触发 + 3T 回归 + 小米 13 实测与误触发循环、§5.24 v0.17.0 CDM 误触发缓解 C=A+B + scan recovery + 三段版本号 + 3T 注入回归、§5.25 车边 CDM 全链验收成功、§5.26 v0.18.0 motion 补触发 + 上锁重试理顺、§5.27 06:47 v0.18.0 车边实测、§5.28 v0.19.0 上锁改版（2 发 9002 + 复核 + 通知）、§5.29 v0.20.0 只读盘点 + 失败码细分 + 车门未关位掩码 + APP_CMD/高阶互斥）与未完成项）。
- 最终验证机 **小米 13**（Android 17 / KernelSU）——全部在 3T 跑通后才上，现在不碰。
- 官方原包：`approach_unlock_20261223/apk/byd_official_9.19.0_vc590.apk`（minSdk=24 / target 35 / arm64-v8a）。

### 假设状态（详见 docs/01 原始假设、docs/12 §5）
- **H1** ✅ 官方原签 9.19 在 3T 能装、能启动、已登录（A9 与 A15 均装过；登录在 A15 完成）。
- **H2** ✅（A15）/ ❌（A9）：A15 + LSPosed 2.2.3 + ZN 1.5.3 下模块注入成功且不被壳杀；A9 上注入即 `0x88c` 崩。
- **H3** ✅（3T）：连接→鉴权→RSSI→9001/9002 成功响应、车况四门解锁/上锁全部实测通过；息屏三关（T-D1/T-H3-2/T-D2，含真深睡 T-D1-IDLE）通过。
- **H4–H9** ⏳ 未验证。

## 目录
```
README.md                       本文件
LICENSE                         GPL-3.0
STATE.md                        当前状态（顶部「★ 当前状态」块）、决策、假设
NEXT_SESSION_PROMPT.md          新会话开场提示词（2026-12-24 原稿；最新状态以 STATE.md / docs/12 为准）
docs/01-探索计划与假设.md       目标、架构草图、H1-H9 假设与验证实验
docs/02-3T-root-LSP-环境.md     3T 的 root/LSPosed/隐藏环境记录
docs/03..09                     闪退根因（dex2oat-flags）/ E2 壳检测 / Vector 对照 / 版本穷举 / ROM 调研 / 老 Xposed / ZN 原生补丁
docs/10-3T刷Android15-E2E3通过.md     刷 Android 15 后 E2/E3 通过（BLE 类方法清单）
docs/11-Android15-非安全环境弹窗与属性伪装.md   bouncy SDK 检测定位；最终用 ezme-nodebug 模块
docs/12-20261225-收尾汇总与交接.md    12-25 00:32 收尾汇总（时间线 / 设备状态 / 改动台账 / 下一步）
docs/13-Android15-H3实验模块v0.4.md  9.19 源码结论 + 命令通道/实验 + H3 跑通记录 + 第 0 步三关（§13–17，含 T-D1-IDLE）；文件名沿用，内容持续追加
docs/14-守候端设计规格.md       ★ 守候端设计规格（Draft v0.8.9：锚点化阈值 / 门边优先（PI+LINK） / 锁态联动 / 「人已离开」语义 / PULL 确认门 / 使用记录 / 不杀 App 红线 / 事件驱动 CONNECT / 后台拉起不前台 + 常驻 FGS / 鉴权态统一释放 / rt_state 持久化 / 合包单 APK / HyperOS 适配 + CDM v0.12–v0.20.0）
docs/15-第1步守候端G与模块v0.9实现.md  ★ 第 1 步实现记录（合包 G [G+BydProxMod] + 模块 v0.9.x–v0.10 历史 + 单测 236 + 3T 实测（含 §5.10–5.18）+ 小米 13/HyperOS 与 CDM（§5.19–5.22）+ 未完成项）
docs/99-前身资料索引.md         冻结前身的资产路径索引
docs/evidence/                  小体量结论证据（T-D1-IDLE 摘要/日志，已脱敏）；大证据与截图在 <LOCAL>/（不入库），清单见其 README
components/lsp_module/          BydProxMod 模块源码（v0.11 已并入合包 app；独立 build.sh/旧 v0.10 APK 仅留档，3T/小米13 统一用合包 APK）
components/guard_app/           ★ 合包 v0.20.0（com.byd.proxguard：守候端 G src/ 22 类含 CdmRules/LockAlert + LSPosed 模块 `../lsp_module`；manifest 含 xposed 声明、CMD 权限与 CDM 声明；build.sh 合并构建；test/ 主机单测 351 PASS；`GUARD_DEBUG=1` 为调试构建）
components/zn_shell_patch/      [A9 时期] Zygisk Next 原生补丁 byd_shell_patch（A15 不再需要，留档）
components/env_spoof/           撤下的属性伪装脚本留档 + ezme-nodebug 模块包（现用）
<LOCAL>/                         （gitignore，不入库）本地私有证据/截图/原始日志/临时产物
```

贡献、开发环境与仓库卫生约定见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 许可证与免责
Copyright (C) 2026 JellyPoi. 本项目采用 **GPL-3.0**（见 `LICENSE`）。
非比亚迪官方项目，与比亚迪无关联；仅在自有车辆上自行评估风险并承担后果；不提供绕过授权或攻击他人车辆的用途。
同前身一样，不随仓库分发官方 APK、官方反编译产物、任何 native so、签名密钥或车辆/位置隐私数据；车辆 MAC 等如需在源码出现请脱敏为占位符。

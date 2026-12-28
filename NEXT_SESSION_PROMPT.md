> **dev-only**：AI 协作开发交接/开场提示词文件，面向使用者的说明见根目录 README.md / README.en.md，可忽略本文件。

> ⚠️ **时效说明（2026-12-29 02:00 再更新）**：本文件是 2026-12-24 凌晨写的开场提示词原稿，正文中的设备/版本描述已过时（3T 已刷 LineageOS 22.2/A15；现为单一合包 APK `com.byd.proxguard`，GitHub 已发布 **v0.21.5**（2026-12-29 发布；2026-12-28 03:35 / 22:13–00:05 小米 13 实车通过：自动解锁+离开上锁、IN_USE/离开上锁；versionCode 2105 / MODVER 0.21.5；官方 RSSI 监控假死自愈：模块 stop+start watchdog + guard RSSI_START kick，docs/14 v0.9.10 DD1–DD7 / docs/15 §5.30 十九；0.21.5 新逻辑未在实车触发，仅单测+审阅覆盖）；上一版 v0.21.4（2026-12-27 18:34 实车通过；versionCode 2104）；功能基线：事实账本 FK + B（weak 只留绝对线 + 车速门禁）+ 上锁类警报高优先级渠道 proxguard_alert_v2 + 首屏未确认上锁留痕；小米 13 已装 0.21.5-release，3T 已装 0.21.5-dbg；已知问题 B-002（旧 bug：「已上锁，车辆仍在上电」提醒被 lock=1 prev=1 回调瞬间清掉，0.21.6 修，见 `<LOCAL>/待办_后续版本.md`）；未覆盖项：RSSI 假死实车复现、高优先级横幅/首屏留痕实车未触发、关 root 的 no-root tail、UI 走查 8 条、CarCondition/官方锁来源/耗电 A/B、模块上报 speedKmh）。**最新状态与下一步以 `STATE.md` 顶部「★ 当前状态」块、`docs/14` 修订表、`docs/15` §5.10–§5.18 为准**；本文件只看流程分工与历史背景即可。

# 新会话开场提示词（复制粘贴到新会话即可）

```
接着做比亚迪蓝牙钥匙「靠近解锁 / 离开上锁」第二条路线的新项目 byd-ble-proximity-lsp（探索阶段）。

先按顺序读这些文件（都在本机，路径：<REPO>/）：
1. README.md、STATE.md
2. docs/01-探索计划与假设.md、docs/02-3T-root-LSP-环境.md、docs/99-前身资料索引.md
3. 3T 的 root/LSPosed/隐藏环境报告：<TOOLS>/3t_root_env_report.md
4. 需要前身细节时再查：<WORKSPACE>/rea-workspace/evidence/pm/work/ble_batt/runs/HANDOFF-20261224.md 与同目录 AUDIT-AND-SIM-b52-to-b53-20261224.html、前身仓库 https://github.com/JellyPoi/byd-ble-proximity-guard

## 背景（已定）
- 旧线（守候端 guard_v3 b53 + 重打包官方 9.16.1 包内嵌桥接 R14 + 9 个 so）已冻结，只做维护；旧仓已同步 b53（commit 4b93071）并标冻结。
- 新线（本仓库）：不改官方包、不重签名、不用桥接 APK/9个so；用「独立守候端 App（自己的 BLE 扫描/判定 FSM/省电控制，逻辑可从 guard_v3 移植）+ LSPosed 模块注入官方原签 9.19.0 包（com.byd.aeri.caranywhere, vc590）」实现靠近解锁/离车上锁。
- 必须 root（放弃的是无 root 方案，不是 root）；必须做 root/LSPosed 隐藏（官方 App SecNeo 壳检测到 LSP/root 会闪退/风险提示）。
- 判定算法自己实现，不实际使用官方「蓝牙无感」（blecs）算法；官方 App 内部的 BLE 钥匙能力如能调用最好（待验证假设，不保证），如被省电压制/调不到，则把该功能放到独立守候端侧自实现或降级。方案处于探索阶段，多留假设，不要下死结论。
- 测试机：一加 3T（adb 序列号 <ADB_SERIAL>，Android 9 / API 28 / arm64-v8a / Magisk root）先行；3T 上会把旧 mod 改造包换成官方原签 9.19（minSdk 24，可装）；小米 13（Android 17 / KernelSU）只在最后阶段验证，现在不碰。不要碰其他 adb 设备（如 <OTHER_ADB_DEVICE>）。

## 硬约束/环境
- 设备只动 3T：adb 用 <TOOLS>/android-sdk/platform-tools/adb.exe，命令一律 -s <ADB_SERIAL>；G Bash 首行 . <HOME>/.workbuddy/bash-pathfix.sh 2>/dev/null；adb push/pull 要 MSYS_NO_PATHCONV=1 且本地路写 <盘>:/...；终端工具标准输出不回显时写文件再读；不要用 monkey 拉守候端，用 am start-foreground-service / root am；不改系统设置/配置/数据库，不做电池优化测试，不把官方车控 App 拉到前台，阈值以 guard_v3 `Thresholds.java` 为准：锚点 UNLOCK_FIRE=-75 / LOCK_FIRE=-85（派生 UNLOCK_PREP=-85、UNLOCK_DROP=-92、LOCK_PREP=-78、PULL_ABS=-92），用户可调锚点，不靠改阈值掩盖逻辑问题。
- 改代码前先备份 .bak（本项目无 git 或 git 必先 commit）；进度写 STATE.md + memory 日报；对用户说人话、先结论后理由、按「预期应该→实际是什么→是否符合预期」给证据（代码行/trace/截图）；文档自称用「本项目/本人」不说「我们」不称自己「作者」。
- GitHub 操作走标准 git 通道（git push 走 GCM，可能弹窗让用户点一次；不要用脚本从凭据助手取 token 调 API，会被本机安全防护拦截）；新仓 https://github.com/JellyPoi/byd-ble-proximity-lsp 的远程仓库由用户在网页新建（若还没建，先做本地）。

## 你现在该做的第一步
1. 只读核对状态：读上述文件、核对 3T 现状（getprop、boot_completed、Magisk/LSPosed 状态、手机上 com.byd.aeri.caranywhere 的版本是不是已经是原签 9.19 —— 若还没换包，向用户确认由你来卸旧 mod 包装官方 9.19 原签包并提醒会丢登录态/旧线桥接到此在 3T 结束）。
2. 按 docs/01 的实验顺序推进：E1 原签 9.19 能正常启动/登录/激活蓝牙钥匙 → E2 LSPosed 模块 v0.1 注入成功（最小日志）并确认 SecNeo 没因 LSP/root 检测闪退 → E3 探测官方 9.19 的 BLE 类/方法（参考前身 bridge2 GuardBridge.java 的反射点，用 approach_unlock_20261223/decomp/jadx_parts 对照 9.19 反编译）→ 试 9001/9002、读 RSSI、连接。每一步把验证结论写回 STATE.md（假设 H1-H9 逐条标记 verified/failed）。
3. 如果仓库还没 push 成功，先按用户指引完成新仓推送。
```

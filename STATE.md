# STATE — byd-ble-proximity-lsp（路线二，探索中）

> 更新时间：2026-12-24 03:22

## 当前阶段
**P0 3T 环境已就绪（2026-12-24 03:17）**，下一步 E1：换装官方原签 9.19 并验证启动/登录；E2 模块 v0.1。实现尚未开始；旧线冻结。

> **新 APP 叫法**：用户 03:19 定——中文暂时就叫「守候端」（新方案的这个），新英文项目名 `byd-ble-proximity-lsp`，APP 正式名字以后再说，不必过度纠结。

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
- 新仓：https://github.com/JellyPoi/byd-ble-proximity-lsp → **远程仓库需由用户在 GitHub 网页新建**（本机安全策略拦截了用凭据助手取 token 调 API 建仓；建好后 `git push -u origin main` 走标准 git 凭据通道）。
- 3T root/LSPosed/隐藏环境：✅ 已由子代理（root-env-3t）完成并验证（2026-12-24 03:17）。**最终方案：Magisk 30.7(30700) 保持不动（App 已随机包名 mvgj.uuz） + Zygisk Next 1.5.3（内置 Zygisk 关、denylist=0） + LSPosed 2.2.3 (7982, API 102, 寄生管理器无独立包) + ZN 隐藏（enforce-denylist just_umount / memory-type anonymous / linker builtin / denylist-policy default）+ /data/adb/service.d/shamiko_props.sh（verifiedbootstate=green/flash.locked=1）**；Shamiko 1.2.5 与 Magisk 30.7 不兼容已禁；DenyList 表 10 条 BYD 进程保持；探针 com.android.egg 测 0 痕迹。备份在 `<TOOLS>/3t_backup/`（data_adb_before.tgz md5 26447675…）；完整报告 `<TOOLS>/3t_root_env_report.md`；已回填 `docs/02`。**尚未装 LSPosed 模块、尚未换原签 9.19。**

## 假设状态（全部未验证 unverified，详见 docs/01）
| # | 假设 | 状态 |
|---|---|---|
| H1 | 官方 9.19 能装 3T | 静态已确认 minSdk 24 ✅；登录/激活运行未验 |
| H0 | 3T root/Zygisk/LSPosed/隐藏环境就绪 | ✅ **已完成**（子代理 03:17）：Magisk 30.7 不动 + Zygisk Next 1.5.3 + LSPosed 2.2.3(7982) + ZN 隐藏(just_umount/anonymous/linker)+prop 伪装；DenyList 10 条 BYD 进程；探针验证 0 痕迹。详见 docs/02 与 <TOOLS>/3t_root_env_report.md |
| H2 | LSPosed 模块可注入原签 9.19 且不被检测 | 环境就绪；未验证（待装 9.19 原签 + 模块） |
| H3 | 官方进程内可调 BLE 能力（连接/RSSI/9001/9002）且不依赖蓝牙无感开关 | 未验证 |
| H4 | 独立守候端 ↔ 模块通信 + 官方进程被杀后自愈 | 未验证 |
| H5 | guard_v3 判定逻辑移植 | 未验证（前身源码可读） |
| H6-H9 | 见 docs/01 | 未验证 |

## 待办（按序）
1. （用户）在 GitHub 网页新建空仓库 `byd-ble-proximity-lsp`（Public，不初始化 README/LICENSE） → 然后把本目录 push 上去（本地已有 git 仓库与初始 commit `d31512c`）。
2. ~~回填 3T root/LSP/隐藏环境报告 → docs/02~~ ✅ 已回填（03:22）。
3. 3T：备份旧线改造包 APK；卸旧 mod 包 → 装官方原签 9.19；验证能启动（不闪退/无风险提示）、登录、蓝牙钥匙激活。**9.19 装好后记得把它的实际进程补进 DenyList（原 10 条是按 9.16.1 的进程名配的）。** 若 SecNeo 检测崩，抓 logcat/lspd 日志排查。
4. LSPosed 模块 v0.1 注入官方 9.19：确认注入、打印 hooks、验证是否可反射调用官方 `BtKeyService` 相关 BLE 能力（E2/E3）。
5. 逐步验证 H3 → 决定架构：模块当"桥接代理"（通信复用旧线广播 / 或 Binder），守候端逻辑可移植 guard_v3 FSM。

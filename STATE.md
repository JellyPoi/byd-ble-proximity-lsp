# STATE — byd-ble-proximity-lsp（路线二，探索中）

> 更新时间：2026-12-24 03:10

## 当前阶段
**P0 环境准备 + P1 最小验证（刚起步）** —— 实现尚未开始；旧线冻结，新线进入探索验证。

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
- 3T root/LSPosed/隐藏环境：已开子代理（root-env-3t）做实机盘点与安装；报告路径 `<TOOLS>/3t_root_env_report.md`（**待回填/待子代理完成后更新 docs/02**）。

## 假设状态（全部未验证 unverified，详见 docs/01）
| # | 假设 | 状态 |
|---|---|---|
| H1 | 官方 9.19 能装 3T | 静态已确认 minSdk 24 ✅；登录/激活运行未验 |
| H2 | LSPosed 模块可注入原签 9.19 且不被检测 | 未验证（3T 隐藏环境正在搞） |
| H3 | 官方进程内可调 BLE 能力（连接/RSSI/9001/9002）且不依赖蓝牙无感开关 | 未验证 |
| H4 | 独立守候端 ↔ 模块通信 + 官方进程被杀后自愈 | 未验证 |
| H5 | guard_v3 判定逻辑移植 | 未验证（前身源码可读） |
| H6-H9 | 见 docs/01 | 未验证 |

## 待办（按序）
1. （用户）在 GitHub 网页新建空仓库 `byd-ble-proximity-lsp`（Public，不初始化 README/LICENSE） → 然后把本目录 push 上去（本地已有 git 仓库与初始 commit `d31512c`）。
2. 回填 3T root/LSP/隐藏环境报告 `<TOOLS>/3t_root_env_report.md` → `docs/02`。
3. 3T：备份旧线改造包 APK；卸旧 mod 包 → 装官方原签 9.19；验证能登录/激活蓝牙钥匙/正常启动（如果 SecNeo 检测崩溃或登录风控，先按 docs/02 的隐藏步骤排查）。
4. LSPosed 模块 v0.1 注入官方 9.19：确认注入、打印 hooks、验证是否可反射调用官方 `BtKeyService` 相关 BLE 能力（E2/E3）。
5. 逐步验证 H3 → 决定架构：模块当"桥接代理"（通信复用旧线广播 / 或 Binder），守候端逻辑可移植 guard_v3 FSM。

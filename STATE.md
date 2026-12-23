# STATE — byd-ble-proximity-lsp（路线二，探索中）

> 更新时间：2026-12-24 03:53

## 当前阶段
**E1 换包已完成（2026-12-24 03:50）**：旧 mod 包（9.16.1 vc561）已备份后卸载，官方原签 9.19.0 vc590 已安装（只读确认 versionName=9.19.0 / vc590 / uid 10209）。**待用户在手机上点开 9.19 完成登录 + 蓝牙钥匙激活**（用户 03:48 选「自己在手机上点开」，本项目不 am start 拉前台）。E2 模块 v0.1 尚未开始；旧线冻结。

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
- 新仓：https://github.com/JellyPoi/byd-ble-proximity-lsp → ✅ 2026-12-24 03:23 已建并 push（`main` HEAD `7d20362`，含 docs/02 回填；origin/main 同步）。
- 3T root/LSPosed/隐藏环境：✅ 已由子代理（root-env-3t）完成并验证（2026-12-24 03:17）。**最终方案：Magisk 30.7(30700) 保持不动（App 已随机包名 mvgj.uuz） + Zygisk Next 1.5.3（内置 Zygisk 关、denylist=0） + LSPosed 2.2.3 (7982, API 102, 寄生管理器无独立包) + ZN 隐藏（enforce-denylist just_umount / memory-type anonymous / linker builtin / denylist-policy default）+ /data/adb/service.d/shamiko_props.sh（verifiedbootstate=green/flash.locked=1）**；Shamiko 1.2.5 与 Magisk 30.7 不兼容已禁；DenyList 表 10 条 BYD 进程保持；探针 com.android.egg 测 0 痕迹。备份在 `<TOOLS>/3t_backup/`（data_adb_before.tgz md5 26447675…）；完整报告 `<TOOLS>/3t_root_env_report.md`；已回填 `docs/02`。**尚未装 LSPosed 模块、尚未换原签 9.19。**
- **E1 换包执行记录（2026-12-24 03:48–03:52，用户授权后执行）**：
  - 备份：`<TOOLS>/3t_backup/byd_mod_9.16.1_vc561_base.apk`（373,573,280 B，md5 `ba89cac875e41ec1188316864b3f69b1`；设备原包与本地 build 任何一份都不等长，这是唯一备份）；`<TOOLS>/3t_backup/byd_mod_data_20261224.tgz`（69,339,314 B，md5 `855e2c2a1c95df0ee03e99690326c6a8`；/data/data 下 176 MB 目录的 root tar.gz）。
  - 卸载旧包（9.16.1 vc561，签名 `ee74c870`）→ 安装 `byd_official_9.19.0_vc590.apk`（md5 已核 `a332b78bb58bdf438274ebdbc1795441`）成功。现版：9.19.0 / vc590 / minSdk 24 / targetSdk 35 / uid **10209** / codePath `/data/app/com.byd.aeri.caranywhere-8ta1rCLTLEn9-JQnSYYAIg==` / 签名 `eb087db9` / firstInstallTime 2026-12-24 03:50:44。
  - ⚠️ **坑：卸载包会让 Magisk 自动清掉该包的全部 DenyList 条目**（卸载后 `denylist` 表 = 0 条）。已用 `magisk --denylist add` 逐条补回 10 条（主进程 + `:lite` `:lite1`~`:lite5` `:push` `:pushservice` `:tools`；9.19 清单 `android:process` 核对与 9.16.1 一致），`magisk --denylist ls` 10/10。**以后每次卸/装该包都要复查这一项。**
  - 装完无 BYD 进程自启；crash buffer 无任何 byd/caranywhere 记录（唯一一条是 03:45 的 `com.android.shell BugreportWarningActivity` NPE，LSPosed 管理器拉起残留，与 9.19 无关）。

## 假设状态（全部未验证 unverified，详见 docs/01）
| # | 假设 | 状态 |
|---|---|---|
| H1 | 官方 9.19 能装 3T | ✅ 已装（2026-12-24 03:50，9.19.0 vc590，uid 10209，来源包 md5 一致）；启动/登录/激活未验（用户手动） |
| H0 | 3T root/Zygisk/LSPosed/隐藏环境就绪 | ✅ **已完成**（子代理 03:17）：Magisk 30.7 不动 + Zygisk Next 1.5.3 + LSPosed 2.2.3(7982) + ZN 隐藏(just_umount/anonymous/linker)+prop 伪装；DenyList 10 条 BYD 进程；探针验证 0 痕迹。详见 docs/02 与 <TOOLS>/3t_root_env_report.md |
| H2 | LSPosed 模块可注入原签 9.19 且不被检测 | 环境就绪；未验证（待装 9.19 原签 + 模块） |
| H3 | 官方进程内可调 BLE 能力（连接/RSSI/9001/9002）且不依赖蓝牙无感开关 | 未验证 |
| H4 | 独立守候端 ↔ 模块通信 + 官方进程被杀后自愈 | 未验证 |
| H5 | guard_v3 判定逻辑移植 | 未验证（前身源码可读） |
| H6-H9 | 见 docs/01 | 未验证 |

## 待办（按序）
1. ~~新建远程仓库并 push~~ ✅ 已完成（远程空仓由用户网页创建，`git push -u origin main` 成功 → HEAD `7d20362`）。
2. ~~回填 3T root/LSP/隐藏环境报告 → docs/02~~ ✅ 已回填（03:22）。
3. ~~备份旧线改造包 APK；卸旧 mod 包 → 装官方原签 9.19~~ ✅ 2026-12-24 03:50（备份 + 换包 + DenyList 10 条补回，见上）。**待做：用户在手机上点开 9.19 → 验证不闪退/无风险提示 → 登录 → 蓝牙钥匙激活**；若 SecNeo 检测崩，抓 logcat/lspd 日志排查。
4. LSPosed 模块 v0.1 注入官方 9.19：确认注入、打印 hooks、验证是否可反射调用官方 `BtKeyService` 相关 BLE 能力（E2/E3）。
5. 逐步验证 H3 → 决定架构：模块当"桥接代理"（通信复用旧线广播 / 或 Binder），守候端逻辑可移植 guard_v3 FSM。

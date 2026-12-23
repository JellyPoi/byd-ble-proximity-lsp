# 08 · 老 Xposed 尝试（EdXposed/Riru 撞 Magisk 30.7）+ ROM 备选清单（2026-12-24 06:11–06:20）

## 1. 「更老的 Xposed」调研与尝试
- **经典 Xposed（rovo89）**：官方最高 Android 8.1（SDK 27），Android 9（SDK 28）没有正式版 → 不适合 3T。
- **EdXposed（Riru 系，YAHFA/SandHook 二选一）**：支持 Android 8.0~11（含 9），是 Android 9 上「老一代 Xposed」的标准选择；自称不改 libart/app_process。
  - 下载并尝试：Riru v26.1.7（`riru-v26.1.7.r530…zip`）、EdXposed v0.5.2.2_4683（`EdXposed-v0.5.2.2_4683-master-release.zip`）、EdXposed Manager 4.6.2（apk），存 `<TOOLS>/edxposed/`。
  - 步骤：禁 ZN 与 Vector（Riru 与 Zygisk 冲突）→ `magisk --install-module riru.zip`（成功）→ 重启 → 装 edxposed.zip。
  - **结果：Riru 在 Magisk 30.7 上起不来**：`dlopen /sbin/.magisk/modules/riru-core/lib/libriru.so: not found`，`RiruDaemon: Riru is not loaded. Restarting zygote does not help`。原因：Riru 期望旧 Magisk 的 `/sbin/.magisk/modules` 镜像路径，Magisk 30.x（Rust 重写）没有这个布局（`/sbin/.magisk` 有但无 modules 目录）。→ EdXposed 安装脚本也因「未检测到 Riru」拒装。
  - 可尝试的绕法（未做）：在 `/data/adb/post-fs-data.d/` 放脚本，开机早期建 `ln -s /data/adb/modules /sbin/.magisk/modules`（tmpfs，每次开机要建）；不确定 Riru 是否还有别的旧 Magisk 假设。或把 Magisk 降到 26.x/27.x（要重新 patch boot，风险大）。
  - 目前 3T 已切到 Riru 尝试态：ZN/Vector 均 disable、riru-core 已装但没生效；**要恢复原状态**：`magisk --remove-modules`? 不 —— 手动：删 `/data/adb/modules/riru-core`（+modules_update），删 ZN/Vector 的 `disable`，重启。
- 结论：老 Xposed 在 3T 上不是「开箱可试」——被 Magisk 30.7 卡住；即便 Riru 跑起来，EdXposed 的 YAHFA/SandHook 同样要改 ArtMethod entry/内联，能否躲过 `isHooked` 未知。

## 2. ROM 备选（综合两次调研，2026-12-24）
| ROM | Android | 最新构建 | 状态 | 备注 |
|---|---|---|---|---|
| **LineageOS 22.2 非官方（dk5av）** | **15** | 2026-11-30 | 活跃（XDA 帖 4810786） | 功能大多 OK；已知 bug 热点；作者在做 LOS24 (A17)；建议用 Lineage recovery，别用 TWRP；有人用 TWRP 刷 Magisk 成功 |
| LineageOS for microG 18.1 | 11 | 2026-09-30（仍月更） | 活跃（官方 microG 构建） | 最「稳」的 Android 11 选择 |
| LineageOS 18.1 官方 | 11 | 2022 后停更 | 停更 | 历史官方版 |
| crDroid 7.19 | 11 | 2022-06-18 | EOL | |
| PixelExperience 11 | 11 | 2021-09-21 | 停止维护 | |
| Project Sakura 5.2 | 11 | 2022-02 | 停更 | |
| /e/OS 2.0-r | 11 | 2024-05 | 遗留 | |
| Kali NetHunter | 10 | 2026-10-17 | 活跃 | 安全测试向，不适合日常 |
| LOS 19.1 非官方 | 12 | 2022 | 停更、相机坏 | |
| HyperOS1 / OOS13 移植 | 13 | 2026-12 | 实验性 | 要重分区到 9GB、内核 permissive、相机/数据未修 |
| — | 12/13/14 | — | 没有靠谱的 3T 专包 | |

## 3. 「能解决问题的最低 Android 版本是多少？」
- **不知道精确阈值**：实测只有 Android 9（崩）与 Android 15（MuMu 上 BydNearbyHook 跑通）/Android 17（小米 13）可用，Android 10–14 无数据。
- 壳的检测是 SDK 门控的（`g_sdkVer_forhook`），大概率是「越新越不相干」，但 Android 11/12 是否就过关没把握（有文章（yxfzedu）显示 Android 13/14 上爱加密也能用 Java 层堆栈陷阱抓 LSPosed 1.9.2）。
- 保守选择：**直接上 Android 15 的 LineageOS 22.2**（与 MuMu 15 同代、已被旁证），别赌 Android 11。

## 4. 3T 当前状态（06:17 已恢复）
- 已在 06:15 回滚：删 `/data/adb/modules/riru-core`、`/data/adb/modules_update/riru-core`、`/data/adb/riru`，去掉 `zygisksu/disable` 与 `zygisk_vector/disable` → 重启 → `vectord` 与 `zn-daemon` 正常、zygote 注入恢复（zygote_states 2, inject_state 1, memory_type 1）、`dex2oat-flags` 空。
- ⚠️ 重启后发现 Vector 配置回滚成 `com.byd.proxmod enabled`（疑为 db 的 WAL 旧快照回放）→ 06:16 用 `cli modules disable com.byd.proxmod` 再次禁用；强停后重开 9.19 正常（pid 7699，TabManager）。
- 当前：Vector 2.2 (3080) 跑着、Enabled Modules 0；`scope` 行（com.byd.proxmod → com.byd.aeri.caranywhere）在；ZN 注入开、memory_type=anonymous；`service.d/fix_dex2oat_flags.sh` 在。
- 注意：如果之后重启后 App 又崩，先查 `cli modules ls` 是否又变 enabled（可能是同一 WAL 回放），再 disable 一次。

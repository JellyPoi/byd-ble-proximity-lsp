# 02 · 3T 的 root / LSPosed / 隐藏环境（持续更新）

> 状态：**子代理（root-env-3t）正在实机处理中（2026-12-24 02:57 起）**；子代理产出报告将在 `<TOOLS>/3t_root_env_report.md`，完成后回填本文件。

## 设备事实（一加 3T）
- adb 序列号：`<ADB_SERIAL>`；adb：`<TOOLS>/android-sdk/platform-tools/adb.exe`（命令一律 `-s <ADB_SERIAL>`）。
- Android 9（API 28），arm64-v8a，已 root（**Magisk**，不是 KernelSU）。
- 现装：旧线 `com.byd.guard`（b53）与改造包 `com.byd.aeri.caranywhere`（官方 9.16.1 重签 + 桥接 R14）。新线开始时会被官方原签 9.19 替换。
- 官方 9.19 原签包：`<WORKSPACE>/approach_unlock_20261223/apk/byd_official_9.19.0_vc590.apk`（minSdk 24 / target 35 / arm64-v8a，可装 Android 9）。

## 为什么需要隐藏
- 比亚迪官方 App 带 SecNeo 加固壳，会检测 root/LSPosed 环境，检测到会**直接崩溃/提示风险不让启动**（用户反馈，且小米 13 上当前隐藏正常）。
- 3T 的 Android 9 与小米 13 的 Android 17 环境不同，隐藏手段（Magisk DenyList/Shamiko、Zygisk Next、LSPosed 的隐藏、HMA 等）需要按 3T 实测选定。

## 目标（本次子代理范围）
1. 盘点 3T 现有 Magisk/模块/LSPosed/Zygisk 状态；
2. 选型并安装：Zygisk 层（Zygisk Next 或 Magisk 内置 Zygisk）+ LSPosed/Vector（Android 9 兼容版本）；
3. 配好对 `com.byd.aeri.caranywhere` 的 root 隐藏与 LSPosed 隐藏；
4. 输出报告与「待原签 9.19 装好后的最终验证步骤」。

## 回填占位（子代理完成后补）
- Magisk 版本/升级情况：待填
- LSPosed/Vector 版本与安装方式：待填
- Zygisk Next 版本：待填
- 隐藏方案：待填
- 验证证据（命令输出/日志）：待填
- 遗留风险：待填

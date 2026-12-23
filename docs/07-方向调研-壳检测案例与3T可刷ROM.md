# 07 · 方向调研：壳检测的公开案例 / 补丁思路 + 一加 3T 可刷新 ROM（2026-12-24 06:00–06:10）

> 本文件是调研记录（两个只读子代理 + 我复核），未动设备。

## 1. 「爱加密 / libDexHelper 的 hook 检测」网上案例
- 没搜到直接讲 `ArtMethod::isHooked` / `g_sdkVer_forhook` 绕过的专门文章（grep.app 三符号 0 命中）。
- 但**同族 libDexHelper 有 3 篇 Frida 绕过实证**，手法都是「在壳里把检测函数/统一处置函数打补丁」：
  1. 看雪 292547（cn-sec.com/archives/5449458.html 转载）：API34 arm64 样本，`isHooked` 经 `sub_432774` 判 entry 是否被 inline hook，4 处检测共用；Frida 把二者 replace 成恒返 0 即过检。
  2. 看雪 292368：pc=0x1fc 是「统一处置函数」带参自杀，写 `mov w0,#0; ret` 通过；并称壳自己 hook 了 pthread_create（Frida 抓不到它的检测线程）。与我们 0x88c / sp=lr=0 同型。
  3. pediy 289545：dump 后按壳线程函数偏移 nop。
  4. GitHub TJT001/ForgeMirror `docs/research/libDexHelper_架构还原.md`：`g_sdkVer_forhook/wrapHook/hookFunAddr_read` 为库内全局名；0x51024 查 `"zygisk.so"`、0x4B4F0 扫 ART 符号/maps；init 含调用点字节/返回地址自检。
- → 结论：**不是无解**，但解法在 native 层（壳内补丁），不在「换框架版本 / 应用层隐藏」。
- 可行方案（按优先级）：
  1. **Zygisk Next 原生模块**（native .so，经 ZN 注入 BYD 进程）：`pltHook android_dlopen_ext`/轮询 maps，见 libDexHelper 加载后 `mprotect` 写 `mov w0,#0; ret` 补 `isHooked`（及 `sub_432774` / 统一处置函数），避开其自检。代价高、脆弱（壳更新失效）、要 9.19 版本重新定位偏移。无公开同类 Zygisk 补丁项目，属新做。
  2. 若可舍弃 Java hook：纯 Zygisk native 方案，不引 LSPosed。
  3. LSPosed/Vector 管理器「禁用内联钩子」应用列表（零成本试一下；存储位置没找到）。

## 2. 一加 3T 可刷的较新 Android ROM（子代理 + 我复核 XDA 帖）
- **首选：非官方 LineageOS 22.2（Android 15）for OnePlus 3/3T，作者 dk5av，2026-11-30 构建**（XDA thread 4810786）
  - 首帖称可用：WiFi / 通话与数据 / 蓝牙 / NFC / 相机 / 音频 / GPS / 指纹 / 传感器 / 三段键 / Dash 快充 / 双击唤醒；有用户实测好评多。
  - 已知 bug：**热点不可用**（作者 12-08 已定位，待 LOS 12 月补丁后出新版）；另有 Wi-Fi 慢、息屏手势/OTG 等小报告。
  - 安装：解锁 bootloader（3T 已解锁，因装了 Magisk）→ 刷 Lineage recovery（帖主明确 **不要用 TWRP**）→ recovery 里 format data+system → sideload ROM（GApps 可选 MindTheGapps 15 arm64）。
  - root：回帖里有人用 TWRP 刷 Magisk 成功（与帖主禁用 TWRP 冲突，自斟酌；LOS 自带 root 也可）。
  - 作者在移植 LOS 24 (Android 17, 4.14 内核)，「快好了」。
- 其他：LineageOS for microG 18.1（Android 11）官方仍月更；LOS 19.1（Android 12）停更；HyperOS 1 / OOS 13 移植实验性（要重分区，不建议）。
- 风险：刷机清全部数据（BYD 登录态/激活、现有 root 环境都要重建）；非官方单人维护；**Android 15 蓝牙栈与老 BLE 钥匙的兼容性未知**（MuMu Android 15 上 9.19 + Vector hook 能跑，是正面旁证）。

## 3. 建议
- 两条路并行：
  - **路 A（快、成功率高）**：3T 刷 LOS 22.2（Android 15）→ 重搭 Magisk + ZN + Vector + BydProxMod，期望绕开只在 Android 9 生效的壳检测。
  - **路 B（不换系统）**：留在 Android 9，写 ZN 原生模块补丁壳的 `isHooked`/处置函数（前人有 Frida 案例可循，需针对 9.19 重新定位）。
- 现状文档：docs/02–06（换 ROM 后按这些重建环境）。

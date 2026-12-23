# 06 · E2 三轮版本穷举 + 子代理独立判断：问题不在框架版本，而在 Android 9 上壳的 ART hook 检测（2026-12-24 05:47–05:56）

## 1. 试了旧 LSPosed 1.9.2 —— 一样崩
- 从 `<TOOLS>/3t_backup/data_adb_before.tgz` 还原 11-29 的 LSPosed 1.9.2（v1.9.2 / 7024）模块目录到 `/data/adb/modules/zygisk_lsposed`；
  旧版配置库 schema 与 2.x 不同：`modules(mid, module_pkg_name, apk_path, enabled)` / `scope(mid, app_pkg_name, user_id)`（2.x 是 modules / modules_state / scope 分表）。
  按旧 schema 加了 `com.byd.proxmod`（enabled=1, mid=10）+ scope(`com.byd.aeri.caranywhere`, user 0)。
- 重启：`LSPosedService version 1.9.2 (7024)` 正常；启动 9.19 → **05:48:55 仍 `0x88c` 崩**。
  logcat 已看到：`LSPosed: Loading xposed for com.byd.aeri.caranywhere/10211` → `LSPosed-Bridge: Loading legacy module com.byd.proxmod` → `Loading class com.byd.proxmod.BydProxModule` →（随后崩）。
- 结论：**LSPosed 1.9.2 / LSPosed 2.2.3 / Vector 2.2 三代全崩** → 不是框架版本问题（用户问的"换老版本 Magisk/LSPosed"：Magisk 版本无关；LSPosed 换老的也没用）。

## 2. 子代理独立分析（关键线索，本地已复核）
- 独立分析员（只读）结论：最可能是**壳自带的 ART 层 hook 检测**，且只在旧 ART（API 28）上有效/开启——所以"同一份壳+同一份框架，Android 15/17 不崩、Android 9 一注入就死"。
- 本地复核：`libDexHelper.so` 里确实能搜到这些符号名：
  `android::art::ArtMethod::isHooked(JNIEnv*, jobject)`、`g_sdkVer_forhook`、`wrapHook`、`hookFunAddr_read`、
  `ArtMethod::entry_point_offset` / `art_method_size` / `data_offset` 等。
  → 壳有"读 ArtMethod 入口点判断是否被 hook"的逻辑，且带 SDK 版本门控（`g_sdkVer_forhook`）。
- 旁证：三次 0x88c 的寄存器不同（E1 属性那条 x11=0x100d；E2 注入这条 x11=0x100c，x14 还随框架变化 LSPosed=0xc5 / Vector=0xd5）→ 壳的"自杀"是带"检测类型+细节"参数的。
- 已排除：框架实现（三家都崩）、框架版本（1.9.2/2.2.3/Vector）、ZN memory-type（匿名/默认都崩）、Magisk/KernelSU、SELinux、denylist。

## 3. 当前设备状态（05:56 已恢复）
- 移除 1.9.2、清掉旧库，**Vector 2.2 (3080) 重新启用**（`vectord`），db 重建后 `cli modules ls`：`com.byd.proxmod disabled`；
  `cli scope add com.byd.proxmod com.byd.aeri.caranywhere` 已补回（scope 行在）。
- ZN：zygisk 注入开、memory_type=anonymous、linker=1、just_umount=2；`dalvik.vm.dex2oat-flags` 空（fix 脚本在）；9.19 正常（pid 5324，SeaLaunchActivity）。

## 4. 判断 / 建议
- **3T 上"LSPosed 框架注入"这条路（任何版本）已被证伪**：只要注入进 BYD 进程，壳的 ART 检测就杀；空模块也杀；换框架版本、换加载形态、藏名字都无效。
- 建议（子代理 + 本人一致）：**把路线二主线迁到 小米 13（Android 17 + Vector 2.2）**——先装 `components/lsp_module/build/BydProxModule-v0.1a.apk`（空模块）→ Vector 作用域只勾 BYD → 开 App 验证不崩即可开工；3T 保留作无模块对照。
- 若必须在 3T 落地：只能走 **ZN 原生模块（native）路线**：自己写 native hook 并先处理壳的 `isHooked` 检测（在它调用前改返回值/绕过）；成本高、随壳更新失效、要真机反复试。
- 未试的小项：LSPosed 2.x 管理器里有「为列表中的应用禁用内联钩子」（"仅在特定应用无法打开时使用"）——其存储位置没找到（manager/daemon 字符串被混淆），
  若能设置可能影响 LSPosed 的内联 hook 形态，值得一试但要先摸清配置存哪。

# 02 · 3T 的 root / LSPosed / 隐藏环境（2026-12-24 已就绪）

> ⚠️ **时效说明（2026-12-25）**：本文件记录的是 **Android 9（OxygenOS 9）时期**的 3T 环境，已随 12-24 深夜刷机（LineageOS 22.2 / Android 15）作废。现行环境见 `docs/10`、`docs/11`、`STATE.md` 顶部与 `docs/12`。

> 完整报告：`<TOOLS>/3t_root_env_report.md`（36 KB，含原始盘点/选型依据/验证命令/回滚）。备份与快照目录：`<TOOLS>/3t_backup/`（含 `data_adb_before.tgz`，md5 `26447675f0beff1a9da7be372e5cb776`，变更前 `/data/adb` 备份；`inventory_before.txt`；旧 LSPosed 日志副本等）。
> 执行者：子代理 root-env-3t（2026-12-24 02:57–03:17，只操作了 `adb -s <ADB_SERIAL>`；未动 `com.byd.guard` 与 `com.byd.aeri.caranywhere` 的安装/数据）。

## 设备事实（一加 3T / ONEPLUS A3010）
- Android 9（API 28），arm64-v8a，内核 3.18.120-perf，ROM `OnePlus3T 9/PKQ1.181203.001` 构建 200220；`ro.build.type=user`、`ro.debuggable=0`、`ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0`。
- adb 序列号 `<ADB_SERIAL>`；adb 在 `<TOOLS>/android-sdk/platform-tools/adb.exe`（一律 `-s <ADB_SERIAL>`）。
- 包/uid：官方车控 `com.byd.aeri.caranywhere` 当前装的是 9.16.1 重签改造包（uid 10206）；守候端 `com.byd.guard` b53（uid 10207）。**新线开始时需换装官方原签 9.19.0（vc590）。**
- 官方 9.19 原签包：`<WORKSPACE>/approach_unlock_20261223/apk/byd_official_9.19.0_vc590.apk`（minSdk 24 / target 35 / arm64-v8a，可装 Android 9）。

## 变更前（2026-12-24 03:03 盘点）
- Root：Magisk **30.7 (30700)**，`su` 正常（`/sbin/su -> ./magisk`，uid 0，context `u:r:magisk:s0`）；**Magisk App 已被官方「隐藏 Magisk 应用」替换为随机包名 `mvgj.uuz`**（versionName 1.0，2025-11-29 装的 stub）。
- 内置 Zygisk **关**（`zygisk=0`）；`denylist=1`（Enforce ON），列表里是 `com.byd.aeri.caranywhere` 的 **10 个进程**（主进程、`:lite`、`:lite1`–`:lite5`、`:push`、`:pushservice`、`:tools`）。
- 已有模块：`zygisk_lsposed` v1.9.2 (7024) 与 `zygisk_shamiko` v1.2.5 (414)，**都带 `disable` 停用**；`org.lsposed.manager` 未装；`/data/adb/lspd` 仅有 11-29 旧日志；`/data/adb/post-fs-data.d`、`service.d` 为空。
- 2025-11-29 历史：当时 LSPosed 1.9.2 工作过；06:22 有 `com.byd.aeri.caranywhere` SIGSEGV 记录，06:35 系统重启后两个模块被加 disable、`zygisk` 被设回 0，原因不明（仅历史记录，不作判定）。

## 最终方案（已实施，2026-12-24 03:16 验证；**未升级 Magisk、未刷 boot，只改 magisk.db settings**）
| 层 | 方案 |
|---|---|
| Root | **Magisk 30.7 保持不动**（不升级：新版移除了隐藏 Magisk 应用/stub；LSPosed 2.2.3 要 Magisk ≥26403、Zygisk Next 1.5.3 要 ≥26402，30.7 满足） |
| Zygisk | **Zygisk Next 1.5.3**（本地 zip，md5 `e23224ee…`）作为唯一 Zygisk 实现；Magisk 内置 Zygisk **保持关闭**（`zygisk=0`）；`denylist=0`（由 Zygisk Next 接管） |
| LSPosed | **LSPosed 2.2.3 (7982)**（官方 lsposed.zip，API 102；**寄生管理器**，无独立管理器包——包管理扫描看不到 `org.lsposed.manager`；action 可借 `com.android.shell` 拉起管理器）。1.9.2 旧模块已备份移除 |
| Shamiko | **v1.2.5 在 Magisk 30.7 上实测报 `[❌ Unsupported environment]`，不可用，保持禁用**（文件保留）；改由 Zygisk Next 内置隐藏 + prop 脚本 |
| 隐藏配置 | `zygiskd`：`enforce-denylist just_umount`；`memory-type anonymous`；`linker builtin`；`denylist-policy default`；Magisk DenyList 列表保持 BYD 的 10 个进程不变；`/data/adb/service.d/shamiko_props.sh`（从 Shamiko service.sh 提取）做 prop 伪装：`verifiedbootstate=green`、`flash.locked=1` |
| 回退方案 | 本地保留 Vector v2.2-3080 zip 可作 LSPosed 回退；旧 1.9.2 与原始 `/data/adb` 已备份（详见报告 §6–§7） |

## 验证结果（4 次重启均正常）
- `zygiskd status`：`inject_state:1`，zygote / zygote_secondary 均注入，`enforce_denylist:2`，`memory_type:1`，`linker:1`，`modules64/32: zygisk_lsposed`，`issue:0`。
- `lspctl status`：LSPosed 2.2.3、API 102、`System server: connected`、`Safe mode: no`、0 modules。
- 进程：`lspd`、`zn-zygisk-companion64/32` 在跑。
- **隐藏探针**：临时把 `com.android.egg` 加入 DenyList → 它的 `mountinfo/maps` 里 **0 处** Magisk/zygisk/lsposed 痕迹；对照（微信）仍能看到 `/sbin tmpfs magisk`（未在表内属正常）。测完已恢复原 10 条表项。
- 未装任何 LSPosed 模块；**尚未用官方原签 9.19 验证**（当前手机上仍是 9.16.1 重造包）。

## 接下来需要注意/未完成
1. **换装官方原签 9.19**（会移除旧线桥接、丢登录态需重登/激活蓝牙钥匙）。装好后第一时间启动验证：不闪退/无风险提示；若崩，抓 `logcat`/`lspd` 日志排查隐藏或 SecNeo 检测点。
2. 9.19 的进程名可能与 9.16.1 不同（当前 DenyList 是主进程 + `:lite*`/`:push`/`:pushservice`/`:tools` 共 10 条）：装好后查看 9.19 实际进程并**把新进程补进 DenyList**（用 `magisk --sqlite` 改，或 Magisk App 设置里加）。
3. 在 LSPosed 里启用模块时作用域只勾 `com.byd.aeri.caranywhere`；模块 v0.1 优先验证「注入成功 + SecNeo 不崩」再验证调用官方 BLE 能力（详见 docs/01 H2/H3）。
4. 管理界面入口：LSPosed 2.2.3 是寄生管理器（无桌面图标）；用 `lspctl` 或 action 广播/命令拉起管理器；具体命令见报告。
5. 两个已知参考：如果 LSPosed 2.2.3 在本机遇到问题时回退 Vector v2.2；另有 11-29 一次 BYD 包原生 SIGSEGV 记录原因未明（若换原签 9.19 也出现，先区分是 SecNeo 检测还是其他）。

## 追加（2026-12-24 03:30，复核时发现的可选检测面 / 待新会话评估）
- 当前 3T 实测：`getenforce` = **Permissive**（SELinux 宽容），`ro.boot.verifiedbootstate=green`、`ro.boot.flash.locked=1`（已由 prop 脚本伪装），`adb_enabled=1`、`development_settings_enabled=1`。若原签 9.19 启动崩/检测失败，这些是可能的检测点：SELinux Permissive（**更正：不要强改 Enforcing，会弄坏系统，见下文 03:40 更正**；检测改由模块 hook 处理）、ADB/开发者选项（调机时需要开，测完可关）、应用列表（`mvgj.uuz` 随机名 Magisk App，可用 HMA 隐藏，本地有 HMA-OSS 包）。
- 当前 Magisk 模块实际清单（只读核对 03:28）：`/data/adb/modules/` 下 `zygisksu` = Zygisk Next 1.5.3（启用，module.prop description 显示 `[✅zygote, ✅zygote_secondary, Root: ✅Magisk (30700), ...]`）、`zygisk_lsposed` = LSPosed 2.2.3 (7982)（启用）、`zygisk_shamiko` = Shamiko 1.2.5（带 `disable`=已停用）、`zn_magisk_compat`（ZN 残留清理项，disable+remove）。`magisk --sqlite`：zygisk=0、denylist=0；DenyList 表 10 条（9.16.1 的 10 个进程）。
- LSPosed 管理器打开方式（无桌面图标）：`su -c 'sh /data/adb/modules/zygisk_lsposed/action.sh'`；CLI：`su -c 'sh /data/adb/modules/zygisk_lsposed/lspctl status'`（当前显示 Modules: 0 installed）。
- Shamiko 复核：最新公开版就是 v1.2.5 (414)（2025-06-18 后未更新）；3T 实测在 Magisk 30.7 + 内置 Zygisk 下启用后模块描述变 `[❌ Unsupported environment]`、隐藏不生效；且 Zygisk Next 自 v1.3 起已内置 Shamiko 的大部分隐藏功能（官方也说不要同时用 Shamiko）；Shamiko 未整合的 prop 隐藏已用其 service.sh 提取为 `/data/adb/service.d/shamiko_props.sh` 补上。

## 更正（2026-12-24 03:40）：SELinux 不要强制 Enforcing！保持原厂 Permissive
- 调查结论：`/proc/cmdline` 含 `androidboot.selinux=permissive`（还有 `androidboot.selinux=disabled`），这是 **一加 3T 官方 OOS 9 的 boot 命令行自带的**（一加社区贴的官方 cmdline、LineageOS issue 849 等均有 3T 升级 9.0.2/9.0.3 后 SELinux 变 permissive 的记录），**不是本项目测试改的**。
- **实测强制 Enforcing 会弄坏系统（重要，勿再尝试）**：运行时 `setenforce 1` 后 logcat 出现 `seapp_context_lookup: No match for app with uid 1000 ... com.davidking.mipop / com.oneplus.aod` → `zygote64: JNI FatalError ... selinux_android_setcontext(...) failed`，这些应用进程直接崩、起不来。说明这台 OOS 9 的 sepolicy (`seapp_contexts`) 本身不完整（原厂才用 permissive）。开机脚本方式（service.d 里 setenforce 1）同样会让 zygote 崩，并被系统恢复成 Permissive。
- 已处理：`setenforce 0` 回 Permissive，删除 `/data/adb/service.d/selinux_enforce.sh` 与 `/data/adb/selinux_enforce_log`；设备已恢复（zygote64 正常、设置生效）。
- **给新会话的处理建议**：别动 SELinux 模式。若官方原签 9.19 检测 permissive，用 LSPosed 模块在目标进程内 hook `android.os.SELinux.isSELinuxEnforced()` 返回 `true`（以及需要时 hook 读取 `/sys/fs/selinux/enforce` 的路径），而不是改系统。
- 本次同时恢复的测试残留设置（原值→新值，已跨重启验证）：`screen_off_timeout` 1800000 → **60000**（30 分钟→1 分钟）；`accelerometer_rotation` 0 → **1**（自动旋转开）、`user_rotation` 0。
- 未改：`adb_enabled=1`、`development_settings_enabled=1`（开发者选项/USB 调试，远程 adb 调机必需；要完全还原需手动关，关后 adb 会断）。其余动画缩放 1.0、`stay_on_while_plugged_in=0`、`show_touches/pointer_location` 未开、`always_finish_activities/background_process_limit` 未设，均为默认；`dumpsys deviceidle whitelist` 仅系统 + 5 个厂商/用户类条目（微信、录音机等，非本轮测试改的）；`pm list packages -d` 的禁用预装（gms/gsf/qihoo 等）是之前就有的精简，未动。

## 追加（2026-12-24 03:50）：已换装官方原签 9.19.0 vc590
- 用户授权后执行：备份旧 mod 包 `base.apk` → `<TOOLS>/3t_backup/byd_mod_9.16.1_vc561_base.apk`（md5 `ba89cac875e41ec1188316864b3f69b1`，373,573,280 B）；备份旧包数据 → `<TOOLS>/3t_backup/byd_mod_data_20261224.tgz`（md5 `855e2c2a1c95df0ee03e99690326c6a8`，69,339,314 B）→ `adb uninstall com.byd.aeri.caranywhere`（旧 9.16.1 vc561 / 签名 `ee74c870` 移除）→ `adb install` 官方 9.19.0 vc590 包成功。
- 现在的包：9.19.0 / vc590 / minSdk 24 / targetSdk 35 / uid **10209** / codePath `/data/app/com.byd.aeri.caranywhere-8ta1rCLTLEn9-JQnSYYAIg==` / 签名 `eb087db9` / firstInstallTime 2026-12-24 03:50:44。`com.byd.guard` b53 未动。
- ⚠️ **卸载会清空该包的 DenyList 条目（Magisk 自动剪枝）**：卸载后 `denylist` 表 0 条 → 已用 `magisk --denylist add` 补回 10 条（主进程 + `:lite` `:lite1`~`:lite5` `:push` `:pushservice` `:tools`；9.19 清单进程名与 9.16.1 相同），`magisk --denylist ls` 10/10。以后重装该包都要复查。
- 尚未启动过 9.19（用户 03:48 选定由自己手动点开 + 登录）；LSPosed 模块仍为 0。

## 追加（2026-12-24 05:00）：E1 闪退根因与修复（详见 docs/03）
- 9.19 启动即崩（`SIGSEGV fault addr 0x88c, sp=lr=0, pc=0x88c`）的根因 = **LSPosed 2.2.3 的 lspd 在 Android 9 上把 `dalvik.vm.dex2oat-flags` 设为 `--inline-max-code-units=0`**，爱加密壳读到即自杀。与 ZN 注入 / just_umount 隐藏 / SELinux permissive / denylist 无关。
- 修复 = 新增 `/data/adb/service.d/fix_dex2oat_flags.sh`（0755；每 5 s 检查并 `/sbin/resetprop -d dalvik.vm.dex2oat-flags`）。备份 `<TOOLS>/3t_backup/fix_dex2oat_flags.sh`。
- 当前 3T 最终状态（04:56 验证）：9.19.0 vc590 已装（uid 10211）；ZN 1.5.3 zygisk 注入 ON（zygote_states 2，just_umount=2 / memory anonymous=1 / linker builtin=1，`zygisk_disabled` 内容 0）；LSPosed 2.2.3 启用（lspd 运行）；Magisk `zygisk=0`、`denylist=0`（Enforce off）、DenyList 表 10 条；`service.d`：`.zn_cleanup.sh`、`fix_dex2oat_flags.sh`、`shamiko_props.sh`（原 shamiko_props；中途曾改名 .off，已改回）。验证：9.19 启动正常（进程存活前台），进程 maps 中 magisk/zygisk/lsposed 命中 0。

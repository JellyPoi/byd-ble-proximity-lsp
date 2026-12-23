# 03 · E1 闪退根因：LSPosed 设置的 `dalvik.vm.dex2oat-flags` 属性 + 修复（2026-12-24）

> **一句话**：LSPosed 2.2.3（Android 9 走属性路线）的守护进程 lspd 开机时把系统属性
> `dalvik.vm.dex2oat-flags` 设为 `--inline-max-code-units=0`；比亚迪官方 9.19 的爱加密(SecNeo)
> 壳 `libDexHelper.so` 的 worker 线程启动时读到这个属性，**主动"自杀"**
> （SIGSEGV, fault addr 0x88c, **sp=0 lr=0 pc=0x88c**）。
> 删掉该属性后 9.19 在 3T 正常启动。**修复** = `/data/adb/service.d/fix_dex2oat_flags.sh` 持续删该属性。

## 1. 现象
- 换装官方原签 9.19 后点启动 → 约 0.4 s 闪退（03:54:29 / :34 / :37 连崩 3 次）。
- `logcat -d -b crash`：`Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x88c`
- tombstone（`<TOOLS>/3t_e1_crash/tombstone_01.txt`）：
  - 崩的线程 tid=8657 ≠ 主线程（线程名沿用 `eri.caranywhere`，壳起的 worker），`pc=0x88c sp=0 lr=0`；
    寄存器每次逐字节一致：`x0=0, x1=x8=x10=x19=0xb6a2888e, x2=0xfff, x3=0x64, x4=0x72, x5=0x8080800000000000,
    x6=0xfefeff7266606b65, x7=0x7f7f7f7f7f7f7f7f, x9=x12=0x88c, x11=0x100d, x28=2`。
  - 主线程（tid=8240）当时在 `libDexHelper.so+0x3e28c` 调 `memcpy`（长度 `0x10c40fcc` = 281,280,460 B ≈ `classes.dex` 281,606,188 B）。
  - 其他壳线程在 sleep / wait4 / poll / usleep。
  - tombstone maps 里 `magisk|zygisk|lsposed` 命中 0 处（ZN just_umount 隐藏生效）。
  - **内存转储里能看到 `dex2oat-flags` / `m.dex2oat-flags` 字符串**（如 `0x73e8eb0e88`、`0x7337f01118`，正好在崩溃线程 x13/x15 寄存器所指的堆缓冲附近）。

## 2. 定位过程（3T 对照实验，2026-12-24 04:17–04:55）
| # | 配置（denylist 表始终 10 条 BYD 进程） | 结果 |
|---|---|---|
| 1 | ZN 1.5.3 zygisk 注入 ON（just_umount）+ LSPosed 2.2.3 启用（0 模块） | 崩 0x88c |
| 2 | 同上 + `zygiskd znmod disable zygisk_lsposed`（运行时） | 崩 0x88c |
| 3 | ZN `zygisk_disabled`（zygote_states:0，zygote 未注入）+ LSPosed 启用 | 崩 0x88c（9.19 与旧 9.16.1 改包都崩） |
| 4 | ZN zygisk 停用 + LSPosed 模块 disable | **9.19 正常运行** |
| 5 | ZN 模块 disable + LSPosed 启用（Magisk 日志 `zygisk_lsposed: ignore`，lspd 不启动） | **9.19 正常运行** |
| 6 | 两者都 disable | 正常运行 |
| 旁支 | 崩溃态 `kill -9 lspd`、`resetprop ro.boot.selinux enforcing`（只改 getprop）、还原 boot prop 伪装、denylist 开/关 | 都不影响（仍崩） |

观察：**凡 lspd 在跑的配置（1/2/3）都崩；lspd 不跑的配置（4/5/6）都不崩**；杀 lspd 无效（属性已写进内存）。
旁证：LSPosed 源码（PR #1810 / Dex2OatService / LSPManagerService）：
`PROP_NAME = "dalvik.vm.dex2oat-flags"`、`PROP_VALUE = "--inline-max-code-units=0"`，
Android < Q 时用 `__system_property_set` 写入；lspd 日志 `LSPosedDex2Oat set dex2oat flags` 即此步。
同类壳公开分析（看雪，libDexHelper 反篡改）：后台线程扫 `/proc/self/maps`、校验可执行段，
命中后清 sp/lr 跳小常数地址"自杀"（那篇是 0x79c），形态与这里的 0x88c 一致 —— 壳把该属性当成"被注入/被篡改"的特征。

## 3. 决定性 A/B（04:53–04:55）
- 在"可运行"配置（#4）里 `resetprop -n dalvik.vm.dex2oat-flags --inline-max-code-units=0`
  → 启动 9.19 → **崩 0x88c**（04:53:26.336 pid 7809）。
- 同配置 `resetprop -d dalvik.vm.dex2oat-flags` → 启动 → **正常**（pid 7878，前台）。
- 完整配置（ZN zygisk ON + just_umount + LSPosed 启用）重启后：lspd 04:54:40 写属性 → 04:55:05 启动 9.19 → 崩；
  删属性后再启动 → 正常（pid 7373）。

→ **属性 ↔ 崩溃** 因果确认；与 zygisk 注入、隐藏、SELinux、denylist 无关。

## 4. 修复
新文件 `/data/adb/service.d/fix_dex2oat_flags.sh`（0755 root:root）：
每 5 秒检查一次，`dalvik.vm.dex2oat-flags` 非空就 `/sbin/resetprop -d` 删掉（lspd 每次开机只写一次，04:54:40 / 04:56:35 各一条日志）。
- 验证（04:56 重启后）：lspd 04:56:35 写属性 → 已被脚本删掉（`getprop` 为空）→ 启动 9.19 正常
  （pid 4185，16 s 后仍存活、前台 SuperLaunchActivity）；进程 maps 里 `magisk|zygisk|lsposed` 命中 0。
- 关闭：删掉这个脚本并重启即恢复原样。
- 备份：`<TOOLS>/3t_e1_crash/fix_dex2oat_flags.sh`、`<TOOLS>/3t_backup/fix_dex2oat_flags.sh`。

## 5. 代价 / 待观察
- LSPosed 设该属性的本意是禁止 dex2oat 内联（提高 hook 成功率）。删掉后理论上"被内联的 Java 方法"可能 hook 不到；
  本项目 hook 目标是壳外少数方法，先这样跑，E2/E3 若发现某个方法 hook 不生效再回来评估（可试着只对 BYD 的进程场景临时恢复）。
- 本修复只解决"壳读属性自杀"这一条；壳是否还有其他检测（如 zygisk 注入痕迹）待 E2/E3 实测。
- 附带确认：把 `ro.boot.selinux` 改成 enforcing（只改属性视图）不能避免崩溃，SELinux permissive 不是这条崩溃的原因。

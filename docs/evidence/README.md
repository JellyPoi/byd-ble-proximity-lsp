# docs/evidence —— 结论性证据归档（公开仓库只放小体量、已脱敏的证据）

> 存放规则（用户 2026-12-25 05:39 / 05:53）：项目产出一律放在仓库内；**可公开的小体量结论证据**放本目录；**大证据 / 截图 / 原始日志等不提交的东西放 `<LOCAL>/`（已 gitignore）**。文档与日志已脱敏（MAC / 序列号 / IP / 用户名 / 本地路径均为占位符）。
>
> 占位符：`<CAR_MAC>`=车辆 BLE MAC（`XX:XX:XX:XX:XX:XX`）；`<CAR_MAC_HEX>`=同一 MAC 的 12 位十六进制；`<MFR_ID>`=由 MAC[0..1] 小端派生的 manufacturerId；`<MFR_DATA>`=由 MAC[2..5] 派生的 4 字节 data；`<ADB_SERIAL>`；`<PHONE_IP>:<PORT>`；`<HOME>`；`<TOOLS>`=本机工具目录；`<WORKSPACE>`=项目资料根；`<REPO>`=仓库根；`<USER>`=本机用户名。

## 仓库内（本目录，已脱敏）

| 文件 | 内容 | 体积 | 关联文档 |
|---|---|---|---|
| `td1_idle_a.log` | T-D1-IDLE 真深睡复测（`force-idle` → `mState=IDLE`，变体 a，10 min，05:38–05:48）窗口内 66 条 PI 日志（MAC 已替换为占位符） | 13 KB | docs/13 §17、docs/14 §0/§5 |
| `td1_idle_a_summary.md` | 同上摘要（判据核对、dumpsys 差值、统计） | 4.5 KB | 同上 |

## 已移出仓库（`<LOCAL>/evidence/`，不入库）

| 文件 | 内容 | 体积 |
|---|---|---|
| `<LOCAL>/evidence/td1_v2_a.txt` | T-D1 复测变体 a（Dozing / `mState=INACTIVE`，10 min）原始 logcat 截取（5241 行，63 条 PI） | 872 KB |
| `<LOCAL>/evidence/shots/s_byd_sec2.png` | 不安全环境弹窗 | 1.0 MB |
| `<LOCAL>/evidence/shots/s_step1.png`、`s_step2b.png`、`s_after_reboot3.png`、`s_ezme_only3.png` | docs/11 弹窗对照验证截图（4 张） | 0.19–1.2 MB |
| `<LOCAL>/evidence/shots/s_0207.png` | 02:07 事故：登录失效弹窗 | 0.96 MB |
| `<LOCAL>/evidence/shots/s_0312.png` | 03:07 主页正常（H3 首通） | 1.19 MB |

## 仓库外本机原始大文件（`<TOOLS>/znmod/`，不入库）

| 文件/模式 | 内容 | 体量 |
|---|---|---|
| `lc_*.txt`（15 个） | 各阶段原始 logcat 截取（E1/E2/E3/H3/9001/9002 等现场） | 85 KB ~ 4.2 MB/个 |
| `exp_success_log.txt` / `lc_0315.txt` | H3 首次全链路（03:08）原始 logcat | 3.4 MB |
| `c_tombstone_*.txt`、`new_tombstone_*.txt` | E1/E2 阶段崩溃 tombstone | 320–400 KB/个 |
| `lspd_verbose_e3.log`、`lv_0125.log`、`e3_probe.log`、`e3_methods.txt` | LSPosed/E3 探测日志与方法清单 | 12–295 KB |
| `byd_AndroidManifest.xml`、`res_dump.txt`、`res_err.txt`、`tree.json`、`byd_resources.arsc`、`byd_mini.apk` | 9.19 包静态 dump | 185 KB ~ 6 MB |
| 其余 `s_*.png`、`magisk_*.png`、`screen_now*.png`、`byd_now.png` | 过程截图（关键 7 张已移 `<LOCAL>/evidence/shots/`） | 12 KB ~ 1.2 MB |

> 小体积源码/脚本在仓库已有副本：`components/env_spoof/byd_env_spoof.sh`、`components/zn_shell_patch/{shellpatch.cpp,module.prop,build.sh}`。

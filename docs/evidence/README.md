# docs/evidence —— 结论性证据归档

> 存放规则（用户 2026-12-25 05:39 定）：项目所有产出（代码/文档/截图/证据/笔记）除 WorkBuddy 强制目录外，一律放仓库 `<REPO>/` 内。结论性、小体量证据放本目录；几 MB 以上的原始 logcat / dump / tombstone 可留本机 `<TOOLS>/znmod/`，在本文件登记路径。

## 仓库内（本目录）

| 文件 | 内容 | 体积 | 关联文档 |
|---|---|---|---|
| `td1_v2_a.txt` | T-D1 复测变体 a（PI + service-UUID filter，Dozing / `mState=INACTIVE`，10 min）原始 logcat 截取（05:04–05:13，5241 行，其中 `ProxGuard: PI` 63 条） | 872 KB | docs/13 §17、docs/14 §0/§5 |
| `shots/s_0207.png` | 02:07 事故：启动过早 → bouncy「不安全环境」→ 关掉重开显示「登录失效，请重新登录」 | 960 KB | docs/13 §7 |
| `shots/s_0312.png` | 03:07 主页正常（登录有效、无弹窗；H3 首通后的车控页） | 1.19 MB | docs/13 §13 |
| `td1_idle_a.log` / `td1_idle_a_summary.md` | T-D1-IDLE 真深睡复测（`force-idle` → `mState=IDLE`，变体 a，10 min，05:38–05:48）的窗口内 66 条 PI 日志与摘要 | 日志 ~13 KB / 摘要 ~4 KB | docs/13 §17、docs/14 §0/§5 |

另：docs/11 的 5 张关键截图已在**仓库内** `docs/11-shots/`（`s_after_reboot3.png`、`s_byd_sec2.png`、`s_ezme_only3.png`、`s_step1.png`、`s_step2b.png`）；`<TOOLS>/znmod/` 下的同名文件是重复副本。

## 仓库外（本机保留的原始大文件，`<TOOLS>/znmod/`）

| 文件/模式 | 内容 | 体量 |
|---|---|---|
| `lc_0207.txt`、`lc_0243.txt`…`lc_0345.txt`（15 个） | 各阶段原始 logcat 截取（E1/E2/E3/H3/9001/9002 等现场） | 85 KB ~ 4.2 MB/个 |
| `exp_success_log.txt`、`lc_0315.txt` | H3 首次全链路（03:08）原始 logcat | 3.4 MB |
| `c_tombstone_*.txt`、`new_tombstone_*.txt` | E1/E2 阶段崩溃 tombstone | ~320–400 KB/个 |
| `lspd_verbose_e3.log`、`lv_0125.log`、`e3_probe.log`、`e3_methods.txt` | LSPosed/E3 探测日志与方法清单 | 12 KB ~ 295 KB |
| `byd_AndroidManifest.xml`、`res_dump.txt`、`res_err.txt`、`tree.json`、`byd_resources.arsc`、`byd_mini.apk` | 9.19 包静态 dump | 185 KB ~ 6 MB |
| `s_now.png`、`s_after_reboot*.png`、`s_ezme_only*.png`、`s_byd_sec*.png`、`s_step*.png`、`magisk_*.png`、`screen_now*.png`、`byd_now.png` | 其余过程截图（关键 5 张已见 `docs/11-shots/`，2 张已挪 `docs/evidence/shots/`） | 12 KB ~ 1.2 MB |

> 小体积源码/脚本在仓库已有副本：`components/env_spoof/byd_env_spoof.sh`、`components/zn_shell_patch/{shellpatch.cpp,module.prop,build.sh}`。`<TOOLS>/znmod/` 下同名文件为原始工作副本。

# Contributing / 开发与仓库卫生约定（公开仓库）

## 可提交 / 不可提交

- **不提交的东西一律放 `<LOCAL>/`**（已 gitignore）：大证据（原始日志、截图）、临时产物、评审交接文档等。`docs/evidence/` 只留小体量、已脱敏的结论证据。
- **构建产物**（`components/*/build/`、`*.idsig`）与 `*.bak*` 备份不入库。

## 占位符（脱敏）

- 文档/代码/提交中不写真实 MAC、adb 序列号、局域网 IP、用户名与本机绝对路径；统一用 `<CAR_MAC>`、`<CAR_MAC_HEX>`、`<MFR_ID>`、`<MFR_DATA>`、`<ADB_SERIAL>`、`<LAN_IP>`、`<LAN_IP>:<PORT>`、`<PHONE_IP>:<PORT>`、`<HOME>`、`<TOOLS>`、`<WORKSPACE>`、`<LOCAL>`（本地私有目录，已 gitignore）、`<REPO>`、`<USER>`（含义见 `docs/evidence/README.md`）。现场原文、原始日志与截图只放 `<LOCAL>/`，不入库。

## 构建环境

- **构建必填环境变量**：`ANDROID_SDK`、`JDK_HOME`、`BYDPROX_KEY`（PKCS12 密钥库路径，仓库外）、`BYDPROX_KEYPASS`（口令，缺失即报错；**不写入任何文件**）。`components/*/build.sh` 无默认口令。

## 防泄漏闸门（必须）

- **脚本**：`bash scripts/hygiene_check.sh`（纯正则扫描 tracked/暂存文件中的真实 IPv4、MAC、Windows 用户目录/本机路径、8 位 hex adb 序列、本地私有目录记号；命中即列出文件:行并 exit 1）。`bash scripts/hygiene_check.sh --staged` 只扫暂存区。
- **本地启用 pre-commit**：`git config core.hooksPath .githooks`（提交前自动执行 `bash scripts/hygiene_check.sh --staged`）。
- **CI**：`.github/workflows/hygiene.yml` 在 push/PR 时跑同一脚本。
- **提交前自检**：`bash components/guard_app/test/run.sh`（主机单测 236 PASS）与 `bash scripts/hygiene_check.sh`。

## 签名口令轮换 + 历史清理现状

- 签名密钥口令已于 2026-12-25 轮换；2026-12-25 曾对全历史做过一次重写清理，但 12-26 新提交又带入了真实设备/路径值——**当前 HEAD 已统一脱敏为占位符**（`<USER>`/`<HOME>`/`<WORKSPACE>`/`<LAN_IP>:<PORT>`/`<CAR_MAC>`/`<ADB_SERIAL>`/`<LOCAL>`）；**历史提交中的旧真实值尚未重写**（是否 `filter-repo` + force push 待用户决定）。

## Issue / PR 与安全报告

- 提 issue 请使用模板（`.github/ISSUE_TEMPLATE/bug_report.md` / `feature_request.md`），PR 请按 `.github/pull_request_template.md` 填写。
- **任何 issue / PR / 提交信息里都不要贴真实 VIN/车架号、蓝牙 MAC、账号、手机号、局域网 IP、adb 序列号、本机用户名/绝对路径、车辆位置、密钥/签名材料或完整原始日志**；日志摘要请先脱敏（可用占位符风格）。原始日志/大证据只放本地私有目录（已 gitignore）。
- 安全问题请走 GitHub Security Advisory 私密渠道（见 [SECURITY.md](SECURITY.md)），不要公开披露。
- 提交前自检：`bash components/guard_app/test/run.sh` 与 `bash scripts/hygiene_check.sh`（0 命中）；本地 hook：`git config core.hooksPath .githooks`。

# Contributing / 开发与提交约定

- **启用防泄漏 pre-commit**：`git config core.hooksPath .githooks`（提交前自动执行 `bash scripts/hygiene_check.sh --staged`；CI 跑同一脚本 `.github/workflows/hygiene.yml`）。
- **占位符**：文档/提交中不要写真实 MAC、局域网 IP、adb 序列号、用户名、本机绝对路径；统一使用 `<CAR_MAC>`、`<LAN_IP>`、`<ADB_SERIAL>`、`<USER>`、`<HOME>`、`<WORKSPACE>`、`<LOCAL>`（本地私有目录，已 gitignore）。现场原文、原始日志与截图只放 `<LOCAL>/`，不入库。
- **构建环境变量**：`ANDROID_SDK`、`JDK_HOME`、`BYDPROX_KEY`（PKCS12 密钥库路径，仓库外）、`BYDPROX_KEYPASS`（口令，不写入任何文件）。`components/*/build.sh` 无默认口令。
- **构建产物**（`components/*/build/`、`*.idsig`）与 `*.bak*` 不入库。
- 提交前自检：`bash components/guard_app/test/run.sh`（主机单测 236 PASS）与 `bash scripts/hygiene_check.sh`。

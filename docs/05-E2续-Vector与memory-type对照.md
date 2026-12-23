# 05 · E2 续：换 Vector 2.2 与 memory-type 对照；「为什么只有 3T」的线索（2026-12-24 05:36–05:42）

## 1. 试了 Vector 2.2 (3080, JingMatrix) —— 一样崩
- 05:36 `magisk --install-module Vector-v2.2-3080-Release.zip`（它自定义脚本会把 `zygisk_lsposed` 加 `disable`；旧 LSPosed 2.2.3 保留为禁用态）。Vector 模块 id = `zygisk_vector`，自带 CLI：`/data/adb/modules/zygisk_vector/cli {status|modules ls/enable/disable|scope ls/add/rm|log|db}`（中文 CLI 可用）。
- 配置库沿用 `/data/adb/lspd/config/modules_config.db`（我们之前的 `com.byd.proxmod` 记录和 scope 行还在，只是 disabled）→ `cli modules enable com.byd.proxmod` 即启用。
- 结果：
  - `:tools` / `:pushservice` 子进程被注入 → 立刻 `0x88c` 崩（05:37:19/21/23）。
  - **主进程第一次没崩**（4296 正常进 TabManager）——因为它是启用模块**之前**预载的 embryo（未注入）；`am force-stop` 后重开，新主进程被注入（日志 `BydProxMod: E2 injected proc=com.byd.aeri.caranywhere pid=8403 main=true`）→ 05:37:47 **立刻 0x88c 崩**。
  - 对照坐实：**崩 ⇔ 进程被 LSPosed/Vector 框架注入**；与哪家实现（官方 LSPosed 2.2.3 / Vector 2.2）无关。
  - Vector 日志能直接看到 legacy 模块加载与 `handleLoadPackage` 输出（`modules_*.log` / logcat tag `VectorLegacyBridge`）；LSPosed 2.2.3 之前没看到这两行（原因未深究）。

## 2. 试 ZN `memory-type default`（不匿名加载）—— 也是崩
- `zygiskd memory-type default` → 重启 → tombstone 里注入物从匿名段变成带路径的映射：
  - `r-x 0x128000 /data/adb/modules/zygisk_vector/zygisk/arm64-v8a.so`
  - `r-x 0xc6000 /data/adb/modules/zygisksu/lib64/libzygisk.so`
  - 05:39:07 主进程仍 `0x88c` 崩。
- 说明：① 之前匿名模式下的两块匿名可执行段 = Vector/LSPosed framework lib（≈0x1da000）与 ZN 的 libzygisk.so（0xc6000）；② 壳的检测不是只看「匿名可执行段」这一条——带路径（含 zygisk_vector 字样）一样死；③ 隐藏到名字都没了（匿名模式）也照样死 → 「隐藏不够彻底」解释不了这个崩。

## 3. 目前为止「为什么只有 3T」的证据
- 已排除：Magisk 版本（检测发生在应用进程内，与 root 管理器版本无关）；官方 LSPosed 2.2.3 vs Vector 2.2（都崩）；ZN memory-type；ZN 自身 zygote 注入（**ZN 注入开启、但 BYD 不被任何模块勾作用域时，9.19 正常**——04:56–05:14 实际使用、05:41 复验）。
- 仍可能的解释：**Android 9 (API 28) 与 Android 17 的注入实现差异**（API<29 走 dex2oat-flags 属性等老路径；新系统上框架在进程内的样子不同，壳抓不到）；**或** 小米13/E其他机子上其实没有把模块作用域勾到 BYD 应用过（待用户确认/可用 `BydProxModule-v0.1a.apk` 几分钟验证）。

## 4. 当前设备状态（05:42）
- **Vector 2.2 (3080) 运行中**（`vectord`），`Enabled Modules: 0`；旧 `zygisk_lsposed` 保留且 disable。
- ZN：zygisk 注入开（zygote_states 2），`memory_type=1 anonymous`（已从 default 改回）、linker=1、just_umount=2；`dalvik.vm.dex2oat-flags` 空（fix 脚本照常）；9.19 正常（pid 4312，SeaLaunchActivity）。

## 5. 下一步选项
1. **小米13 上验证**：装 `components/lsp_module/build/BydProxModule-v0.1a.apk`（空模块，安全）→ Vector 2.2 作用域只勾 `com.byd.aeri.caranywhere` → 开 BYD App：不崩 → Android 17 可行（主线迁小米13）；崩 → 说明是通用反注入，小米13 以前能跑只因没勾作用域。
2. 3T 上试旧 LSPosed 1.9.2（备份在 `<TOOLS>/3t_backup/data_adb_before.tgz`：modules/zygisk_lsposed + lspd 旧配置）——预期也会崩，成本约 10 分钟。
3. 3T 上改走 **ZN 原生模块路线**（ZN 本层注入壳不拦）或研究壳检测点。

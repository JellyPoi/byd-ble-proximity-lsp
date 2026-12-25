# 11 · Android 15 登录后弹「非安全环境」：bouncy SDK 环境检测与 build 属性伪装

> 2026-12-25 00:08 → 00:20。承接 `docs/10`（A15 上 E2/E3 一次通过）。用户登录后 App 弹窗报非安全环境。

## 1. 现象
- 登录后进主页，弹系统样式对话框：**「当前为不安全环境，即将关闭APP，如有疑问请致电热线」**，按钮「关闭」（截图 `<LOCAL>/evidence/shots/s_byd_sec2.png`）。
- 进程不崩（pid 存活），只是被弹窗拦住。

## 2. 定位：文案来自哪里
- 从设备 pull 出 `resources.arsc`（5.6 MB），用 `aapt2 dump resources` 找文案，命中：

| 资源名 | 文本 |
|---|---|
| `string/bouncy_root_close` | 「当前为不安全环境，即将关闭APP，如有疑问请致电热线」← **就是弹的这个** |
| `string/bouncy_root_check` | 「检测到您在不安全环境下，请注意保护您的信息安全」 |
| `string/bouncy_integrity_check_tip` | 「检测到您当前APP源自未知来源，可能导致您信息泄露，请在官方应用市场下载正版APP…」 |
| `string/bouncy_hook_check_tip` | 「检测到您在HOOK环境下，请注意保护您的信息安全」 |

- 前缀 `bouncy_*` + logcat 里大量 `bangcle-tag: verification ok` → 这是**梆梆安全（Bangcle）的检测 SDK**（应用隐私政策里也写了「梆梆安全界面防劫持 sdk」）。
- 资源表导出办法（可复用）：`adb exec-out "su -c 'unzip -p <base.apk> resources.arsc'" > res.arsc`，配 `AndroidManifest.xml` 打成最小 zip 后 `aapt2 dump resources`。

## 3. 先排除「常规痕迹」（都对，不是原因）
- `/proc/<bydpid>/maps` 无 magisk/zygisk/lspd/proxmod 痕迹；`mountinfo` 无 magisk/zygisk/debug_ramdisk/lspd → ZN `just_umount` 生效、LSPosed 只有匿名段。
- Magisk App 包名已不可见（`pm list packages` 无 com.topjohnwu.magisk）。
- Magisk DenyList 含 BYD 全部 10 个进程（两套写法共 20 条）；ZN 配置同 A9 旧环境（denylist_enforce=2 just_umount / denylist_policy=0 / linker=1 / memory_type=1）。
- 不是 LSPosed 注入触发（A15 上壳本来就不杀，见 docs/10）。

## 4. 对照实验：到底哪个属性触发

| 步骤 | 改动（resetprop，内存值） | 结果 |
|---|---|---|
| 0 | 现状：`ro.build.type=userdebug`、`ro.build.tags=test-keys`、`ro.debuggable=1`、flavor/display.id 含 userdebug+test-keys、`ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0` | ❌ 弹窗 |
| 1 | 仅 boot 状态：`ro.boot.verifiedbootstate=green`、`ro.boot.flash.locked=1`、`ro.boot.vbmeta.device_state=locked` | ❌ 弹窗仍在（截图 `<LOCAL>/evidence/shots/s_step1.png`） |
| 2 | 再加 build 属性：`ro.build.type=user`、`ro.build.tags=release-keys`、`ro.debuggable=0`、`ro.build.flavor=lineage_oneplus3-user`、`ro.build.display.id=… release-keys`、以及 product/system/system_ext/vendor/vendor_dlkm/odm 的 `.build.type/.build.tags` 全改 user/release-keys | ✅ **弹窗消失**，主页车控正常（截图 `<LOCAL>/evidence/shots/s_step2b.png`） |

→ 触发点是 **LineageOS 的 userdebug / test-keys / debuggable=1 这组构建属性**（root/环境检测），光伪装 boot 状态不够。

## 5. 持久化：service.d 脚本

文件：`/data/adb/service.d/byd_env_spoof.sh`（0755 root:root；仓库副本 `components/env_spoof/byd_env_spoof.sh`）：

```sh
#!/system/bin/sh
RP=/product/bin/resetprop
[ -x "$RP" ] || RP=resetprop
$RP ro.boot.verifiedbootstate green
$RP ro.boot.flash.locked 1
$RP ro.boot.vbmeta.device_state locked
$RP ro.build.type user
$RP ro.build.tags release-keys
$RP ro.debuggable 0
$RP ro.build.flavor lineage_oneplus3-user
$RP ro.build.display.id "lineage_oneplus3-user 15 BP1A.250505.005 eng.arved release-keys"
$RP ro.product.build.type user
$RP ro.product.build.tags release-keys
$RP ro.system.build.type user
$RP ro.system.build.tags release-keys
$RP ro.system_ext.build.type user
$RP ro.system_ext.build.tags release-keys
$RP ro.vendor.build.type user
$RP ro.vendor.build.tags release-keys
$RP ro.vendor_dlkm.build.type user
$RP ro.vendor_dlkm.build.tags release-keys
$RP ro.odm.build.type user
$RP ro.odm.build.tags release-keys
```

- **回滚**：`su -c 'rm /data/adb/service.d/byd_env_spoof.sh'` + 重启（重启后属性回到 ROM 原值）。
- 重启后验证（00:19–00:20）：`ro.build.type=user`、`ro.build.tags=release-keys`、`ro.debuggable=0`、`verifiedbootstate=green`、`flash.locked=1`、`vbmeta.device_state=locked`；`getprop | grep -iE 'userdebug|test-keys'` 无输出；启动 BYD → 无弹窗、主页正常（截图 `<LOCAL>/evidence/shots/s_after_reboot3.png`）；BydProxMod v0.3 watch hooks 仍正常安装（`W installed rssi 17/17`、`BtSvc 17/18`（`triggerBtConnect` 报 miss，待查——e3 dump 里有该名，可能是父类/签名差异）、`ChanMgr 8/8`、`BleMgr 6/6`）。

## 6. 附：小米 13 上那三个模块与本问题的关系（用户问）

| 模块 | 实际作用 | 对 3T/BYD 这个弹窗 |
|---|---|---|
| Play Integrity Fork (osm0sis & chiteroman) | 伪造 Google Play Integrity 判定（Google Wallet / RCS / 用 Play Integrity 的 App），hook GMS/DroidGuard | 无关：BYD 不走 Play Integrity，3T 这台 LOS 也没有 GMS |
| RClone (NewFuture) | 开机自动管理 rclone 挂载（云盘 mount），不是隐藏模块 | 无关 |
| TEESimulator (JingMatrix) | 把选定 App 的硬件密钥认证（KeyStore/KeyMint attestation）重定向到进程内参考实现，骗过查 TEE 证书里 boot state 的「强完整性」检测 | 本次未用到；BYD 的 bouncy 检测看 build 属性，改属性即通过（没动 TEE）。若以后遇到走 KeyStore attestation 的检测，它才是对应工具；3T 上兼容性未测 |

→ 三个模块是给小米 13（HyperOS + GMS + Play Integrity 强检测场景）配的，不是 3T 的解；3T 当前生效的隐藏 = ZN just_umount + DenyList 10 进程 + Magisk App 已隐藏 + `byd_env_spoof.sh` 属性伪装。

## 7. 最终方案（00:28）：改用现成 Magisk 模块，自写脚本撤下

> 用户提出「有现成模块就用现成的，不必自己写脚本」。找到并实测了现成模块，结论是它能单独解决。

- 现成模块：**Hide UserDebug, Test-Keys and LineageOS**（`ezme-nodebug` v1，ez-me，2022-10，`Magisk-Modules-Alt-Repo/ezme-nodebug`，3.3 KB）。
  - `service.sh` 开机时：把当前所有值里含 `userdebug` / `test-keys` / `lineage_` 的属性收集起来改写（`userdebug→user`、`test-keys→release-keys`、去掉 `lineage_`）写进自己目录的 `system.prop`，`sleep 30` 后 `resetprop -n --file system.prop`；并 `resetprop --delete ro.lineage.*` 一组。
- 实测（**只装 ezme-nodebug、自写脚本移出 service.d**，00:26 重启，00:27 检查）：
  - `ro.build.type=user`、`ro.build.tags=release-keys`、`ro.build.flavor=oneplus3-user`、`ro.build.display.id=oneplus3-user 15 BP1A.250505.005 eng.arved release-keys`、`getprop | grep -cE 'userdebug|test-keys'` = 0
  - `ro.debuggable` 仍 = 1，`ro.boot.verifiedbootstate=orange`、`ro.boot.flash.locked=0`、`ro.boot.vbmeta.device_state` 为空 —— 模块不管这些
  - 启动 BYD（SeaLaunchActivity，pid 4590）→ **主页正常、无「不安全环境」弹窗**（`<LOCAL>/evidence/shots/s_ezme_only3.png`）；BydProxMod v0.3 watch 日志正常（`BtSvc.androidStartBleScan -> true`、`broadcastBtKeyScanFail(10)` 等）
- 结论：弹窗由 **userdebug / test-keys 那组构建属性**触发（不必动 `ro.debuggable`，也不必动 boot 状态/TEE）。最终采用现成模块；**自写脚本 `byd_env_spoof.sh` 已从设备删除**（仓库 `components/env_spoof/` 留档）。
- 注意事项：
  - 模块里 `sleep 30` 后才生效：开机后约 35–40 秒内启动 BYD 可能仍会碰到弹窗（等半分钟再开；该 ROM 上 BYD 开机不会自启）。
  - 模块会删 `ro.lineage.*` 并抹掉值里的 `lineage_` → 会影响 LineageOS OTA（作者说明：OTA 前禁用模块）。
  - 安装：`magisk --install-module` 在 Magisk 30.7 上落到 `/data/adb/modules_update/ezme-nodebug`，要手动 `mv` 到 `/data/adb/modules/` 再重启。
  - 回滚：Magisk 里移除该模块（或删 `/data/adb/modules/ezme-nodebug`）+ 重启。

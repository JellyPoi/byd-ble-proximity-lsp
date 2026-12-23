# byd_shell_patch (Zygisk Next 原生模块实验)

在 `com.byd.aeri.caranywhere`（含 `:tools` 等子进程）里给 `libDexHelper.so` 打补丁：
- 0x32cf0  kill_fn → ret（中和壳的「杀/上报」原语）
- 0x3380c/0x33810  ArtMethod::isHooked → mov w0,#0; ret
- 0x338a0/0x338a4  core hook check（≈sub_432774）→ mov w0,#0; ret

安装：`/data/adb/modules/byd_shell_patch/{module.prop, zygisk/arm64-v8a.so}`（chown 0:0, 755）。
需要 Zygisk Next 启用；配合 Vector 2.2 + BydProxModule 使用。偏移仅对 9.19.0（libDexHelper md5 eeeac344…）有效。
细节见 docs/09。

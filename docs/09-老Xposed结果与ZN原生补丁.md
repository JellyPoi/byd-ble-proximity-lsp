# 09 · 老 Xposed（EdXposed）失败 + ZN 原生补丁壳检测（进行中）2026-12-24 06:30–07:20

> 结论先说：EdXposed 也崩（所有 Xposed 实现全军覆没）。
> 已用「ZN 原生模块补丁 libDexHelper」拿到了**半成功**：主进程带 Vector + BydProxMod 存活 ≥90s（E2 注入日志 main=true），
> 但存在概率性崩溃（壳内部 ELF/maps 解析函数 0x7b308/0x7b358），:tools 子进程多次崩。稳定化未完成。

## 1. EdXposed（Riru）路线：不通
- Riru v26.1.7 只收 `modules/<id>/riru/lib64/*.so` 且要求 `moduleApiVersion 24..26`（v24 起 `init` 协议变了）。
  EdXposed v0.5.2.2 是旧三调协议（exports `init(void*)`，只接 Riru v23.x 的旧布局）。
- 降级 Riru **v23.9**（最后一代支持旧布局：`/data/adb/riru/modules/<id>/module.prop` + `/system/lib64/libriru_<id>.so`）：
  - Magisk 30.7 上能跑（`ro.dalvik.vm.native.bridge=libriruloader.so`，module system.prop 生效；需 `/sbin/.magisk/modules` 软链 → post-fs-data.d 脚本）。
  - `magisk --install-module` 会把包放进 `modules_update/`——必须手动移到 `modules/`（同之前 Riru v26 的坑）。
  - 启动后 `EdXposed` 日志正常（`Loaded edxp.dex` / `Installed EdXposed Service` / `registered package receiver`）。
- 配置（无 UI 办法）：`/data/misc/edxp_<rand>/0/conf/`:
  - `modules.list` = 一行模块 base.apk 路径（`/data/app/com.byd.proxmod-vqQqO_zOZh9YtTw4Dp3q_g==/base.apk`）
  - `com.byd.proxmod.conf` = 作用域（`com.byd.aeri.caranywhere`）；权限 0660 root:system。
- **结果**：注入 + 空模块（BydProxMod v0.1a）→ `BydProxMod: E2 injected ... main=true` 打出后 ~0.45s **同样 0x88c 崩**，寄存器签名完全一致
  （x1=0xb6a2888d, x3=0xffc303d1fb4b00f9, x7=0x1fffff, x11=0x100c, x13=4, x14=0xb9）→ 与框架实现无关。
- 另：EdXposed 空模块列表（不加载模块）时，被 zygote 继承的 `libriru_2761.so`/`libsandhook.edxp.so` 在场也崩（8127 例）→ 壳也看映射。

## 2. SMC：磁盘上的 libDexHelper.so 文本是加密的
- 磁盘文件（md5 `eeeac3443bf2ef554a818f8bfcbe74f0`，1070509 B）直接反汇编是垃圾：0x2d208 起与内存大面积不同（205,713/255k 字）。
- 从**正常运行**的 BYD 进程 `/proc/<pid>/mem` ds=4096 整段 dump（基址 = maps 中 offset 0 段起始），得到解密镜像（1,212,416 B）→ capstone 线性反汇编密度 100%。
- 抓取时机：进程刚起 10s 内（无 Xposed），`dd if=/proc/PID/mem bs=4096 skip=<base/4096> count=296`（busybox 算术 32 位会溢出，skip 用十进制）。

## 3. 壳的检测原语（偏移为 9.19 解密镜像，vaddr=0）
- **kill_fn** `0x32cf0`：签名 `(w0=category, w1=magic, w2=0xfff)`；`tst w8, w0`（w8=`*(*(0xd6dd8? 0x102dd8 链)+0x164)` 配置位图）→ 未启用则跳 `0x32f4c`：`mov x0,#0; mov sp,x0; mov x30,x0; br x12`（x12=(magic&0xfff)&~3 → 0x88c）。
- **xposed 类（category 0x80）**：3 条检测汇到 `0x55568`：`kill_fn(0x80, 0xb6a2888d, 0xfff)`：
  - `0x54cc0`: `getenv("CLASSPATH")` 非空且 len≥6
  - `0x54e50`: 两个栈上字符串比较相等
  - `0x55510`: `0x53a8c(w19,"libart.so",buf)` 返回 1
- **core check** `0x338a0`（= 看雪文章同族 `sub_432774`）：`(x0, code_addr, out_buf)` 返回 w0&1；调用者 `0x33868`、`0x3455c`、`0x53bbc`、`0x644fc`、`0x64538`、`0x645e0`（返回 0 时都跳「干净」分支，不读 out）。
- **isHooked** `0x3380c`：`FromReflectedMethod → entry → 0x338a0(0, entry, &buf)` → `return w0 & (buf[0]==0)`；无 bl 直接调用（JNI 注册）。
- **批检函数** `0x34144`（≈ `sub_433028`）：内含 FORTIFY kill trap `0x341bc/0x341c4`（`strlen(ptr,1)` 直接 abort — 见 §4.3）。
- 布局与公开分析（另一 app 的 libDexHelper，偏移 0x431bc4/0x4326e0/0x432774/0x433028…）逐项差 ~0x112c，模式完全吻合（`isHooked` 里 `cset w8,eq; and w0,w0,w8` 等）。

## 4. ZN 原生模块 `byd_shell_patch` v0.1（源码 `components/zn_shell_patch/`）
- 结构：`/data/adb/modules/byd_shell_patch/{module.prop, zygisk/arm64-v8a.so}`；标准 zygisk API v5 头（zygisk-module-sample），NDK r27c `aarch64-linux-android28-clang++ -shared -fPIC -O2 shellpatch.cpp -llog`。
- 逻辑：
  - `preAppSpecialize`：读 `args->nice_name`，**前缀** `com.byd.aeri.caranywhere` → 记 target；否则 `setOption(DLCLOSE_MODULE_LIBRARY)`。
  - `postAppSpecialize`：target → `pthread_create` watcher 线程。
  - ⚠️ **必须在 postAppSpecialize 起线程**：preAppSpecialize 里 `pthread_create` 会让 ZN 的 `set cleanns failed with 22` → zygote `selinux_android_setcontext ... Operation not permitted` → JNI FatalError → SIGABRT。
  - watcher：轮询 `/proc/self/maps`（2ms）找 `libDexHelper.so` offset=0 基址 → 等所有补丁位首字 == 解密后期望值（kill_fn 0x32cf0 期望 `d107c3ff`）→ `mprotect(page,RWX)` 写补丁 → 之后 6s 每 20ms 复验，变回非补丁值就重打。
  - 补丁表（v0.1 当前）：
    | 偏移 | 原字 | 写入 | 含义 |
    |---|---|---|---|
    | 0x32cf0 | d107c3ff | d65f03c0 | kill_fn → `ret` |
    | 0x3380c | a9be4ffc | 52800000 | isHooked → `mov w0,#0` |
    | 0x33810 | a9017bfd | d65f03c0 | `ret` |
    | 0x338a0 | a9ba6ffc | 52800000 | core check → `mov w0,#0` |
    | 0x338a4 | a90167fa | d65f03c0 | `ret` |
- 实测（07:11 开机后，ZN+Vector+本模块）：
  - ✅ 主进程 `com.byd.aeri.caranywhere`：Vector 加载 → `BydProxMod: E2 injected proc=com.byd.aeri.caranywhere pid=4642 main=true lpCl=true` → 5 个补丁全打上 → **存活 ≥90s**，`ResumedActivity=…TabManager`（前台）。E2 在这台 3T 上**第一次跑通**（有加载日志、无闪退）。
  - ✅ `:pushservice` 存活；❌ `:tools`（支付宝 LogServiceInToolsProcess）多次 SIGSEGV。
  - ❌ 概率性崩溃：4 次里 2 次进程在打补丁后 16–70ms 崩在 `libDexHelper+0x7b308/0x7b358`（ELF 符号解析/路径规则插入的大函数；`x19` 结构 count 字段变成指针低 32 位 `0xd47f23f6`→地址算到 0x73a3bxxxxx）。`x25` 节点含 `Lcom/sec…` 类名、栈上 `where/.e`+`data`。
  - 另一条旧崩溃（已规避）：FORTIFY strlen abort @0x341c4（打补丁抢在解密完成的同一毫秒 → 疑似自检/竞争）；加了 wait-decrypt 后未再出现。
- 未解问题 / 下一步：
  1. 0x7b308 崩溃根因：疑似壳对自身代码的完整性自检（我们改了 3 处 code bytes）或打补丁时机的竞争。可试：延迟 100–300ms 再打；只打 core check 不打 kill_fn；跳过该检查函数。
  2. `:tools` 子进程同因（补丁打了仍崩，同为 0x7b3xx 型）。
  3. 稳定后：`BydProxModule` 把 `DO_HOOKS=true` → E3 探测 BLE 类。

## 5. 设备当前状态（07:14）
- 已清理：Riru v23.9（riru-core）、EdXposed 模块、`/data/adb/riru`、post-fs-data.d 的 riru 软链脚本；frida-server 已 kill（二进制留在 /data/local/tmp/frida-server）。
- 已装/启用：ZYGISK Next 1.5.3（enable）、Vector 2.2（enable，`com.byd.proxmod` enabled + scope BYD）、`byd_shell_patch` v0.1。
- 残留未清：EdXposed Manager（`org.meowcat.edxposed.manager`）、`/data/adb/edxp`、`/data/misc/edxp_GfbTncg6pnnzz9vQ`、`/data/local/tmp/*` 若干。
- 备份：boot/recovery `<TOOLS>/3t_backup/boot_backup_30700_20261224.img` 等；`fix_dex2oat_flags.sh` 仍在。

## 6. 下午续测（13:47–14:05）：主进程能长期存活，但多数启动仍会崩 + E3 尝试未成功
- **长期存活实证**：07:11 那次的主进程 `pid 4642`（Vector + BydProxMod v0.1a + 三处补丁）一直活到 13:47 以后（**>6.5 小时**），
  期间 `ResumedActivity` 是 `…TabManager`，无新 tombstone；`:pushservice`(7972) 也同时存活。说明这条路在“过关后的稳态”下是可行的。
- **但启动过关率低**：多轮测试（每轮 force-stop + 重启 Activity，观察 22s）里主进程存活约 20–30%；`:tools` 子进程高频崩。
- **原子补丁（v0.4）+ 日志跳板**：把补丁改成原子写（64 位一次写两条指令；kill_fn 用 `ldr x16,#8; br x16`+字面量、先写字面量再写指令），避免半补丁状态；
  给 `kill_fn` 换成跳到我们 `kill_stub`（记录 `cat/magic/caller_off` 后返回）。
  - 日志显示：存活进程里确实会触发 **xposed 检测并调用 kill_fn**：`KILL cat=0x80 magic=0xb6a2888d a3=0xfff caller_off=0x55574`，被成功拦截。
  - 但多数崩溃发生在 **KILL 日志之前**（还有不走 kill_fn 的处置路径），或在拦截后约 2.4s 由 worker 线程崩。
- **剩余崩溃形态（tombstone 证据）**：
  1. **主线程、打补丁后 10–60ms**：pc=`libDexHelper+0x7b438`（`ldr x26,[x8,x24,lsl #3]`）或 `+0x7b358`（`str x25,[x9,w8,sxtw #3]`），
     都在同一个“路径/规则字符串解析 + 容器插入”代码区（0x7b180–0x7b37c 一带，外层还有 `0x7b380` 的入口）。
     该处 `vector` 容器结构在栈上、内容未初始化/损坏（count 字段读成了 0x6f…/0x48… 等随机值），
     fault addr 呈 `0x6fdxxxxx`（同一 boot 内多次完全相同低地址特征，如 0x6fdbd70e8b）或固定值 `0x7d8831eaf8`。
     固定 sp（如 `0x7fc546ea50`）→ 像是**确定性的某条代码路径用了一个未初始化的局部容器**，而非随机内存踩踏。
  2. **worker 线程、KILL 拦截后 ~2.4s**：`pc=0x3018dc9d40 / 0x3018ccdd40`（跳向非法地址），`lr` 指向 `libDexHelper+0xafd04`，
     对应 0xafd00 处的 `bl 0x2dcd0`（PLT trampoline，GOT 槽 0x101d40）。正常进程里该 GOT 值 = `base+0xaf5dc`（库内函数指针），
     崩溃时变成了 `0x3018dc9d40` → **GOT/内部函数指针表被破坏**（像壳自毁/反篡改处置，或内部状态已被破坏）。
  3. 偶发旧式 `0x88c`（xposed kill）仍见：发生在 watcher 尚未把 kill_fn 打上补丁的窗口（v0.3 等全部点一起就绪，v0.4 改为按点独立后就绪）。
- **E3 尝试（BydProxModule v0.2）**：`DO_HOOKS=true`、仅主进程 hook `Instrumentation.callApplicationOnCreate` 再 probe 9 个 BLE 类；
  装到 3T（`com.byd.proxmod` 新路径，Vector 自动更新 apk_path、enabled+scope 保持）。5 次尝试全部未成功：
  - 日志可见 `BydProxMod: E2 hook Instrumentation.callApplicationOnCreate installed`（说明 hook 本身安装成功），
    但随后 ~40ms 内主进程崩（4 次 fault `0x6fdb…` = 上述 0x7b358 型），第 5 次 0.44s 后 worker 线程 `0x88c` 崩。`probe` 从未执行到。
- **判断**：壳有**不止 kill_fn 的多套处置/自毁路径**（不走 kill_fn 的数据结构破坏、GOT 破坏、另有 0x88c 路径）。
  靠“补 3 个函数”已能把部分进程（尤其主进程）推过检测并长期运行，但无法让每次启动都稳定过关；规则树/容器那处更像“检测判定/上报数据组装”被中断后走入异常路径。
- **当前 3T 状态（已回干净基线）**：`zygisksu`（ZN）启用；`zygisk_vector`（Vector）与 `byd_shell_patch` 均带 `disable`；BYD 正常启动存活（pid 3938）。
  安装的 proxmod 为 v0.2（DO_HOOKS=true），Vector db 里 `com.byd.proxmod` 仍 enabled + scope BYD（Vector 已禁用故不会注入）。
  注意：`components/lsp_module/build.sh` 每次构建会清空 `build/`，v0.1/v0.1a 的 apk 已被覆盖删除（v0.2 在）。

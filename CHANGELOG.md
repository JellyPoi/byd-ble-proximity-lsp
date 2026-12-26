# Changelog

版本号规则（自 v0.17.0 起）：`versionName = major.minor.patch`，`versionCode = major*10000 + minor*100 + patch`；模块版本随 APK 同步。

## v0.21.0 — 2026-12-27

以「事实账本」替换旧的 armed/超时模型，修复 2026-12-26 晚车边/房间内日志暴露的误解锁、离开不上锁、白拉起与主动断链问题；同版补齐日志/诊断/锚点校验等交付项。

### 行为变化（请先读）

- **事实态 FK**：`UNKNOWN / IN_USE / LEFT_OBSERVED`，持久化到 `rt_fk`（旧版升级/新装默认 `UNKNOWN`）。解锁成功或连接后见 `lock=1` → `IN_USE`；真实离开证据 → `LEFT_OBSERVED`；**3 分钟超时、100 秒静默、无样本、自动回锁/行驶落锁都不会改变事实态或重新武装**（删除 silence re-arm 与 `LEFT_PI` 重武装）。
- **解锁守卫**：必须满足事实态可接近 + 先有「远→近」轨迹（弱样本/链路丢失后，连续 ≥2 条 PI 样本达到 `CONNECT_GATE`，或 LINK 快/普通档多帧）+ 当前会话的新鲜车况/锁态快照 + `lock==2`；`lock==1` 直接进入 `IN_USE` 不再发 9001。单条强样本（含 `BREAK_STRONG`）不再直接触发解锁/拉起。**不把「未上电」作为解锁条件**（车辆上电且已锁时，符合轨迹与锁态仍可解锁）。
- **离开判定（不依赖上电）**：① 非 G 主动的链路断开 + 近期运动；② 链路连续 3 帧 ≤ `LOCK_FIRE` + 相对同一链路基线下降 ≥ `max(8, |U-L|+2)` dB 且持续 ≥5 s + 60 s 安静期已过 + 近期运动；③ 无样本 ≥60 s + 近期运动 + 存在在场记忆（`IN_USE`）；车内弱信号（同一链路刚建立、下降不足）不算离开。`LEFT_OBSERVED` 后在任何状态都可发起上锁（含引擎重启恢复的 `IN_USE`）。
- **连接与链路**：解锁后保持链路；**除用户手动「断开」/总开关外，不再自动发送 DISCONNECT**（上锁成功/释放只发 `RSSI_STOP` 并解绑）；删除 G 的 10 秒让路与模块的 10 秒 `requestConnect` 串行化跳过；连接失败不再进入 30 秒 COOLDOWN，退避只节流重试、不阻塞解锁/上锁。
- **上锁与车况**：自动回锁/行驶落锁/实体钥匙锁车只记录，不再触发 `manual_lock`（不再断链/清状态）；官方 App 发送的 9002 回执只记录不改事实态；手动「上锁」按钮走完整锁流程并处理回执。成功上锁后若车况显示仍在上电/未熄火（`powerGear=3` 或 `readyLight>0` 且 `powerGear` 未知），通过 `proxguard_alert` 通知提醒手动下电；**不自动下电**。`gear_not_off(44)`/`conflict(66)`/`doorStates` 提醒沿用 v0.20.0。
- **CDM**：`onDeviceAppeared` 只作唤醒提示；未武装（非 `LEFT_OBSERVED` / 无轨迹 / `IN_USE`）时仅记日志，不进入 NEAR、不拉起官方 App。
- **省电空闲**：`ARMED` 且无 link/session 时连续 90 秒（60–120 s 窗口）无 PI 样本 → 停扫回 `IDLE`（仅省电，不改事实态、不判离开；下次 motion 再唤醒）；`IDLE` 时 `armed` 恒为 false，空闲时清除 backoff/lock/unlock/pending 等运行时残留。

### 新增与改进

- **车况读取**：读取模块 `LOCK` 事件 extras（`powerGear/readyLight/carStatus/desc`，可选 `speedKmh` 预留接口）并写入日志/状态；车速 >2 km/h 时禁止解锁（取不到速度时未知放行）。
- **日志**：三级切换（详细/日常/精简，默认日常；`usage-yyyyMMdd.log` 始终保留 7 天全量事件+5 秒快照）；`guard.log` 改为 512 KB 分片滚动（保留最近 7 片，不再整删）；解锁否决原因、FK 转换证据、离开证据快照、上锁提醒原因均写入日志。
- **诊断包导出**：App 内一键生成 zip（版本/锚点/派生值/开关/状态、`guard*.log`、7 天 usage、尽力读取的模块 logcat/LSPosed 日志尾部），MAC 仅保留尾 4 位、IPv4 打码，通过系统分享面板导出。
- **锚点硬校验**：越界输入拒绝应用并提示有效范围（`U/L ∈ [-100,-30]`，`L ∈ [U-17, U-7]`），界面实时预览派生阈值；不再静默回退默认值。
- **无 root 冷启动开关**：默认关；开启后跳过 `su` 回退与 `pidof` 诊断（UI 注明需 root，或官方 App 可后台拉起时才有意义）。
- **模块**：版本 0.21.0；移除官方 App `requestConnect` 串行化跳过；debug 构建独有只读出站帧探针（`BleMgr.send/sendV2`，默认关，`CMD dbg_send_probe` 开关，release 构建不含探针代码）。
- **诊断/错误文案**：`code=127` 时 `mLastError` 明确提示「未授权 root（请在 KernelSU/Magisk 允许 ProxGuard）」。
- 版本：`0.21.0` / `versionCode 2100` / 模块 `0.21.0`；单测 474 PASS（含五场日志回放与追加回归用例）。

### 已知边界

- 首次启用或升级后事实态为 `UNKNOWN`：需要一次「远离→靠近」轨迹（或手动解锁一次）建立资格；屏幕熄灭的首次 CDM 靠近不会自动解锁。
- 车况字段语义仅确认 `powerGear=3` 上电 / `1` 下电；`readyLight/carStatus` 仅记录，不作为解锁/上锁门槛。速度字段当前模块未暴露（按未知放行）。
- 上电状态下 9002 是否被车端以 44（电源挡位未关闭）拒绝需车边实测；两种结果都已兼容。
- 首次真实车边/息屏场景仍待验证（房间内/无车注入回归已通过）。

## v0.20.0 — 2026-12-26

- 指令失败码细分（`failReason`：ok/conflict 66/opt_fail 65/gear_not_off 44/fail）与解锁/上锁处理、通知文案。
- 9002 回执车门未关位掩码（`doorStates & 0x3F`）提醒。
- 官方 App `onSendBtKeyCmd` 观测（`APP_CMD`，仅记录）与高阶车控互斥等待。
- 修复/完善 v0.19.0 上锁策略：最多 2 发 9002 + `LOCKSTATE` 复核 + `proxguard_alert` 通知。

## v0.19.0 — 2026-12-26

- 最终上锁策略：9002 最多 2 次（每次等 3 s，间隔 1 s）→ 无回执发 `LOCKSTATE` 复核；复核仍未锁上/超时/断链时通过独立通知渠道 `proxguard_alert` 提醒手动确认；新增 `LockAlert`。

## v0.18.0 — 2026-12-26

- CDM 运动补触发（修复 30 秒延迟）；上锁重试理顺（3 秒超时、迟到 result 计成功、回调 lock=2 成功、lock=1 取消）。
- 版本号改为三段式（0.18.0 / 1800）。

## v0.17.0 — 2026-12-26

- CDM 误触发缓解：近 120 秒运动门槛 + CDM 失败递增退避/连续失败暂停；可选扫描恢复策略；三段版本号规则确立。

## v0.16 — 2026-12-26

- CDM 设备出现事件触发已知车 MAC 直连（息屏无扫描路径）；失败沿用 backoff/cooldown；`disappeared` 只记日志。

## v0.15 — 2026-12-26

- CompanionDeviceManager observe 权限与关联恢复；息屏设备出现事件首次生效。

## v0.11 – v0.14 — 2026-12-25/26

- 合包单 APK（守候端 + LSPosed 模块，同签名）；CDM 关联（WATCH profile）与权限修复；脱敏与防泄漏闸门。

# T-D1-IDLE —— 真深睡（`mState=IDLE`）下变体 a 复测摘要

- 时间：2026-12-25 05:38:01 – 05:48:03 CST（epoch 1798148281 → 1798148883，采样窗 600.7 s）
- 设备/环境：3T / LineageOS 22.2（Android 15）；屏熄 `mWakefulness=Dozing`；不充电（`USB powered: false`）；电量 82 % → 81 %
- 被测：探针 `com.byd.proxguard` v0.1-step5；**变体 a** = PendingIntent + service-UUID filter（`42594420-4155-544f-e0a9-e50e24dcca9e`），无 FGS，默认 ScanMode
- 原始过滤日志（窗口内 66 条 `ProxGuard: PI …`）：[`td1_idle_a.log`](td1_idle_a.log)

## 状态核验（前置 → 测试中 → 恢复）

| 时点 | `mForceIdle` | `mState` | `mLightState` | `mWakefulness` | 备注 |
|---|---|---|---|---|---|
| 05:37:35（force-idle 前） | — | `INACTIVE` | `IDLE` | `Dozing` | 基线（前一轮 T-D1 复测态） |
| 05:37:44（`dumpsys deviceidle force-idle` 后） | `true` | **`IDLE`** | `OVERRIDE` | `Dozing` | 提示 `Now forced in to deep idle mode` |
| 05:48:14（10 min 测试中/停扫时） | `true` | **`IDLE`** | `OVERRIDE` | `Dozing` | 全程未离开 IDLE |
| 05:48:36（`dumpsys deviceidle unforce` 后） | `false` | `IDLE` | `OVERRIDE` | `Dozing` | 强制标志已清；AOSP `exitForceIdleLocked()` 仅在 `mScreenOn` 时 `becomeActiveLocked` → 熄屏下状态停在 IDLE，点亮/移动后按正常 Doze 状态机退出 |

`dumpsys deviceidle whitelist | grep proxguard` = 0 条（全程无白名单）。

## dumpsys bluetooth_manager（com.byd.proxguard）

| 项 | 基线（05:37:36） | 测试后（05:48:14） | 差值 |
|---|---|---|---|
| LE scans (started/stopped) | 15 / 15 | 16 / 16 | +1 / +1 |
| Scan time active / suspend / total (ms) | 1,549,763 / 2,410,572 / 3,960,335 | 2,163,060 / 2,410,572 / 4,573,632 | **active +613,297**；**suspend +0**；total +613,297 |
| Total number of results | 538 | 606 | **+68**（窗口内日志 66 条） |

→ 深睡期间无 Suspended 增量，Active Time 全程增长，结果计数递增。

## PI 样本统计（`td1_idle_a.log`，n=66）

| 指标 | 值 |
|---|---|
| 条数 / 时长 | 66 条 / 600.7 s（≈6.6 条/min，均值间隔 9.2 s） |
| 唤醒延迟 `latMs` | min 12 / **中位 20** / p95 24.8 / max 25 ms |
| RSSI | min -101 / max -81 / 中位 -84.0 / 均值 -86.5 |
| 相邻样本间隔 | 中位 8.9 s / 均值 9.2 s / min 0.20 s / **max 31.6 s**；>15 s 共 16 次、>20 s 6 次、>25 s 4 次 |
| 簇（间隔 <2 s 归簇） | 44 簇，簇大小 1–3 条（1 条 24 簇 / 2 条 18 簇 / 3 条 2 簇，合计 66）；簇首间隔中位 13.8 s（min 2.6 / max 31.8） |
| 每分钟条数（第 0..10 min） | 4, 8, 7, 6, 8, 4, 5, 7, 8, 7, 2（末分钟为残段） |
| 广播内容 | 全部为 `BYD BLE3`，`**:**:**:XX:XX`，rec 前缀 `02010611069ecadc240ee5a9e04f54554120445942090942594420424c453307ff<CAR_MAC_HEX>00..` |

**最大间隔证据**：top 间隔（间隔 s，前条 RSSI，后条 RSSI）=
(31.6, -83, -83)、(28.3, -83, -89)、(27.6, -94, -90)、(26.6, -84, -83)、(23.1, -92, -84)、(22.7, -91, -84)。
→ 强信号（-83）也会出现 ~30 s 间隔（>3 个 10.24 s 周期），因此 docs/14 v0.7 取 `PI_NO_SAMPLE_GAP`=60 s（**只清窗/日志，不算「人已离开」、不 re-arm**）、静默重武装 ≥100 s；`PI_WIN` 去重仍按簇（<2 s 取最大）。

## 判据核对（同 T-D1 四条）

| # | 判据 | 结果 |
|---|---|---|
| 1 | 10 min PI 条数 ≥1 | ✅ 66 条（参考 INACTIVE 63 条） |
| 2 | dumpsys 不再 Suspended 占满 / Active Time 增长 | ✅ suspend 增量 0；active +613 s；results +68 |
| 3 | latMs 中位 ≤2 s / p95 ≤5 s | ✅ 中位 20 ms / p95 24.8 ms / max 25 ms |
| 4 | 全程 `mState=IDLE`、不充电、Dozing | ✅ `mForceIdle=true` + `mState=IDLE` 全程；`USB powered:false`；`mWakefulness=Dozing` |

**结论：T-D1-IDLE PASS（3T / LOS 22.2，单次 10 min）** —— 真深睡下 PI + service-UUID filter 扫描照常出结果，唤醒延迟与 INACTIVE 时同量级（中位 20 ms vs 18 ms）。

## 过程与恢复

- 测试前停掉上一轮扫描：`am broadcast -a com.byd.proxguard.CTL -n com.byd.proxguard/.CtlReceiver --es cmd scan_pending_stop`
- `adb shell dumpsys deviceidle force-idle` → 确认 `mState=IDLE` 后开扫（`--es filter uuid`）；同时设备端挂 720 s 看门狗做兜底 `unforce`（已执行）。
- 恢复：`scan_pending_stop` → `dumpsys deviceidle unforce`（`mForceIdle=false`）→ 删 `/data/local/tmp/td1_idle_unforce.log` → 确认 whitelist 无 `com.byd.proxguard`。

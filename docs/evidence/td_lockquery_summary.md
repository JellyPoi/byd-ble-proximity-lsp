# 车边锁态实测摘要（v0.8 / A7，2026-12-25 06:59–07:01，3T）

> 详细时间线与结论见 `docs/13` §18；原始模块日志在本机 `<LOCAL>/evidence/td_lockquery_raw_20261225.log`（不入库）。

| 项 | 实测 |
|---|---|
| 模块 | BydProxMod v0.8（`LOCK` 事件 / `LOCKSTATE` 查询 / `AUTH_OK` 自动查） |
| AUTH_OK 自动查询首帧回调 | `dt=1858 ms`，但该帧全 0 占位（`lock=-1`） |
| 真实锁态到达（lock=2） | 查询发出后约 **1.97 s** |
| `CMD lockstate`（有缓存时） | `dt=1132 ms`，`cached` 为上次车况 |
| 查询前缓存 | 首次 `cached=null`；之后 `cached=lock{2,2,2,2,Rear=2}` |
| 回调线程 / 进程 | `main` 线程、主进程 pid 16006 |
| lock 值 | `1=UNLOCK`（LF/RF/LR/RR=1）、`2=LOCKED`（LF/RF/LR/RR=2）；Rear 解锁时仍=2，不参与判定 |
| 过渡帧 | 车况帧里可能出现全 0（`lock=-1`）→ G 按 unknown 处理 |
| 9001 后官方是否自查车况 | **否**：`handleCmdSuccessResult(false,5,null)` 后无 `btInquiryCarCondition` 调用；车端主动推车况帧 → 回调 `lock=1` |
| 9001 链路时延 | 命令 07:00:40.417 → 回包 07:00:40.912（495 ms）→ `lock=1` 回调 07:00:41.609 |

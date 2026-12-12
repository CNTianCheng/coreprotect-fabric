# 容量与性能

本文把实测数字与代码里的开关固化下来，方便估算「这台服一年要多少磁盘、回档要多久、卡不卡 tick」。
数据来源：`CHANGELOG.md` 的 v1.9.2 / v1.9.0 条目、`.build-tools/perf/PERF-NOTES.md` §2 的 BenchWrite 实测，以及 `database/DatabaseManager.java` 的实现。

## 写入成本：v1.9.1 → v1.9.2 的 100 倍差距

v1.9.1 每写一行就是一个 `INSERT` + 一次 fsync（`synchronous=full`）；v1.9.2 起改成「先入队、再按批提交」：

- 队列：`ArrayBlockingQueue`，容量 65536 行（`DatabaseManager.java:239`）；
- 提交时机：凑满 `database.batchMaxRows`（默认 1000）**或** 等满 `database.batchIntervalMs`（默认 250 ms）——**先到者触发**，整批一个事务（`DatabaseManager.java` 的批量写注释 `:47-49`）；
- 提交线程：单写线程；读走独立读池（2–8 线程）。

实测（sqlite-jdbc 3.46.1.0，WAL，真实 `co_chat` 表结构，固定插入 4000 行，`.build-tools/perf/PERF-NOTES.md` §2）：

| 写入方式 | 总耗时 | 每行 | 单次最大停顿 |
| --- | --- | --- | --- |
| 逐行 autocommit，`synchronous=FULL`（＝v1.9.1 行为） | 2310–3876 ms | **578–969 µs** | 7.6–22.5 ms |
| 逐行 autocommit，`synchronous=NORMAL` | 209–275 ms | 52–69 µs | 2.9–5.9 ms |
| 每 500 行一个事务，FULL | 34–40 ms | 8.6–9.9 µs | 0.8 ms |
| 每 500 行一个事务，NORMAL | 21–33 ms | **5.3–8.3 µs** | 0.2–0.3 ms |

`CHANGELOG.md` v1.9.2 条目记录的口径是：**每行约 578–969 µs → 约 8.3 µs，fsync 从每秒 60 次降到每秒约 4 次**（60 行/秒的写入速度下，250 ms 一批＝4 批/秒＝4 次 fsync）。

换算：

- 每 10 万行 ≈ **0.83 秒**的数据库线程时间（8.3 µs × 100,000），分摊到后台写线程，不占主线程 tick；
- fsync **次数**由批大小决定，不是固定值：批大小 = `min(database.batchMaxRows, 写入速率 × database.batchIntervalMs)`（默认 1000 行 / 250 ms，`DatabaseManager.java:2285-2292`；一批一个事务见 `:2311-2402`），所以 **fsync 次数 = 行数 ÷ 批大小**。以 60 行/秒为例，每批 15 行 → 10 万行 ≈ **6,667 次 fsync**（≈4 次/秒，约 28 分钟写完）；写入越快批越大，满 1,000 行/批时 10 万行只要 **100 次**；
- 批量只降低 fsync 的**次数**，不改变单次 fsync 的磁盘代价（每次仍是把该事务的 WAL 落到盘上），所以机械盘上衡量的是「每秒几次 fsync」而不是「fsync 总量」；
- 若把 `database.syncMode` 改成 `normal`，每行还能再省约 1/3 的时间，代价是极端断电时可能丢最后一批（见下文「syncMode 的影响」）。

## 每 10 万行占多少磁盘

v1.9.0 起 schema 改成字典表（`co_name` / `co_world` / `co_action` / `co_state`），文本只存一次，日志表里只留 id。v1.9.0 条目给的实测口径：

| 指标 | 数值 |
| --- | --- |
| 迁移前体积（v2，41.7 万行） | 46.4 MB |
| 迁移后体积（v3 字典表，41.7 万行） | 24.3 MB（**-48%**） |
| 迁移过程中的临时峰值 | 48.6 MB → 25.2 MB |

每行多少字节，用本仓 **30 万行参考库**的实测值算（[storage-and-size.md](./storage-and-size.md) §B1–B2，`co_block` 30 万行、整库 26,234,880 B、空库基线 167,936 B）：

- **净行宽**（扣掉空库基线，只算数据与索引）：(26,234,880 − 167,936) / 300,000 = **86.9 B/行**；
- **整库口径**（含索引页与空库基线，容量预估用这个，最保守）：26,234,880 / 300,000 = **87.4 B/行**。

| 数据量 | v3 整库体积（约，87.4 B/行） |
| --- | ---: |
| 10 万行 | **8.7 MB** |
| 50 万行 | 44 MB |
| 100 万行 | 87 MB |
| 1000 万行 | 874 MB |

注意：

- 行的宽度差异很大：`co_chat`/`co_command` 带 256 字符以内的文本（`MAX_TEXT_LENGTH`，`CoreProtectFabric.java:262`），`co_block` 只有坐标+id+时间，同样 10 万行体积可以差 2–3 倍；
- 上表是**有效数据**体积（含索引页）；删除行后文件不会自动缩小，要靠 `VACUUM`（见下一节与 [operations.md](./operations.md#purge-runbook)）；
- 别和历史口径混用：**61.2 B/行**是 `OVERVIEW.md` v1.9.0 条目「整库 ÷ 行数」的旧样本口径（41.7 万行、24.32 MB），**65.4 B/行**是 storage-and-size.md §B2「只算 `co_block` 主表 + 两个热索引」的口径；本页的容量预估统一用 **87.4 B/行**（整库、含基线），三者分母不同；
- 热备文件 `<db>.backup` 是完整副本，规划磁盘时要额外算一份。

<a id="wal-checkpoint"></a>

## WAL 与 checkpoint

SQLite 在 WAL 模式下，写入先进 `<db>-wal`，checkpoint 时才合并回主库。

- **插件自己的 checkpoint**：每 `database.checkpointMinutes` 分钟（默认 10）在写线程执行一次 `PRAGMA wal_checkpoint(PASSIVE)`（`DatabaseManager.java:889-900`），失败只 WARN `WAL checkpoint failed`，不影响写入；
- **SQLite 自动 checkpoint**：页数超过 `wal_autocheckpoint` 阈值（SQLite 默认 1000 页，4 KiB 页约 4 MB）时会自己触发一次；
- **关服时**：`close()` 在关掉读连接之后执行 `PRAGMA wal_checkpoint(TRUNCATE)` 把 WAL 截断（`DatabaseManager.java:978-988`）；
- **压缩后**：`vacuumAsync()` 里也会 `wal_checkpoint(TRUNCATE)`（`:1866-1889`）。

所以正常情况下 `<db>-wal` 只有几 MB 到几十 MB，会周期性回落。**WAL 只涨不落**的常见原因：

1. 有一个长事务/未结束的读连接挡住 checkpoint（PASSIVE 不会打断读者）——重启可解；
2. 写线程持续满载，checkpoint 排队等着；
3. 手工删过 `-wal`/`-shm`，让文件状态不一致。

## 关键 PRAGMA 与其影响

`applyPragmas()`（`DatabaseManager.java:727-747`）在每次打开连接时设置：

| PRAGMA / 配置 | 值 | 影响 |
| --- | --- | --- |
| `busy_timeout` | `10000`（10 s） | 写锁冲突时最多等 10 秒，而不是立刻失败 |
| `cache_size` | `-database.cacheSizeMB×1024`（默认 128 → 约 128 MB 页缓存） | 调大=读命中率高、内存占用高；这是**每连接**的缓存 |
| `mmap_size` | `1073741824`（1 GiB，固定） | 读路径用 mmap 避免堆内拷贝；文件比 1 GiB 小就全映射 |
| `temp_store` | `MEMORY` | 临时表/排序走内存，大查询更快 |
| `journal_mode` | `WAL` | 读写不互斥；崩溃恢复需要 checkpoint |
| `synchronous` | 由 `database.syncMode` 决定（默认 `FULL`） | 见下 |

`database.syncMode` 的取值与代价（`syncModePragma()`，`DatabaseManager.java:754-765`；非法值会 WARN 并退回 `FULL`）：

| 值 | fsync 行为 | 适用 |
| --- | --- | --- |
| `full`（默认） | 每个事务 fsync 一次 WAL | 默认；一台服务器断电最多丢最后一批（≤250 ms 的数据） |
| `normal` | 只在 checkpoint 时 fsync | 写入快约 1/3；断电可能丢最后一批，文件不会损坏 |
| `off` | 几乎不 fsync | 只建议测试服 |
| `extra` | 比 full 更严格 | 一般不需要 |

`database.syncMode` 是**可以热改的**：改完 `/co reload`，`applySyncMode()` 会把新值应用到现有写连接，不用重启（`CoCommand.java:568-570`）。而 `database.cacheSizeMB`、`database.file`、`dataRetention.enabled`、`metrics.enabled` 必须重启（`/co reload` 会提示 `reload.restart_required`）。

## 读取与查询预算

- 读池线程数 `READ_THREADS = max(2, min(8, CPU 核数))`（`DatabaseManager.java:152`）；查询不阻塞写线程，也不阻塞主线程（回调回主线程输出）。
- `/co status` 的 8 张表计数有 20 秒总预算、每条 5 秒（`DatabaseManager.java:162-163`）；超时显示 `n/a` 而不是 0。
- 控制台/RCON 查询最多同步等 10 秒（`LookupService.java:93`），超时先回 `still_running`，结果晚些写进日志。
- 分页由 `lookup.maxLines` 决定（默认 10 行/页），`p:` 最大 1000 页（`ParamParser.java:19`）；想一次看多年记录就缩小 `t:` 或用 `a:`/`b:` 过滤，别靠大页码。

## 保留策略建议

1. **短周期**：`dataRetention.enabled=true`、`dataRetention.maxDays=30~90`。注意它**只在启动时执行一次**（`CoreProtectFabric.java:197-202`），所以要么定期重启，要么用 `/co purge` 手动清。
2. **长周期**：每月一次维护窗口，`/co purge t:365d`（或按需 `t:180d`），等压缩日志出现再放人。
3. **磁盘预算**：`数据库大小 × 3`——1 份主库 + 2 倍临时空间给 `VACUUM`/`VACUUM INTO`。低于这个值时压缩与热备都会被跳过（日志里有 `Skipping the database compaction` / `Skipping the database backup`）。
4. **备份**：模组的热备是**单份滚动**（`<db>.backup`，每 `database.backupMinutes` 覆盖一次，默认 6 小时），不能替代多份历史备份；重要服在维护窗口把 `.db`、`.db-wal`、`.db.backup` 一起复制走。
5. **批量参数**：写入量大（>200 行/秒）时把 `database.batchMaxRows` 调到 2000–5000、`database.batchIntervalMs` 保持 100–250，可进一步减少 fsync；代价是"最后 N 毫秒的数据"风险窗口变大。
6. **别在高峰跑 purge/压缩**：`VACUUM` 会长时间占用写线程（日志的 `took N ms` 就是实际耗时），建议在维护窗口执行。

## jar 体积

- v1.9.4 三棵树的成品 jar（`build/libs/coreprotect-fabric-*-1.9.4.jar`，与 GitHub release 资产同字节）实测：1.21 = **14,581,465 B**、1.21.11 = **14,579,149 B**、26.1.2 = **14,579,373 B**；
- 构成：其中 **98.15%** 是嵌套的驱动 `META-INF/jars/sqlite-jdbc-3.50.2.0.jar`（压缩后 14,309,044 B），模组自身代码只有 228,433 B（1.57%）——逐条目实测见 [storage-and-size.md](./storage-and-size.md) §A1；
- 体积与数据库无关，装哪个树都一样；
- 关于"jar 能不能更小、数据库能不能更省"的实测与提案，见 [storage-and-size.md](./storage-and-size.md)。

## 容量估算速查

```
有效行数 ≈ 日活跃记录行数 × 保留天数
主库容量 ≈ 有效行数 × 87.4 B（整库口径，含索引页与空库基线）
磁盘需求 ≈ 主库容量 × 3（1 份主库 + 2 倍 VACUUM / VACUUM INTO 临时空间）
```

例：一个 200 人在线的生存服，平均 40 行/秒写入、保留 90 天：

```
行数 ≈ 40 × 86400 × 90 ≈ 3.1 亿行
主库 ≈ 3.1e8 × 87.4 B ≈ 2.7e10 B ≈ 27 GB
磁盘需求 ≈ 27 GB × 3 ≈ 81 GB
```

这个量级下应当：缩短保留天数、对 `co_chat`/`co_command` 单独限流、把数据库放到 SSD，并按 [operations.md](./operations.md#purge-runbook) 定期 purge。

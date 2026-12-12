# 运维剧本

四套常用剧本：误炸恢复、玩家申诉查证、批量清理、日常巡检。命令细节见 [commands.md](./commands.md)，故障处置见 [troubleshooting.md](./troubleshooting.md)。

## 剧本一：误炸恢复

目标：用最少的时间把一片区域恢复到"炸之前"，并且保留反悔的手段。

### 1. 先查证，别急着动手

```
/co lookup r:20 t:10m a:-block
/co lookup r:20 t:10m a:#tnt
/co lookup r:20 t:10m a:chat
```

- `a:-block` 看被破坏的方块，`a:#tnt` 看 TNT 造成的记录，`a:chat` 看附近有没有人自曝（需要 `coreprotect.chat`）。
- 每行一般包含「时间 / 玩家 / 动作 / 方块 / 坐标」；聊天与命令文本最多记 256 个字符（`CoreProtectFabric.java:262` 的 `MAX_TEXT_LENGTH`）。
- 这一步既能确认破坏者，也能确认**时间窗口**——回档时用同一个 `t:` 才不会漏或多。

### 2. 记录坐标环

回档之前先写进值班记录：

```
区域：主城东侧农田  世界：overworld
X -120 .. -80   Z 300 .. 340   Y 62 .. 78
时间：2026-12-12 22:31 起 10 分钟
```

- 坐标环至少覆盖「会被影响的范围」，后面 `undo` 后悔、二次核验、写事故报告都靠它。
- 需要精确坐标时用 F3 或 `/co lookup` 输出里的坐标列。

### 3. 回档

```
/co rollback u:Steve t:10m r:20
```

- 站在现场执行，`r:` 以**你**为中心、只作用于你所在维度（`CoCommand.java:492-502`）；半径上限 1000，超了会被钳制并提示。
- 不确定范围就先小范围试：`/co rollback u:Steve t:10m r:8`，效果不对立刻 `/co undo`。
- 一次最多动 `rollback.maxBlocks`（默认 5000）个方块；超了会提示 `rollback.too_many`，需要分片回档（先 `r:` 小的，再分块）。
- 没有 `u:` 也可以回，但必须显式带 `t:` 或 `r:`（`CoCommand.java:461-468`），例如 `/co rollback t:10m r:20`（回所有人在这个范围内的改动）。

### 4. 不满意就 undo

```
/co undo
```

- 必须是**执行回档的那名玩家**在游戏里输入，且只能撤销**最近一次**；撤销记录在配置目录的 `coreprotect-fabric-undo.json`，关服重启后仍有效。
- 控制台/RCON/命令方块执行的回档**没有**撤销记录，`/co undo` 只会回 `There is nothing to undo.`（见 [troubleshooting.md](./troubleshooting.md#console-undo)）。
- 撤销前想再确认一遍，用 `/co lookup` 看当前状态，别连续 rollback / undo 来回折腾。

### 5. 收尾

- 用 `/co status` 确认写入队列正常（队列行数为 0 左右）。
- 把「查证 → 处理」写进事故记录：时间、玩家、坐标环、执行的命令、是否 undo。

## 剧本二：玩家申诉查证

目标：给出可复核的证据链，而不是"我觉得是他"。

```
/co lookup u:Steve t:2d
/co lookup u:Steve r:16 t:30m a:-block
/co lookup u:Steve t:2d a:chat
/co lookup u:Steve t:2d a:container
/co online Steve t:1d
```

- **方块**：`a:-block` 只看破坏、`a:+block` 只看放置；配合 `b:` 精确到方块类型（如 `b:chest`）。
- **容器**：`a:container`（或 `+container`/`-container`）看拿/放；告示牌用 `a:sign`。
- **聊天/命令**：`a:chat`、`a:command` 需要额外节点（默认等级 3/4），不是所有管理员都能看；文本里的 `§` 颜色码在记录前已被剥掉（v1.9.3）。
- **在线/会话**：`/co online <玩家>` 看该玩家最近的上线/下线会话。
- **现场核对**：`/co i` 开启检查模式后左键点方块，显示该坐标的完整历史；右键点容器看存取记录。
- **半径**：`r:` 需要你本人站在附近；申诉对象在别的维度时改用 `u:` + `t:`，不要用半径。

判读要点：

| 现象 | 可能含义 |
| --- | --- |
| 同一玩家短时间大量 `-block` 且无 `+block` | 典型破坏 |
| `-block` 后紧跟 `+block` 同一坐标 | 拆了重建，可能是正常施工 |
| `a:#tnt` / `a:#creeper` 记录 | 爆炸导致，未必是人为 |
| `a:#piston` 记录 | 红石/机械造成，回档需注意活塞成对行 |
| `a:chat` 里有"我炸的" | 直接证据，截图留档 |

证据留存：截图 `/co lookup` 输出（含时间与坐标列）+ 记录你执行过的命令；不要把 undo/rollback 当成"销毁证据"的操作先做掉。

<a id="purge-runbook"></a>

## 剧本三：批量清理（purge）

目标：把旧数据删掉、让文件真的变小，且过程中可回退。

> `/co purge` **不可撤销**，没有 undo。先备份。

### 1. 评估

```
/co status
```

看 8 张表的行数与文件路径/大小（`co_block` 通常占绝大多数）。对照 [performance.md](./performance.md) 的「每 10 万行约 5–6 MB」估算能回收多少。

### 2. 备份

停机备份（最稳）：

```powershell
# 停服后执行；.db-wal / .db-shm 也要一起复制
Copy-Item config/coreprotect.db* D:\backup\coreprotect-2026-12-12\ -Force
```

在线备份（不中断服务）：模组自带热备，每次启动后每隔 `database.backupMinutes`（默认 360 分钟＝6 小时）用 `VACUUM INTO` 生成 `<db>.backup`（`DatabaseManager.java:902-940`），只有一份、会被下一次覆盖；磁盘剩余不足 2 倍文件大小时会跳过并告警。想要多份历史就自己再复制。

### 3. 小范围试跑

```
/co purge t:180d b:stone e:Steve
```

- 先看回显的范围行（例如 `t:15552000s, b:stone, e:Steve`），确认筛对了；
- 先用小范围（`t:7d` 或 `b:` 限定）验证，再跑大范围。

### 4. 正式清理

```
/co purge t:90d
```

- `t:` 必填；`u:`/`a:`/`b:`/`e:`/`r:` 都会生效（v1.9.4 修复，`CoCommand.java:518-522`）；`p:` 对 purge 无效。
- 删除在**一个事务**里完成（`DatabaseManager.java:1739-1774`），失败整体回滚，不会出现"只删了一半表"。
- 完成后自动触发后台压缩：日志出现 `Database compacted: A MB -> B MB (freed C MB, took D ms).`；磁盘不足 2 倍文件大小时会跳过并告警（`DatabaseManager.java:1866-1870`）。
- 如果文件没变小：见 [troubleshooting.md](./troubleshooting.md#purge-not-shrinking)。

### 5. 长期策略

- 打开 `dataRetention.enabled=true`、`dataRetention.maxDays=N`：**只在启动时执行一次**（`CoreProtectFabric.java:197-202`），所以要么定期重启让策略生效，要么自己安排 `/co purge`。
- 数据量大的服建议固定维护窗口：停服 → 复制 `.db*` → 启动 → `/co purge t:90d` → 等压缩完成再放人。
- 不要用文件管理器直接删 `.db-wal`：那会把最近未 checkpoint 的记录丢掉。

## 剧本四：日常巡检

每天/每周跑一次 `/co status`，关注这几行：

| 行 | 正常 | 异常与含义 |
| --- | --- | --- |
| 表行数 | 平稳增长 | 某张表暴涨：`co_chat`/`co_command` 可加限流（v1.9.3 起命令/告示牌 60 条/分钟/人）；`co_entity` 暴涨看刷怪农场 |
| 保留策略 | 与你的设定一致 | 显示「关」但你期望自动清理：改 `dataRetention.enabled` 后重启 |
| 数据库（admin） | 指向 config 目录下的 `coreprotect.db` | 路径不对：`database.file` 被改过，或启动时用了别的 working dir |
| 日志开关（admin） | 该记的都 `on` | 被误关：`logging.*` 里对应项改回 `true` 再 `/co reload` |
| 写入统计（admin） | `队列` 接近 0，`丢弃` 为 0 | **`丢弃` 非 0 = 有记录永久丢了**，见下 |
| 权限组（admin） | 与你配置的组数一致 | 组数为 0 但你知道配了组：`permissionGroups.enabled` 没开 |

### `丢弃`（dropped）非 0 意味着什么

`writeStats()` 返回三元组「已提交批次数 / 队列中行数 / 已丢弃行数」（`DatabaseManager.java:2511-2516`）。丢弃只发生在两种情形：

1. **队列满**：写队列是 65536 行的有界队列（`DatabaseManager.java:239`），磁盘卡住时新行直接丢并计数（`:242-243`）；
2. **批量写连续失败**：连续 `MAX_FLUSH_FAILURES`（6）次失败后，这一批会被丢弃而不是无限重试（`DatabaseManager.java:166-172`），随后按 1s→2s→4s… 最多 30s 退避重试。

排查顺序：

1. 看服务器日志里 `[CoreProtect]` 的 WARN：磁盘满（`database or disk is full`）、只读挂载、`WAL checkpoint failed`；
2. `df -h` / Windows 资源监视器看 `config` 所在磁盘剩余——**至少留 2 倍数据库大小**给 VACUUM 和热备；
3. 检查是不是有别的进程在长时间锁住数据库文件（备份脚本、杀毒扫描）；
4. 队列持续增长但没丢弃：说明写入吞吐不够，调大 `database.batchMaxRows`、调小 `database.batchIntervalMs`，或把 `database.syncMode` 从 `full` 换成 `normal`（牺牲"一条都不丢"换吞吐，见 [performance.md](./performance.md)）；
5. 处理完重启一次，让保留策略与字典回收重新跑。

### 还要顺手看的三件事

- `logs/latest.log` 里搜 `[CoreProtect] Database backup`：确认热备在写（`Database backup written: … (N MB, took M ms)`），以及有没有 `Skipping the database backup`（磁盘不够）。
- 搜 `Rollback left N position(s) alone`：说明有回档跳过了未加载区块，需要再跑一次（见 [troubleshooting.md](./troubleshooting.md#rollback-unloaded-chunks)）。
- 搜 `Database integrity check`：崩溃后重启会做 `quick_check`，看到 `passed` 就没事；看到 `reported:` 或 `Corrupted files moved to` 立刻按排障文档处理。

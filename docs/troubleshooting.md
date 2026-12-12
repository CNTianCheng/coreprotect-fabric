# 排障手册

先做三件事：看日志、看 `/co status`、确认装的是哪棵树的 jar。

- 日志过滤：服务器日志里所有本模组的行都以 `[CoreProtect]` 开头，`grep '\[CoreProtect\]' logs/latest.log` 即可。
- 启动时一定会有 `[CoreProtect] Enabled. Database: <路径>, default language: <语言>`（`CoreProtectFabric.java:195-196`），拿它确认数据库文件到底在哪。
- 装错版本不会"降级运行"：`coreprotect-fabric-1.21` 的 `fabric.mod.json` 写死 `"minecraft": "1.21"`、`"java": ">=21"`、`"fabricloader": ">=0.16.9"`，把 1.21 的 jar 丢到 1.21.1/1.21.11 上会在启动期直接报依赖不满足或 mixin 目标缺失。

## mixin 加载失败

典型日志（Fabric 侧）：`Mixin apply for mod coreprotect failed`、`IncompatibleMixinException`、`NoSuchMethodError`、`NoSuchFieldError`，或者启动直接崩在 `net.coreprotect.fabric.mixin.*`。

原因与排查：

1. **版本/映射不匹配**。三棵树各自绑定自己的 MC 版本与映射（1.21 树：`yarn_mappings=1.21+build.9`、`loom 1.8.13`）；换版本必须换对应树的 jar。
2. **`coreprotect.mixins.json` 是 `required: true`、`injectors.defaultRequire: 1`**：任何一个注入点找不到就整体加载失败，不会静默降级。升级 MC 后先在开发机跑一遍 `./gradlew build` + `./gradlew runServer`。
3. **核对映射后的目标**：用 `javap` 反编译映射后的 jar 确认方法签名，再写 `@Inject`。历史教训：`defaultRequire` 曾被写成 0，注入点不匹配也会"成功"启动，但功能悄悄失效（见 [../CONTRIBUTING.md](../CONTRIBUTING.md) 的 "Hard-won rules"）。
4. **`compatibilityLevel` 跟 Java 版本走**：1.21 树是 `JAVA_21`（`src/main/resources/coreprotect.mixins.json` 的 `compatibilityLevel` 字段）；用 Java 25 构建的树必须同步改成 `JAVA_25`，否则 JVM 直接拒绝加载 mixin。

处理：换回与服务器版本一致的树 → 删除 `run/` 缓存重试 → 仍失败就带上完整启动日志与 `fabric.mod.json` 里的依赖块提单。

## 数据库打不开 / 只读

日志表现：

```
[CoreProtect] Failed to open the database <path> - block, container, item, ... will not be logged
[CoreProtect] Database open retry failed (N attempt(s) left): <reason>
```

- 打开失败会**自动重试 3 次、每 30 秒一次**（`DatabaseManager.java:175-176`、`:330-387`）；成功时会打印 `Database opened on retry (<path>).`。
- 文件级检查清单：
  1. 路径存在且可写：`config/`（Fabric 的配置目录）必须有写权限；容器里常见是挂载成只读；
  2. 磁盘没满（见下一节）；
  3. 没有别的进程占着 `coreprotect.db`（备份脚本、另一个服务器实例、杀毒软件扫描）；
  4. 文件不是从别的机器直接拷来的坏文件——崩溃后重启会跑 `PRAGMA quick_check`（`CoreProtectFabric.java:186-194`），失败时日志会出现 `Database integrity check reported: <detail>`。
- 只读数据库的典型报错是 SQLite 的 `attempt to write a readonly database`；此时查询还能用，但新记录会全部进 `丢弃`。
- **损坏自动处理**：quick_check 失败时会把 `.db` / `.db-wal` / `.db-shm` 移进 `<db>.corrupt-<时间戳>/`，然后按 `database.autoRestoreBackup`（默认 `true`）尝试用 `<db>.backup` 恢复；恢复不了就新建空库并提示（`DatabaseManager.java:811-875`）。日志关键字：`Corrupted files moved to`、`The corrupted copy is kept in`。
- 换库：改 `database.file` 后必须**重启**（`/co reload` 只能提示 `reload.restart_required`，不能换文件）。

## 磁盘满

- 症状：写入失败 → 队列积压 → `丢弃` 上涨；日志里出现 `database or disk is full`、`Database backup failed`、`Skipping the database backup: X MB free, Y MB needed`。
- 空间预算至少按「数据库大小 × 3」留：
  - `VACUUM`（purge 后压缩）需要 **2 倍**文件大小的临时空间，不够会跳过并告警（`DatabaseManager.java:1866-1870`）；
  - 热备 `VACUUM INTO` 再需要 2 倍（`DatabaseManager.java:902-940`），且 `<db>.backup` 本身是一份完整副本；
  - WAL 在 checkpoint 前也会占空间（见 [performance.md](./performance.md#wal-checkpoint)）。
- 紧急处置：停服 → 复制走 `<db>`、`<db>.backup` → 删除旧的 `<db>.corrupt-*` 目录与不再需要的 `.backup` → 启动 → `/co purge t:<更短的天数>`。
- 不要手工 `rm coreprotect.db-wal`：那会丢掉尚未 checkpoint 的记录，并可能让主库处于不一致状态。

<a id="queue-backlog"></a>

## 写队列积压

`/co status` 的「写入统计」三元组是「已提交批次数 / 队列中行数 / 已丢弃行数」（`DatabaseManager.java:2511-2516`）：

| 现象 | 含义 | 处理 |
| --- | --- | --- |
| 队列长期 > 0 且缓慢上涨 | 写入吞吐 < 记录速度（磁盘慢、`syncMode=full`、批量太小） | 调大 `database.batchMaxRows`、调小 `database.batchIntervalMs`；必要时 `database.syncMode=normal` |
| 队列接近 65536 | 队列快满（`DatabaseManager.java:239`），再满就开始丢 | 立刻减负：关掉非必要日志开关（`logging.chat` 等），或先 `/co purge` 降行数 |
| 丢弃 > 0 | **已有记录永久丢失** | 按上一节排查磁盘/权限；修好后重启 |
| 写入统计整行看不到 | 当前账号没有 `coreprotect.admin` | 用管理员账号或给节点 |

补充：批量写失败会按 1s→2s→4s… 最多 30s 退避重试（`DatabaseManager.java:166-172`），连续 6 次失败会丢弃当前批次；关服时最多等 30 秒把队列清空（`CoreProtectFabric.java` 关服钩子 → `database.close()`）。

<a id="rollback-unloaded-chunks"></a>

## 回档跳过未加载区块

日志：

```
[CoreProtect] Rollback left N position(s) alone because their chunk was not loaded; run the command again for those.
```

- 这是**预期行为**：未加载的区块不能安全修改，回档不会为了改方块而强行把区块加载进来（那会造成卡顿和"凭空加载"）。计数与这条警告都在 `RollbackManager.finish()` 里：`unloadedSkips` 累加后 `LOGGER.warn("Rollback left {} position(s) alone because their chunk was not loaded")`（`RollbackManager.java:569-573`），字段声明在 `:254-255`。
- 处理：让管理员/玩家站到那片区域，让区块加载后再执行一次同样的回档命令；或者分片、多次小半径回档。
- 同一节还可能出现活塞告警：活塞的成对行缺失时该位置会被跳过（`RollbackManager.java:574-578`），这类位置通常需要手工修。

<a id="console-undo"></a>

## 控制台 /co undo 返回 There is nothing to undo

**这是 v1.9.3 起就存在的既有设计，不是缺陷，不需要提单。**

- 撤销记录只对"玩家执行的回档/恢复"生成：`publishUndo()` 在操作者为 `null`（控制台、RCON、命令方块）时直接返回，不写记录（`RollbackManager.java:589-595`）。
- 因此控制台执行 `/co undo` 永远只会得到 `coreprotect.undo.empty`（显示为 `There is nothing to undo.`）。
- 另外，即使记录存在，撤销也只对**该玩家**生效：撤销记录存在 `Map<UUID, LastOperation> lastOperations`（`RollbackManager.java:116`），`publishUndo()` 以 `job.operator.getUuid()` 为键写入（`:591`），`startUndo()` / `isRunning()` 也用 `operator.getUuid()` 取（`:430`、`:467`，成功后 `:535` 移除），别人不能替他还原。

变通做法：

1. 让执行回档的管理员**在游戏里**执行 `/co undo`；
2. 或者让管理员在游戏里重新执行反向操作（`/co restore`，或再 `rollback` 一次）；
3. 控制台批处理场景下，把"回档 + 反向回档"写成成对的两条命令，别指望 undo。

## 其它常见现象

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 查询回 `still_running` | 控制台/RCON 查询超过 10 秒（`LookupService.java:93`） | 结果稍后会写进服务器日志；缩小 `t:`/`r:` 范围 |
| `/co lookup a:xxx` 报 `invalid_action` | `a:` 不在白名单（`LookupService.java:38-45`） | 用命令手册里的动作表拼写 |
| 控制台带 `r:` 被拒 | 半径必须有真实玩家做中心（`CoCommand.java:492-502`） | 改用 `t:`+`u:`/`b:` |
| `r:`/`p:` 提示被钳制 | 上限 1000（`ParamParser.java:17-19`） | 缩小范围或分页 |
| 回档没动任何方块，提示 `rollback.empty` | 过滤器没匹配到记录（时间窗、`u:` 拼错、`a:` 选错） | 先用 `/co lookup` 用同样参数验证 |
| `/co language xx` 报 `unknown_language` | 该语言文件不存在 | `/co language list` 看可用语言（内置 `en_us`/`zh_cn`/`zh_tw`/`ja_jp`/`ru_ru`） |
| 语言文件缺失 | 回退链是「玩家选择 → 配置默认 → `en_us`」（`i18n/Translator.java:27`） | 缺 `en_us` 会打 `Missing en_us language file!`，重新解压 jar 覆盖 |
| 更新检查失败 | GitHub API 限流/断网（`util/UpdateChecker.java`） | 不影响日志与回档；忽略或关掉 `updateCheck.enabled` |
| bStats 上报失败 | 出站被拦（`util/BStatsMetrics.java`） | 不影响功能；`metrics.enabled=false` 可关 |
| `/co status` 行数显示 `n/a` | 统计超过 20 秒预算（`DatabaseManager.java:162`） | 正常降级；大库上等一会儿再试 |
| purge 后文件没有变小 | 见下 | 见下 |

<a id="purge-not-shrinking"></a>

### purge 之后文件没有变小

1. 压缩被跳过：磁盘剩余不足 2 倍文件大小，日志有 `Skipping the database compaction`（`DatabaseManager.java:1866-1870`）→ 腾空间后重新执行一次 `/co purge` 或用 sqlite3 手工 `VACUUM`（停机时）；
2. 压缩只做了增量回收：`incremental_vacuum(2000)` 只回收 2000 页（`DatabaseManager.java:182`、`:1879`），空页多时要多跑几轮；
3. 索引与字典表占空间：`co_block` 的 `(wid,x,y,z)` 与 `(time,name_id)` 索引在数据删除后仍占页，需要 `VACUUM` 才会真正缩小；
4. `.db-wal` 还没 checkpoint：正常会在 10 分钟内被动 checkpoint（`database.checkpointMinutes`），停机时还会做一次 `wal_checkpoint(TRUNCATE)`（`DatabaseManager.java:978-988`）；
5. 你看到的是 `<db>.backup` 占的空间：那是热备副本，删掉即可（下一次热备会重新生成）。

## 报告问题要带什么

1. 三棵树中**哪一棵**、模组版本（`/co status` 第一行）、MC 版本、Java 版本、Fabric Loader / Fabric API 版本；
2. `/co status` 完整输出（打码路径即可）；
3. `logs/latest.log` 中所有 `[CoreProtect]` 行；
4. 复现命令的原文（含过滤器），以及期望结果与实际结果；
5. 数据库文件大小与 `config` 所在磁盘剩余空间。

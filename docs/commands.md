# 命令手册

适用于 **v1.9.4**（`coreprotect-fabric-1.21` / `-1.21.11` / `-26.1.2` 三棵树的命令完全一致）。
命令注册见 `coreprotect-fabric-1.21/src/main/java/net/coreprotect/fabric/command/CoCommand.java:42-98`，参数解析见同目录 `ParamParser.java`。

## 命令速查

| 命令 | 作用 | 权限节点（默认等级） |
| --- | --- | --- |
| `/co help` | 帮助 | `coreprotect.help`（公开） |
| `/co status` | 数据库与运行状态 | `coreprotect.status`（1） |
| `/co inspect` / `/co i` | 开关检查模式 | `coreprotect.inspect`（1） |
| `/co lookup [参数]` | 查询历史记录 | `coreprotect.lookup`（1），聊天/命令另需节点 |
| `/co online [玩家] [参数]` | 在线玩家 / 某玩家最近会话 | `coreprotect.online`（1） |
| `/co rollback [参数]` | 回档 | `coreprotect.rollback`（4） |
| `/co restore [参数]` | 恢复（反回档） | `coreprotect.restore`（4） |
| `/co undo` | 撤销上一次回档/恢复 | `coreprotect.undo`（4） |
| `/co purge t:<time> [参数]` | 永久清理旧数据 | `coreprotect.purge`（4） |
| `/co reload` | 重载配置 | `coreprotect.reload`（4） |
| `/co language [list\|<代码>]` | 查看/切换语言 | `coreprotect.language`（公开） |
| `/co debug natural` | 自然破坏判定诊断 | `coreprotect.debug`（4） |

> 括号里的数字是「默认权限等级」：`permissions.lookupLevel` 默认 1，`permissions.adminLevel` 默认 4（`config/CoreProtectConfig.java` 的 `permissions` 段）。用权限组（`permissionGroups`）或 LuckPerms 之类的桥接把 `coreprotect.<node>` 授给玩家即可，数值等级是第一套判定，节点是第二套。
>
> `/coreprotect` 是 `/co` 的别名（`CoCommand.java:98`）。

## 通用规则

1. **权限有两套判定，任一满足即放行**：先看数值等级（`permissions.lookupLevel` / `adminLevel` / `chatLevel` / `commandLevel`），不满足再查 `permissionGroups` 里的 `coreprotect.<node>` 名单（按 UUID；在线模式下也按名字，`util/Permissions.java:113-159`）。命令在各自分支里用 `Permissions.has(...)` 检查（例如 lookup 在选中 `a:chat` 时二次校验，`CoCommand.java:440`）。
2. **查询/回档都是异步的**：查询走读线程池，结果回调回主线程；回档/恢复/撤销以 4 ms 为一片在主线程推进（`rollback/RollbackManager.java:66-68`），所以大范围操作不会把服务器卡死，但也不会瞬间完成。
3. **控制台/RCON/命令方块**：
   - 带 `r:` 的命令会被拒绝（`coreprotect.error.radius_needs_player`，`CoCommand.java:492-502`），半径必须有真实玩家做中心。
   - `/co undo` 只能撤销**玩家**执行的回档（见下文「undo」一节），控制台执行只会得到 `There is nothing to undo.`。
   - 查询最长等 10 秒（`LookupService.java:93` 的 `CONSOLE_TIMEOUT_MS`），超时先回 `still_running`，结果稍后写进服务器日志。
4. **同一执行者同一时刻只能有一个回档任务**（`error.busy`）；控制台/RCON/命令方块共用同一个「操作者」，彼此也算同一个执行者（`RollbackManager.java:466-471`）。
5. **裸数字 token**：不带冒号的数字会被当作页码（`ParamParser.java:74-85`），例如 `/co lookup u:Steve 2` 等于 `p:2`。

## /co help

```
/co help
```

- 参数：无。
- 权限：公开（`util/Permissions.java:42` 的 `PUBLIC_NODES` 含 `help`）。
- 行为：输出命令清单与「权限等级」说明（`CoCommand.java:47`）；裸 `/co` 也走这里（`:46`）。
- 示例：`/co help`

<a id="co-status"></a>

## /co status

```
/co status
```

- 参数：无。
- 权限：`coreprotect.status`（默认等级 1）；带 `coreprotect.admin` 时额外显示数据库路径、日志开关与写入统计（`CoCommand.java:277`）。
- 输出字段（`CoCommand.java:270-330`）：
  | 字段 | 含义 | 谁能看到 |
  | --- | --- | --- |
  | 版本 | 模组版本 `1.9.4` | 所有人 |
  | 表行数 | 8 张日志表的行数：`co_block`、`co_container`、`co_item`、`co_sign`、`co_entity`、`co_session`、`co_command`、`co_chat`（`DatabaseManager.java:149-150`；失败的行显示 `n/a`） | 所有人 |
  | 语言 | 默认语言与可用语言列表 | 所有人 |
  | 保留策略 | `dataRetention` 开/关与实际天数 | 所有人 |
  | 数据库 | SQLite 文件的绝对路径 | `coreprotect.admin` |
  | 日志开关 | 11 个 `logging.*` 开关（block/container/entity/chat/command/session/natural/hopper/dispenser/item/signEdit） | `coreprotect.admin` |
  | 权限组 | `permissionGroups` 开/关与组数（`Permissions.groupCount()`） | `coreprotect.admin` |
  | 写入统计 | 已提交批次数 / 队列中行数 / 已丢弃行数（`DatabaseManager.java:2511-2516` 的 `writeStats()`） | `coreprotect.admin` |

  没有详细权限时，最后一行只提示 `coreprotect.status.restricted`（附带 `permissions.adminLevel`）。
- 示例：`/co status`
- 注意：行数统计有 20 秒预算（`DatabaseManager.java:162` 的 `COUNTS_BUDGET_NANOS`），大库上可能显示 `n/a`，这是查询失败/超时后的正常降级（`CoCommand.java:286-294`），不是数据库坏了；队列行数持续不为 0 时看 [troubleshooting.md](./troubleshooting.md#queue-backlog)。

## /co inspect 与 /co i

```
/co inspect [on|off]
/co i [on|off]
```

- 参数：可选 `on` / `off`；省略即切换（`CoCommand.java:45-58` 的 `toggle()`）。
- 权限：`coreprotect.inspect`（默认等级 1）。
- 行为（`inspect/Inspector.java`）：开启后，
  - 左键点击方块 → 显示该坐标的方块历史（`showBlockHistory`，`:69`）；
  - 右键点击容器/附近 → 显示相邻方块的记录（`showAdjacentHistory`，`:117`）；
  - 放置方块时也会顺手查询该位置（`lookupForBlock`，`:124`）。
  - 提示标题使用 `coreprotect.inspect.*` 文案（如容器标题 `inspect.container.header`）。
- 示例：`/co i`，然后左键点一下被炸的位置。

## /co lookup

```
/co lookup [u:<玩家>] [t:<时长>] [a:<动作>] [r:<半径>] [b:<方块>] [e:<排除>] [p:<页码>]
```

- 参数：全部可选。默认时间窗口为 `lookup.defaultTimeSeconds`（默认 604800 秒＝7 天，`ParamParser.java:60-62`）；默认动作 `block`；默认第 1 页。
- 权限：`coreprotect.lookup`（默认等级 1）。查询聊天/命令记录时按所选动作再校验一次更细的节点（`CoCommand.java:440`）：`a:chat` 需要 `coreprotect.chat`（默认等级 `permissions.chatLevel`＝3），`a:command` 需要 `coreprotect.command`（默认等级 `permissions.commandLevel`＝4）。这样「能查方块」的人不会顺带看到别人的私聊。
- 行为：按时间倒序分页输出；每页行数由 `lookup.maxLines`（默认 10）决定；`r:` 以玩家为中心并限定在玩家所在维度（`CoCommand.java:444`、`:492-502`）。
- 示例：
  - `/co lookup u:Steve t:1h` —— Steve 最近一小时
  - `/co lookup r:15 t:10m a:-block` —— 身边 15 格内最近十分钟被破坏的方块
  - `/co lookup a:chat u:Steve p:2` —— 第 2 页聊天记录
- 常见错误：`u:` 拼错人名不会报错，只会是空结果；`a:` 不在白名单里会报 `coreprotect.error.invalid_action`（`LookupService.java:68-73`）。

## /co online

```
/co online [<玩家>] [t:<时长>] [p:<页码>]
```

- 参数：不带参数列出当前在线玩家；带玩家名时显示该玩家最近的会话记录。裸的非数字 token 会被当成玩家名（`ParamParser.parse(raw, defaultTime, bareAsUser=true)`）。
- 权限：`coreprotect.online`（默认等级 1）。
- 行为见 `CoCommand.java:349-394`；会话数据来自 `co_session` 表。
- 示例：`/co online`、`/co online Steve t:1d`

## /co rollback

```
/co rollback [u:<玩家>] [t:<时长>] [r:<半径>] [a:<动作>] [b:<方块>] [e:<排除>]
```

- 参数：**`u:` 可省略**，但此时必须显式给出 `t:` 或 `r:`（`CoCommand.java:461-468`）；否则报 `coreprotect.error.missing_user`。
  > 这条规则是 v1.9.4 的修复点：解析器会预填 7 天窗口，旧实现因此把 `/co rollback b:stone` 当成「回档所有人最近一周的石头」（`CoCommand.java:456-460` 的注释）。
- 权限：`coreprotect.rollback`（默认等级 4）。
- 行为：查询在读线程池执行，方块修改在主线程按 4 ms 切片推进（`RollbackManager.java:66-68`）；完成时报告处理数量；没有可回档的记录时提示 `rollback.empty`；一次性目标超过 `rollback.maxBlocks`（默认 5000）时提示 `rollback.too_many`（`RollbackManager.java:284-285`、`:327`）。
- 记录坐标环：回档前先把范围记进值班记录（如「主城 x -120..-80, z 300..340, y 60..90」），后面 undo 或二次核验都靠它。
- 示例：
  - `/co rollback u:Steve t:1h` —— 撤销 Steve 最近一小时的全部改动
  - `/co rollback u:Steve t:30m r:25 b:tnt` —— 只回掉 25 格内的 tnt 方块
  - `/co rollback t:10m r:10` —— 无 `u:`，但有显式 `t:` 和 `r:`，合法
- 变通：`r:` 需要玩家执行；控制台请改用 `t:` + `u:`/`b:` 组合，或让管理员小号站在现场执行。

## /co restore

```
/co restore [u:<玩家>] [t:<时长>] [r:<半径>] [a:<动作>] [b:<方块>] [e:<排除>]
```

- 参数与权限同 `rollback`（节点 `coreprotect.restore`，默认等级 4）。
- 行为：`rollback` 的逆操作，把记录里的 `old`/`new` 对调后重放（`CoCommand.java:448-477`，`isRestore=true`）。
- 示例：`/co restore u:Steve t:1h`（把刚才回掉的东西放回去）

## /co undo

```
/co undo
```

- 参数：无。
- 权限：`coreprotect.undo`（默认等级 4）。
- 行为：
  - 只能撤销**玩家**执行的上一次 `rollback`/`restore`；撤销数据写在配置目录的 `coreprotect-fabric-undo.json`（`RollbackManager.java:71-72`、`:1370`），回档进行中最多每 5 秒重写一次（`:516-523`，后台线程），结束与关服时再落盘（`:463`、`:536`），写临时文件后原子替换（`:1413-1429`），重启后仍在。
  - **控制台 / RCON / 命令方块执行的回档不会产生撤销记录**：`publishUndo()` 在 `job.operator == null` 时直接返回（`RollbackManager.java:589-595`）。因此在控制台执行 `/co undo` 只会得到 `There is nothing to undo.`。这是 v1.9.3 起就存在的既有设计，不是缺陷；详见 [troubleshooting.md](./troubleshooting.md#console-undo)。
  - 撤销成功后才删除记录；失败会保留，可重试（`RollbackManager.java:528-542`）。
- 示例：`/co undo`（由执行回档的那名管理员在游戏里输入）

## /co purge

```
/co purge t:<时长> [u:<玩家>] [a:<动作>] [b:<方块>] [e:<排除>] [r:<半径>]
```

- 参数：`t:` **必填**（`CoCommand.java:512-515`，报 `coreprotect.purge.require_time`）。`u:`、`a:`、`b:`、`e:`、`r:` 可选，且**全部生效**——v1.9.4 修掉了「`/co purge u:Steve t:1d` 把所有人的数据都删了」的旧缺陷（`CoCommand.java:518-521` 的注释，审计项 L4-01）。`p:` 可以解析但对 purge 没有意义。
- 权限：`coreprotect.purge`（默认等级 4）。
- 行为：
  1. 先回显生效范围，例如 `t:86400s, u:Steve`（`CoCommand.java:522`、`:542-551`）；
  2. 在**一个事务**里删除 8 张表中满足条件的行（`DatabaseManager.java:1739-1774`），失败整体回滚；
  3. 回收不再被引用的字典项（`co_name`/`co_world`/`co_action`/`co_state`）并清空 id 缓存；
  4. 完成后后台触发一次压缩（`vacuumAsync()`，`DatabaseManager.java:1859-1889`），日志打印 `Database compacted: A MB -> B MB (freed C MB, took D ms).`，日志磁盘不足 2 倍文件大小时会跳过并告警。
- 不可逆：purge 没有 undo。执行前先备份（见 [operations.md](./operations.md#purge-runbook)）。
- 示例：
  - `/co purge t:90d` —— 删除 90 天前的全部记录
  - `/co purge t:30d u:Steve` —— 只删 Steve 30 天前的记录
  - `/co purge t:7d b:stone e:Steve` —— 删 7 天前的石头记录，保留 Steve 的
- 常见错误：漏 `t:` → `purge.require_time`；控制台带 `r:` → `radius_needs_player`；DELETE 失败 → `coreprotect.purge.failed`（写问题，不是查询问题）。

## /co reload

```
/co reload
```

- 参数：无。
- 权限：`coreprotect.reload`（默认等级 4）。
- 行为（`CoCommand.java:553-579`）：
  - 重新读取 `config/coreprotect-fabric.json`；文件坏了会报 `reload.failed` 并保留旧值（不会「假成功」）；
  - 重载语言文件；
  - 重新应用 `database.syncMode` 到现有连接（不需要重启）；
  - 对只能在启动时生效的项（`database.cacheSizeMB`、`database.file`、`dataRetention.enabled`、`metrics.enabled`）追加提示 `reload.restart_required`。
- 示例：`/co reload`

## /co language

```
/co language            # 显示当前语言与可选列表
/co language list       # 只列可选语言
/co language zh_cn      # 切换语言
/co language auto       # 跟随客户端/default 重置
```

- 权限：公开（`coreprotect.language` 在 `PUBLIC_NODES` 里）。
- 行为（`CoCommand.java:587-620`）：使用 `coreprotect.language.current` / `.list` / `.set` / `.reset` 文案；玩家选择写入 `co_user`/`co_user_uuid`（按 UUID 存，改名不丢）；控制台执行切换会报 `player_only`（只有 `language` / `language list` 能在控制台看）。
- 内置语言：`en_us`、`zh_cn`、`zh_tw`、`ja_jp`、`ru_ru`（`src/main/resources/assets/coreprotect/lang/`）。
- 示例：`/co language zh_cn`

## /co debug natural

```
/co debug natural
```

- 参数：`natural`（固定子命令；**没有** `stopwatch` 子命令——v1.9.4 的命令树里只有 `debug natural`，`CoCommand.java:92-94`）。
- 权限：`coreprotect.debug`（默认等级 4）。
- 行为（`CoCommand.java:637-675`）：
  1. 先提示这会**在主世界出生点放置真实场景**（`natural_warning`）；
  2. 以出生点为中心强制加载周边区块（`baseX-1..baseX+1`、`baseZ-1..baseZ+2`，即 3×4 个区块，`:654-658`）；
  3. 摆放羊毛+火、火把+水、TNT、漏斗→箱子、通电投掷器/发射器、活塞推羊毛等场景（`:678-730`），用来核对自然破坏/活塞/容器的判定与记录；
  4. 60 秒后释放强加载（`:667-671`），避免强制区块永久写进存档。
- ⚠️ 会真的改世界：请只在测试服或临时世界执行，不要在正式服的主世界出生点跑。
- 示例：`/co debug natural`

---

<a id="filters"></a>

# 过滤器

七个键由 `ParamParser.java:88-127` 的 `switch` 统一解析：`u:`、`t:`、`a:`、`r:`、`b:`、`e:`、`p:`。任何其它键（比如 `w:dimension`）都会走到 `default` 分支，报 `coreprotect.error.invalid_param`——**目前没有维度过滤**（见 [compatibility.md](./compatibility.md)）。

## u: 玩家

- 语义：限定操作者。查询 SQL 是 `name_id IN (SELECT id FROM co_name WHERE name = ? COLLATE NOCASE)`（`DatabaseManager.java:1933-1946`），即按记录里的玩家名匹配、**大小写不敏感**。
- 大小写：`u:Steve`、`u:steve`、`u:STEVE` 等价。
- 通配：**不支持**（`u:` 不做 LIKE 匹配）；改名后的旧记录仍记在旧名字下，需要按旧名字查。
- 示例：`u:Steve`

## t: 时间

- 语义：以「现在」为终点向前回溯的窗口；内部被换算成 `now - 时长` 的时间戳下界。
- 语法（`TimeUtil.java:10-11`、`:24-53`）：
  - 纯数字＝秒：`t:3600`；
  - 组合：`w` 周、`d` 天、`h` 小时、`m` 分钟、`s` 秒，顺序必须 `w→d→h→m→s`，可省略中间项：`t:2d12h`、`t:1h30m`、`t:7d`；
  - 输入先 `trim()` + `toLowerCase()`，所以 `t:1M` 是 **1 分钟**（没有「月」单位），`t:2H` 等价 `2h`；
  - 溢出、负数、`t:0`、乱序（如 `t:30m2h`）都会报 `coreprotect.error.invalid_time`。
- 默认值：`lookup`/`rollback`/`restore` 不写 `t:` 时用 `lookup.defaultTimeSeconds`（默认 604800＝7 天）；`purge` 不写 `t:` 直接拒绝（`CoCommand.java:512-515`）。
- 示例：`t:30m`、`t:7d`、`t:3600`

## a: 动作

- 语义：限定记录类型；默认 `block`。
- 可取值（`LookupService.java:38-45`，大小写不敏感、写入时转小写）：
  - 方块：`block`（所有方块类记录）、`+block`（放置）、`-block`（破坏）；
  - 容器：`container`、`+container`、`-container`、`#container`；
  - 实体：`kill`/`kills`、`#kill`/`#kills`、`death`、`#death`；
  - 交互：`chat`、`#chat`、`command`、`#command`、`session`、`+session`、`-session`、`#session`；
  - 物品：`item`、`+item`、`-item`、`#item`；
  - 告示牌：`sign`、`#sign`。
- `#` 形式是「原因」过滤（`LookupService.java:52-55` 的 `KNOWN_HASH_ACTIONS`）：`#explosion`、`#creeper`、`#tnt`、`#wither`、`#end_crystal`、`#enderman`、`#piston`、`#water`、`#lava`、`#fluid`、`#fire`、`#decay`、`#hopper`、`#dropper`、`#dispenser`，以及上面列出的 `#container`/`#kill`/`#kills`/`#death`/`#chat`/`#command`/`#session`/`#item`/`#sign`。
- 不在白名单 → `coreprotect.error.invalid_action`（`LookupService.java:68-73`；v1.9.4 不再静默返回空结果）。
- 示例：`a:-block`、`a:#tnt`、`a:chat`、`a:+container`

## r: 半径

- 语义：以**执行者本人**为中心、球形半径内；同时限定在执行者所在维度（`CoCommand.java:492-502`）。
- 取值：1–1000（`ParamParser.java:17` 的 `MAX_RADIUS`）；超过 1000 会被钳制并附 `notice.radius_clamped`；`r:0`/负数 → `invalid_radius`。
- 控制台/RCON/命令方块执行带 `r:` 的命令会被拒绝（`error.radius_needs_player`），不再像旧版那样悄悄用 `(0,0,0)`。
- 只对**有坐标的表**（方块、容器、物品、告示牌、实体）生效；聊天/命令/会话没有坐标，`r:` 对它们不起作用（只会记一条一次性提示）。
- 示例：`r:25`

## b: 方块 / 物品 / 实体

- 语义：只保留「新状态」匹配的方块记录，或匹配的物品/实体数据行。
- 匹配规则（`DatabaseManager.java:2058-2063`、`:2009-2020` 的 `likeEscape`）：最终语句是 `col LIKE '%值%' ESCAPE '\'`，即**子串包含**匹配；输入里的 `%`、`_`、`\` 一律被转义成字面量（v1.9.4 起），所以过滤值**不支持通配符**——`b:stone` 能命中 `minecraft:stone`（子串），`b:sto%` 则命中「名字里真的带 `sto%` 的方块」。需要「一个名字的多种变体」时，用多个 `b:` 参数分别查，或用 `a:` + `b:` 组合。
- 名字可带命名空间：`b:minecraft:stone` 等价于 `b:stone`（存储时已是 `minecraft:stone`）。
- 大小写不敏感（写入前 `toLowerCase()`）。
- 告示牌/容器等表里应用不到 `b:` 时会记一条一次性提示，不报错。
- 示例：`b:stone`、`b:tnt`、`b:oak_log`、`b:minecraft:chest`

## e: 排除

- 语义：`b:` 的反向版本，同时也能排除方块名、物品/实体名与**玩家名**（玩家维度的排除见 `DatabaseManager.java:1944-1946`，`name_id NOT IN (… COLLATE NOCASE)`）。
- 匹配规则与 `b:` 相同（`LIKE … ESCAPE '\'` 子串包含，`%`/`_`/`\` 被转义为字面量，`DatabaseManager.java:2064-2073`）。
- 示例：`e:water`、`e:Steve`（排除 Steve 的所有改动）、`e:air`

## p: 页码

- 语义：查询结果分页。取值 1–1000（`ParamParser.java:19` 的 `MAX_PAGE`）；超限钳制并附 `notice.page_clamped`。
- 每页行数由 `lookup.maxLines` 决定（默认 10，范围 1–1000）。
- 只对 `lookup`（以及 `online`）有意义；对 `rollback`/`restore`/`purge` 解析通过但无效果。

## 哪些命令接受哪些键

| 命令 | u: | t: | a: | r: | b: | e: | p: |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `lookup` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| `online` | —（裸名字） | ✅ | — | — | — | — | ✅ |
| `rollback` | ✅（可省略） | ✅ | ✅ | ✅ | ✅ | ✅ | —（解析但无效） |
| `restore` | ✅（可省略） | ✅ | ✅ | ✅ | ✅ | ✅ | —（解析但无效） |
| `purge` | ✅ | ✅（必填） | ✅ | ✅ | ✅ | ✅ | —（解析但无效） |

- 「—（解析但无效）」：解析器共用一套键，所以不会报错，但该命令不会用到这个值。
- 各命令的键集合常量在 `CoCommand.java:114-122`：`LOOKUP_KEYS`、`ROLLBACK_KEYS`、`PURGE_KEYS`、`ONLINE_KEYS`——它们决定 Tab 补全建议；`purge` 的集合是 `u: t: a: r: b: e:`，**没有** `p:`。
- 反过来，**没有任何命令接受 `w:`**：写 `w:minecraft:overworld` 一律 `invalid_param`。

## 组合规则

- 所有键可自由组合，条件之间是「与」关系；同一命令里重复同一个键以最后一次为准。
- `u:` 与 `e:<玩家名>` 不是同一件事：`u:` 选人，`e:` 排除人/方块/物品/实体。
- `a:` 的 `#原因` 只在方块类记录上有意义；把 `#chat` 用在 rollback 上不会报错，但没有匹配行。
- `r:` 与 `t:` 一起用时是「半径内的这段时间」。

## 错误与提示对照

| 键 | 触发条件 |
| --- | --- |
| `coreprotect.error.invalid_param` | 未知过滤器键（如 `w:`）、非数字裸 token |
| `coreprotect.error.invalid_time` | `t:` 解析失败、为 0 或溢出 |
| `coreprotect.error.invalid_radius` | `r:` 非正数 |
| `coreprotect.error.invalid_page` | `p:` 非正数 |
| `coreprotect.error.invalid_action` | `a:` 不在动作白名单 |
| `coreprotect.error.missing_user` | rollback/restore 无 `u:` 且无显式 `t:`/`r:` |
| `coreprotect.error.radius_needs_player` | 控制台/RCON/命令方块带 `r:` |
| `coreprotect.error.busy` | 同一执行者已有回档在进行 |
| `coreprotect.notice.radius_clamped` / `notice.page_clamped` | 超上限被钳制 |
| `coreprotect.purge.require_time` | purge 缺 `t:` |
| `coreprotect.rollback.empty` / `rollback.too_many` | 无匹配记录 / 超过 `rollback.maxBlocks` |
| `coreprotect.undo.empty` | 没有可撤销的记录（含控制台场景） |

## 权限节点总表

| 节点 | 默认等级来源 | 适用命令 |
| --- | --- | --- |
| `coreprotect.help` | 公开（0） | `/co help` |
| `coreprotect.language` | 公开（0） | `/co language` |
| `coreprotect.status` | `permissions.lookupLevel`（1） | `/co status` |
| `coreprotect.inspect` | `permissions.lookupLevel`（1） | `/co inspect`、`/co i` |
| `coreprotect.lookup` | `permissions.lookupLevel`（1） | `/co lookup` |
| `coreprotect.online` | `permissions.lookupLevel`（1） | `/co online` |
| `coreprotect.chat` | `permissions.chatLevel`（3） | `lookup a:chat` / `a:#chat` |
| `coreprotect.command` | `permissions.commandLevel`（4） | `lookup a:command` / `a:#command` |
| `coreprotect.admin` | `permissions.adminLevel`（4） | `/co status` 详细视图 |
| `coreprotect.rollback` | `permissions.adminLevel`（4） | `/co rollback` |
| `coreprotect.restore` | `permissions.adminLevel`（4） | `/co restore` |
| `coreprotect.undo` | `permissions.adminLevel`（4） | `/co undo` |
| `coreprotect.purge` | `permissions.adminLevel`（4） | `/co purge` |
| `coreprotect.reload` | `permissions.adminLevel`（4） | `/co reload` |
| `coreprotect.debug` | `permissions.adminLevel`（4） | `/co debug natural` |

映射逻辑见 `util/Permissions.java:79-89`（`requiredLevel()`）与 `:113-159`（`has()`）；节点常量见 `:16-45`。

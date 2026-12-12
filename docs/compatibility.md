# 与原版 CoreProtect 插件的对照

本模组是 **Fabric 模组**，不是 Bukkit 插件的移植：命令名、过滤器语法刻意保持接近，但实现、数据文件和能力边界都不同。本文列出「哪些一样、哪些没有、数据能不能搬」。

对照基线：CoreProtect 插件（Bukkit/Spigot/Paper）与 **本模组 v1.9.4**（`coreprotect-fabric-1.21` / `-1.21.11` / `-26.1.2` 三棵树的命令树一致，见 `command/CoCommand.java:42-98`）。

## 功能对照表

| 功能 | CoreProtect 插件 | 本模组 v1.9.4 | 说明 |
| --- | --- | --- | --- |
| 方块破坏/放置记录 | ✅ | ✅ | `co_block`，含 `type`（0=破坏/1=放置/2=自然） |
| 容器存取（箱子/桶/熔炉…） | ✅ | ✅ | `co_container`；含漏斗、投掷器、发射器 |
| 物品拾取/丢弃/合成消耗 | ✅ | ✅ | `co_item`，带数据组件（附魔等可还原） |
| 实体死亡/击杀 | ✅ | ✅ | `co_entity`，含 `kill`/`kills`/`death` |
| 聊天 / 命令 / 登录会话 | ✅ | ✅ | `co_chat` / `co_command` / `co_session` |
| 告示牌编辑 | ✅ | ✅ | `co_sign` |
| 自然破坏（火/水/岩浆/衰变/爆炸/活塞/末影人…） | ✅ | ✅ | 以 `#cause` 记录，`a:#tnt` 这类原因过滤可用 |
| `/co lookup` | ✅ | ✅ | 参数与语义接近；分页 `p:`、每页行数 `lookup.maxLines` |
| `/co rollback` | ✅ | ✅ | 4 ms/tick 时间切片；超过 `rollback.maxBlocks` 拒绝 |
| `/co restore` | ✅ | ✅ | `rollback` 的逆向重放 |
| `/co undo` | ✅ | ⚠️ | **只撤销玩家执行的回档**；控制台/RCON/命令方块执行的回档没有撤销记录（v1.9.3 起的既有设计） |
| `/co inspect`（含 `/co i`） | ✅ | ✅ | 左键方块、右键容器/相邻 |
| `/co purge` | ✅ | ✅ | `t:` 必填；`u:/a:/r:/b:/e:` 全部生效（v1.9.4 修复） |
| `/co status` | ✅ | ✅ | 字段见 [commands.md](./commands.md#co-status) |
| `/co reload` | ✅ | ✅ | `database.syncMode` 可热应用，其余部分需要重启 |
| `/co language` | ✅ | ✅ | 内置 5 种语言，按 UUID 记忆 |
| `/co version` | ✅ | ❌ | 用 `/co status` 第一行看版本 |
| `/co near` | ✅ | ❌ | 用 `/co lookup r:<半径>` 代替（半径上限 1000） |
| `/co consumers` | ✅ | ❌ | 未实现"谁在消耗这个容器"的聚合视图 |
| `w:` 世界/维度过滤 | ✅ | ❌ | **未实现**：`w:` 不是合法键，写进去会被当成未知参数（`ParamParser.java:124-126` 的 `default` 分支）。半径 `r:` 只在执行者所在维度生效 |
| `#preview` 回档预览 | ✅ | ❌ | 没有"只预览不落方块"的模式；替代做法：先 `/co lookup` 核对，再小半径 `/co rollback` + `/co undo` |
| `#global` 跨世界回档 | ✅ | ❌ | 一次回档只作用于执行者所在维度 |
| 对外查询 API（Java 插件 API） | ✅（CoreProtectAPI） | ❌ | 没有对外 Java API；需要程序化查询请用只读连接直接读 SQLite（schema 见下） |
| LuckPerms / 权限插件桥接 | ✅ | ❌ | 权限走「数值等级（`permissions.lookupLevel` 等）＋ `permissionGroups` 名单」两套，`coreprotect.<node>` 形式的名字也认（`util/Permissions.java:16-45`） |
| 与插件共享数据 | — | ❌ | 见下文「数据文件不通用」 |

图例：✅ 支持；⚠️ 有行为差异；❌ 不支持。

## 数据文件不通用

**无法直接读取 CoreProtect 插件的 MySQL 或 SQLite 库，也无法把本模组的库交给插件用。**

原因：

1. **存储引擎不同**：本模组只有 SQLite（文件在 Fabric 配置目录，默认 `config/coreprotect.db`，与 `config/coreprotect-fabric.json` 同目录）；插件的 MySQL 完全没有支持。
2. **表结构不同（schema v3）**：v1.9.0 起做了字典化——`co_name`（方块/玩家名）、`co_world`、`co_action`、`co_state` 四张字典表，日志表里只存 id；`co_command`/`co_chat` 带 `wid_id`（维度），`co_user` 带 `uuid`，另有 `co_user_uuid(uuid, language)` 表。插件的列（如 `co_block` 的 `data`/`blockdata` 文本列）在这里不存在，反之亦然。
3. **迁移标记**：本模组用 `PRAGMA user_version=3` 判断 schema；把插件的库改名丢进来会被当成未知/旧库处理，而不是"自动迁移"。
4. **v2 旧库**：如果是从本模组 v1.9.0 之前升上来的，启动时会自动迁移并把旧文件留成 `coreprotect.db.bak-v2`；这与插件库无关。

想做数据搬家只能自己写 ETL：从插件的 `co_block` 等表读出时间/玩家/坐标/方块，再按本模组的 schema v3 写入（或者更省事——只迁移"玩家名单 + 最近 N 天你真正需要的记录"）。**不要**试图直接改本模组的 `.db` 文件结构：schema 版本、字典 id、`wid_id` 的映射都是内部约定。

## 命令与过滤器差异速记

- 两边共用的键：`u:` `t:` `a:` `r:` `b:` `e:` `p:`；**本模组没有** `w:`。
- 本模组的 `b:`/`e:` 是**字面量子串匹配**：`%`、`_`、`\` 都会被转义成普通字符（v1.9.4），所以插件里常用的 `b:minecraft:*_log` 这种通配写法在这里**不会**按通配生效。
- 本模组的 `a:` 白名单固定（`LookupService.java:38-45`），拼错会直接报 `invalid_action`，不是静默空结果。
- 半径 `r:` 必须有玩家做中心，控制台/RCON 执行会被拒；插件里"控制台带半径"的用法在这里不可用。
- 回档是异步的（4 ms/tick）；大范围回档"命令返回了但方块还在变"是正常的，看聊天栏的完成提示与控制台日志。

## 从插件迁移过来时最容易踩的三件事

1. **没有 `w:`**：跨维度清理要分别在每个维度执行，或者用 `u:` + `t:` 过滤。
2. **没有 `#preview`**：先在测试服复制一份库试跑回档，或先小半径 + `/co undo` 验证。
3. **控制台没有 undo**：把"回档 + 撤销"写成成对的管理员操作，别指望控制台批处理能回退（见 [troubleshooting.md](./troubleshooting.md#console-undo)）。

## 相同点（可以放心照搬的部分）

- 命令前缀 `/co` 与 `/coreprotect` 别名；
- 过滤器键的拼写与含义（`u:` 玩家、`t:` 时间、`a:` 动作、`r:` 半径、`b:` 方块、`e:` 排除、`p:` 页码）；
- 时间写法 `1h`、`7d`、`2d12h`（本模组另外支持纯数字＝秒，且 `m` 是分钟不是月）；
- 权限节点命名 `coreprotect.<node>`；
- 「先 lookup 查证、再 rollback 处理、不满意 undo」的工作流（undo 的适用范围见上表）。

# CoreProtect Fabric 文档

面向服主、运维与二次开发者的文档包，对应 **v1.9.4** 的三棵维护分支：

| 分支目录 | Minecraft | Java | 状态 |
| --- | --- | --- | --- |
| `coreprotect-fabric-1.21` | 1.21 | 21 | 完整功能版 |
| `coreprotect-fabric-1.21.11` | 1.21.11 | 21 | 完整功能版 |
| `coreprotect-fabric-26.1.2` | 26.1.2 | 25 | 完整功能版 |

三棵树的 Java 代码同源（同一套包名与类结构），本文档中的行号以 `coreprotect-fabric-1.21` 为准；在另外两棵树上类名、字段名与命令行为一致，行号可能相差几行。

## 页面索引

| 文档 | 内容 | 适合谁 |
| --- | --- | --- |
| [commands.md](./commands.md) | 命令手册：`/co` 全部子命令、参数、权限节点、过滤器语法与示例 | 服主、管理员、管理机器人作者 |
| [operations.md](./operations.md) | 运维剧本：误炸恢复、申诉查证、批量清理、日常巡检 | 服主、值班管理 |
| [troubleshooting.md](./troubleshooting.md) | 排障：mixin 加载失败、数据库打不开/只读、磁盘满、写队列积压、未加载区块跳过、控制台 `/co undo` | 服主、运维 |
| [performance.md](./performance.md) | 容量与性能：写入成本、每 10 万行体积、WAL 增长、checkpoint、缓存/同步模式、保留策略 | 服主、性能调优者 |
| [compatibility.md](./compatibility.md) | 与原版 CoreProtect 插件（Bukkit）的功能对照，明确不支持项与数据不通用 | 从插件迁移的服主 |
| [storage-and-size.md](./storage-and-size.md) | jar 与数据库体积优化提案（含实测数据） | 服主、维护者 |

## 建议阅读路径

- **刚装上模组**：先 [commands.md](./commands.md) 的「命令速查」，再按 [operations.md](./operations.md) 的「日常巡检」配置一次 `/co status`。
- **刚被炸服**：直接跳到 [operations.md](./operations.md) 的「误炸恢复」，按「查证 → 记录 → rollback → undo」四步走。
- **从 Bukkit 版 CoreProtect 迁过来**：先读 [compatibility.md](./compatibility.md)，确认哪些功能没有、数据能不能搬。
- **服务器卡顿 / 磁盘吃紧**：读 [performance.md](./performance.md)，再用 [troubleshooting.md](./troubleshooting.md) 的「写队列积压」「磁盘满」定位。

## 约定

- 命令前缀统一写成 `/co`，`/coreprotect` 是它的别名（`CoCommand.java:98` 把 `coreprotect` 重定向到 `co`）。
- 权限节点一律写全 `coreprotect.<node>`；不带前缀的同名节点也接受（`util/Permissions.java:55-62` 会剥掉 `coreprotect.` 前缀再比较）。默认只认「数值权限等级」这一套：`permissions.lookupLevel`（默认 1）、`permissions.adminLevel`（默认 4）。
- 过滤器键后面必须紧跟冒号，例如 `u:Steve`、`t:7d`；裸数字 token 只当页码用（`command/ParamParser.java:74-85`）。
- 配置键名与 `config/coreprotect-fabric.json` 中的字段一一对应，例如 `database.cacheSizeMB`、`rollback.maxBlocks`。

## 过滤器速查（详见 [commands.md](./commands.md#filters)）

| 键 | 含义 | 例 | 备注 |
| --- | --- | --- | --- |
| `u:<玩家>` | 限定操作者 | `u:Steve` | 大小写不敏感；回档/恢复里可省略 |
| `t:<时长>` | 时间窗口 | `t:7d`、`t:2h30m`、`t:3600` | 纯数字＝秒；也支持 `w/d/h/m/s` 组合 |
| `a:<动作>` | 动作过滤 | `a:+block`、`a:chat`、`a:#explosion` | `#` 开头是「原因」，见命令手册 |
| `r:<半径>` | 以玩家为中心的球半径 | `r:20` | 上限 1000，超限自动钳制并提示；控制台/RCON 直接拒绝 |
| `b:<方块>` | 只保留匹配的方块/物品/实体 | `b:stone`、`b:minecraft:chest` | 字面量「包含」匹配（`%`/`_` 会被转义，不支持通配） |
| `e:<排除>` | 排除匹配的方块/物品/实体/玩家 | `e:water` | 同上 |
| `p:<页码>` | 结果分页 | `p:2` | 每页行数由 `lookup.maxLines` 决定（默认 10） |

## 与仓库其它文档的关系

- [../README.md](../README.md)：项目总览、版本矩阵、安装与自行构建。
- [../CHANGELOG.md](../CHANGELOG.md)：每个版本的完整中文说明与英文摘要（v1.9.2 的实测写入成本、v1.9.0 的字典化体积数据都在里面）。
- [../CONTRIBUTING.md](../CONTRIBUTING.md)：开发环境、测试脚本、已知踩坑规则。
- [../AGENTS.md](../AGENTS.md)：给后续开发者/AI 代理的开发约束（构建、脚本、发布、审计纪要）。
- [../OVERVIEW.md](../OVERVIEW.md)、[../OVERVIEW_EN.md](../OVERVIEW_EN.md)：中文/英文架构总览。

## 文档事实来源

本包中每个结论都能在代码或版本记录里对上号，主要引用位置：

- 命令注册与分支：`coreprotect-fabric-1.21/src/main/java/net/coreprotect/fabric/command/CoCommand.java:42-98`（子命令）、`:114-122`（各命令接受的过滤器键）、`:270-675`（各命令实现）。
- 参数与过滤器解析：`command/ParamParser.java:58-127`；时长语法：`util/TimeUtil.java:10-11`、`:24-53`。
- 动作白名单：`command/LookupService.java:38-45`（`a:` 可选值）、`:52-55`（`#` 原因）。
- 权限：`util/Permissions.java:16-45`（节点常量）、`:79-89`（等级映射）。
- 数据与行为：`database/DatabaseManager.java`（建表 `:102-134`、PRAGMA `:727-747`、批量写 `:239-245`）、`rollback/RollbackManager.java`（时间切片 `:66-68`、撤销记录 `:71-72`、未加载区块跳过 `:569-573`）。
- 配置默认值：`config/CoreProtectConfig.java`（文件位于 `config/coreprotect-fabric.json`，配置项含默认值与钳制范围）。

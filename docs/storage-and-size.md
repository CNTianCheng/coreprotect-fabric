# jar 与数据库体积优化（实测提案）

**一句话结论**

- **jar**：体积问题只有一条 —— 成品 jar 的 **98.1%** 是 `sqlite-jdbc-3.50.2.0.jar`，而那个驱动里 **98.5%** 是 24 个平台的 native 动态库。默认只保留 6 个平台，成品从 **14,579,149 B** 降到 **4,048,068 B**（**−72.2%**）；代价是未覆盖平台缺少 native 时，模组会用一条**指错方向的日志**静默停掉记录功能（§A4）。
- **数据库**：体积问题不在 schema，而在**清理之后不回收**。实测删掉「保留 7 天」以外的数据后文件**一个字节都没变小**（`incremental_vacuum(2000)` 两次共回收 2 页 = 8 KiB），而 `VACUUM` 一次能瘦 **48.8%**。索引层面安全可得的只有 **3.70%**；删 `idx_block_pos` 能省 **19.8%** 但会拖慢半径查询 —— **不建议为体积动索引**。真正的大额空间在 `co_*.nbt` 的 SNBT 文本（实测 **−57.4%**），但需要 schema 迁移，建议排到 v2。

> **测量环境**：Windows 11 amd64、JDK 21.0.12.1+1（`.build-tools/jdk/`）、sqlite-jdbc **3.50.2.0**（与 `build.gradle:24-25` 的 `include` 同版本）。
> **采样 jar**：三棵树的 v1.9.4 成品（见 §A1 表），正文数字以 `coreprotect-fabric-1.21.11/build/libs/coreprotect-fabric-1.21.11-1.9.4.jar`（14,579,149 B）为准。
> **采样库**：`coreprotect-fabric-1.21.11/run/coreprotect.db`（空库，167,936 B）+ 用**当前 v3 schema** 灌入 30 万行 `co_block` 的参考库。
> 本页每个数字都是本机实测（不是估算），每条命令都能原地重跑；测量脚本在 `.dsh-scratch/size-jar/`（未跟踪的实验目录）。代码行号以 `coreprotect-fabric-1.21` 为准（三棵维护树行号一致，已逐条核对）。
> 写入成本、每 10 万行体积、checkpoint 的日常口径见 [performance.md](./performance.md)；本页只回答「体积能不能更小、值不值得变小」。

---

## 0. 复现方式

### 0.1 四个脚本（都在 `.dsh-scratch/size-jar/`）

| 脚本 | 用途 | 运行 |
| --- | --- | --- |
| `strip-experiment.ps1` | 拆 jar、列出 24 个平台 native、按档位剥离后重新打包并实测体积 | `pwsh -File .dsh-scratch\size-jar\strip-experiment.ps1` |
| `DbStats.java` | 数据库体检：PRAGMA、`dbstat` 逐对象体积、schema、行数、时间范围、文本列长度、gzip 估算、按天龄拆分 | 见下方编译命令 |
| `Dbtool.java` | 跑批实验：`size` / `sql` / `vac` / `pagesize` / `incr` / `eqp` / `nbt` | 同上 |
| `WalTest.java` | WAL 增长实验（单事务灌 N 行并观察 `-wal` 体积） | 同上 |

```powershell
# 一次准备（$jdk 指 JDK 21 的 bin 目录；驱动用从 jar 里拆出来的那一份，避免依赖 Gradle 缓存）
$jdk = '.build-tools\jdk\jdk-21.0.12.1+1\bin'
$cp  = '.dsh-scratch\size-jar\sqlite-jdbc-3.50.2.0.orig.jar;.dsh-scratch\size-jar'
& "$jdk\javac.exe" -d .dsh-scratch\size-jar .dsh-scratch\size-jar\DbStats.java
& "$jdk\javac.exe" -d .dsh-scratch\size-jar .dsh-scratch\size-jar\Dbtool.java
& "$jdk\javac.exe" -d .dsh-scratch\size-jar .dsh-scratch\size-jar\WalTest.java
```

### 0.2 度量口径（不写清就会得出互相矛盾的数字）

- **jar 的两种大小**：ZIP 条目里的 `Length` 是**未压缩**大小，`CompressedLength` 才是实际占的磁盘字节。本页统一用「压缩后字节 ÷ **成品 jar 字节数**」，即 1.21.11 的 14,309,044 / 14,579,149 = **98.15%**（§A1 表）；另外两个分母只在对照时出现：未压缩分子除以成品 jar 是 14,346,392 / 14,579,149 = 98.40%，压缩后分子除以「jar 内条目压缩后合计」是 14,309,044 / 14,556,451 = 98.30%——三者只差分母，不要混着引用。
- **SQLite 文件大小** = `page_count × page_size`。`dbstat` 只统计**对象**（表/索引）占的页，差值全部是 `auto_vacuum` 需要的 **pointer-map 页**（不归属任何对象，`dbstat` 不统计）。实测验证：把同一个库 `PRAGMA auto_vacuum=NONE; VACUUM;` 重建后，文件大小与 `dbstat` 合计**完全相等**（26,234,880 → 26,202,112）。

---

## A. jar 体积

### A1 成品 jar 的构成（实测，三棵树）

| 树 | 成品 jar | 条目压缩后合计 | 其中驱动（压缩后） | 驱动占 jar |
| --- | ---: | ---: | ---: | ---: |
| `coreprotect-fabric-1.21` | 14,581,465 | 14,558,491 | 14,309,044 | **98.13%** |
| `coreprotect-fabric-1.21.11` | 14,579,149 | 14,556,451 | 14,309,044 | **98.15%** |
| `coreprotect-fabric-26.1.2` | 14,579,373 | 14,556,677 | 14,309,044 | **98.15%** |

三棵树嵌套的是**同一个** `META-INF/jars/sqlite-jdbc-3.50.2.0.jar`（未压缩 14,346,392 B），所以 §A2–§A3 的剥离结论对三棵树同时成立。（`.build-tools/audit/AUDIT-NOTES.md:730` 记的是 2026-11-15 14:13 的中间构建，那组 jar 字节数已作废，一律以上表的本机实测为准。）

以 1.21.11 为例逐前缀拆开：

| 前缀 | 条目数 | 未压缩 | **压缩后** | 占 jar |
| --- | ---: | ---: | ---: | ---: |
| `META-INF/jars/sqlite-jdbc-3.50.2.0.jar` | 1 | 14,346,392 | **14,309,044** | 98.15% |
| `net/coreprotect/**`（模组自身） | 104 | 544,554 | 228,433 | 1.57% |
| `assets/coreprotect/**` | 7 | 56,505 | 17,255 | 0.12% |
| 根目录（`fabric.mod.json`、`LICENSE_*` 等） | 3 | 2,787 | 1,501 | 0.01% |
| `META-INF/`（`MANIFEST.MF` + 目录条目） | 2 | 417 | 214 | ≈0% |
| 目录条目（`assets/`、`net/`） | 2 | 0 | 4 | ≈0% |
| ZIP 结构（本地头 + 中央目录 + EOCD） | — | — | **22,698** | 0.16% |
| **合计** | **119** | 14,950,655 | **14,579,149** | 100% |

结论：**模组自己的代码只有 228 KB（1.57%）**。想瘦身只能动驱动。

复现：

```powershell
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$jar = 'coreprotect-fabric-1.21.11\build\libs\coreprotect-fabric-1.21.11-1.9.4.jar'
(Get-Item $jar).Length
$z = [System.IO.Compression.ZipFile]::OpenRead((Resolve-Path $jar))
$z.Entries | Group-Object { if ($_.FullName -match '^([^/]+/[^/]+)/') { "$($Matches[1])/" } elseif ($_.FullName -match '^([^/]+)/') { "$($Matches[1])/" } else { '(root)' } } |
  ForEach-Object { [pscustomobject]@{ Prefix = $_.Name; Entries = $_.Count; Raw = ($_.Group | Measure-Object Length -Sum).Sum; Compressed = ($_.Group | Measure-Object CompressedLength -Sum).Sum } } |
  Sort-Object Compressed -Descending | Format-Table -AutoSize
$z.Dispose()
```

顺带一个实测事实：外层 jar 对嵌套 jar 只做了**几乎无效的二次压缩** —— 14,346,392 → 14,309,044，只省 **37,348 B（0.26%）**。所以「外面换更强的压缩算法」这条路没有价值（见 §A3 的 `store` 对照）。

### A2 驱动里的 24 个平台 native（实测）

`org/sqlite/native/` 下是 **24 个平台目录**（任务描述里的「22 个」与实际不符；每个目录 1 个 native 文件 + 1 个目录条目，所以条目数是 48）。合计 **25,591,680 B 未压缩**、**14,093,189 B 压缩后**，占驱动压缩后载荷的 **98.5%**。

| 平台 | 未压缩 B | jar 内 deflate B | | 平台 | 未压缩 B | jar 内 deflate B |
| --- | ---: | ---: | --- | --- | ---: | ---: |
| Linux-Android/x86 | 1,344,332 | 707,070 | | FreeBSD/x86_64 | 1,059,360 | 565,170 |
| Linux/ppc64 | 1,264,144 | 634,903 | | Windows/x86_64 | 992,768 | 553,810 |
| Mac/x86_64 | 1,259,308 | 676,536 | | Linux/arm | 969,168 | 536,224 |
| Linux-Android/x86_64 | 1,229,864 | 650,741 | | Linux/armv6 | 960,996 | 535,441 |
| Linux-Android/aarch64 | 1,195,808 | 631,298 | | Linux/x86 | 957,128 | 562,616 |
| FreeBSD/aarch64 | 1,192,440 | 630,945 | | Linux/armv7 | 956,896 | 534,772 |
| Linux-Android/arm | 1,158,604 | 625,952 | | FreeBSD/x86 | 952,688 | 540,735 |
| Mac/aarch64 | 1,107,712 | 594,043 | | Windows/x86 | 929,280 | 540,687 |
| Windows/aarch64 | 1,099,776 | 611,070 | | Windows/armv7 | 810,496 | 558,620 |
| Linux/aarch64 | 1,088,240 | 579,832 | | Linux/riscv64 | 759,968 | 504,073 |
| Linux-Musl/aarch64 | 1,087,992 | 577,525 | | **合计（24 个）** | **25,591,680** | **14,093,189** |
| Linux-Musl/x86_64 | 1,079,200 | 578,434 | | | | |
| Linux/x86_64 | 1,072,480 | 572,074 | | | | |
| Linux-Musl/x86 | 1,063,032 | 590,618 | | | | |

复现（脚本打的 `== native list (desc by size) ==` 表）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .dsh-scratch\size-jar\strip-experiment.ps1
```

### A3 离线剥离实验（实测体积，不是估算）

做法（全程在 `.dsh-scratch` 里做，**没有碰仓库里的任何产物**）：

1. 复制成品 jar；
2. 把 `META-INF/jars/sqlite-jdbc-3.50.2.0.jar` 取出来；
3. 按候选集合删除其它 `org/sqlite/native/<OS>/<arch>/` 目录（连同目录条目）；
4. 用 `System.IO.Compression` 重写嵌套 jar，再写回外层 jar 副本；
5. 量成品大小，与 14,579,149 B 对比。

| 档位 | 保留平台 | native 字节 | 嵌套 jar | **成品 jar（deflate）** | 节省 | 压缩率 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| **keep4** | Windows/x86_64、Mac/x86_64、Mac/aarch64、Linux/x86_64 | 4,432,268 | 2,640,742 | **2,890,031** | 11,689,118 | **−80.18%** |
| **keep6** | keep4 + Linux/aarch64、Linux-Musl/x86_64 | 6,599,708 | 3,799,648 | **4,048,068** | 10,531,081 | **−72.23%** |
| **keep8** | Windows/x86_64、Windows/aarch64、Mac/x86_64、Mac/aarch64、Linux/x86_64、Linux/aarch64、Linux/armv7、Linux-Musl/x86_64 | 8,656,380 | 4,946,110 | **5,193,129** | 9,386,020 | **−64.38%** |

外层压缩模式对照（证明「再压一次」没用 —— 嵌套 jar 已是 deflate）：

| 档位 | deflate | store | 差值 |
| --- | ---: | ---: | ---: |
| keep4 | 2,890,031 | 2,909,348 | store 大 19,317 B（+0.67%） |
| keep6 | 4,048,068 | 4,068,429 | store 大 20,361 B（+0.50%） |
| keep8 | 5,193,129 | 5,215,066 | store 大 21,937 B（+0.42%） |

复现（同一份脚本的 `== strip experiment result ==` 段）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .dsh-scratch\size-jar\strip-experiment.ps1
# 产出：.dsh-scratch\size-jar\coreprotect-fabric-1.21.11-1.9.4.keep{4,6,8}-{deflate,store}.jar
```

### A4 缺 native 时会发生什么（实测，不是推测）

实验：从 `sqlite-jdbc-3.50.2.0.jar` 删掉 `org/sqlite/native/Windows/x86_64/`（2 个条目，−556,730 B），在本机 Windows 11 amd64 上连接：

```
os.name=Windows 11 os.arch=amd64
driver class loaded (no native yet)          ← Class.forName("org.sqlite.JDBC") 成功
CONNECT FAILED: java.sql.SQLException :: Error opening connection
  caused by org.sqlite.NativeLibraryNotFoundException :
    No native library found for os.name=Windows, os.arch=x86_64, paths=[...]
java.lang.UnsatisfiedLinkError: no sqlitejdbc in java.library.path: [...]
```

三个关键事实：

1. **驱动类能加载**，`Class.forName` 不报错 —— 失败点在**第一次真正 `getConnection`**。
2. 失败是**运行时异常**，不是启动期错误；只在服务端启动时测一次连接的话很容易漏掉。
3. 在模组里这条异常会走到 `database/DatabaseManager.java:341-343`（`Class.forName` + `DriverManager.getConnection`）→ 被 `DatabaseManager.java:327-335` 捕获，打印的是：

   > `Failed to open the database … Check the path, the file permissions and the free disk space.`

   —— **指向了完全错误的排查方向**（既不是路径、也不是权限、也不是磁盘满），然后 `scheduleOpenRetry(3)` 每 30 秒重试（`DatabaseManager.java:175-176`、`:373-387`）。与此同时监听器与命令**照常注册**（`:327-335` 的注释说明这是刻意行为），结果是：**服务器能正常开、玩家能进服，但方块/容器/物品/告示牌/实体/会话/聊天/命令记录全部静默丢弃**。

结论：瘦身必须配「明确报错 + 指向完整包」，否则等于把「装不上」变成「装上了但没数据」。

复现：

```powershell
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
Copy-Item .dsh-scratch\size-jar\sqlite-jdbc-3.50.2.0.orig.jar .dsh-scratch\missing-native\stripped.jks -Force
$z = [System.IO.Compression.ZipFile]::Open((Resolve-Path .dsh-scratch\missing-native\stripped.jks), 'Update')
@($z.Entries | Where-Object { $_.FullName -like 'org/sqlite/native/Windows/x86_64/*' }) | ForEach-Object { $_.Delete() }
$z.Dispose()
& "$jdk\java.exe" -cp ".dsh-scratch\missing-native\stripped.jks;.dsh-scratch\missing-native" TestLoad
```

### A5 建议方案

1. **默认发行瘦身到 keep6**（4,048,068 B，−72.2%）：`keep4`（2.9 MB）留给「确定只用官方 x64 平台」的场景。keep6 的取舍必须写清 —— 驱动里实测有 **24 个平台目录**（§A2），留 6 个、**剔除 18 个**：

   | keep6 仍覆盖（6 个） | 不再覆盖（18 个，按 jar 内 `org/sqlite/native/` 实际目录） |
   | --- | --- |
   | `Windows/x86_64` | `Windows/x86`、`Windows/aarch64`、`Windows/armv7` |
   | `Mac/x86_64`、`Mac/aarch64` | `FreeBSD/x86`、`FreeBSD/x86_64`、`FreeBSD/aarch64` |
   | `Linux/x86_64`、`Linux/aarch64` | `Linux/x86`、`Linux/arm`、`Linux/armv6`、`Linux/armv7`、`Linux/riscv64`、`Linux/ppc64` |
   | `Linux-Musl/x86_64` | `Linux-Musl/x86`、`Linux-Musl/aarch64` |
   | —— | `Linux-Android/aarch64`、`Linux-Android/arm`、`Linux-Android/x86`、`Linux-Android/x86_64` |

   受影响的真实场景：**Alpine/musl + ARM**（部分 ARM 云面板、Oracle Ampere 上的 Alpine 镜像）走 `Linux-Musl/aarch64`，**Windows on ARM 服务器**走 `Windows/aarch64` —— 这两类在 keep6 里**没有 native，会静默停止记录**（§A4）；论坛上常被担心的两类反而**仍然覆盖**：Mac ARM 客户端自带的官方服务端走 `Mac/aarch64`，Pterodactyl 常见的 Alpine/musl x86_64 走 `Linux-Musl/x86_64`。
2. **同一版本额外发布 `-all-platforms` 完整 jar**（14,579,149 B，即现在的成品），放 GitHub release 附件；Modrinth/CurseForge 主文件用瘦身版。版本号相同，靠文件名区分。
3. **启动时把 native 缺失翻译成人话**：在 `DatabaseManager.java:327-335` 的 `catch` 里先判 `cause instanceof org.sqlite.NativeLibraryNotFoundException`（或消息含 `no sqlitejdbc in java.library.path`），命中就打一条专门日志，内容固定为：当前 `os.name` / `os.arch` + 「本 jar 是精简版，不含该平台的 SQLite 驱动，请下载 `coreprotect-fabric-<ver>-all-platforms.jar`」+ releases 链接；**不要**再用「检查路径/权限/磁盘空间」误导。其余异常仍走原日志。
4. 可选（不建议本轮做）：运行期自动下载 native —— 离线服/内网会失败，且引入网络依赖，违背当前「零外部依赖」。

### A6 实现路径（**本轮不改 build.gradle**，只给方案）

现状链路的实测依据：

- `build.gradle:24-25` → `implementation` + `include 'org.xerial:sqlite-jdbc:3.50.2.0'`；Loom 的 `include` 是**原样嵌套**，不带任何裁剪，最终落在 `META-INF/jars/sqlite-jdbc-3.50.2.0.jar`。
- `build.gradle:77-81` 的 `jar { from('LICENSE') … }` 只加了一个 LICENSE，**不碰**嵌套 jar。
- 产物分工：`build/devlibs/coreprotect-fabric-1.21.11-1.9.4-dev.jar` = 267,528 B（remap 前的中间件，不含嵌套 jar），`build/libs/coreprotect-fabric-1.21.11-1.9.4.jar` = 14,579,149 B（remap 后、含嵌套 jar 的成品）。要改的是**成品**。

Gradle 写法要点（7 条，按重要性）：

1. **挂点选 `remapJar` 之后**：新建独立 task，`mustRunAfter(remapJar)`，直接读写 `tasks.named('remapJar').flatMap { it.archiveFile }`。不要挂 `jar`（那是中间件，改完会被 remap 覆盖），也不要在 `processResources` 里改（那时嵌套 jar 还不存在）。
2. **用 `java.util.zip` 手写重写，不要用 Gradle 的 `zipTree`**：`zipTree` 只适合「拆开再打一个平铺的 zip」，无法在 ZIP 里**替换**一个嵌套 ZIP 条目，也无法保留内层条目的压缩方式。
3. **白名单按目录前缀过滤**：`org/sqlite/native/<OS>/<arch>/`。注意每个平台目录**有 2 个条目**（目录条目 + native 文件，目录条目 `Length = 0`），只删 `.so/.dll/.dylib` 会留下空目录；按前缀删最稳。
4. **平台矩阵做成 Gradle property**：`-PsqlitePlatforms=windows-x86_64,macos-x86_64,...`，默认值就是 keep6；`all` 走同一逻辑不裁剪。这样 `-all-platforms` 包和精简包**共用一份代码**，避免两份构建逻辑漂移。
5. **保持默认 DEFLATE**：实测外层二次压缩只省 0.26%，改 STORED 反而大 20 KB（§A3）；`ZipOutputStream` 默认即可，别设 `setLevel(0)`。
6. **写回是「生成新文件再原子替换」**：`Files.move(tmp, target, REPLACE_EXISTING, ATOMIC_MOVE)`，失败时保留原文件；任务要声明 `outputs.file` 以便增量构建正确失效。
7. **加断言而不是加约定**：产出后检查（a）`META-INF/jars/sqlite-jdbc-*.jar` 存在且只含白名单平台；（b）成品 `< 6 MB`（keep6 实测 4.05 MB）。这条断言适合和 CI 一致性门一起做，`AGENTS.md` §10 的检查清单也应加一行。

风险与回退：Loom 升级可能改变 `remapJar` 的输入输出形态（1.8.13 / 1.17.19 目前一致）；回退方式是发 `-all-platforms` 包，不需要回滚代码。

---

## B. 数据库体积

### B1 空库基线：167,936 B（= 41 页 × 4096 B）

`coreprotect-fabric-1.21.11/run/coreprotect.db` 是随仓库附带的**几乎空库**（1 个玩家名、5 条命令记录）。它说明「固定成本」有多高：

| 部分 | 页数 | 字节 | 占空库 |
| --- | ---: | ---: | ---: |
| 14 张表（各 1 页） | 14 | 57,344 | 34.1% |
| **22 个索引（16 个显式 + 6 个 autoindex，各 1 页）** | 22 | **90,112** | **53.7%** |
| `sqlite_schema` | 3 | 12,288 | 7.3% |
| `sqlite_sequence`（AUTOINCREMENT 记账表） | 1 | 4,096 | 2.4% |
| pointer-map 页（`auto_vacuum=INCREMENTAL` 需要） | 1 | 4,096 | 2.4% |
| **合计** | **41** | **167,936** | 100% |

`PRAGMA` 现状：`page_size=4096`、`page_count=41`、`freelist_count=0`、`auto_vacuum=2`（INCREMENTAL）、`journal_mode=wal`、`user_version=3`、`wal_autocheckpoint=1000`、`journal_size_limit=-1`、`synchronous=2`。

两个直接可用的结论：

- **一个空的 CoreProtect 库有超过一半是索引**（90,112 B / 53.7%）。每加一个索引，空库就 +1 页，大库就 +「行数 × 键宽」。
- `freelist_count=0` 说明这个库还没经历过删除；一旦开始 purge，`freelist` 会涨（§B3.6）。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" DbStats coreprotect-fabric-1.21.11\run\coreprotect.db
# 关键行：file= / freelist bytes / dbstat_documented_pages_bytes_total
& "$jdk\java.exe" -cp "$cp" DbStats coreprotect-fabric-1.21.11\run\coreprotect.db | Select-String 'file=|freelist bytes|dbstat_documented'
```

### B2 参考库（30 万行 `co_block`）的构成

用**当前 v3 schema** 灌入：`co_block` 300,000 行、`co_container` 30,000、`co_item`/`co_chat`/`co_command`/`co_session` 各 20,000、`co_entity` 5,000、`co_sign` 2,000。`VACUUM` 之后：

| 类别 | 字节 | 占文件 |
| --- | ---: | ---: |
| 表（含 `sqlite_sequence`） | 13,307,904 | 50.7% |
| **索引（含 autoindex）** | **12,881,920** | **49.1%** |
| `sqlite_schema` | 12,288 | 0.05% |
| pointer-map（8 页） | 32,768 | 0.12% |
| **文件合计** | **26,234,880** | 100% |

逐个索引（这是「改索引能不能省体积」的全部依据）：

| 索引 | 字节 | 页 | 占文件 | 占索引总量 |
| --- | ---: | ---: | ---: | ---: |
| `idx_block_pos(wid_id,x,y,z)` | **5,181,440** | 1265 | 19.75% | 40.2% |
| `idx_block_time(time,name_id)` | **4,472,832** | 1092 | 17.05% | 34.7% |
| `idx_container_pos` | 503,808 | 123 | 1.92% | 3.9% |
| `idx_container_time` | 425,984 | 104 | 1.62% | 3.3% |
| `idx_item_pos` | 335,872 | 82 | 1.28% | 2.6% |
| `idx_item_time` | 286,720 | 70 | 1.09% | 2.2% |
| `idx_session_time` | 286,720 | 70 | 1.09% | 2.2% |
| `idx_command_time` | 286,720 | 70 | 1.09% | 2.2% |
| `idx_chat_time` | 286,720 | 70 | 1.09% | 2.2% |
| `idx_command_world(wid_id,time)` | 266,240 | 65 | 1.01% | 2.1% |
| `idx_chat_world(wid_id,time)` | 266,240 | 65 | 1.01% | 2.1% |
| `idx_entity_pos` | 90,112 | 22 | 0.34% | 0.7% |
| `idx_entity_time` | 77,824 | 19 | 0.30% | 0.6% |
| `idx_sign_pos` | 40,960 | 10 | 0.16% | 0.3% |
| `idx_sign_time` | 32,768 | 8 | 0.12% | 0.3% |
| `idx_user_uuid` | 4,096 | 1 | 0.02% | ≈0% |
| 6 个 autoindex（UNIQUE 约束） | 36,864 | 9 | 0.14% | 0.3% |

逐表：`co_block` 9,961,472；`co_container` 925,696；`co_item` 634,880；`co_command` 573,440；`co_chat` 573,440；`co_session` 352,256；`co_entity` 143,360；`co_sign` 102,400；`co_state` 16,384；其余 6 张表各 4,096。

**每行成本系数**（容量预估用）：

- `co_block` 一行 = 表 33.20 B + `idx_block_pos` 17.27 B + `idx_block_time` 14.91 B = **65.4 B/行**
- 折算 **100 万行 `co_block` ≈ 65 MB**（只算主表 + 两个热索引）

> 与仓库既有的「61.2 B/行」（`OVERVIEW.md` v1.9.0 条目：41.7 万行 46.38 MB → 24.32 MB）**分母不同，不可直接比较**：那个口径是「整库体积 ÷ 行数」，本页 65.4 B 只算 `co_block` 主表 + 两个热索引；本页参考库里 `co_container` 与 `co_item` 还额外占了 1.56 MB。两个数字各自成立，写容量预估时要说清口径。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" DbStats <参考库路径>      # dbstat 逐对象表 + schema + 文本列长度
& "$jdk\java.exe" -cp "$cp" Dbtool size <参考库路径>   # file/page_count/freelist/dbstat 合计
```

### B3 逐条评估

#### B3.1 索引：能省，但省下的那一份不值

先用 `EXPLAIN QUERY PLAN` 确认「哪些索引真被查询用到」（参考库实测）：

| 查询形态 | 实际计划 | 结论 |
| --- | --- | --- |
| `WHERE time BETWEEN ? AND ?` | `SEARCH … USING COVERING INDEX idx_*_time` | 每种表的 `*_time` 索引都在用 |
| `WHERE time … AND name_id = ?` | `COVERING INDEX idx_block_time (time>? AND time<?)` | `name_id` **没有**参与索引定位，只是覆盖读；`u:` + `t:` 仍要扫时间窗口内所有行 |
| `WHERE wid_id=? AND x/y/z BETWEEN …`（半径/坐标） | `COVERING INDEX idx_block_pos (wid_id=? AND x>? AND x<?)` | `*_pos` 索引在用 |
| `WHERE wid_id=? AND time BETWEEN …` | `SEARCH co_block USING INDEX idx_block_pos (wid_id=?)` | 只有 `wid:` + `t:` 时走 pos 索引、拿不到 time 剪枝（大库隐患，属性能问题） |
| `WHERE old_id IS NOT NULL` | `SCAN co_block` | 迁移去重用的 `old_id/new_id/data_id` **没有常驻索引** |

`idx_block_old` / `idx_block_new` / `idx_container_data` / `idx_item_data` / `idx_entity_data` 是**迁移专用**：`DatabaseManager.java:530-534`、`:547-551` 在 `migrateV1ToV2` 里建，迁移完就 `DROP`。稳态库里根本不存在它们，所以「删这几个索引省体积」不成立。真正会按 `old_id/new_id/data_id` 过滤的只有迁移去重那一次（`DatabaseManager.java:542-546`），其余全是 `SELECT` 投影里的 `LEFT JOIN`（`:1243`、`:1306`、`:1333`、`:1360`、`:1407`、`:1432`、`:1457`）。

实测删除效果（每次 `DROP INDEX` 后 `VACUUM` 再量文件）：

| 改动 | 文件 | 节省 | 占原文件 | 代价 |
| --- | ---: | ---: | ---: | --- |
| 删 4 个小表的 pos 索引（`idx_{container,item,sign,entity}_pos`） | 26,234,880 → **25,264,128** | **970,752** | **−3.70%** | 容器/物品/告示牌/实体的半径查询退化（表只有 2k–30k 行，可接受） |
| 删 `idx_block_pos` | → 21,049,344 | 5,185,536 | −19.76% | **不可接受**：`/co near`、`r:` 与 `wid:` 查询全部退化 |
| 删 `idx_block_time` | → 21,757,952 | 4,576,928 | −17.44% | **不可接受**：所有 `t:` 查询退化为全表扫 |
| 删 `idx_chat_world` + `idx_command_world` + `idx_entity_pos` | → 25,612,288 | 622,592 | −2.37% | 聊天/命令的 `wid:` + `t:` 退化（表小，影响小） |
| **新增** 8 个 `idx_*_user(name_id,time)`（优化 `u:` 过滤） | → 32,399,360 | **+6,164,480（+23.5%）** | — | 直接让库大 1/4；且见上表：`u:` + `t:` 本来就能被 `idx_block_time` 覆盖 |

> `DROP INDEX` 本身**不会**让文件变小：删 `idx_block_pos` 后文件仍是 26,234,880 B，`freelist` 变成 1265 页 —— 只有 `VACUUM`/`incremental_vacuum` 之后空间才真的还给文件系统（§B3.6）。

**判断**：索引层面的体积天花板是 −19.8%，但那是拿半径查询换的；安全可得的只有 **−3.70%（970 KB）**。**不建议为体积改索引**，把这些数字当已知常数即可。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" Dbtool eqp <库路径>                     # 上面的查询计划
& "$jdk\java.exe" -cp "$cp" Dbtool sql <副本库> <drop-index.sql>     # 里面写 DROP INDEX …
& "$jdk\java.exe" -cp "$cp" Dbtool vac <副本库>                     # VACUUM 后再 size
& "$jdk\java.exe" -cp "$cp" Dbtool size <副本库>
```

#### B3.2 AUTOINCREMENT 与 `sqlite_sequence`

现状：`co_block`/`co_container`/`co_item`/`co_sign`/`co_entity`/`co_session`/`co_command`/`co_chat` 都是 `id INTEGER PRIMARY KEY AUTOINCREMENT`（`DatabaseManager.java:106-129`）。代价只有一张 `sqlite_sequence` 表：**1 页 = 4,096 B**（空库 2.4%、30 万行库 0.02%），**不随行数增长**。

**判断**：改它省不到 4 KB，却引入 rowid 复用风险（`AUTOINCREMENT` 保证 id 单调不复用，回档/撤销逻辑依赖 id 边界）。**不建议动。**

#### B3.3 `co_command` / `co_chat` 的 `message` 长度

参考库消息是 12.1 B 短串（`co_chat.message` 20,000 行共 241,566 B）。真实服显然更长，于是做对照：把 `message` 改成聊天 60 B、命令 30 B（仍 20,000 行），`VACUUM` 后：

| 对象 | 12.1 B 消息 | 60 B 消息 | 变化 |
| --- | ---: | ---: | ---: |
| `co_chat` 表 | 573,440 | 1,556,480 | +983,040 |
| `co_command` 表 | 573,440 | 937,984 | +364,544 |
| 整个文件 | 26,234,880 | 27,586,560 | **+1,351,680（+5.15%）** |

加成 1,320,000 B 的实际文本，文件涨 1,351,680 B（1.024×，页对齐放大很小）。也就是说**消息文本基本 1:1 计入文件**，纯文本无压缩。

**判断**：不做特殊处理（截断会破坏审计价值）。运维口径可以给「每 10 万条 60 B 消息 ≈ 7 MB」；想进一步省只能按表分治保留期，成本不低，收益取决于服型。

#### B3.4 `co_container.nbt` / `co_item.nbt` 的 SNBT 文本

现状：`ItemStackCodec.java:31-45` 用 `ItemStack.UNCOUNTED_CODEC` 经 `NbtOps` 序列化成 **SNBT 文本**写进 `TEXT` 列（`:53` 反向解析），全程**没有压缩** —— 这是整个库里唯一存在大比例压缩空间的部分。

合成样本实测（当前 schema，50,000 行，中等复杂度物品 SNBT）：

| 形态 | 每行 | 50,000 行合计 | 页 |
| --- | ---: | ---: | ---: |
| SNBT 文本（现在） | 277.2 B | 13,860,864 | 3,384 |
| gzip 后存 BLOB | 118.1 B | 5,906,432 | 1,442 |
| 原始 SNBT 字节 → gzip | 226.9 → 83.8 B（**压缩率 0.370**） | 11,343,055 → 4,191,597 | — |

**节省 7,954,432 B = −57.4%**（就这一张表）。折算：30,000 个容器行 ≈ 省 **7.6 MB**。

代价与风险：改 `ItemStackCodec` + 提 `user_version` + 迁移旧行（gzip 后不可 `LIKE`/SQL 编辑，只能整体解码 —— 当前代码本来就是整体解码，影响小）；风险集中在迁移期损坏与「旧库回退到旧版本」的兼容性。

**判断**：**值得做，但排在 v2**。本轮只留档：−57.4% 是这个库里唯一「大额且安全」的体积优化点。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" Dbtool nbt <副本库> 50000
# NBT  sample  rows=50000 raw_bytes=11343055 gzip_bytes=4191597 ratio=0.370 …
# NBT  table   z_nbt_text  bytes=13860864 pages=3384 ; z_nbt_blob bytes=5906432 pages=1442
```

#### B3.5 WAL 增长

实测（当前配置 `wal_autocheckpoint=1000`、`journal_size_limit=-1`），**一个 5 万行事务**：

```
after 50000 rows in ONE transaction: -wal = 3,613,272 B   (主库文件不变)
after wal_checkpoint(PASSIVE):                -wal = 3,613,272 B   ← 不缩
after journal_size_limit=0 + checkpoint(TRUNCATE): -wal = 0 B      ← 才缩
```

三个可操作事实：

1. 一次大回档/大 purge 的 WAL 峰值 ≈ 该事务写入量的 1 倍（5 万行 → 3.45 MiB）。
2. `PASSIVE` checkpoint（`DatabaseManager.java:889-897` 的定时任务用的就是 PASSIVE）**只把帧回写主库，不截断文件**，所以 `-wal` 会一直保持历史最高水位；`journal_size_limit=-1` 意味着**没有上限**。
3. 只有 `wal_checkpoint(TRUNCATE)`（`vacuumAsync()`：`DatabaseManager.java:1876-1879`）才能真正把 WAL 缩回去。

**判断**：建议在 `applyPragmas` 里加 `PRAGMA journal_size_limit=67108864`（64 MiB）。收益：磁盘峰值 = 主库 + min(实际 WAL 峰值, 64 MiB)，而不是「主库 + 某次大回档留下的 3.45 MB 乃至更多」；成本 1 行；风险≈0（`journal_size_limit` 只影响 checkpoint 之后的截断上限，不影响事务提交）。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" WalTest <副本库> 50000
```

#### B3.6 `auto_vacuum=INCREMENTAL` 与 purge 之后能不能变瘦

本提案里**最有价值的负面结论**。在 30 万行库上按「保留 7 天」删除（删掉 98,399 行 `co_block` 以及所有更旧的容器/物品/告示牌/实体/会话/聊天/命令行），再按 `DatabaseManager.java:1845-1856` 的方式回收：

| 步骤 | 文件 | freelist | 真实数据（dbstat） |
| --- | ---: | ---: | ---: |
| 删除前 | 26,234,880 | 0 页 | 26,202,112 |
| 删除 7 天外数据后 | **26,234,880（没变）** | **2,708 页（11,091,968 B）** | 15,110,144 |
| `PRAGMA incremental_vacuum(2000)` 第 1 次 | 26,230,784 | 2,707 页 | 15,110,144 |
| 第 2 次 | **26,226,688** | 2,706 页 | 15,110,144 |
| `VACUUM` | **13,438,976** | 0 页 | 13,422,592 |

- `incremental_vacuum(2000)` 两次一共只回收 **2 页 = 8 KiB（0.03%）**。原因不是参数不够，而是 **`incremental_vacuum` 只能回收文件尾部的空闲页**；purge 删的是散落全库的旧行，尾部没有可回收页。
- 真正让文件变瘦的是 `VACUUM`：**26,234,880 → 13,438,976（−48.8%）**。
- 现状：`/co purge` 之后会 `vacuumAsync()`（`command/CoCommand.java:536`），所以**手动 purge 会瘦**；但**启动期的自动保留期只调 `incrementalVacuum()`**（`DatabaseManager.java:1726`、`:1845-1856`），所以**自动清理基本不回收空间**。
- `vacuumAsync()` 还有前置条件：可用空间必须 ≥ 文件大小 × 2（`DatabaseManager.java:1865-1870`），否则只打一条警告跳过 —— 「磁盘快满时恰好无法自救」。

**判断**：(a) `auto_vacuum` 的成本实测只多占 8 页 = 32,768 B，换来 `incremental_vacuum` 能力，取舍是对的，**不建议改回 NONE**；(b) 自动保留期之后，若 `freelist` 超过阈值（比如 > 25% 文件大小），应排一次 `VACUUM`（事务空闲、磁盘够两倍时做）；(c) 文档里明确「purge 不等于变瘦，要 VACUUM」。

复现：

```powershell
& "$jdk\java.exe" -cp "$cp" Dbtool sql  <副本库> <purge.sql>   # DELETE … WHERE time < (SELECT MAX(time) FROM co_block) - 7*86400
& "$jdk\java.exe" -cp "$cp" Dbtool incr <副本库> 2000          # 每次调用打印 BEFORE/AFTER
& "$jdk\java.exe" -cp "$cp" Dbtool vac  <副本库>
```

#### B3.7 保留期策略

现状（代码事实）：

- `config/CoreProtectConfig.java:118-121`：`dataRetention.enabled`（默认 **false**）、`maxDays`（默认 30；`<1` 会被重置为 30，见 `:380-381`）；
- 生效时机：**只在启动时**跑一次 —— `CoreProtectFabric.java:199-201` → `database.purgeAsync(before, r.maxDays)`（`DatabaseManager.java:1726`）；
- 改配置**必须重启**才生效（`:419-421` 把 `dataRetention` 放进 `restartRequired`）；
- 清理之后接 `incrementalVacuum()`，即 §B3.6 说的「几乎不回收」。

**量化**：以本文 30 万行参考库为例，禁掉 7 天外数据 = 真实数据降到 **57.6%**（15,110,144 / 26,202,112），配 `VACUUM` 后文件 **−48.8%**。折算到 100 万行库（≈65 MB）：一个 7 天窗口大致能把稳态体积压到 40% 上下 —— 具体比例取决于流量曲线，**需要真实库样本才能定**（§D）。

**判断**：**建议做，但主要是文档 + 一个小代码改动**：

1. 文档（本页 + [operations.md](./operations.md) 巡检）：明确「关掉保留期 = 库只会变大」；给出「先 `/co purge t:30d`，再重启/等 VACUUM」的操作顺序。
2. 代码：把清理从「仅启动」改成**每日一次**（现有 `worker`/scheduler 足够，成本低），并在清理后按 §B3.6(b) 的条件决定是否 `VACUUM`。风险：误删窗口从「重启时」扩大到「每天」，所以**默认值必须保持关闭**，且日志要打印删除了多少行。

---

## B4 三条验收要求的量化判断

| 方案 | 实测/推算节省 | 实施成本 | 风险 | 建议 |
| --- | --- | --- | --- | --- |
| **改索引** | 安全可得只有 **−3.70%（970,752 B / 30 万行库）**；激进删 `idx_block_pos` −19.76%、删 `idx_block_time` −17.44% | 低（1 条 DDL + 迁移里 `DROP INDEX`） | 中～高：半径/时间查询退化；`DROP INDEX` 后还需 `VACUUM` 才回空间 | **不做**；只记 4 个小表 pos 索引的 −3.7% 为已知项 |
| **压缩 nbt** | **−57.4%**（该表 13,860,864 → 5,906,432 B；30k 容器行 ≈ 省 7.6 MB） | 中高（改 codec + 提 `user_version` + 迁移旧行） | 中：迁移期损坏；gzip 后不可 SQL 侧检索（当前也整体解码，影响小） | **v2 再做**；本轮留档 |
| **加保留期** | 禁 7 天外数据后真实数据 −42.4%，配 `VACUUM` 文件 **−48.8%**；只靠自动 `incremental_vacuum` 实测 **−0.03%** | 低（文档 + 每日调度） | 低～中：误删（默认关闭即可）；`VACUUM` 需 2× 磁盘 | **做**：文档先行，代码侧补「每日清理 + 条件 VACUUM」 |

---

## C. 风险与回退

| 改动 | 风险 | 回退 |
| --- | --- | --- |
| jar 默认瘦身 | 未覆盖平台启动后**静默不记录**（§A4）；keep6 只留 6 个平台、剔除 18 个（清单见 §A5，含 `Linux-Musl/aarch64`、`Windows/aarch64`） | 发 `-all-platforms` 完整包；用户换包即恢复，不涉及数据 |
| jar 重写任务（build 侧） | Loom 升级导致挂点变化 | 删掉该 task 即回到现状；`-all-platforms` 走同一逻辑，不丢构建能力 |
| 索引删除 | 查询变慢；`DROP INDEX` 后文件不缩 | 随时 `CREATE INDEX` 重建（耗时 = 全表扫，大库要停机窗口） |
| nbt 压缩 | 迁移期数据损坏 | 迁移前自动备份（`AGENTS.md` §6 已有约定：删列/重建表前自动备份） |
| 每日保留期 | 误删历史 | 默认 `enabled=false`；日志打印删除行数与时间窗口 |

本轮**没有改动** `build.gradle` 与任何 schema，以上改动都还只是提案，回退成本为 0。

---

## D. 没做到的 / 需要真实库样本的部分

1. **真实服的 nbt 占比**：用的是合成样本（平均 226.9 B/行 SNBT）。真实服里潜影盒/箱子物品的 SNBT 会长很多，gzip 对长文本更有效、压缩率可能更高，但**没有真实库样本不能下定论**。需要一份真实 `coreprotect.db`（或 `co_container`/`co_item` 的前 1000 行）才能给准确数字。
2. **真实服的消息长度分布**：本文用 60 B 聊天 / 30 B 命令做对照，真实分布未知。
3. **长期 WAL 行为**：只测了单事务峰值，没跑跨多次 checkpoint 的时序。
4. **`/co purge` 的实际耗时**：`gcDictionaries()`（`DatabaseManager.java:673`）用 `NOT IN (SELECT old_id … UNION SELECT new_id …)` 扫描，大库耗时未知 —— 这属性能而非体积，留给 [performance.md](./performance.md)。
5. **三棵树 jar 的剥离实验**：只对 1.21.11 的成品跑了完整剥离；三棵树嵌套的是同一个驱动 jar（已核对），结论可迁移，但**没有逐树实测**产物大小。

---

## 附：一句话备忘（给下一位改这块的人）

- 想瘦 jar：只动 `META-INF/jars/sqlite-jdbc-3.50.2.0.jar` 里的 `org/sqlite/native/<OS>/<arch>/`，默认 6 个平台，另发 all-platforms；别忘了把「缺 native」翻译成人话（§A4）。
- 想瘦库：`VACUUM` 才是回收手段，`incremental_vacuum` 只回收尾部页（§B3.6）；`nbt` 是唯一大比例压缩点（§B3.4）；索引别动（§B3.1）。

# AGENTS.md — 开发与代理约束

本文件面向**后续开发者与 AI 代理**：动这个仓库之前必须遵守的构建、脚本、发布与记录规则。
人读的开发环境说明在 [CONTRIBUTING.md](./CONTRIBUTING.md)，功能与命令在 [docs/](./docs/README.md)。

## 1. 仓库布局

| 目录 | 说明 |
| --- | --- |
| `coreprotect-fabric-1.21/` | **维护中**，MC 1.21 + Java 21，v1.9.4 完整功能版 |
| `coreprotect-fabric-1.21.11/` | **维护中**，MC 1.21.11 + Java 21，v1.9.4 |
| `coreprotect-fabric-26.1.2/` | **维护中**，MC 26.1.2 + Java 25（mojmap），v1.9.4 |
| `coreprotect-fabric/`、`coreprotect-fabric-1.21.x/`、`coreprotect-fabric-26.x/` | 历史构建，v1.0.0，只在必要时做安全修复 |
| `.build-tools/` | 构建/发布/测试脚本、审计纪要、性能纪要；**不是**源码目录 |
| `.github/workflows/build.yml` | CI：三棵树构建 + 脚本 ASCII 检查 |
| `docs/` | 文档包（中文为主），索引 [docs/README.md](./docs/README.md) |

三棵维护树的 Java 源码同包名、同类结构，**任何功能改动默认三棵树一起改**；只改一棵要在提交信息里写清原因。

## 2. 环境与构建

| 树 | Minecraft | Java | Gradle wrapper | Fabric Loom | 映射 | 产物 |
| --- | --- | --- | --- | --- | --- | --- |
| 1.21 | 1.21 | 21 | 8.10.2 | 1.8.13 | yarn `1.21+build.9` | `build/libs/coreprotect-fabric-1.21-<版本>.jar` |
| 1.21.11 | 1.21.11 | 21 | 9.7.1 | 1.17.19 | yarn `1.21.11+build.6` | `build/libs/coreprotect-fabric-1.21.11-<版本>.jar` |
| 26.1.2 | 26.1.2 | 25 | 9.7.1 | 1.17.19 | mojmap（`yarn_mappings=unused`） | `build/libs/coreprotect-fabric-26.1.2-<版本>.jar` |

```bash
cd coreprotect-fabric-1.21        # 或 -1.21.11 / -26.1.2
./gradlew build                   # Windows: gradlew.bat build
./gradlew runServer               # 本地起测试服
```

- **三棵树都必须构建通过**才算改完；CI 用 `./gradlew build --no-daemon --console=plain`。
- `gradle.properties` 里 `org.gradle.jvmargs=-Xmx2G`、`org.gradle.parallel=true`；内存紧张的机器用 `-Dorg.gradle.jvmargs=-Xmx1400m`。
- **`--offline` 在 1.21 树不可用**：fabric-loom 1.8.13 不在离线缓存里，`--offline` 会失败。1.21.11 / 26.1.2 两棵树可以用 `--offline --no-daemon -Xmx1400m`（见 `.build-tools/audit/AUDIT-NOTES.md:372`、`:730`）。
- 构建前不要同时跑两个 Gradle 进程，也不要同时起两个测试服（会抢 `run/` 与端口）。
- `build.gradle` 的 `options.release` 与 `sourceCompatibility/targetCompatibility` 必须与 Java 版本一致（1.21 树是 `21`）。

## 3. 版本号与发布

- 版本号**两处同步**：`src/main/java/net/coreprotect/fabric/CoreProtectFabric.java` 的 `MOD_VERSION` 与 `gradle.properties` 的 `mod_version`；顺手更新 README 版本矩阵与 `docs/` 里出现的 jar 名。
- 发布是**两步**，缺一不可：
  1. `pwsh -File .build-tools/modrinth/publish.ps1 -DumpPayload` —— 只校验三棵树 jar 的 sha256 并生成 payload，**不改项目正文与图标**；
  2. `pwsh -File .build-tools/modrinth/probe6.ps1 -YesICreateAVersion` —— 真正创建版本，预期连续三次 HTTP `200 CREATED`。
- **绝不传 `-SetIcon`**：图标是项目资产的固定版本（`publish.ps1` 里保留该参数只为兼容旧调用）；永远不要跑 `make-icon.ps1`。
- `modrinth/token.txt` 是机密：不要 `cat`、不要回显、不要提交。
- 参见 `.build-tools/audit/AUDIT-NOTES.md:415`（两步流程）、`:419`（图标口径）。

## 4. 脚本与编码

- **`.build-tools/` 下的 `*.ps1` 必须是纯 ASCII**（含注释与字符串）。原因：没有 BOM 的脚本在部分 Windows 环境下被按 ANSI 解码，中文会变成乱码，曾直接毁掉发布正文。
  - 改完跑 `pwsh -File .build-tools/check-ascii.ps1`（递归扫描，任何 >127 字节即失败）。
  - CI 的 `scripts-ascii` job 会用 `grep -rlP '[^\x00-\x7F]'` 覆盖 `*.ps1/*.sh/*.bat`，命中即失败。
- PowerShell 引号陷阱：`git commit -m "...\"双引号\"..."` 会被 PowerShell 拆成 pathspec。**提交信息一律写进临时文件，用 `git commit -F <文件>`**（见 `AUDIT-NOTES.md:418`）。
- **绝不 `git add -A`**：`run/`、`build/`、`*.db*`、`apikey.txt`、临时脚本会被一并提交。按路径逐个 `git add <path>`。
- 不提交：`build/`、`run/`、`*.db`、`*.db-wal`、`*.db-shm`、`*.backup`、`modrinth/token.txt`、本地测试服目录。
- 只杀命令行匹配 `*coreprotect*` 的 java 进程，别整片 `taskkill /im java.exe`。

## 5. Mixin 与映射

- `src/main/resources/coreprotect.mixins.json` 是 `required: true`、`injectors.defaultRequire: 1`：注入点必须精确命中，否则整包加载失败。
- 写/改 mixin 前，用 `javap` 反编译**映射后**的 jar 核对目标方法签名；不要凭 1.21 源码印象。
  历史教训：`defaultRequire` 曾为 0，注入点不匹配也"成功"启动，功能静默失效。
- `compatibilityLevel` 跟 Java 版本走：Java 21 的树写 `JAVA_21`，Java 25 的树写 `JAVA_25`。
- 新增 mixin 要同步更新 `coreprotect.mixins.json`，并确认三个树的映射下都能编译。

## 6. 数据库与 schema

- 当前 schema 版本是 **3**（`PRAGMA user_version=3`，字典表 `co_name`/`co_world`/`co_action`/`co_state`）。改表结构必须：
  1. 提升 `user_version`；
  2. 写启动迁移（含从 v2 升级的路径，旧文件保留为 `coreprotect.db.bak-v2`）；
  3. 删列/重建表前先自动备份；
  4. 更新 [docs/performance.md](./docs/performance.md) 的体积口径。
- 不要手工改 `.db` 文件结构，也不要把原版 CoreProtect 插件的库拷进来用（不兼容，见 [docs/compatibility.md](./docs/compatibility.md)）。
- `VACUUM`/`VACUUM INTO` 需要 2 倍文件大小的临时空间；备份是单份滚动 `<db>.backup`，不要假设有多份历史。

## 7. 测试

- 三棵树 `./gradlew build` 全绿。
- **单元测试只在旗舰树** `coreprotect-fabric-1.21.11`（`src/test/java`，junit5 + `net.fabricmc:fabric-loader-junit`）：
  - 跑法：`gradlew -p coreprotect-fabric-1.21.11 test --offline --no-daemon --console=plain`（当前 7 suites / 75 tests）。
  - 必须经 `fabric-loader-junit` 在 Knot 里跑：裸 junit bootstrap 会因为 `RegistryEntry$Reference.setRegistryKey` 是包级私有而抛 `IllegalAccessError`（vanilla 靠 Fabric API 的 access widener 才开放）。
  - 测试里要先 `SharedConstants.createGameVersion()`（dev 环境没有 `/version.json`）；`SignBlockEntity.setText` 在无 world 时 NPE，改用直接写 `frontText` / `backText`。
  - 另两棵树暂无单测；纯函数/契约层改动**先补测试再改代码**。
- 真服验证用脚本，不要手搓：
  - `pwsh -File .build-tools/test-full.ps1 -WorkDir <项目目录> -Gradle <gradle.bat> -Fresh`
  - `pwsh -File .build-tools/test-quick.ps1`
- 回档正确性用 RCON `execute if block <x> <y> <z> <block>` 核验，别只看聊天栏提示。
- 改动命令/过滤器/配置项时，同步更新 [docs/commands.md](./docs/commands.md) 与 [docs/operations.md](./docs/operations.md)。

## 8. 审计纪要（必须写）

- 每个任务完成后，把**决定、实测数字、踩坑与原因**追加到 **`.build-tools/audit/AUDIT-NOTES.md`**（固定路径，别新建 `NOTES-*.md`）。
- 性能实测数据写 **`.build-tools/perf/PERF-NOTES.md`**，用户可见的变更摘要写 **`CHANGELOG.md`**（中英两段）。
- 纪要里的数字必须能被复现：写清测试环境、sqlite-jdbc 版本、jar 大小、命令原文。

## 9. 文档约定（`docs/`）

- 文档必须与**代码事实**一致：每条行为尽量标 `文件:行号`，行号以 `coreprotect-fabric-1.21` 树为准（三棵树同源，类名一致）。
- 不要写"应该""大概"：没实测的数字不要写成结论；体积/耗时类结论要注明来源（CHANGELOG / PERF-NOTES / 现场测量）。
- 命令与过滤器清单必须与 `command/CoCommand.java` 的分支、`command/ParamParser.java` 的 `case` 分支逐条对齐。
- 版本号只写仓库真实存在的版本；改完代码后发现文档过时，同一次提交里一起改。

## 10. 提交前检查清单

- [ ] 三棵树 `./gradlew build` 通过
- [ ] `pwsh -File .build-tools/check-ascii.ps1` 通过
- [ ] 没有 `git add -A`，没有把 `build/`、`run/`、`*.db*`、`token.txt` 加进暂存区
- [ ] 提交信息用 `-F <文件>`，英文祈使句
- [ ] 改动涉及的命令/配置/过滤器已同步到 `docs/`
- [ ] 重要决定与实测数字已写入 `.build-tools/audit/AUDIT-NOTES.md`

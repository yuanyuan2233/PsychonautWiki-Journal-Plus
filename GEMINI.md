# PsychonautWiki Journal 项目协作与开发规则

本规则适用于 `PsychonautWiki Journal` Android 主仓库（随 Git 版本管理，所有 `worktree` / Swarm `share` 工作副本自动继承）。

## 一、工作区与分支边界

- **主仓库位置**：`g:\Dev\repos\jounral\jounral local`（默认主分支 `main`）；同级目录的 `jounral cloud`、`jounral-fix-v13` 为独立或历史对照目录，未经明确要求不要误改。
- **并发隔离**：当存在外部并行开发会话或启动 Swarm 多路修改时，必须从干净基线切出独立分支与 `worktree`（或使用 `workspace: "share"`），严禁多个会话共享同一 `main` 工作树直接 `git commit`。
- **任务收尾清理**：分支合并回 `main` 且验证通过后，核查 `git worktree list` 与临时 `swarm-*` 分支，确认无未合流提交后及时清理，避免长期残留僵尸工作树。

## 二、高冲突共享文件避让约定

多 Agent 并行开发时，以下共享文件极易冲突，须遵循分拆或单点收口策略：

| 共享文件 / 目录 | 并行约定 |
| :--- | :--- |
| `app/src/main/res/values*/strings.xml` | 并行分支新增字符串一律写入独立文件（如 `strings_<feature>.xml`），不直接修改公共 `strings.xml`。 |
| `AppDatabase.kt` 与 `app/schemas/` | Room 版本升级与迁移脚本由单一负责人或 Stage 0 契约阶段统一落地，禁止多路并发改版本号。 |
| `app/build.gradle.kts` | 依赖新增与 `versionCode` / `versionName` 变更集中处理；每次发版或功能迭代合并前必须确认版本号已递增。 |
| `Substances.json` / `substances_zh_dict.json` | 优先通过幂等 Python 管道脚本写入，多路采集先输出至 `work/` 独立分片文件，再统一去重、校验、合库。 |
| `ExperienceDao.kt` / `JournalExport.kt` / `RoutineSchedulerManager.kt` | 涉及外键顺序、备份兼容与调度互斥锁，改动或合流后必须做跨模块回归检查。 |

## 三、Windows 构建与测试环境避坑

- **禁止并行写作者擅自运行 Gradle**：并行写代码期间严禁单个写作者触发 `./gradlew`，避免抢占 Gradle Daemon 或触发 Windows 目录文件锁。
- **中文路径 / 编码导致的单测 `ClassNotFoundException`**：若在含非 ASCII 路径或 Windows 默认 GBK 环境下运行 `.\gradlew.bat :app:testDebugUnitTest` 出现类加载失败，优先显式传递编码参数（如 `"-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=GBK"`）或使用纯 ASCII 路径/独立构建缓存目录（如 `G:\Cache` 下）。

## 四、药典数据与跨模块语义红线

- **权威信源与零编造**：药典与 PK/PD 数据必须基于权威医学/药理来源（DrugBank、FDA DailyMed、EMA SmPC、PubMed、PsychonautWiki 等）；缺乏人类实测数据时对应字段显式填 `null`，禁止估算伪造，禁止加入无来源黑话或中二别名。
- **合并前强制一致性校验**：批量合入药典后，必须校验 ① 唯一主键归一化无重复条目、② 枚举与给药途径符合解析器白名单、③ 用户可见字段（名称、描述、禁忌等）无未翻译英文残留。
- **语义联动回归检查**：
  - 涉及物质名/别名归一化的改动，必须排查搜索、快速记录（`AddIngestionSearchViewModel`）及统计等所有 `LazyColumn` `key` 生成逻辑，严防重复 `key` 闪退；
  - 涉及 Room 外键约束的改动，必须确认事务内先插父表（如 `Experience`）再插子表（如 `Ingestion`）；
  - 涉及导入/清空与后台日程调度的改动，必须确保 `RoutineSchedulerManager` 互斥锁覆盖完整，无 `onResume` 并发竞态真空期。

## 五、界面保真、共存与发版纪律

- **尊重既有界面**：除非需求明确要求重设计，否则汉化、重构或后端升级不得擅自篡改原有 UI 布局、删除原版交互功能（如时间轴拖动、详情曲线）或添加多余视觉标识。
- **双包共存与模拟器测试**：测试版/并行分支安装到模拟器验证时使用独立共存包名后缀，不得未经确认覆盖用户既有数据与正式包。
- **本地小步提交，发版前确认**：阶段性成果仅本地原子 `git commit`；`git push`、打 Tag 与发布 GitHub Release（含签名 APK 附件与精炼中文更新说明）必须经用户明确授权。

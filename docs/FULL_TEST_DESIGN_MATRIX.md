# PsychonautWiki Journal 全量测试设计与缺陷验收矩阵

> 工作分支：`test/full-suite-and-inventory-fix`（独立 worktree：`G:\Dev\journal\full-test`）
> 目标：建立覆盖「单测（L1）→ 真实 Room 跨领域集成测试（L2）→ ViewModel 状态流测试（L3）→ 模拟器端到端 UI 测试（L4）」的四层全量测试体系，并通过红测驱动彻底消除“药物入库后记录服药不扣库存”及同类跨模块断链缺陷。

---

## 一、四层测试金字塔架构

| 层级 | 运行方式 | 载体 | 职责边界 |
| :--- | :--- | :--- | :--- |
| **L1 领域与合约单测** | `.\gradlew.bat :app:testDebugUnitTest` | JVM JUnit4 | 单位换算、批次匹配、FEFO 排序、药理 PK/DDI 引擎、记忆状态机、表单校验、OCR/条码解析、双语与安全门禁 |
| **L2 真实 Room 跨领域集成测试** | `.\gradlew.bat :app:connectedDebugAndroidTest` | AndroidX In-Memory Room (`AppDatabase`) | `DefaultMedicationActionCoordinator` 真实事务（入库、手动记服药扣库存、编辑剂量重算、删除服药/删除体验冲销、跨盒 FEFO、过期跳过、扣空归档与冲销恢复、乐观锁冲突、处方批量入库、日程快捷确认与全部确认、`JournalBackupCoordinator` 全表导出/清空/导入往返） |
| **L3 ViewModel 与入口联动测试** | `.\gradlew.bat :app:testDebugUnitTest` | JVM + Coroutines | `FinishIngestionScreenViewModel`、`EditIngestionViewModel`、`RoutineSchedulerManager`、`MemoryCheckDialogViewModel`、`MedicineBoxInboundViewModel`、`AddIngestionSearchViewModel` 等入口是否统一经过协调器且防并发重复提交 |
| **L4 模拟器端到端 UI 与迁移测试** | `.\gradlew.bat :app:connectedDebugAndroidTest` | Android 35 AOSP ATD 模拟器 + Compose UI Test | 数据库 `9 → 13` 迁移、完整离线资产加载、真实 App 启动后「药箱入库 → 记录服药 → 库存减少 → 编辑/删除回退」及五大主 Tab 导航冒烟 |

---

## 二、已审计出的核心缺陷清单（红测优先覆盖）

| 缺陷编号 | 严重度 | 根因定位 | 红测对应 |
| :--- | :--- | :--- | :--- |
| **BUG-INV-01** | P0 | `FinishIngestionScreenViewModel.createAndSaveIngestion()` 直接写 `ExperienceRepository`，完全未调用 `MedicationActionCoordinator` 扣减库存 | `L2-INV-01`、`L3-VM-01`、`L4-E2E-01` |
| **BUG-INV-02** | P0 | `EditIngestionViewModel` 修改剂量/单位/药物或删除单条记录，以及 `ExperienceViewModel.deleteExperience()` 删除整条体验时，未冲销或重算 `InventoryTransaction`（且若先删 `Ingestion`，外键 `ON DELETE SET NULL` 会清空 `ingestionId` 导致无法追溯） | `L2-INV-04`、`L2-INV-05`、`L2-INV-06` |
| **BUG-INV-03** | P0 | `RoutineSchedulerManager.confirmDose` / `confirmAllUnconfirmed` / `markDoseUnconfirmed` / `skipOrDeleteRoutineIngestion`（服务通知栏、日志、日历、详情、日程、编辑页 6 个入口）全部绕过 `MedicationActionCoordinator`，既不扣库存也不更新 `memoryState` 或写 `MemoryStateTransition` | `L2-RTN-01`、`L2-RTN-02`、`L2-RTN-03` |
| **BUG-INV-04** | P0 | `DefaultMedicationActionCoordinator.deductFefoLocked` 仅按 `formulationId` 或 `LOWER(TRIM(legacyName))` 精确匹配；手动记药 `formulationId == null` 且常为英文标准名（如 `Sertraline`），而药箱 `legacyName` 常为中文/剂型名（如 `盐酸舍曲林片`），导致中英文/别名/`moiety` 匹配失败静默扣 0 | `L1-MATCH-01~06`、`L2-INV-02` |
| **BUG-INV-05** | P0 | `deductFefoLocked` 未做剂量单位 ↔ 库存单位换算：库存单位为 `片`（规格 `50 mg/片`）、服药记录为 `50 mg` 时，直接把 `50.0` 当成 `50 片` 扣空药盒；无规格且单位不兼容时也未做防误扣拦截 | `L1-UNIT-01~10`、`L2-INV-03` |

---

## 三、全量模块测试用例矩阵（10 大业务域）

### 域 1：药箱入库与批次管理（Inventory Inbound & Lifecycle）
- `L1-INB-01`：手填/OCR/条码入库表单校验（空药名、负数/0/超限数量、非法日期、规格缺单位）。
- `L1-INB-02`：药品分组键解析（单方 `moiety:`、复方 `compound:`、制剂 `form:`、手填 `legacy:`）。
- `L2-INB-01`：单批入库写入 `InventoryBatch` + `PURCHASE` 流水，余额一致。
- `L2-INB-02`：20 位国药追溯码 `CN_TRACE_20` 活跃库存去重拦截，归档后允许再次入库。
- `L2-INB-03`：批次余量人工校准（增/减/调零自动归档）写入 `ADJUST` 流水。
- `L2-INB-04`：过期批次丢弃写入 `DISCARD` 流水并归档清零。
- `L2-INB-05`：处方批量入库原子事务（多药批次 + `PrescriptionRecord` + 补药策略 + 可选日程创建）。

### 域 2：服药记录与库存自动扣减/冲销（核心闭环）
- `L1-UNIT-01~10`：单位换算矩阵：
  - 同类计数单位直扣（`片 ↔ tablet`、`粒 ↔ capsule`、`支 ↔ ampoule`、`滴 ↔ drop` 等）；
  - 质量→计数规格换算（`50 mg` ÷ `50 mg/片` = `1 片`；`0.05 g` ÷ `50 mg/片` = `1 片`；`250 mcg` ÷ `0.25 mg/片` = `1 片`）；
  - 体积→计数规格换算（`5 mL` ÷ `5 mL/支` = `1 支`；`0.005 L` ÷ `5 mL/支` = `1 支`）；
  - 质量↔质量直扣（库存 `10 g`、服药 `500 mg` → 扣 `0.5 g`）；
  - 体积↔体积直扣（库存 `100 mL`、服药 `0.01 L` → 扣 `10 mL`）；
  - 单位不兼容且无 `strengthPerUnit` 时拒绝误扣（返回 0 并给清晰原因，绝不把 `50 mg` 当 `50 片`）；
  - `dose == null` 或 `<= 0` 或 `NaN/Infinity` 时安全跳过不扣减；
  - `CustomUnit` 换算后剂量（如 `1 颗` = `50 mg`）与原始单位（`1 颗`）协同换算。
- `L1-MATCH-01~06`：批次多级匹配矩阵：
  - `formulationId` 精确命中优先；
  - `formulationId` 为空时通过 `groupKey`（`moiety:` / `legacy:`）命中；
  - 英文标准名（`Sertraline`）↔ 中文通用名（`舍曲林`）↔ 带剂型/盐基后缀中文名（`盐酸舍曲林片`）自动命中；
  - 复方制剂（`compound:...`）不与单方（`moiety:...`）串扣；
  - 严格隔离 `profileId`（不同档案互不扣减）；
  - 未填 `consumerName`（本人）正常扣减，为他人记录（`consumerName != null` 且非本人）按约定处理不误扣或明确隔离。
- `L2-INV-01`：入库 `Sertraline`（中文 `盐酸舍曲林片`，`28 片`，`50 mg/片`）→ 手动记录 `Sertraline 50 mg` → 剩余 `27 片`，产生 1 条 `CONSUME (-1)` 流水。
- `L2-INV-02`：FEFO 排序 + 过期跳过 + 跨盒扣减（A 盒已过期跳过；B 盒近效期剩 1 片扣空并自动 `isArchived=true`；C 盒远效期继续扣 1 片）。
- `L2-INV-03`：库存不足（仅剩 1 片、服药 3 片）→ 扣至 0 归档，**不阻塞**服药记录成功落库。
- `L2-INV-04`：编辑服药剂量（`50 mg → 100 mg` 补扣 1 片；`100 mg → 50 mg` 冲销 1 片；改为 `未知剂量` 全部冲销）。
- `L2-INV-05`：删除单条服药记录 → 在删除 `Ingestion` 前先 `REVERT` 冲销全部净扣减，因扣空自动归档的批次恢复 `isArchived=false` 且余额准确。
- `L2-INV-06`：删除整条 `Experience`（含多条服药记录）→ 全部关联 `Ingestion` 库存依次冲销恢复。
- `L2-INV-07`：连续确认 → 撤回 → 再次确认 → 再次撤回，净冲销幂等（不超额回补）。

### 域 3：常规服药日程、提醒与记忆状态机
- `L1-MEM-01`：状态迁移合法矩阵与非法跳转拦截（沿用并扩展 `MedicationMemoryTransitionMatrixTest`）。
- `L2-RTN-01`：通知栏/日志/详情页调 `RoutineSchedulerManager.confirmDose(ingestionId)` → 统一经协调器扣减库存、推进 `memoryState = TAKEN_CONFIRMED`、记录 `MemoryStateTransition`。
- `L2-RTN-02`：批量 `confirmAllUnconfirmed()` → 所有未确认日程服药逐条确认并扣减对应库存。
- `L2-RTN-03`：`markDoseUnconfirmed(ingestionId)` 与 `skipOrDeleteRoutineIngestion(ingestionId)` → 对称冲销已扣库存并同步状态。
- `L2-RTN-04`：迟服补服（`LATE_TAKEN`）与撤回（`REVERT`）在真实 Room 事务下与乐观锁并发冲突处理。

### 域 4：补药预测与效期预警（Replenishment Engine）
- `L1-REP-01`：低比例/低天数/低绝对量/临期/已过期状态判定与静默期（`mutedUntil`）抑制（已有 + 补充真实流水扣减联动验证）。
- `L2-REP-01`：入库 → 多次记录服药扣减 → 重算剩余可用天数与补药状态升级。

### 域 5：临床药理数据库、PK 曲线与 DDI 引擎
- `L1-PK-01`：单室/多室/代谢物/前药/稳态叠加/双语 PK 与 DDI 等价性（现有套件回归保持 100% 通过）。
- `L1-CAT-01`：离线临床库包签名、并发检索、黄金数据一致性门禁。

### 域 6：自定义物质与自定义单位（CustomSubstance & CustomUnit）
- `L2-CU-01`：使用 `CustomUnit`（如 `1 粒 = 50 mg`）手动记服药时的库存换算与扣减；删除 `CustomUnit` 时扁平化 `Ingestion` 历史。
- `L2-CS-01`：自定义物质入库（手填药名）→ 手动记录自定义物质服药 → 库存准确扣减与重命名一致性。

### 域 7：备份导出、清空与导入往返（Backup & Restore）
- `L2-BKP-01`：包含 `Experience`、`Ingestion`、`InventoryBatch`、`InventoryTransaction`、`InventoryReplenishmentPolicy`、`MedicationSchedule`、`RoutineOccurrence`、`MemoryStateTransition`、`PrescriptionRecord`、`UserProfile` 的全量导出 → 清空 → 导入后，所有主键重映射、外键关联与余额 100% 一致，且 `AnonymousContributionOutbox` 严格物理排除。
- `L2-BKP-02`：旧版 v1 JSON 备份导入后自动补齐默认 `self` 档案且零崩溃。

### 域 8：数据库迁移（Room Migrations 9 → 13）
- `L4-MIG-01`：现有 `Migration9To13Test` 在真实 Android 35 模拟器上全绿通过，覆盖存量数据迁移、列补齐、`memoryState` 回填、孤儿外键清理与 `PrescriptionRecord` 建表。

### 域 9：OCR / 条码 / 处方解析与双语/安全门禁
- `L1-OCR-01`：药盒双面 OCR、处方 OCR、国药准字/NDC/20位追溯码解析（现有回归全绿）。
- `L1-GATE-01`：`BilingualArchitectureGateTest`、`StringResourcesParityTest`、`RoomSchemaAdditiveGateTest`、`AuditRemediationGateTest`、`AuditSecurityHardeningRegressionTest` 全绿。

### 域 10：端到端 UI、真实系统闹钟与模拟器冒烟（L4）
- `L4-E2E-01`：真实模拟器启动 App，完成「药箱手动入库 → 日志新增服药 → 返回药箱确认库存减少与流水记录 → 编辑/删除服药确认库存恢复」全闭环 UI/DB 验证。
- `L4-E2E-02`：五大底部导航 Tab（日志、统计、药典搜索、药箱、设置）完整切换零崩溃验证。
- `L4-ALM-01~03`：真实 Android 35 模拟器通过 `/system/xbin/su 0 cmd alarm set-time` 将系统时钟拨至闹钟触发前 2 秒，实测 `dumpsys alarm` 注册核验、`TIME_SET` 重调度保活、真实 `RTC_WAKEUP` 准点唤醒 `RoutineAlarmReceiver` 弹出系统通知栏提醒，并触发通知栏「确认服药」（真实扣库存 10→9 + 消通知 + 推记忆态）、「跳过」（不扣库存 + 标 `SKIPPED`）以及锁屏隐身模式脱敏保护，测试结束后精准恢复系统时钟与自动对时。

# PsychonautWiki Journal Plus

基于 Jetpack Compose 开发的离线个人用药记录、家庭药箱管理、规律服药提醒、药代动力学分析与科学减害（Harm Reduction）参考工具（中英双语增强版）。

[![Latest Release](https://img.shields.io/github/v/release/yuanyuan2233/PsychonautWiki-Journal-Plus?label=Release&color=blue)](https://github.com/yuanyuan2233/PsychonautWiki-Journal-Plus/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPL%20v3-green.svg)](LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-orange.svg)](https://developer.android.com/about/versions/oreo)
[![Offline & Private](https://img.shields.io/badge/Privacy-Offline--First-success.svg)](https://github.com/yuanyuan2233/PsychonautWiki-Journal-Plus)

---

## 项目背景与维护声明

PsychonautWiki Journal 原由 Isaak Hanimann 开源维护（至 v11.11 版本）。**PsychonautWiki Journal Plus** 为该工具在开源社区的长期独立延续与功能增强分支（当前版本 `v14.3.0`）。

本项目遵循 GNU General Public License v3.0 协议持续维护，秉持以下原则：
- **完全开源**：应用源码、离线药理数据库构建管道与双语一致性校验测试公开透明；
- **隐私优先、离线为先**：全部个人用药记录、药箱库存与加密处方照片仅存储在设备本地；支持设置页「纯离线模式」硬阻断一切远端数据包与版本更新请求，非纯离线状态下仅在用户手动点击「检查版本更新」时请求 GitHub Releases API，零静默后台联网、零遥测与广告追踪；显式关闭系统自动云备份与换机迁移；
- **科学与临床药理校准**：综合临床药理学权威资料（DrugBank / FDA DailyMed / EMA / Health Canada DPD / PubChem / CPIC / 国家药典）与减害社区资料（PsychonautWiki / TripSit / FreeODwiki / DIZ），持续校准双语词典、房室药代模型与相互作用规则。

---

## 核心特性（v14.x 架构全景）

### 1. 家庭药箱、离线 OCR 拍药盒/拍处方与 FEFO 库存闭环
- **药箱库存与 FEFO 自动扣减/冲销闭环**：按药名与释药剂型（普通、缓释、控释、肠溶、口崩、长效储库）分组管理在库批次，严格隔离单方与复方药盒；手动记服药、编辑/删除历史记录与规律服药确认全链路走统一协调器按 FEFO（先到期先出）扣减与冲销库存，支持实盘校准、过期废弃与不可变流水账本。
- **纯离线 PP-OCRv5 识别与多码扫描**：内置离线 PP-OCRv5 模型，支持拍摄药盒主信息面与效期面分步识别，以及中国 20 位药品追溯码、69 码 EAN-13、UPC-A、GS1 DataMatrix 扫码入库，并具备历史药盒自学习回填与药典规格校准。
- **处方夹与一键续方**：支持多页处方离线拍照识别与批量入库，处方原图使用 Android KeyStore + AES-GCM 加密保存在应用私有保险箱目录（绝不进入系统相册），支持收藏与一键续方。
- **服药记忆核对与补药策略**：支持 8 态服药记忆流转（待触发 / 待核对 / 已推迟 / 存疑 / 已服药 / 已过窗 / 已补服 / 已跳过）、推迟提醒（Snooze）真实闹钟唤醒、药盒实盘联动扣减、三级静音控制与锁屏隐身提醒；支持按余量比例、可用天数与绝对阈值配置补药预警。

### 2. 剂型释药全链路、双轨药代动力学与 CYP450 相互作用
- **剂型释药绑定与临床房室模型双轨并行**：支持同途径剂型与释药机制（IR / ER 等）绑定及编辑切换；对内置临床药理数据包采用多房室串联动力学求解（解析核遇重根自动无感回退 DOPRI45 ODE 求解器，严格分离代谢转化分数与效价权重），存量物质保留等效模型以维持历史曲线连续性，支持一级、双相缓释、前药级联、长效储库与零级饱和消除。
- **血药浓度全景图与自由缩放时间线**：支持 `24小时 / 3天 / 7天 / 14天 / 30天 / 本次体验窗` 多尺度浏览、体验详情血药曲线自由平移缩放、多药叠加或共享时间轴分轨、历史未排空残留自动回溯（按各药临床洗脱期，缓释与长效储库制剂自动扩展回溯窗口）、未来消除预测、待确认日程联动预测、游标定格跟读与母体/活性代谢物分层明细。
- **CYP450 酶促 DDI 与临床安全参考**：自动检测强/中效 CYP 抑制剂与诱导剂及混合释药联用并绘制“未受联用影响标准曲线”虚线对比；结合药物实际临床洗脱期回溯历史与规律服药记录，并内置 24 小时同成分累计剂量（含液体 `mL/L` 浓度换算）、重复成分与最短给药间隔非指令性安全校验。
- **自定义物质一等公民与个体化 PK 覆盖**：支持为自定义物质配置半衰期、达峰时间、洗脱期、生物利用度、剂型角色、活性代谢物及默认时程（重命名自动跨表同步）；支持通过 `PkCustomizationStore` 对内置药物设定优先于默认剂型的个人代谢参数并随备份同步。

### 3. 规律服药计划与智能提醒
- **五种周期调度模型**：每日多时段、每周指定日、每隔 N 天、每隔 N 小时/分、周期循环（用 X 天停 Y 天），支持多时段独立剂量、估算标准差、自定义单位、服用人、起止日期与总次数上限。
- **精准闹钟、通知栏直达与漏记补录**：基于 `AlarmManager` 准时触发高优先级或锁屏隐身通知，支持通知栏快捷「已服药 / 跳过」或静默自动记录；重启、时间/时区变更及应用更新后按可配置窗口自动补录并恢复调度；自动识别同日/活性窗口内已有体验并以「当日备忘」无重复计入合并。

### 4. 只读临床数据包、加密备份与数据库故障救援
- **核心临床药理数据包（`core-pharma-v2.db` v7）**：内置签名校验的只读 SQLite 临床药理包，收录 **2,756 种**活性成分、**122 种**活性代谢物、**2,164 种**临床制剂、**6,228 条**商品规格（覆盖国内 NMPA 与 FDA NDC）、**6,987 条**包装条码映射、**9,628 条**药物相互作用规则及 **25,880 条**双语别名；同时内置 **488 种**物质与 **643 个**给药途径的减害与药理词典（其中 243+ 种含详尽 ADME 与受体亲和力图谱）。支持本地导入签名 `.db` / `.db.gz` 分片包及区域习惯预设（中国大陆 / 国际通用）。
- **Room v13 数据库与 AES-256-GCM 加密备份**：提供 `v9 → v13` 平滑增量迁移；备份导出支持「纯数据 JSON（可选口令加密）」与「含加密处方原图（强制 AES-256-GCM 口令加密）」两种模式，完整覆盖用药记录、规律服药、药箱库存、处方夹、自定义单位、自定义耐受与个体化 PK 参数。
- **数据库故障救援模式**：数据库异常无法打开时自动进入救援页，支持导出原始数据库快照（`.bak` / 含 WAL 压缩快照）或原生只读模式抢救导出核心 JSON 记录。

### 5. 18 大类物质目录、耐受时序分析、自动选色与免重启双语切换
- **18 大类两级物质目录**：物质栏采用 Material 3 卡片式 18 大类两级目录与跨语言检索，统一全部物质计数口径，支持中英文及别名归一化最近使用排序。
- **耐受时序甘特矩阵**：动态绘制完全耐受/半耐受渐变色带、预计归零倒计时与模拟摄入推演，支持按个人主观体感自适应调整恢复天数或标记提前归零。
- **13 色系 × HSL 真彩色定制与自动选色**：内置 13 类主色相、`100 ~ 900` 标准色阶、HSL 微调滑块与色相环最大间隔自动选色器，接入服药记录、日程与时间轴笔记，兼容历史 `AdaptiveColor` 预设。
- **应用内免重启中英热切换**：支持「简体中文 / English / 跟随系统」即时切换，药典名称、临床说明、相互作用与全栈 UI 通过门禁单测（G1–G4）保障三端资源对齐与算法等价。

---

## 功能全景

| 模块 | 主要功能 |
| :--- | :--- |
| **日记 (Journal) & 规律服药** | 快捷用药录入、同途径剂型/释药绑定与剂量阶梯参考、舒尔金主观评级、随记、可自由平移缩放的血药/代谢物实况与 CYP DDI 对比曲线、PK 血药全景图；规律服药计划、通知栏快捷确认/跳过、推迟提醒（Snooze）闹钟唤醒、未确认追踪与「当日备忘」智能合并。 |
| **药箱 (Medicine Box) & 处方夹** | 离线 OCR 拍药盒/拍处方入库、20 位追溯码/GS1/EAN 扫码、按释药剂型分组与单复方隔离管理、FEFO 自动扣减/冲销与不可变库存流水、临期/补药预警、加密处方原图保险箱与一键续方、8 态服药记忆核对。 |
| **物质 (Drugs)** | 18 大类 Material 3 两级目录，收录 488 种物质（643 给药途径）与 `core-pharma-v2`（v7）2,756 种临床活性成分/2,164 种制剂，提供剂量参考、五阶段时程、房室 ADME 参数、受体亲和力谱、相互作用警示及完整 PK 自定义物质管理。 |
| **统计 (Stats)** | 物质伴侣频次图、用药日历、按本地时区分桶与已确认口径的多时间跨度统计，以及支持主观自适应与模拟推演的耐受时序甘特矩阵。 |
| **设置 (Settings) & 安全指南** | 纯数据/含处方加密导入导出、数据包管理与纯离线模式（硬阻断远端与更新请求）、区域习惯预设、锁屏隐身提醒、语言热切换、应用内 SemVer 2.0 检查更新、物质色彩与自定义单位管理、安全用药与减害科普手册。 |

---

## 下载、安装与权限说明

从 [GitHub Releases 页面](https://github.com/yuanyuan2233/PsychonautWiki-Journal-Plus/releases/latest) 下载预编译的稳定版 APK：

- **系统要求**：Android 8.0 (API 26) 及以上（`targetSdk = 35`）
- **共存包名与桌面名称**：
  - 正式发布版：`com.isaakhanimann.journal.zh.plus`（可与旧版汉化版 `com.isaakhanimann.journal.zh` 及原版 Journal 同时共存安装）
  - 本地调试版：`com.isaakhanimann.journal.zh.plus.debug`（可与正式版及旧版同时共存安装）
  - 桌面图标名称为 `Journal+`，低调且便于区分版本。
- **权限说明**（全部个人数据处理均在本地完成，不申请位置权限）：
  - `CAMERA`：仅用于药盒/处方离线 OCR 识别与药品条码/追溯码扫码；
  - `POST_NOTIFICATIONS`：用于规律服药、服药记忆核对与补药提醒通知；
  - `SCHEDULE_EXACT_ALARM`：用于保障规律服药按设定时间准时触发；
  - `RECEIVE_BOOT_COMPLETED`：用于在设备重启、系统时间/时区变更或应用更新后，经解锁态校验恢复本地提醒计划。

---

## 本地编译与测试

### 环境要求
- JDK 17
- Android SDK 35
- Gradle 8.9（通过项目自带 `./gradlew` Wrapper 自动使用）

### 常用命令
```bash
git clone https://github.com/yuanyuan2233/PsychonautWiki-Journal-Plus.git
cd PsychonautWiki-Journal-Plus

# 运行本地 JVM 单元测试（含双语门禁、PK 核与 Room 迁移测试）
./gradlew :app:testDebugUnitTest

# 本地调试构建（包名为 com.isaakhanimann.journal.zh.plus.debug，可与正式版共存）
./gradlew assembleDebug

# 生产环境 Release 构建（启用 R8 混淆、资源压缩与独立包名 .zh.plus）
./gradlew assembleRelease
```
- **签名与 CI 自动发版配置**：
  - 本地执行 `assembleRelease` 时可通过 Gradle 属性或环境变量提供 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；
  - 远端 `.github/workflows/build-release.yml` 已接入 GitHub Actions Repository Secrets（`KEYSTORE`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`），支持 `workflow_dispatch` 手动构建与 `v*.*` 标签自动签名发版，并强制执行离线资产核验、单测/Lint 门禁、`apksigner` 验签、`aapt2` 包名与非调试断言及 `SHA256SUMS.txt` 生成。
- **离线资产说明**：`app/src/main/assets/` 已纳入离线 PP-OCRv5 模型、`Substances.json`、`Substances.original.json`（英文模式叠加层）及签名只读数据包 `pharma_packs/core-pharma-v2.db`；构建期仅排除中间映射文件 `substances_zh_dict.json`。

---

## 致谢与数据来源

本项目的数据整理、药理模型与中英双语资料受益于以下开源项目与权威知识库：

- **Isaak Hanimann**：原版 PsychonautWiki Journal 的架构设计与核心代码作者；
- **LAPKB / pharmsol**：隔室药代动力学（1/2 室静脉推注/恒速输注/一阶吸收）解析求解核算法参考（遵循 GNU GPL v3.0 协议）；
- **临床与药政权威数据源**：DrugBank、FDA DailyMed / openFDA、EMA EPAR、Health Canada DPD、PubChem（LactMed / LiverTox）、CPIC、国家药典委员会《中华人民共和国药典》与《国家基本药物目录》；
- **减害与社区知识库**：PsychonautWiki、TripSit、FreeODwiki 社群、苏黎世药物信息中心（DIZ）。

---

## 减害与免责声明

1. 本应用旨在提供个人用药记录、药理数据查阅与风险减害（Harm Reduction）参考，所载药代参数、剂量区间及相互作用信息均整理自公开学术文献与权威资料，仅供非指令性科学参考，不构成临床医疗诊断、处方或用药调整建议。
2. 本项目坚决反对任何形式的违法涉药或滥用行为；临床用药方案调整请务必遵医嘱。
3. 遇有急性药物不良反应或医疗紧急情况，请立即拨打当地急救电话寻求专业医疗救助。

---

## 许可证

本项目依据 [GNU General Public License v3.0](LICENSE) 持续开源：
- 原版版权所有 (C) 2022–2024 Isaak Hanimann.
- 隔室药代动力学解析核算法参考自 [LAPKB/pharmsol](https://github.com/LAPKB/pharmsol)（GNU GPL v3.0），源码文件中保留完整上游版权与 GPL-3.0 许可头。
- PsychonautWiki Journal Plus 维护 (C) 2026 yuanyuan2233 与开源贡献者.

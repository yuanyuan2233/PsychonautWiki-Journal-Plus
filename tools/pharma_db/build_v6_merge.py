#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
v5 基线 + demo 精选增量 -> core-pharma-v2.db (data_version=6) 构建与签名脚本。

严格遵循三档分层合并策略与发版护栏：
  - 底座：直接无损读取 pharma-fix 精修 v5 core-pharma-v2.db（441 L1 / 68 代谢物 / 569 L2 / 1117 L3 / 976 条码 / 226 L4 / 6062 别名 / 全量双语覆盖层），避免 local/work/staging 残留 auto_* 污染；
  - 一档（高价值低风险直合）：
      1) L4 机制型 DDI 规则（FDA_CYP_TABLE / FDA_CYP_PRODRUG），按 rule_id 与机制签名去重不覆盖 v5；
      2) L1 存量 441 成分缺失字段回填（严格 fill-null-only：atc_code / receptor_profile / cyp450_profile，pharma_class_codes 仅做并集追加）；
      3) L1/L2 规范别名增量（task01 / task04，仅命中有效目标、经 _is_clean_alias 与误映射黑名单过滤）；
      4) task03 PopPK 二室模型参数（frm:propofol:injection:ir:std），合入前强校验 strict_2cmt_beta=True 与 pharmsol_verify，增量补充至 v5 丙泊酚注射液制剂；
  - 二档（筛选、清洗与补齐双语后合入）：
      1) L4 DDINTER UNSAFE (Major) 规则：双端闭合于 v5 L1、不覆盖已有双药对，按 L3 临床覆盖优先级裁剪（默认上限 800 条）；
      2) L2 FDA/EMA 新增临床制剂与复方（task02）：归属 v5 L1、完整正值规格、至少含一项有效 PK 字段、剔除量纲/剂型/兽药异常项、映射规范中文剂型、清洗 risk_banner_en 截断与交叉引用残渣并补齐 risk_banner_zh；
      3) L2 国内医保目录新增规格（task04）：剔除无规格 :std 空壳，仅保留可从 v5 同成分同释放机制同给药途径基线完整继承 PK 参数与剂量边界的国内常见规格；
      4) L1 英文临床警示（task02_moieties）：严格 fill-null-only，清洗 FDA 交叉引用残渣并补齐对应中文警示；
  - 三档（严格保留 v5 原样或舍弃）：
      1) 100% 沿用 v5 L3 商品变体与真实 NMPA 条码；
      2) 舍弃 demo 新增未精修 L1、低质量代谢物、quarantine_review.json 与 demo 密钥/退化门禁；
  - 发版门禁：
      data_version=6、prod-ed25519-primary-v1 签名、require_bilingual_en=True（含名称与警示全列零汉字校验）、
      golden_check.min_table_rows 不低于 v5（430 / 50 / 550 / 200 / 3500）并新增 manufactured_product_variant 下限检查。
"""

from __future__ import annotations

import argparse
import json
import math
import re
import sqlite3
import sys
import tempfile
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import build_pharma_packs as bpp  # noqa: E402
from clinical_seed_data import normalize_alias  # noqa: E402
from staging_loader import map_formulation_id, map_moiety_id  # noqa: E402

DATA_VERSION_V6 = 6
CJK_RE = re.compile(r"[\u4e00-\u9fff]")
VALID_CYP_KEYS = frozenset(
    {
        "substrates",
        "strongInhibitors",
        "moderateInhibitors",
        "weakInhibitors",
        "strongInducers",
        "moderateInducers",
    }
)

# 已知自动采集误映射别名黑名单
BLOCKED_DEMO_ALIASES: set[tuple[str, str, str]] = {
    ("埃索美拉唑镁", "MOIETY", "moi:dexlansoprazole"),  # 埃索美拉唑 != 右兰索拉唑
    ("甲基胍基乙酸", "MOIETY", "moi:sam_e"),  # 肌酸 != 腺苷蛋氨酸
}

# 经人工/规则审计确认的 task02 异常制剂剔除名单
BLOCKED_TASK02_FORMULATIONS: dict[str, str] = {
    "frm:aminophylline:injection:ir:25mg": "half_life_hours=216.0h 与茶碱参考半衰期 8h 严重冲突（正则误抓）",
    "frm:amantadine:solution:ir:50mg": "half_life_hours=4.0h 与金刚烷胺参考半衰期 16h 严重冲突（疑似 Tmax 误抓）",
    "frm:armodafinil:tablet:ir:50mg": "half_life_hours=4.0h 与阿莫达非尼参考半衰期 15h 严重冲突",
    "frm:armodafinil:tablet:ir:200mg": "half_life_hours=4.0h 与阿莫达非尼参考半衰期 15h 严重冲突",
    "frm:armodafinil:tablet:ir:250mg": "half_life_hours=4.0h 与阿莫达非尼参考半衰期 15h 严重冲突",
    "frm:baclofen:injection:ir:50mcg": "注射液被误标为 ORAL 途径（实为鞘内注射制剂）",
    "frm:budesonide_formoterol:tablet:ir:160mcg_4_5mcg": "吸入粉雾剂被误标为 tablet",
    "frm:hydrochlorothiazide_losartan:tablet:ir:50mg_12_5mg": "复方组分剂量倒置（与正确条目 frm:losartan_hydrochlorothiazide:tablet:ir:50mg_12_5mg 重复）",
    "frm:metformin:tablet:er:0mg": "规格为 0mg（解析异常）",
    "frm:mirtazapine:ointment:ir:20mg": "兽用经皮软膏（Mirataz）非人用临床制剂",
    "frm:venlafaxine:tablet:ir:37_5mg": "half_life_hours=2.0h 与文拉法辛母体 5h/代谢物 11h 不符（疑似 Tmax 误抓）",
}

# 英文原始剂型 -> v5/v6 规范中文剂型映射（对齐 UnitAndProfileLocalization.DOSAGE_FORM_BILINGUAL）
DOSAGE_FORM_ZH_MAP: dict[tuple[str, str], str] = {
    ("tablet", "IR"): "片剂",
    ("tablet", "ER"): "缓释片",
    ("tablet", "CR"): "控释片",
    ("tablet", "EC"): "肠溶片",
    ("tablet", "ODT"): "口崩片",
    ("capsule", "IR"): "胶囊",
    ("capsule", "ER"): "缓释胶囊",
    ("capsule", "CR"): "控释胶囊",
    ("capsule", "EC"): "肠溶胶囊",
    ("injection", "IR"): "注射液",
    ("injection", "DEPOT"): "长效注射液",
    ("solution", "IR"): "口服溶液",
    ("suspension", "IR"): "混悬液",
    ("granule", "IR"): "颗粒剂",
    ("patch", "ER"): "透皮贴剂",
    ("gel", "IR"): "外用凝胶",
    ("spray", "IR"): "鼻喷雾剂",
}

# 规范化中文同义剂型（对齐 UnitAndProfileLocalization.kt，减少无意义碎片化）
DOSAGE_FORM_CANONICAL_MAP: dict[str, str] = {
    "口服片剂": "片剂",
    "胶囊剂": "胶囊",
    "口服胶囊剂": "胶囊",
    "口服溶液剂": "口服溶液",
    "舌下片剂": "舌下片",
    "注射剂": "注射液",
    "凝胶": "凝胶剂",
    "鼻用喷雾剂": "鼻喷雾剂",
}

# 规范化组分含量单位大小写与同义写法
STRENGTH_UNIT_CANONICAL_MAP: dict[str, str] = {
    "mg/ml": "mg/mL",
    "ug": "mcg",
    "u/ml": "U/mL",
}

# v6 实装库已知 PK 参数自洽精修表（消除 1-cmt >10% 偏差与 2-cmt 终末半衰期失配，全部通过 pharmsol_verify 0.0% 误差复验）
V6_PK_CONSISTENCY_PATCHES: dict[str, dict[str, Any]] = {
    # 1-cmt: CL/Vd 与 ke 严格对齐标称 half_life_hours
    "frm:alprazolam:tablet:ir:0.4mg": {"vd_central_l": 50.898, "ke_hours_inv": 0.061888},
    "frm:alprazolam:tablet:ir:0_4mg": {"vd_central_l": 50.898, "ke_hours_inv": 0.061888},
    "frm:alprazolam:capsule:ir:0_3mg": {"vd_central_l": 50.898, "ke_hours_inv": 0.061888},
    "frm:fluoxetine:capsule:ir:20mg": {"clearance_l_per_h": 3.587, "ke_hours_inv": 0.00722, "ka_hours_inv": 0.65},
    "frm:fluoxetine:tablet:ir:10mg": {"clearance_l_per_h": 3.587, "ke_hours_inv": 0.00722, "ka_hours_inv": 0.65},
    "frm:lamotrigine:tablet:ir:25mg": {"vd_central_l": 85.693, "ke_hours_inv": 0.023902},
    "frm:lamotrigine:tablet:ir:100mg": {"vd_central_l": 85.693, "ke_hours_inv": 0.023902},
    "frm:omeprazole:capsule:ec:20mg": {"clearance_l_per_h": 21.0, "vd_central_l": 30.3},
    "frm:quetiapine:tablet:ir:25mg": {"vd_central_l": 1106.55, "ke_hours_inv": 0.106638},
    "frm:quetiapine:tablet:ir:100mg": {"vd_central_l": 1106.55, "ke_hours_inv": 0.106638},
    "frm:quetiapine:tablet:er:200mg": {"vd_central_l": 1191.67, "ke_hours_inv": 0.099021},
    "frm:zolpidem:tablet:ir:10mg": {"clearance_l_per_h": 10.54},
    # 2-cmt: 修正终末半衰期 beta 与标称母体 half_life_hours 严重偏差
    "frm:clonazepam:tablet:ir:0_5mg": {"clearance_l_per_h": 4.514, "ke_hours_inv": 0.045804},
    "frm:clonazepam:tablet:ir:2mg": {"clearance_l_per_h": 4.514, "ke_hours_inv": 0.045804},
    "frm:risperidone:tablet:ir:1mg": {
        "clearance_l_per_h": 26.6525,
        "vd_central_l": 55.0,
        "ke_hours_inv": 0.484591,
        "kcp_hours_inv": 0.35,
        "kpc_hours_inv": 0.55,
    },
    # task02 新合入 ER 制剂补齐缓释时长（release_duration_hours > 0）及临床剂量安全边界
    "frm:clarithromycin:tablet:er:500mg": {
        "release_duration_hours": 12.0,
        "max_single_dose_mg": 1000.0,
        "max_daily_dose_mg": 1000.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:10mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:20mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:30mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:40mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:50mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:capsule:er:60mg": {
        "release_duration_hours": 8.0,
        "tmax_hours": 4.5,
        "max_single_dose_mg": 60.0,
        "max_daily_dose_mg": 60.0,
        "min_interval_hours": 24.0,
    },
    "frm:methylphenidate:tablet:er:72mg": {
        "release_duration_hours": 10.0,
        "tmax_hours": 6.5,
        "max_single_dose_mg": 72.0,
        "max_daily_dose_mg": 72.0,
        "min_interval_hours": 24.0,
    },
    "frm:paliperidone:tablet:er:1_5mg": {
        "release_duration_hours": 20.0,
        "tmax_hours": 24.0,
        "max_single_dose_mg": 12.0,
        "max_daily_dose_mg": 12.0,
        "min_interval_hours": 24.0,
    },
    "frm:paliperidone:tablet:er:6mg": {
        "release_duration_hours": 20.0,
        "tmax_hours": 24.0,
        "max_single_dose_mg": 12.0,
        "max_daily_dose_mg": 12.0,
        "min_interval_hours": 24.0,
    },
}

# task02 清洗后的临床黑框警示双语对照表（按清洗后规范英文模板匹配，杜绝截断与残渣）
CLEAN_RISK_BANNER_RULES: list[tuple[str, str, str]] = [
    (
        "CONCOMITANT USE WITH OPIOIDS",
        "Concomitant use of benzodiazepines and opioids may result in profound sedation, respiratory depression, coma, and death. Benzodiazepines also carry risks of abuse, misuse, addiction, physical dependence, and withdrawal reactions.",
        "黑框警示：苯二氮䓬类与阿片类药物合用可致深度镇静、呼吸抑制、昏迷甚至死亡；存在滥用、依赖及突然停药戒断风险。",
    ),
    (
        "SERIOUS SKIN RASHES",
        "Lamotrigine can cause serious skin rashes, including Stevens-Johnson syndrome, requiring hospitalization and immediate discontinuation of treatment.",
        "黑框警示：拉莫三嗪可致严重皮肤不良反应（含 Stevens-Johnson 综合征），需严格按阶梯滴定，出现皮疹应立即停药就医。",
    ),
    (
        "ABUSE, MISUSE, AND ADDICTION",
        "Methylphenidate extended-release products have a high potential for abuse and misuse, which can lead to the development of a substance use disorder, including addiction.",
        "黑框警示：哌甲酯缓释制剂具有较高的滥用与误用风险，可能导致物质使用障碍和药物依赖，须在医生严密监测下使用。",
    ),
    (
        "DEMENTIA-RELATED PSYCHOSIS",
        "Elderly patients with dementia-related psychosis treated with antipsychotic drugs are at an increased risk of death. Antipsychotics are not approved for dementia-related psychosis; certain indications also carry an increased risk of suicidal thoughts and behaviors in young patients.",
        "黑框警示：抗精神病药用于老年痴呆相关精神病患者可增加死亡风险（未获批该适应症）；部分抗抑郁适应症在青少年及年轻成人中亦存在自杀念头增加风险。",
    ),
    (
        "SUICIDAL IDEATION IN CHILDREN AND ADOLESCENTS",
        "Atomoxetine increased the risk of suicidal ideation in short-term studies in children and adolescents with ADHD; closely monitor for clinical worsening and suicidality.",
        "黑框警示：托莫西汀在儿童及青少年 ADHD 短期研究中可增加自杀意念风险，用药初期及调量期须密切监测情绪与行为变化。",
    ),
    (
        "SUICIDAL",
        "Antidepressants increased the risk of suicidal thoughts and behaviors in children, adolescents, and young adults in short-term studies; monitor closely for clinical worsening and suicidality.",
        "黑框警示：抗抑郁药在儿童、青少年及年轻成人短期研究中可增加自杀念头和行为风险，起始治疗及调量期间应密切随访。",
    ),
    (
        "COMPLEX SLEEP BEHAVIORS",
        "Complex sleep behaviors, including sleep-walking and sleep-driving while not fully awake, may occur following eszopiclone use and may result in serious injury or death; discontinue immediately if experienced.",
        "黑框警示：服用右佐匹克隆后可能出现梦游、睡眠驾驶等复杂睡眠行为并致严重伤害或死亡，一旦发生须立即停药。",
    ),
    (
        "LITHIUM TOXICITY",
        "Lithium toxicity is closely related to serum lithium concentrations and can occur at doses close to therapeutic levels; facilities for prompt and accurate serum lithium monitoring must be available before initiating treatment.",
        "黑框警示：锂盐中毒与血药浓度密切相关，治疗窗窄且可在接近治疗剂量时发生，起始治疗前必须具备及时准确的血锂监测条件。",
    ),
    (
        "FETAL TOXICITY",
        "Drugs that act directly on the renin-angiotensin system can cause injury and death to the developing fetus; discontinue as soon as pregnancy is detected.",
        "黑框警示：作用于肾素-血管紧张素系统的药物可致胎儿损伤甚至死亡，一旦确认妊娠应立即停药。",
    ),
    (
        "HYPERKALEMIA",
        "Amiloride may cause potentially fatal hyperkalemia (serum potassium > 5.5 mEq/L), especially when used without a kaliuretic diuretic or in patients with renal impairment or diabetes.",
        "黑框警示：阿米洛利可引起潜在致命性高钾血症（血钾 > 5.5 mmol/L），单用或合并肾功能不全/糖尿病患者须严密监测血钾。",
    ),
    (
        "PULMONARY, HEPATIC AND CARDIAC TOXICITY",
        "Amiodarone is intended only for indicated life-threatening arrhythmias because its use is accompanied by substantial pulmonary, hepatic, and proarrhythmic toxicity.",
        "黑框警示：胺碘酮可致严重肺毒性、肝毒性及致心律失常风险，仅限用于危及生命的特定心律失常。",
    ),
    (
        "PREMATURE DISCONTINUATION OF APIXABAN",
        "Premature discontinuation of apixaban without adequate alternative anticoagulation increases the risk of thrombotic events; epidural or spinal hematoma may occur during neuraxial anesthesia.",
        "黑框警示：在缺乏替代抗凝方案时过早停用阿哌沙班可显著增加血栓事件风险；椎管内麻醉/穿刺期间存在硬膜外或脊髓血肿风险。",
    ),
    (
        "CARDIOVASCULAR THROMBOTIC EVENTS",
        "NSAIDs cause an increased risk of serious cardiovascular thrombotic events (including myocardial infarction and stroke) and serious gastrointestinal bleeding, ulceration, and perforation, which can be fatal.",
        "黑框警示：非甾体抗炎药（NSAIDs）可增加严重心血管血栓事件（心肌梗死、卒中）及致命性胃肠道出血、溃疡和穿孔风险。",
    ),
    (
        "CODEINE SULFATE",
        "Codeine exposes patients to risks of opioid addiction, abuse, misuse, life-threatening respiratory depression, accidental ingestion, and ultra-rapid CYP2D6 metabolism leading to fatal morphine toxicity.",
        "黑框警示：可待因存在阿片类成瘾、滥用及致命性呼吸抑制风险；CYP2D6 超快代谢者可因吗啡过量导致严重中毒或死亡。",
    ),
    (
        "LACTIC ACIDOSIS",
        "Postmarketing cases of metformin-associated lactic acidosis have resulted in death, hypothermia, hypotension, and resistant bradyarrhythmias; avoid in severe renal impairment and monitor risk factors.",
        "黑框警示：二甲双胍相关性乳酸酸中毒可致低体温、低血压、顽固性心动过缓甚至死亡，重度肾功能不全禁用并须防范缺氧与脱水诱因。",
    ),
    (
        "INTRAVENOUS MIDAZOLAM",
        "Intravenous midazolam has been associated with respiratory depression and respiratory arrest, especially when used for sedation in noncritical care settings; continuous monitoring and resuscitation equipment are required.",
        "黑框警示：注射用咪达唑仑可引发严重呼吸抑制和呼吸骤停，须在具备持续监护与复苏设备条件下缓慢给药。",
    ),
    (
        "SERIOUS NEUROPSYCHIATRIC EVENTS",
        "Serious neuropsychiatric events, including agitation, depression, sleep disturbances, and suicidal thoughts and behavior, have been reported with montelukast; weigh benefits and risks and monitor patients.",
        "黑框警示：孟鲁司特钠可能引起激动、抑郁、睡眠障碍及自杀念头/行为等严重神经精神不良事件，用药前须权衡获益风险并密切随访。",
    ),
]

# task02_moieties 5 条缺失警示的清洗后双语补全（严格 fill-null-only）
CLEAN_MOIETY_WARNING_ZH: dict[tuple[str, str], str] = {
    (
        "moi:acarbose",
        "pregnancy_lactation_warning_zh",
    ): "妊娠期安全性尚未充分确立（FDA 原妊娠分级 B 级），妊娠期仅在明确必要时使用；动物乳汁可见微量分布，哺乳期妇女不建议使用。",
    (
        "moi:acarbose",
        "contraindication_summary_zh",
    ): "对阿卡波糖过敏者、糖尿病酮症酸中毒、肝硬化、炎症性肠病、结肠溃疡、部分肠梗阻或易发生肠梗阻及伴显著消化吸收障碍/肠胀气加重的慢性肠道疾病患者禁用。",
    (
        "moi:atenolol",
        "pregnancy_lactation_warning_zh",
    ): "妊娠期使用 β 受体阻滞剂存在胎儿损伤与宫内发育受限风险；阿替洛尔可经人乳汁显著排泄（乳汁/血浆浓度比 1.5–6.8），曾有哺乳婴儿发生心动过缓报道，早产儿或肾功能不全婴儿风险更高，哺乳期须慎用。",
    (
        "moi:atenolol",
        "contraindication_summary_zh",
    ): "窦性心动过缓、二度及以上房室传导阻滞、心源性休克、显性心力衰竭及对阿替洛尔或辅料过敏者禁用。",
    (
        "moi:calcitriol",
        "contraindication_summary_zh",
    ): "高钙血症、存在维生素 D 中毒证据或对骨化三醇及同类药物/辅料过敏者禁用。",
}


def _has_cjk(text: str | None) -> bool:
    return bool(text and CJK_RE.search(text))


def _load_pharmsol_verify(v5_staging_dir: Path | None) -> Any:
    """加载 pharmsol_verify 解析核校验模块。"""
    if getattr(bpp, "pharmsol_verify", None) is not None:
        return bpp.pharmsol_verify
    candidates = []
    if v5_staging_dir is not None:
        candidates.append(v5_staging_dir / "_runners" / "task03")
    candidates.append(Path(r"G:\Dev\journal\local\work\staging\_runners\task03"))
    for cdir in candidates:
        if (cdir / "pharmsol_verify.py").is_file():
            if str(cdir) not in sys.path:
                sys.path.insert(0, str(cdir))
            import pharmsol_verify as pv  # type: ignore

            bpp.pharmsol_verify = pv
            return pv
    return None


def _clean_fda_cross_refs(text: str) -> str:
    """去除 FDA 说明书交叉引用残渣（如 ( 2.1 , 4.2 )、[see Warnings (5.1)]、(See WARNINGS .)）。"""
    s = text.strip()
    # 去掉 [see ...] / (see ...) 交叉引用
    s = re.sub(r"\[\s*see\b[^\]]*\]", "", s, flags=re.IGNORECASE)
    s = re.sub(r"\(\s*see\b[^)]*\)", "", s, flags=re.IGNORECASE)
    # 去掉末尾残留的 "Pregnancy: See WARNINGS - Pregnancy and Fetal Injury ."
    s = re.sub(
        r"\bPregnancy:\s*See\s+WARNINGS\s*[-–]?\s*Pregnancy and Fetal Injury\s*\.?",
        "Pregnancy: Beta-blockers may cause fetal harm and intrauterine growth restriction; weigh maternal benefit against fetal risk.",
        s,
        flags=re.IGNORECASE,
    )
    # 去掉孤立的章节编号括号如 ( 2.1 , 4.2 )
    s = re.sub(r"\(\s*\d+(?:\.\d+)*(?:\s*,\s*\d+(?:\.\d+)*)*\s*\)", "", s)
    # 规范空白与标点
    s = re.sub(r"\s+([.,;:])", r"\1", s)
    s = re.sub(r"\s{2,}", " ", s).strip()
    return s


def _clean_and_translate_risk_banner(raw_en: str | None) -> tuple[str | None, str | None]:
    """将 task02 原始 risk_banner_en 清洗去截断/去残渣，并映射为双语 (zh, en)。"""
    if not raw_en or not raw_en.strip():
        return None, None
    upper = raw_en.upper()
    for needle, clean_en, clean_zh in CLEAN_RISK_BANNER_RULES:
        if needle in upper:
            return clean_zh, clean_en
    raise RuntimeError(f"发现未纳入双语清洗映射表的新 risk_banner_en，请人工审阅后再合入: {raw_en!r}")


def _map_dosage_form_zh(dosage_form: str, release_mechanism: str, generic_name_zh: str = "") -> str:
    """将 demo 英文剂型代码统一映射为 v5 规范中文剂型名称。"""
    if _has_cjk(dosage_form):
        return dosage_form.strip()
    df_low = dosage_form.strip().lower()
    rel_up = release_mechanism.strip().upper()
    if "分散片" in generic_name_zh:
        return "分散片"
    if "干混悬剂" in generic_name_zh:
        return "干混悬剂"
    if (df_low, rel_up) in DOSAGE_FORM_ZH_MAP:
        return DOSAGE_FORM_ZH_MAP[(df_low, rel_up)]
    fallback = {
        "tablet": "片剂",
        "capsule": "胶囊剂",
        "injection": "注射液",
        "solution": "口服溶液",
        "suspension": "混悬液",
        "granule": "颗粒剂",
        "ointment": "外用软膏",
        "patch": "透皮贴剂",
        "gel": "外用凝胶",
    }
    return fallback.get(df_low, dosage_form)


def _normalize_generic_name_en(name_en: str | None, components: list[list[Any]], dosage_form_en: str, release_mech: str) -> str:
    """确保英文制剂名首字母规范且零汉字。"""
    s = (name_en or "").strip()
    if not s or _has_cjk(s):
        base = " / ".join(c[0].replace("moi:", "").replace("_", " ").title() for c in components)
        s = f"{base} {release_mech} {dosage_form_en}"
    # 首字母大写（不改动全大写缩写）
    if s and s[0].islower():
        s = s[0].upper() + s[1:]
    # 去掉复方斜杠后的小写开头，如 "Losartan / hydrochlorothiazide" -> "Losartan / Hydrochlorothiazide"
    s = re.sub(r"(/\s*)([a-z])", lambda m: m.group(1) + m.group(2).upper(), s)
    return s


def load_v5_baseline_from_db(
    v5_db_path: Path,
) -> tuple[
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[tuple[str, str, str, str]],
]:
    """从精修 v5 core-pharma-v2.db 无损读取全部表记录，保证 100% 沿用 v5 底座。"""
    conn = sqlite3.connect(str(v5_db_path))
    conn.row_factory = sqlite3.Row
    try:
        meta = dict(conn.execute("SELECT meta_key, meta_value FROM pack_meta").fetchall())
        if str(meta.get("data_version")) != "5":
            raise RuntimeError(f"基线 DB 预期 data_version=5，实际为 {meta.get('data_version')!r}: {v5_db_path}")

        moieties = [dict(r) for r in conn.execute("SELECT * FROM active_moiety ORDER BY moiety_id")]
        metabolites = [dict(r) for r in conn.execute("SELECT * FROM active_metabolite ORDER BY metabolite_id")]
        formulations = [dict(r) for r in conn.execute("SELECT * FROM clinical_formulation ORDER BY formulation_id")]

        comps_by_fid: dict[str, list[list[Any]]] = {}
        for r in conn.execute(
            "SELECT formulation_id, moiety_id, strength_value, strength_unit, strength_mg_equivalent, sort_order "
            "FROM formulation_component ORDER BY formulation_id, sort_order"
        ):
            comps_by_fid.setdefault(r["formulation_id"], []).append(
                [
                    r["moiety_id"],
                    r["strength_value"],
                    r["strength_unit"],
                    r["strength_mg_equivalent"],
                    r["sort_order"],
                ]
            )
        for f in formulations:
            f["components"] = comps_by_fid.get(f["formulation_id"], [])

        variants = [dict(r) for r in conn.execute("SELECT * FROM manufactured_product_variant ORDER BY variant_id")]
        codes_by_vid: dict[str, list[list[Any]]] = {}
        for r in conn.execute(
            "SELECT variant_id, code_type, code_prefix_or_gtin, pack_quantity "
            "FROM package_code_mapping ORDER BY variant_id, code_type, code_prefix_or_gtin"
        ):
            codes_by_vid.setdefault(r["variant_id"], []).append(
                [r["code_type"], r["code_prefix_or_gtin"], r["pack_quantity"]]
            )
        for v in variants:
            v["codes"] = codes_by_vid.get(v["variant_id"], [])

        rules = [dict(r) for r in conn.execute("SELECT * FROM drug_interaction_rule ORDER BY rule_id")]

        v5_aliases: list[tuple[str, str, str, str]] = [
            (r["display_alias"], r["target_type"], r["target_id"], r["locale"])
            for r in conn.execute(
                "SELECT display_alias, target_type, target_id, locale FROM legacy_name_alias "
                "ORDER BY alias_normalized, target_type, target_id"
            )
        ]
    finally:
        conn.close()

    return moieties, metabolites, formulations, variants, rules, v5_aliases


def _merge_demo_l1_fill_null(
    moieties: list[dict[str, Any]],
    demo_staging_dir: Path,
) -> dict[str, int]:
    """一档：仅对 v5 既有 441 个 moiety_id 回填缺失的 ATC / 药理类并集 / 受体谱 / CYP450 酶谱。"""
    t1_dir = demo_staging_dir / "task01_intl_baseline"
    stats = {
        "atc_filled": 0,
        "classes_enriched": 0,
        "receptor_filled": 0,
        "cyp_filled": 0,
    }
    if not t1_dir.is_dir():
        return stats

    by_id = {m["moiety_id"]: m for m in moieties}
    for jf in sorted(t1_dir.glob("auto_task01_moieties_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("active_moieties") or []:
            if raw.get("deprecated_at"):
                continue
            mid = map_moiety_id(raw["moiety_id"])
            target = by_id.get(mid)
            if target is None:
                continue

            # 1) atc_code 仅补空
            inc_atc = (raw.get("atc_code") or "").strip()
            if inc_atc and not (target.get("atc_code") or "").strip():
                target["atc_code"] = inc_atc
                stats["atc_filled"] += 1

            # 2) pharma_class_codes 并集增量（不覆盖/删除任何 v5 既有药理类）
            inc_cls = [str(c).strip() for c in (raw.get("pharma_class_codes") or []) if str(c).strip()]
            if inc_cls:
                base_cls = json.loads(target["pharma_class_codes_json"])
                seen = set(base_cls)
                added = [c for c in inc_cls if c not in seen]
                if added:
                    target["pharma_class_codes_json"] = json.dumps(
                        base_cls + added, ensure_ascii=False, separators=(",", ":")
                    )
                    stats["classes_enriched"] += 1

            # 3) receptor_profile 仅补空
            inc_rec = raw.get("receptor_profile") or []
            if inc_rec and not json.loads(target["receptor_profile_json"]):
                target["receptor_profile_json"] = json.dumps(
                    inc_rec, ensure_ascii=False, separators=(",", ":")
                )
                stats["receptor_filled"] += 1

            # 4) cyp450_profile 仅补空且严格校验键白名单
            inc_cyp_raw = raw.get("cyp450_profile") or {}
            if isinstance(inc_cyp_raw, dict) and inc_cyp_raw and not json.loads(target["cyp450_profile_json"]):
                clean_cyp = {
                    k: [str(x) for x in v]
                    for k, v in inc_cyp_raw.items()
                    if k in VALID_CYP_KEYS and isinstance(v, list) and v
                }
                if clean_cyp:
                    target["cyp450_profile_json"] = json.dumps(
                        clean_cyp, ensure_ascii=False, separators=(",", ":")
                    )
                    stats["cyp_filled"] += 1

    return stats


def _merge_demo_l1_warnings_fill_null(
    moieties: list[dict[str, Any]],
    demo_staging_dir: Path,
) -> dict[str, int]:
    """二档：仅当 v5 某 moiety_id 缺少 *_en 警示列时，清洗 FDA 交叉引用残渣后回填，并补齐对应中文警示。"""
    t2_dir = demo_staging_dir / "task02_fda_ema_pk"
    stats = {
        "pregnancy_lactation_warning_filled": 0,
        "hepatic_renal_warning_filled": 0,
        "contraindication_summary_filled": 0,
        "matching_zh_filled": 0,
    }
    if not t2_dir.is_dir():
        return stats

    by_id = {m["moiety_id"]: m for m in moieties}
    col_pairs = [
        ("pregnancy_lactation_warning_en", "pregnancy_lactation_warning_zh", "pregnancy_lactation_warning_filled"),
        ("hepatic_renal_warning_en", "hepatic_renal_warning_zh", "hepatic_renal_warning_filled"),
        ("contraindication_summary_en", "contraindication_summary_zh", "contraindication_summary_filled"),
    ]
    for jf in sorted(t2_dir.glob("auto_task02_moieties_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("active_moieties") or []:
            if raw.get("deprecated_at"):
                continue
            mid = map_moiety_id(raw["moiety_id"])
            target = by_id.get(mid)
            if target is None:
                continue
            for en_col, zh_col, stat_key in col_pairs:
                if (target.get(en_col) or "").strip():
                    continue
                raw_val = (raw.get(en_col) or "").strip()
                if not raw_val or _has_cjk(raw_val):
                    continue
                cleaned = _clean_fda_cross_refs(raw_val)
                if not cleaned or _has_cjk(cleaned):
                    continue
                target[en_col] = cleaned
                stats[stat_key] += 1
                if not (target.get(zh_col) or "").strip():
                    zh_text = CLEAN_MOIETY_WARNING_ZH.get((mid, zh_col))
                    if zh_text:
                        target[zh_col] = zh_text
                        stats["matching_zh_filled"] += 1
    return stats


def _verify_2cmt_strict(f: dict[str, Any], pv_mod: Any) -> tuple[bool, str]:
    """合入前独立运行 strict_2cmt_beta=True（2% 容差）与 pharmsol_verify 校验。"""
    if int(f.get("compartment_count") or 1) != 2:
        return False, "compartment_count != 2"
    ke = f.get("ke_hours_inv")
    kcp = f.get("kcp_hours_inv")
    kpc = f.get("kpc_hours_inv")
    cl = f.get("clearance_l_per_h")
    vd = f.get("vd_central_l")
    hl = f.get("half_life_hours")
    if not all(v is not None and float(v) > 0 for v in (ke, kcp, kpc, cl, vd, hl)):
        return False, "missing positive 2-cmt parameters"
    ke, kcp, kpc, cl, vd, hl = map(float, (ke, kcp, kpc, cl, vd, hl))
    s = ke + kcp + kpc
    p = ke * kpc
    disc = s * s - 4.0 * p
    if disc <= 0:
        return False, f"non-positive discriminant: {disc}"
    beta = 0.5 * (s - math.sqrt(disc))
    if beta <= 0:
        return False, f"non-positive beta: {beta}"
    if abs(ke * vd - cl) / cl > 0.02:
        return False, f"ke*Vd={ke*vd:.4f} != CL={cl}"
    t_half_beta = math.log(2.0) / beta
    if abs(t_half_beta - hl) / hl > 0.02:
        return False, f"strict_2cmt_beta failed: t1/2_beta={t_half_beta:.4f} vs hl={hl}"
    if pv_mod is None:
        return False, "pharmsol_verify module unavailable"
    res = pv_mod.verify_formulation(f)
    if not res.get("ok"):
        return False, f"pharmsol_verify failed: {res.get('errors')}"
    return True, f"ok (t1/2_beta={t_half_beta:.4f}h, hl_err={res.get('hl_rel_err_pct')}%)"


def _merge_demo_poppk_2cmt(
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    demo_staging_dir: Path,
    pv_mod: Any,
) -> dict[str, Any]:
    """一档：仅从 task03 auto_task03_poppk_*.json 吸收通过 strict_2cmt_beta + pharmsol_verify 校验的二室微常数（跳过 quarantine）。"""
    t3_dir = demo_staging_dir / "task03_pubmed_poppk"
    stats: dict[str, Any] = {"upgraded_existing": 0, "added_new": 0, "skipped": 0, "verified_details": []}
    if not t3_dir.is_dir():
        return stats

    v5_m_ids = {m["moiety_id"] for m in moieties}
    by_fid = {f["formulation_id"]: f for f in formulations}

    for jf in sorted(t3_dir.glob("auto_task03_poppk_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("clinical_formulations") or []:
            if raw.get("deprecated_at"):
                stats["skipped"] += 1
                continue
            ok, msg = _verify_2cmt_strict(raw, pv_mod)
            if not ok:
                stats["skipped"] += 1
                stats["verified_details"].append({"source_id": raw.get("formulation_id"), "status": "rejected", "reason": msg})
                continue

            fid = map_formulation_id(raw["formulation_id"])
            comps = raw.get("components") or []
            comp_mids = [map_moiety_id(c["moiety_id"]) for c in comps]
            if not comp_mids or any(mid not in v5_m_ids for mid in comp_mids):
                stats["skipped"] += 1
                continue

            # 优先匹配完全一致的 formulation_id；若为 :std 泛化条目，匹配 v5 中同成分/同释放/同途径的 1 室制剂进行二室参数升级
            targets: list[dict[str, Any]] = []
            if fid in by_fid:
                targets = [by_fid[fid]]
            elif fid.endswith(":std"):
                sorted_mids = tuple(sorted(comp_mids))
                for cand in formulations:
                    cand_mids = tuple(sorted(c[0] for c in cand["components"]))
                    if (
                        cand_mids == sorted_mids
                        and cand["release_mechanism"] == raw["release_mechanism"]
                        and cand["route"] == raw["route"]
                        and int(cand.get("compartment_count") or 1) == 1
                        and not cand.get("ke_hours_inv")
                    ):
                        targets.append(cand)

            if not targets:
                stats["skipped"] += 1
                continue

            for cur in targets:
                if int(cur.get("compartment_count") or 1) >= 2 and cur.get("ke_hours_inv"):
                    stats["skipped"] += 1
                    continue
                for k in (
                    "compartment_count",
                    "half_life_hours",
                    "ke_hours_inv",
                    "kcp_hours_inv",
                    "kpc_hours_inv",
                    "clearance_l_per_h",
                    "vd_central_l",
                ):
                    if raw.get(k) is not None:
                        cur[k] = raw[k]
                # 升级后再次对目标制剂跑一次 strict_2cmt_beta + pharmsol_verify
                ok_post, msg_post = _verify_2cmt_strict(cur, pv_mod)
                if not ok_post:
                    raise RuntimeError(f"PopPK 升级后复验失败 {cur['formulation_id']}: {msg_post}")
                stats["upgraded_existing"] += 1
                stats["verified_details"].append(
                    {"source_id": fid, "target_id": cur["formulation_id"], "status": "upgraded", "verify": msg_post}
                )

    return stats


def _build_v5_formulation_baseline_index(
    formulations: list[dict[str, Any]],
) -> dict[tuple[tuple[str, ...], str, str], dict[str, Any]]:
    """按 (sorted_moiety_ids, release_mechanism, route) 建立 v5 基线制剂索引，优先选 PK/边界最完整条目。"""
    grouped: dict[tuple[tuple[str, ...], str, str], list[dict[str, Any]]] = {}
    for f in formulations:
        mids = tuple(sorted(c[0] for c in f["components"]))
        key = (mids, f["release_mechanism"], f["route"])
        grouped.setdefault(key, []).append(f)

    def _completeness_score(f: dict[str, Any]) -> tuple[int, int, str]:
        pk_fields = (
            "half_life_hours",
            "tmax_hours",
            "bioavailability_fraction",
            "ke_hours_inv",
            "max_single_dose_mg",
            "max_daily_dose_mg",
            "min_interval_hours",
            "risk_banner_zh",
        )
        score = sum(1 for k in pk_fields if f.get(k) is not None)
        return (score, int(f.get("compartment_count") or 1), f["formulation_id"])

    return {k: sorted(vs, key=_completeness_score, reverse=True)[0] for k, vs in grouped.items()}


def _merge_demo_task02_formulations(
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    demo_staging_dir: Path,
    v5_baseline_idx: dict[tuple[tuple[str, ...], str, str], dict[str, Any]],
) -> dict[str, Any]:
    """二档：筛选并清洗 task02 FDA/EMA 新增临床制剂与复方规格。"""
    t2_dir = demo_staging_dir / "task02_fda_ema_pk"
    stats: dict[str, Any] = {
        "added": 0,
        "with_bilingual_banner": 0,
        "skipped_blocked": 0,
        "skipped_existing_or_oob": 0,
        "skipped_missing_str_or_pk": 0,
    }
    if not t2_dir.is_dir():
        return stats

    v5_m_ids = {m["moiety_id"] for m in moieties}
    by_fid = {f["formulation_id"]: f for f in formulations}

    for jf in sorted(t2_dir.glob("auto_task02_formulations_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("clinical_formulations") or []:
            if raw.get("deprecated_at"):
                continue
            fid = map_formulation_id(raw["formulation_id"])
            if fid in by_fid:
                stats["skipped_existing_or_oob"] += 1
                continue
            if fid in BLOCKED_TASK02_FORMULATIONS:
                stats["skipped_blocked"] += 1
                continue

            comps = raw.get("components") or []
            comp_mids = [map_moiety_id(c["moiety_id"]) for c in comps]
            if not comp_mids or any(mid not in v5_m_ids for mid in comp_mids):
                stats["skipped_existing_or_oob"] += 1
                continue

            # 完整规格（全部组分 strength_value > 0）
            if not all(c.get("strength_value") is not None and float(c["strength_value"]) > 0 for c in comps):
                stats["skipped_missing_str_or_pk"] += 1
                continue

            # 至少一项有效 PK 字段（half_life_hours / bioavailability_fraction）
            hl = raw.get("half_life_hours")
            bio = raw.get("bioavailability_fraction")
            valid_hl = hl is not None and 0.05 <= float(hl) <= 2000.0
            valid_bio = bio is not None and 0.0 < float(bio) <= 1.0
            if not (valid_hl or valid_bio):
                stats["skipped_missing_str_or_pk"] += 1
                continue

            # 清洗 risk_banner_en 并补齐 risk_banner_zh
            banner_zh, banner_en = _clean_and_translate_risk_banner(raw.get("risk_banner_en"))

            # 从 v5 同成分同释放机制同途径基线做缺省补全（不覆盖 FDA 实测字段）
            base = v5_baseline_idx.get((tuple(sorted(comp_mids)), raw["release_mechanism"], raw["route"]))
            if not banner_zh and not banner_en and base is not None:
                banner_zh = base.get("risk_banner_zh")
                banner_en = base.get("risk_banner_en")

            comp_rows = []
            for c in comps:
                sv = float(c["strength_value"])
                su = c.get("strength_unit")
                mg_eq = c.get("strength_mg_equivalent")
                if mg_eq is None:
                    mg_eq = bpp._to_mg_equiv(sv, su)
                comp_rows.append([map_moiety_id(c["moiety_id"]), sv, su, mg_eq, int(c.get("sort_order") or 0)])

            generic_zh = (raw.get("generic_name_zh") or "").strip()
            generic_en = _normalize_generic_name_en(
                raw.get("generic_name_en"), comp_rows, raw["dosage_form"], raw["release_mechanism"]
            )
            dosage_zh = _map_dosage_form_zh(raw["dosage_form"], raw["release_mechanism"], generic_zh)

            raw_single = raw.get("max_single_dose_mg")
            raw_daily = raw.get("max_daily_dose_mg")
            base_single = base.get("max_single_dose_mg") if base else None
            base_daily = base.get("max_daily_dose_mg") if base else None
            resolved_single = raw_single if raw_single is not None else base_single
            resolved_daily = raw_daily if raw_daily is not None else base_daily
            # 防止 task02 从 FDA 说明书误将起始剂量抓成 max_daily_dose_mg 导致单次极量 > 每日极量倒挂
            if resolved_single is not None and resolved_daily is not None and float(resolved_single) > float(resolved_daily):
                if base_daily is not None and float(base_daily) >= float(resolved_single):
                    resolved_daily = base_daily
                else:
                    resolved_daily = resolved_single

            new_f = {
                "formulation_id": fid,
                "generic_name_zh": generic_zh,
                "generic_name_en": generic_en,
                "dosage_form": dosage_zh,
                "release_mechanism": raw["release_mechanism"],
                "route": raw["route"],
                "is_compound": 1 if len(comp_rows) > 1 else int(raw.get("is_compound") or 0),
                "compartment_count": 1,
                "half_life_hours": float(hl) if valid_hl else (base.get("half_life_hours") if base else None),
                "tmax_hours": raw.get("tmax_hours") if raw.get("tmax_hours") is not None else (base.get("tmax_hours") if base else None),
                "ka_hours_inv": None,
                "ke_hours_inv": None,
                "kcp_hours_inv": None,
                "kpc_hours_inv": None,
                "k13_hours_inv": None,
                "k31_hours_inv": None,
                "clearance_l_per_h": None,
                "vd_central_l": None,
                "lag_time_hours": float(raw.get("lag_time_hours") if raw.get("lag_time_hours") is not None else (base.get("lag_time_hours") if base else 0.0)),
                "release_duration_hours": float(
                    raw.get("release_duration_hours")
                    if raw.get("release_duration_hours") is not None
                    else (base.get("release_duration_hours") if base else 0.0)
                ),
                "bioavailability_fraction": float(bio) if valid_bio else (base.get("bioavailability_fraction") if base else None),
                "food_effect": (
                    raw["food_effect"]
                    if raw.get("food_effect") and raw["food_effect"] != "UNKNOWN"
                    else (base.get("food_effect") if base else (raw.get("food_effect") or "UNKNOWN"))
                ),
                "pk_role": raw.get("pk_role") or (base.get("pk_role") if base else "STANDARD"),
                "max_single_dose_mg": resolved_single,
                "max_daily_dose_mg": resolved_daily,
                "min_interval_hours": (
                    raw.get("min_interval_hours")
                    if raw.get("min_interval_hours") is not None
                    else (base.get("min_interval_hours") if base else None)
                ),
                "risk_banner_zh": banner_zh,
                "risk_banner_en": banner_en,
                "components": comp_rows,
            }
            formulations.append(new_f)
            by_fid[fid] = new_f
            stats["added"] += 1
            if banner_zh and banner_en:
                stats["with_bilingual_banner"] += 1

    return stats


def _merge_demo_task04_nmpa_formulations(
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    demo_staging_dir: Path,
    v5_baseline_idx: dict[tuple[tuple[str, ...], str, str], dict[str, Any]],
) -> dict[str, int]:
    """二档：合入国内医保目录常见新增规格，强制从 v5 同成分同释放机制同途径基线继承 PK 与剂量边界。"""
    t4_dir = demo_staging_dir / "task04_nmpa_formulations"
    stats = {"added": 0, "skipped_existing_or_std": 0, "skipped_no_v5_baseline": 0}
    if not t4_dir.is_dir():
        return stats

    v5_m_ids = {m["moiety_id"] for m in moieties}
    by_fid = {f["formulation_id"]: f for f in formulations}

    for jf in sorted(t4_dir.glob("auto_task04_formulations_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("clinical_formulations") or []:
            if raw.get("deprecated_at"):
                continue
            fid = map_formulation_id(raw["formulation_id"])
            if fid in by_fid or fid.endswith(":std"):
                stats["skipped_existing_or_std"] += 1
                continue

            comps = raw.get("components") or []
            comp_mids = [map_moiety_id(c["moiety_id"]) for c in comps]
            if not comp_mids or any(mid not in v5_m_ids for mid in comp_mids):
                stats["skipped_existing_or_std"] += 1
                continue
            if not all(c.get("strength_value") is not None and float(c["strength_value"]) > 0 for c in comps):
                stats["skipped_existing_or_std"] += 1
                continue

            # 强制要求命中 v5 同成分 + 同释放机制 + 同给药途径基线制剂，杜绝空壳
            base = v5_baseline_idx.get((tuple(sorted(comp_mids)), raw["release_mechanism"], raw["route"]))
            if base is None or base.get("half_life_hours") is None:
                stats["skipped_no_v5_baseline"] += 1
                continue

            comp_rows = []
            for c in comps:
                sv = float(c["strength_value"])
                su = c.get("strength_unit")
                mg_eq = c.get("strength_mg_equivalent")
                if mg_eq is None:
                    mg_eq = bpp._to_mg_equiv(sv, su)
                comp_rows.append([map_moiety_id(c["moiety_id"]), sv, su, mg_eq, int(c.get("sort_order") or 0)])

            generic_zh = (raw.get("generic_name_zh") or "").strip()
            generic_en = _normalize_generic_name_en(
                raw.get("generic_name_en"), comp_rows, raw["dosage_form"], raw["release_mechanism"]
            )
            dosage_zh = _map_dosage_form_zh(raw["dosage_form"], raw["release_mechanism"], generic_zh)

            new_f = {
                "formulation_id": fid,
                "generic_name_zh": generic_zh,
                "generic_name_en": generic_en,
                "dosage_form": dosage_zh,
                "release_mechanism": raw["release_mechanism"],
                "route": raw["route"],
                "is_compound": 1 if len(comp_rows) > 1 else int(raw.get("is_compound") or 0),
                "compartment_count": base["compartment_count"],
                "half_life_hours": base["half_life_hours"],
                "tmax_hours": base["tmax_hours"],
                "ka_hours_inv": base["ka_hours_inv"],
                "ke_hours_inv": base["ke_hours_inv"],
                "kcp_hours_inv": base["kcp_hours_inv"],
                "kpc_hours_inv": base["kpc_hours_inv"],
                "k13_hours_inv": base["k13_hours_inv"],
                "k31_hours_inv": base["k31_hours_inv"],
                "clearance_l_per_h": base["clearance_l_per_h"],
                "vd_central_l": base["vd_central_l"],
                "lag_time_hours": float(base.get("lag_time_hours") or 0.0),
                "release_duration_hours": float(base.get("release_duration_hours") or 0.0),
                "bioavailability_fraction": base["bioavailability_fraction"],
                "food_effect": base["food_effect"],
                "pk_role": base["pk_role"],
                "max_single_dose_mg": base["max_single_dose_mg"],
                "max_daily_dose_mg": base["max_daily_dose_mg"],
                "min_interval_hours": base["min_interval_hours"],
                "risk_banner_zh": base.get("risk_banner_zh"),
                "risk_banner_en": base.get("risk_banner_en"),
                "components": comp_rows,
            }
            formulations.append(new_f)
            by_fid[fid] = new_f
            stats["added"] += 1

    return stats


def _merge_demo_ddi_rules(
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    variants: list[dict[str, Any]],
    rules: list[dict[str, Any]],
    demo_staging_dir: Path,
    max_ddinter_rules: int,
) -> dict[str, int]:
    """
    合入两类高价值 L4 DDI 规则：
      1) 一档：全部命中 v5 闭包的 FDA_CYP_TABLE / FDA_CYP_PRODRUG（不覆盖 v5 旧规则）；
      2) 二档：DDINTER 且 severity_level == 'UNSAFE'（双端命中 v5 L1、不覆盖已有双药对），
         按双端具备 L3 临床在售制剂 > 单端具备 L3 > 其余 v5 L1 优先级裁剪至 max_ddinter_rules。
    """
    t7_dir = demo_staging_dir / "task07_ddi_rules"
    stats = {
        "fda_cyp_added": 0,
        "ddinter_unsafe_added": 0,
        "ddinter_both_l3_added": 0,
        "ddinter_one_l3_added": 0,
        "skipped_duplicate_or_oob": 0,
    }
    if not t7_dir.is_dir():
        return stats

    v5_m_ids = {m["moiety_id"] for m in moieties}
    v5_classes = {
        str(c).strip().upper()
        for m in moieties
        for c in json.loads(m["pharma_class_codes_json"])
    }
    l3_fids = {v["formulation_id"] for v in variants}
    m_with_l3 = {c[0] for f in formulations if f["formulation_id"] in l3_fids for c in f["components"]}

    existing_ids = {r["rule_id"] for r in rules}
    existing_sig = {
        (r["subject_type"], r["subject_id"], r["object_type"], r["object_id"], r["mechanism_type"], r.get("enzyme_code"))
        for r in rules
    }
    existing_moiety_pairs: set[tuple[str, str]] = set()
    for r in rules:
        if r["subject_type"] == "MOIETY" and r["object_type"] == "MOIETY":
            a, b = sorted((r["subject_id"], r["object_id"]))
            existing_moiety_pairs.add((a, b))

    fda_candidates: list[dict[str, Any]] = []
    ddinter_candidates: list[dict[str, Any]] = []

    for jf in sorted(t7_dir.glob("auto_task07_*.json")):
        data = json.loads(jf.read_text(encoding="utf-8"))
        for raw in data.get("drug_interaction_rules") or []:
            if raw.get("deprecated_at"):
                continue
            src = (raw.get("source_ref") or "").strip().upper()
            if src not in ("FDA_CYP_TABLE", "FDA_CYP_PRODRUG", "DDINTER"):
                continue

            st = raw["subject_type"]
            ot = raw["object_type"]
            sid = map_moiety_id(raw["subject_id"]) if st == "MOIETY" else raw["subject_id"]
            oid = map_moiety_id(raw["object_id"]) if ot == "MOIETY" else raw["object_id"]

            if st == "MOIETY" and sid not in v5_m_ids:
                stats["skipped_duplicate_or_oob"] += 1
                continue
            if ot == "MOIETY" and oid not in v5_m_ids:
                stats["skipped_duplicate_or_oob"] += 1
                continue
            if st == "PHARMA_CLASS" and sid.strip().upper() not in v5_classes:
                stats["skipped_duplicate_or_oob"] += 1
                continue
            if ot == "PHARMA_CLASS" and oid.strip().upper() not in v5_classes:
                stats["skipped_duplicate_or_oob"] += 1
                continue

            szh = (raw.get("summary_zh") or "").strip()
            sen = (raw.get("summary_en") or "").strip()
            dzh = (raw.get("detail_zh") or "").strip() or None
            den = (raw.get("detail_en") or "").strip() or None
            if not szh or not sen or _has_cjk(sen) or (dzh and (not den or _has_cjk(den))):
                stats["skipped_duplicate_or_oob"] += 1
                continue

            rec = {
                "rule_id": raw["rule_id"],
                "subject_type": st,
                "subject_id": sid,
                "object_type": ot,
                "object_id": oid,
                "mechanism_type": raw["mechanism_type"],
                "enzyme_code": raw.get("enzyme_code"),
                "half_life_multiplier": raw.get("half_life_multiplier"),
                "active_metabolite_multiplier": raw.get("active_metabolite_multiplier"),
                "is_prodrug_blocked": int(raw.get("is_prodrug_blocked") or 0),
                "severity_level": raw["severity_level"],
                "summary_zh": szh,
                "detail_zh": dzh,
                "summary_en": sen,
                "detail_en": den,
                "source_ref": src,
                "subject_route": raw.get("subject_route"),
            }
            if src in ("FDA_CYP_TABLE", "FDA_CYP_PRODRUG"):
                fda_candidates.append(rec)
            elif src == "DDINTER" and rec["severity_level"] == "UNSAFE" and st == "MOIETY" and ot == "MOIETY":
                ddinter_candidates.append(rec)

    # 先合入 FDA CYP / Prodrug（高优先级）
    for rec in sorted(fda_candidates, key=lambda x: x["rule_id"]):
        sig = (rec["subject_type"], rec["subject_id"], rec["object_type"], rec["object_id"], rec["mechanism_type"], rec["enzyme_code"])
        if rec["rule_id"] in existing_ids or sig in existing_sig:
            stats["skipped_duplicate_or_oob"] += 1
            continue
        rules.append(rec)
        existing_ids.add(rec["rule_id"])
        existing_sig.add(sig)
        if rec["subject_type"] == "MOIETY" and rec["object_type"] == "MOIETY":
            existing_moiety_pairs.add(tuple(sorted((rec["subject_id"], rec["object_id"]))))
        stats["fda_cyp_added"] += 1

    # 按临床 L3 优先级排序后合入 DDINTER UNSAFE
    def _ddinter_priority(r: dict[str, Any]) -> tuple[int, str]:
        s_l3 = r["subject_id"] in m_with_l3
        o_l3 = r["object_id"] in m_with_l3
        tier = 0 if (s_l3 and o_l3) else (1 if (s_l3 or o_l3) else 2)
        return (tier, r["rule_id"])

    for rec in sorted(ddinter_candidates, key=_ddinter_priority):
        if stats["ddinter_unsafe_added"] >= max_ddinter_rules:
            break
        pair = tuple(sorted((rec["subject_id"], rec["object_id"])))
        if rec["rule_id"] in existing_ids or pair in existing_moiety_pairs:
            stats["skipped_duplicate_or_oob"] += 1
            continue
        rules.append(rec)
        existing_ids.add(rec["rule_id"])
        existing_moiety_pairs.add(pair)
        stats["ddinter_unsafe_added"] += 1
        s_l3 = rec["subject_id"] in m_with_l3
        o_l3 = rec["object_id"] in m_with_l3
        if s_l3 and o_l3:
            stats["ddinter_both_l3_added"] += 1
        elif s_l3 or o_l3:
            stats["ddinter_one_l3_added"] += 1

    return stats


def _collect_demo_clean_aliases(
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    demo_staging_dir: Path,
) -> list[tuple[str, str, str, str]]:
    """一档：仅收集命中有效 MOIETY / FORMULATION 且通过 _is_clean_alias 与黑名单的规范别名。"""
    valid_m_ids = {m["moiety_id"] for m in moieties}
    valid_f_ids = {f["formulation_id"] for f in formulations}
    out: list[tuple[str, str, str, str]] = []

    for sub, pattern in (
        ("task01_intl_baseline", "auto_task01_aliases_*.json"),
        ("task04_nmpa_formulations", "auto_task04_aliases_*.json"),
    ):
        tdir = demo_staging_dir / sub
        if not tdir.is_dir():
            continue
        for jf in sorted(tdir.glob(pattern)):
            data = json.loads(jf.read_text(encoding="utf-8"))
            for a in data.get("legacy_name_aliases") or []:
                tt = a.get("target_type")
                txt = (a.get("alias_text") or "").strip()
                loc = (a.get("locale") or "zh").strip()
                if not txt or not bpp._is_clean_alias(txt):
                    continue
                if tt == "MOIETY":
                    tid = map_moiety_id(a["target_id"])
                    if tid in valid_m_ids and (txt, "MOIETY", tid) not in BLOCKED_DEMO_ALIASES:
                        out.append((txt, "MOIETY", tid, loc))
                elif tt == "FORMULATION":
                    tid = map_formulation_id(a["target_id"])
                    if tid in valid_f_ids and (txt, "FORMULATION", tid) not in BLOCKED_DEMO_ALIASES:
                        out.append((txt, "FORMULATION", tid, loc))
    return out


# v5 底座遗留的 3 组重复/同义活性代谢物去重映射：drop_id -> keep_id（防止 PK 级联引擎重复累加暴露）
DUPLICATE_METABOLITE_DROP_TO_KEEP: dict[str, str] = {
    "met:aripiprazole:dehydroaripiprazole": "met:aripiprazole:dehydro_aripiprazole",
    "met:losartan:e3174": "met:losartan:exp3174",
    "met:risperidone:9_oh_risperidone": "met:risperidone:paliperidone",
}


def _apply_v6_quality_fixes(
    metabolites: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    variants: list[dict[str, Any]],
    rules: list[dict[str, Any]],
    aliases: list[tuple[str, str, str, str]],
) -> tuple[list[tuple[str, str, str, str]], dict[str, int]]:
    """
    v6 实装库专项质量精修：
      1) 清除 v5 底座遗留的 3 条重复/同义活性代谢物（补全保留条目的缺失 tmax_hours）；
      2) 应用 V6_PK_CONSISTENCY_PATCHES（非 Depot 1/2 室 PK 自洽对齐 + 10 条 ER 制剂 release_duration_hours 补齐）；
      3) 规范化 dosage_form 同义分裂、formulation_component.strength_unit 写法及 L3 approval_number_normalized 无前缀格式；
      4) 从已有 FDA CYP_SUBSTRATE 权威规则为 32 条缺失乘子的 DDInter PK_CYP_INHIBITION 规则回填定量乘子；
      5) 清洗前导连字符脏别名、IUPAC 立体异构碎屑短别名（1S/2R/2S）及进口批号 locale 标签。
    """
    stats = {
        "duplicate_metabolites_removed": 0,
        "pk_and_er_patched": 0,
        "dosage_form_normalized": 0,
        "strength_unit_normalized": 0,
        "approval_number_normalized_fixed": 0,
        "ddi_multipliers_backfilled": 0,
        "dirty_aliases_removed": 0,
        "alias_locale_fixed": 0,
    }

    met_by_id = {m["metabolite_id"]: m for m in metabolites}
    drop_met_ids: set[str] = set()
    for drop_id, keep_id in DUPLICATE_METABOLITE_DROP_TO_KEEP.items():
        if drop_id in met_by_id and keep_id in met_by_id:
            if met_by_id[keep_id].get("tmax_hours") is None and met_by_id[drop_id].get("tmax_hours") is not None:
                met_by_id[keep_id]["tmax_hours"] = met_by_id[drop_id]["tmax_hours"]
            drop_met_ids.add(drop_id)
    if drop_met_ids:
        metabolites[:] = [m for m in metabolites if m["metabolite_id"] not in drop_met_ids]
        stats["duplicate_metabolites_removed"] = len(drop_met_ids)

    for f in formulations:
        patch = V6_PK_CONSISTENCY_PATCHES.get(f["formulation_id"])
        if patch:
            for k, v in patch.items():
                f[k] = v
            stats["pk_and_er_patched"] += 1

        df = (f.get("dosage_form") or "").strip()
        if df in DOSAGE_FORM_CANONICAL_MAP:
            f["dosage_form"] = DOSAGE_FORM_CANONICAL_MAP[df]
            stats["dosage_form_normalized"] += 1

        for comp in f.get("components") or []:
            su = comp[2]
            if isinstance(su, str) and su.strip().lower() in STRENGTH_UNIT_CANONICAL_MAP:
                canon = STRENGTH_UNIT_CANONICAL_MAP[su.strip().lower()]
                if su != canon:
                    comp[2] = canon
                    stats["strength_unit_normalized"] += 1

    for v in variants:
        norm_app = bpp.normalize_approval_number(v.get("approval_number") or v.get("approval_number_normalized"))
        if norm_app and v.get("approval_number_normalized") != norm_app:
            v["approval_number_normalized"] = norm_app
            stats["approval_number_normalized_fixed"] += 1

    # 建立 (inhibitor_moiety_id, enzyme_code) -> half_life_multiplier 索引（来自 FDA_CYP_TABLE / 既有 CYP_SUBSTRATE 规则）
    cyp_inhibit_mult: dict[tuple[str, str], float] = {}
    for r in rules:
        if (
            r.get("subject_type") == "MOIETY"
            and r.get("object_type") == "CYP_SUBSTRATE"
            and r.get("mechanism_type") == "PK_CYP_INHIBITION"
            and r.get("enzyme_code")
            and r.get("half_life_multiplier") is not None
        ):
            cyp_inhibit_mult[(r["subject_id"], str(r["enzyme_code"]).upper())] = float(r["half_life_multiplier"])

    for r in rules:
        if (
            r.get("mechanism_type") == "PK_CYP_INHIBITION"
            and r.get("half_life_multiplier") is None
            and r.get("active_metabolite_multiplier") is None
            and r.get("subject_type") == "MOIETY"
            and r.get("enzyme_code")
        ):
            mult = cyp_inhibit_mult.get((r["subject_id"], str(r["enzyme_code"]).upper()))
            if mult is not None:
                r["half_life_multiplier"] = mult
                stats["ddi_multipliers_backfilled"] += 1

    cleaned_aliases: list[tuple[str, str, str, str]] = []
    for display_alias, target_type, target_id, locale in aliases:
        txt = (display_alias or "").strip()
        if not txt or txt.startswith("-"):
            stats["dirty_aliases_removed"] += 1
            continue
        low = txt.lower()
        if low in {"1r", "1s", "2r", "2s", "3r", "3s", "4r", "4s"}:
            stats["dirty_aliases_removed"] += 1
            continue
        if (txt, target_type, target_id) in BLOCKED_DEMO_ALIASES:
            stats["dirty_aliases_removed"] += 1
            continue
        if target_type == "MOIETY" and target_id == "moi:armodafinil" and normalize_alias(txt) in {"莫达非尼", "modafeini"}:
            stats["dirty_aliases_removed"] += 1
            continue
        fixed_loc = locale
        if fixed_loc == "zh" and not _has_cjk(txt):
            fixed_loc = "en"
            stats["alias_locale_fixed"] += 1
        cleaned_aliases.append((txt, target_type, target_id, fixed_loc))

    return cleaned_aliases, stats


def validate_all_bilingual_columns_strict(db_bytes: bytes) -> None:
    """对齐 Android 端 BilingualArchitectureGateTest：校验全部中英文配对列（含名称列）零缺失、零汉字泄漏。"""
    with tempfile.NamedTemporaryFile(suffix=".db", delete=False) as tf:
        tf.write(db_bytes)
        tmp_path = Path(tf.name)
    try:
        conn = sqlite3.connect(str(tmp_path))
        try:
            checks = [
                ("active_moiety", "moiety_id", "canonical_name_zh", "canonical_name_en"),
                ("active_moiety", "moiety_id", "pregnancy_lactation_warning_zh", "pregnancy_lactation_warning_en"),
                ("active_moiety", "moiety_id", "hepatic_renal_warning_zh", "hepatic_renal_warning_en"),
                ("active_moiety", "moiety_id", "contraindication_summary_zh", "contraindication_summary_en"),
                ("clinical_formulation", "formulation_id", "generic_name_zh", "generic_name_en"),
                ("clinical_formulation", "formulation_id", "risk_banner_zh", "risk_banner_en"),
                ("active_metabolite", "metabolite_id", "name_zh", "name_en"),
                ("drug_interaction_rule", "rule_id", "summary_zh", "summary_en"),
                ("drug_interaction_rule", "rule_id", "detail_zh", "detail_en"),
                ("manufactured_product_variant", "variant_id", "brand_name_zh", "brand_name_en"),
                ("manufactured_product_variant", "variant_id", "manufacturer_zh", "manufacturer_en"),
                ("manufactured_product_variant", "variant_id", "spec_label_zh", "spec_label_en"),
                ("manufactured_product_variant", "variant_id", "quantity_unit_zh", "quantity_unit_en"),
            ]
            errors: list[str] = []
            for table, id_col, zh_col, en_col in checks:
                for row_id, zh_val, en_val in conn.execute(f"SELECT {id_col}, {zh_col}, {en_col} FROM {table}"):
                    zh_s = (str(zh_val) if zh_val is not None else "").strip()
                    en_s = (str(en_val) if en_val is not None else "").strip()
                    if zh_s and not en_s:
                        errors.append(f"{table}.{en_col} missing for {row_id}")
                    if en_s and _has_cjk(en_s):
                        errors.append(f"{table}.{en_col} contains CJK for {row_id}: {en_s!r}")
            if errors:
                raise RuntimeError(f"全列双语零汉字门禁失败（共 {len(errors)} 处）: {errors[:10]}")
        finally:
            conn.close()
    finally:
        tmp_path.unlink(missing_ok=True)


def main() -> None:
    default_v5_db = bpp.REPO_ROOT / "app" / "src" / "main" / "assets" / "pharma_packs" / "core-pharma-v2.db"
    default_v5_staging = Path(r"G:\Dev\journal\local\work\staging")
    default_demo_staging = Path(r"G:\Dev\journal\pharma-pipeline\work\staging")
    default_out_dir = bpp.REPO_ROOT / "work" / "out_v6"

    parser = argparse.ArgumentParser(description="融合 v5 基线与 demo 三档精选增量，构建 core-pharma-v2.db (v6)")
    parser.add_argument("--v5-db", default=str(default_v5_db), help="pharma-fix 精修 v5 core-pharma-v2.db 路径")
    parser.add_argument("--v5-staging-dir", default=str(default_v5_staging), help="用于定位 pharmsol_verify 的 staging 目录")
    parser.add_argument("--demo-staging-dir", default=str(default_demo_staging), help="pharma-pipeline demo Staging 目录")
    parser.add_argument("--out-dir", default=str(default_out_dir), help="v6 产物输出目录")
    parser.add_argument("--max-ddinter-rules", type=int, default=800, help="DDINTER UNSAFE 规则合入上限（默认 800）")
    parser.add_argument("--asset-encoding", choices=["raw", "gzip"], default="raw")
    parser.add_argument("--key-id", default=None)
    parser.add_argument("--private-key-env", default=None)
    parser.add_argument("--private-key-file", default=None)
    parser.add_argument("--allow-demo-keys", action="store_true")
    parser.add_argument("--demo-seed", default=None)
    parser.add_argument("--reproducible-demo", action="store_true")
    parser.add_argument("--issued-at", default=None)
    parser.add_argument("--expires-at", default=None)
    parser.add_argument("--snapshot-date", default=None)
    parser.add_argument("--built-at-epoch-millis", type=int, default=None)
    args = parser.parse_args()

    if args.key_id is None:
        args.key_id = bpp.DEMO_DEFAULT_KEY_IDS[0] if args.allow_demo_keys else "prod-ed25519-primary-v1"

    v5_db_path = Path(args.v5_db)
    v5_staging = Path(args.v5_staging_dir)
    demo_staging = Path(args.demo_staging_dir)
    out_dir = Path(args.out_dir)
    if not v5_db_path.is_file():
        raise FileNotFoundError(f"v5 基线数据库不存在: {v5_db_path}")
    if not demo_staging.is_dir():
        raise FileNotFoundError(f"demo staging 目录不存在: {demo_staging}")

    pv_mod = _load_pharmsol_verify(v5_staging)
    if pv_mod is None:
        raise RuntimeError("无法加载 pharmsol_verify 模块，无法执行 PopPK 二室模型解析核校验")

    priv_key = bpp.resolve_signing_key(args)
    issued_at, expires_at, _snapshot_date, built_at_ms = bpp.resolve_build_timestamps(args)

    # 1. 无损加载完整 v5 精修基线
    moieties, metabolites, formulations, variants, rules, v5_aliases = load_v5_baseline_from_db(v5_db_path)
    if not variants:
        raise RuntimeError("v5 基线加载异常：L3 商品变体为空，中止 v6 构建")

    v5_counts = {
        "active_moiety": len(moieties),
        "active_metabolite": len(metabolites),
        "clinical_formulation": len(formulations),
        "manufactured_product_variant": len(variants),
        "package_code_mapping": sum(len(v["codes"]) for v in variants),
        "drug_interaction_rule": len(rules),
        "legacy_name_alias": len(v5_aliases),
    }

    # 先冻结 v5 基线制剂索引，供二档 Task02 / Task04 继承使用（严禁链式继承 demo 数据）
    v5_baseline_idx = _build_v5_formulation_baseline_index(formulations)

    # 2. 按三档护栏合入 demo 精选增量
    # 一档
    l1_delta = _merge_demo_l1_fill_null(moieties, demo_staging)
    poppk_delta = _merge_demo_poppk_2cmt(moieties, formulations, demo_staging, pv_mod)
    # 二档
    l1_warn_delta = _merge_demo_l1_warnings_fill_null(moieties, demo_staging)
    t2_l2_delta = _merge_demo_task02_formulations(moieties, formulations, demo_staging, v5_baseline_idx)
    t4_l2_delta = _merge_demo_task04_nmpa_formulations(moieties, formulations, demo_staging, v5_baseline_idx)
    ddi_delta = _merge_demo_ddi_rules(
        moieties, formulations, variants, rules, demo_staging, max_ddinter_rules=args.max_ddinter_rules
    )
    # 一档别名（保留全部 v5 别名 + demo 清洗别名）
    demo_aliases = _collect_demo_clean_aliases(moieties, formulations, demo_staging)
    extra_aliases = list(v5_aliases) + demo_aliases

    # 2.5 v6 实装库专项质量精修（代谢物去重、剂量边界、1/2室 PK 自洽、ER 缓释时长、L3 批号规范、DDInter CYP 乘子、格式与脏别名清理）
    extra_aliases, quality_fix_stats = _apply_v6_quality_fixes(metabolites, formulations, variants, rules, extra_aliases)

    # 3. 强校验 + 写入 v6 SQLite（强制 require_bilingual_en=True）
    bpp.validate_clinical_catalog(
        moieties, metabolites, formulations, rules, variants=variants, strict_2cmt_beta=False
    )
    bpp.DATA_VERSION = DATA_VERSION_V6

    out_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        core_raw, core_counts = bpp.build_core_pharma_db(
            Path(tmp) / "core-pharma-v2.db",
            issued_at=issued_at,
            built_at_epoch_millis=built_at_ms,
            moieties=moieties,
            metabolites=metabolites,
            formulations=formulations,
            variants=variants,
            rules=rules,
            extra_aliases=extra_aliases,
            pack_id="core-pharma",
            require_bilingual_en=True,
        )

    # 额外执行与 Android 端 BilingualArchitectureGateTest 等价的全列双语零汉字校验
    validate_all_bilingual_columns_strict(core_raw)

    # 4. 零退化门禁断言（不得低于去重后的 v5 基线）
    expected_floors = {
        "active_moiety": v5_counts["active_moiety"],
        "active_metabolite": v5_counts["active_metabolite"] - quality_fix_stats["duplicate_metabolites_removed"],
        "clinical_formulation": v5_counts["clinical_formulation"],
        "manufactured_product_variant": v5_counts["manufactured_product_variant"],
        "drug_interaction_rule": v5_counts["drug_interaction_rule"],
        "legacy_name_alias": v5_counts["legacy_name_alias"],
    }
    for key, floor in expected_floors.items():
        if core_counts[key] < floor:
            raise RuntimeError(f"v6 退化拦截：{key} 从预期下限={floor} 降至 v6={core_counts[key]}")

    if args.asset_encoding == "raw":
        core_artifact_bytes = core_raw
        core_artifact_name = "core-pharma-v2.db"
    else:
        core_artifact_bytes = bpp.deterministic_gzip(core_raw, "core-pharma-v2.db")
        core_artifact_name = "core-pharma-v2.db.gz"
    (out_dir / core_artifact_name).write_bytes(core_artifact_bytes)

    # 发版门禁：不低于去重后的 v5 基线（430 / 50 / 550 / 200 / 3500）并保留 manufactured_product_variant 下限检查
    min_rows = {
        "active_moiety": max(430, expected_floors["active_moiety"]),
        "active_metabolite": max(50, expected_floors["active_metabolite"]),
        "clinical_formulation": max(550, expected_floors["clinical_formulation"]),
        "manufactured_product_variant": max(1100, expected_floors["manufactured_product_variant"]),
        "drug_interaction_rule": max(200, expected_floors["drug_interaction_rule"]),
        "legacy_name_alias": 3500,
    }
    manifest_payload = {
        "manifest_version": 1,
        "issued_at": issued_at,
        "expires_at": expires_at,
        "pack_schema_version": bpp.PACK_SCHEMA_VERSION,
        "min_app_version": 73,
        "max_app_version": None,
        "revoked_versions": {},
        "packs": [
            {
                "pack_id": "core-pharma",
                "pack_type": "CORE_PHARMA",
                "city_code": None,
                "data_version": DATA_VERSION_V6,
                "requires": {},
                "artifacts": [
                    {
                        "encoding": args.asset_encoding,
                        "url": f"asset://pharma_packs/{core_artifact_name}",
                        "sha256": bpp.sha256_bytes(core_artifact_bytes),
                        "size": len(core_artifact_bytes),
                        "uncompressed_size": len(core_raw),
                    }
                ],
                "patches": [],
                "golden_check": {
                    "min_table_rows": min_rows,
                    "required_probe_ids": [
                        "frm:acetaminophen:tablet:ir:500mg",
                        "frm:acetaminophen_codeine:tablet:ir:500_8_4mg",
                        "frm:acetaminophen_codeine:tablet:ir:300_15mg",
                        "frm:ibuprofen:capsule:er:300mg",
                        "frm:aspirin:tablet:ec:100mg",
                        "frm:midazolam:tablet:ir:15mg",
                        "frm:paliperidone_palmitate:injection:depot:100mg",
                        "frm:bupropion:tablet:sr:150mg",
                        "frm:bupropion:tablet:er:150mg",
                        "frm:lamotrigine:tablet:ir:25mg",
                        "frm:estradiol_valerate:tablet:ir:1mg",
                    ],
                },
            }
        ],
    }

    signed_manifest = bpp.sign_manifest(manifest_payload, args.key_id, priv_key)
    (out_dir / "manifest.json").write_bytes(
        (json.dumps(signed_manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    )

    report = {
        "data_version": DATA_VERSION_V6,
        "key_id": args.key_id,
        "artifact": core_artifact_name,
        "size_bytes": len(core_artifact_bytes),
        "size_mb": round(len(core_artifact_bytes) / (1024 * 1024), 2),
        "sha256": bpp.sha256_bytes(core_artifact_bytes),
        "v5_baseline_counts": v5_counts,
        "v6_final_counts": core_counts,
        "golden_min_table_rows": min_rows,
        "demo_merge_delta": {
            "tier1_l1_fill_null": l1_delta,
            "tier1_poppk_2cmt": poppk_delta,
            "tier1_clean_aliases_candidates": len(demo_aliases),
            "tier2_l1_warnings_fill_null": l1_warn_delta,
            "tier2_task02_fda_ema_l2": t2_l2_delta,
            "tier2_task04_nmpa_l2": t4_l2_delta,
            "tier1_and_2_ddi_rules": ddi_delta,
            "v6_quality_fixes": quality_fix_stats,
        },
    }
    (out_dir / "v6_merge_report.json").write_bytes(
        (json.dumps(report, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    )
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

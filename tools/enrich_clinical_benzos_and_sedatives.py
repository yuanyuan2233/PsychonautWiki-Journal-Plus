# -*- coding: utf-8 -*-
"""
Phase 6: Clinical Benzodiazepines & Contemporary Sedative/Hypnotic/Neuro Expansion.

Idempotently:
1. Adds 14 authoritative clinical drugs (10 clinical benzodiazepines + 4 contemporary
   non-BZD sedative/hypnotic/anxiolytic/anticonvulsant drugs) with verified human
   clinical PK, active metabolite cascades, receptor profiles, DDI warnings, and
   strictly monotonic ROA dose/duration tables:
   - Benzodiazepines (10):
     Estazolam, Nitrazepam, Clorazepate, Clobazam, Remimazolam,
     Dimdazenil, Tofisopam, Lormetazepam, Flurazepam, Brotizolam
   - Contemporary Sedatives / Hypnotics / Neuro-Psychiatry (4):
     Ciprofol, Daridorexant, Etifoxine, Levetiracetam
2. Patches 8 existing clinical entries without breaking historical primary keys:
   - Midazolam: adds intramuscular, insufflated, buccal ROAs + crossTolerances + dosageRemark
   - Diazepam: adds intravenous, intramuscular, rectal ROAs + dosageRemark
   - Lorazepam: adds intravenous, intramuscular, sublingual ROAs + dosageRemark
   - Clonazepam: adds intravenous ROA + dosageRemark
   - Chlordiazepoxide: adds benzodiazepine/anxiolytic/habit-forming categories
   - Cinolazepam: adds benzodiazepine/hypnotic categories + Chinese commonNames
   - Anexate: preserves key, enriches Flumazenil/安易醒 aliases & clinical reversal remark
   - Vistaril: preserves key, enriches Hydroxyzine/安泰乐 aliases & antihistamine/anxiolytic categories
3. Synchronizes app/src/main/assets/substances_zh_dict.json and
   app/src/main/java/com/isaakhanimann/journal/ui/tabs/search/SubstanceLocalizationHelper.kt.
4. Validates schema, ROAs, monotonic dose tiers, PK fields, and localization parity.

Usage:
    python tools/enrich_clinical_benzos_and_sedatives.py
"""

from __future__ import annotations

import copy
import json
from pathlib import Path
from typing import Any

from enrich_authoritative_pk_and_clinical_drugs import (
    HELPER_KT_PATH,
    SUBSTANCES_PATH,
    VALID_DURATION_UNITS,
    VALID_PK_ROLES,
    ZH_DICT_PATH,
    build_pinyin_tokens,
    make_common_names,
    met,
    pk,
    target,
    update_localization_helper,
)

VALID_ROA_NAMES = {
    "oral",
    "sublingual",
    "buccal",
    "insufflated",
    "rectal",
    "transdermal",
    "subcutaneous",
    "intramuscular",
    "intravenous",
    "smoked",
    "inhaled",
}

CATEGORY_ZH_MAP = {
    "benzodiazepine": "苯二氮䓬类",
    "depressant": "中枢抑制剂",
    "habit-forming": "易成瘾",
    "anxiolytic": "抗焦虑药",
    "hypnotic": "催眠药",
    "sedative": "镇静剂",
    "anticonvulsant": "抗惊厥药",
    "antiepileptic": "抗癫痫药",
    "antihistamine": "抗组胺药",
    "antidote": "解毒剂",
    "common": "常见物质",
}


NEW_PHASE6_DRUGS: list[dict[str, Any]] = [
    # ==================== 10 Clinical Benzodiazepines ====================
    {
        "name": "Estazolam",
        "zh_name": "艾司唑仑",
        "zh_aliases": ["艾司唑仑", "舒乐安定", "三唑氯安定", "ProSom", "Eurodin"],
        "commonNames": make_common_names(
            ["艾司唑仑", "舒乐安定", "三唑氯安定"],
            ["ProSom", "Eurodin", "Estazolam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB01215",
        "isApproved": True,
        "summary": "国内门诊与住院最常用的中效三唑并苯二氮䓬类催眠抗焦虑药（商品名舒乐安定）；起效平稳、中等半衰期（10 - 24 小时），无显著长效活性代谢物蓄积，但高龄与肝功能减退者次日宿醉及跌倒风险依然明显。",
        "effectsSummary": "显著缩短入睡潜伏期、减少夜间觉醒并缓解急性焦虑紧张，兼有轻中度肌松及抗惊厥效应。",
        "dosageRemark": "临床成人常规睡前口服 1 - 2 mg（老年或体弱者建议 0.5 mg 起步）；连续用药建议不超过 2 - 4 周。按 Ashton 口径参考，约 1 - 2 mg 艾司唑仑大致相当于 10 mg 地西泮抗焦虑/镇静效价。",
        "generalRisks": "次日嗜睡宿醉、头晕步态不稳（老年人髋部骨折高危）、顺行性遗忘与呼吸抑制。",
        "longtermRisks": "长期每日服用极易形成生理依赖与耐受性；骤停可诱发反跳性失眠、激越、震颤及戒断性惊厥。",
        "saferUse": [
            "严禁与酒精、阿片类、巴比妥类或其他中枢抑制剂联用，以免叠加致命性呼吸抑制",
            "避免联用伊曲康唑、酮康唑、利托那韦或克拉霉素等强效 CYP3A4 抑制剂",
            "停药应采取阶梯式缓慢减量，切勿在长期服用后突然断药",
        ],
        "tolerance": {
            "full": "连续每日服用 1 - 2 周可形成显著镇静耐受与苯二氮䓬交叉耐受",
            "half": "4 - 7 天",
            "zero": "2 - 3 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "高心理与躯体依赖潜力（属国家第二类精神药品严格管制）",
        "toxicities": [
            "过量或合用酒精/阿片类可致深度昏迷、低血压与呼吸衰竭",
            "高龄患者夜间起身跌倒与谵妄风险",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "hypnotic", "anxiolytic", "common"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "催眠药", "抗焦虑药", "常见物质"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / GHB / Propofol (显著协同抑制呼吸中枢，致昏迷与窒息死亡风险剧增)",
                "强效 CYP3A4 抑制剂 (酮康唑、伊曲康唑、利托那韦等阻滞清除并成倍放大镇静毒性)",
            ],
            "unsafe": [
                "Fluvoxamine / Erythromycin / Cimetidine (抑制 CYP3A4 延长次日嗜睡与协调障碍)",
                "Gabapentinoids / Tricyclic Antidepressants (叠加嗜睡、共济失调与跌倒风险)",
            ],
            "uncertain": [
                "Carbamazepine / Rifampin (CYP3A4 强诱导剂可显著加快消除并削弱催眠疗效)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 0.5,
                    "commonMin": 1.0,
                    "strongMin": 2.0,
                    "heavyMin": 4.0,
                },
                "duration": {
                    "onset": {"min": 15.0, "max": 45.0, "units": "minutes"},
                    "comeup": {"min": 45.0, "max": 90.0, "units": "minutes"},
                    "peak": {"min": 1.5, "max": 3.0, "units": "hours"},
                    "offset": {"min": 3.0, "max": 6.0, "units": "hours"},
                    "total": {"min": 6.0, "max": 10.0, "units": "hours"},
                    "afterglow": {"min": 8.0, "max": 16.0, "units": "hours"},
                },
                "bioavailability": {"min": 85.0, "max": 95.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="舒乐安定 / ProSom",
            half_life="10.0 - 24.0 小时 (成人典型均值约 14.0 小时；吸烟诱导代谢者约 10h，老年人可延长至 20h+)",
            half_life_hours=14.0,
            t_max="口服 1.0 - 3.0 小时 (均值约 2.0 小时)",
            t_max_hours=2.0,
            bioavailability="口服吸收迅速且几乎完全（约 90% 以上）",
            cyp_enzymes=[
                "CYP3A4 (主要肝氧化羟化及三唑环代谢清除底物 / Substrate)",
            ],
            clearance="主要经肝脏 CYP3A4 羟化生成 4-羟基艾司唑仑及无活性氧代物后结合排泄，原形经尿排出 < 5%",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=14.0,
            washout_hours=72.0,
            washout_note="母体主导中效清除（无长效去甲地西泮级联代谢物），正常成人约 3 天完成血浆洗脱；但高龄、肝病或合用 CYP3A4 抑制剂者次日残余镇静显著延长。",
            mechanism_summary="中效三唑并苯二氮䓬 GABA-A 正向变构调节剂（PAM），直接由母体介导平稳促眠与抗焦虑效应。",
            indications=[
                "入睡困难、夜间易醒及早醒型短期失眠",
                "焦虑状态及术前辅助镇静",
            ],
            contraindications=[
                "重症肌无力、严重呼吸功能不全与重度睡眠呼吸暂停综合征",
                "合用强效 CYP3A4 抑制剂（如酮康唑、伊曲康唑）及妊娠期",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (α1/α2/α3/α5 BZD 位点)", "高亲和力完全正向变构调节剂 (增强 GABA 诱导的 Cl- 内流频率)", "high", 0.94, "母体主导"),
            ],
        ),
    },
    {
        "name": "Nitrazepam",
        "zh_name": "硝西泮",
        "zh_aliases": ["硝西泮", "硝基安定", "莫加顿", "Mogadon", "Alodorm"],
        "commonNames": make_common_names(
            ["硝西泮", "硝基安定", "莫加顿"],
            ["Mogadon", "Alodorm", "Nitrazepam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB01595",
        "isApproved": True,
        "summary": "经典长效 7-硝基苯二氮䓬类药物，广泛用于顽固性失眠及肌阵挛/婴儿痉挛等特定癫痫发作；特点是主要经肝脏硝基还原及 NAT2 乙酰化清除（极少依赖 CYP3A4），但半衰期长达 18 - 36 小时且具有突出肌松与增加气道分泌物倾向。",
        "effectsSummary": "深沉持久的催眠、强骨骼肌松弛与广谱抗惊厥作用，次日宿醉残余嗜睡感较强。",
        "dosageRemark": "成人失眠常用睡前 5 mg（范围 2.5 - 10 mg），老年减半至 2.5 mg；抗癫痫剂量需由神经科个体化滴定。按 Ashton 口径参考，约 10 mg 硝西泮大致相当于 10 mg 地西泮。",
        "generalRisks": "显著次日困倦、肌无力跌倒、构音障碍、唾液及支气管分泌物增多（肺功能不全者易诱发排痰困难与低氧）。",
        "longtermRisks": "长半衰期导致多日连续服药后明显蓄积；长期应用易致耐受、认知迟钝及停药戒断反跳。",
        "saferUse": [
            "慢阻肺、哮喘急性期或吞咽咳嗽反射减弱者慎用（气道分泌物增多可阻塞气道）",
            "严禁与酒精、阿片类及其他中枢镇静药混用",
        ],
        "tolerance": {
            "full": "连续使用数日至数周逐渐出现催眠与抗惊厥耐受",
            "half": "5 - 10 天",
            "zero": "2 - 4 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "中高躯体依赖与滥用风险",
        "toxicities": [
            "过量致深度昏迷、肌张力丧失、严重呼吸抑制及误吸性肺炎",
            "儿童/婴儿超量可致气管分泌物淤积及吞咽困难",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "hypnotic", "anticonvulsant"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "催眠药", "抗惊厥药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / Barbiturates / GHB (重度叠加呼吸抑制与误吸窒息风险)",
            ],
            "unsafe": [
                "Valproic acid (在儿童肌阵挛患者中偶有叠加深度嗜睡与分泌物增多报告)",
                "Cimetidine / Oral Contraceptives (可轻中度延缓肝清除并放大次日宿醉)",
            ],
            "uncertain": [
                "Rifampin / Phenytoin (可轻度加速清除，但远弱于对 CYP3A4 底物 BZD 的影响)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 2.5,
                    "commonMin": 5.0,
                    "strongMin": 10.0,
                    "heavyMin": 20.0,
                },
                "duration": {
                    "onset": {"min": 20.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 45.0, "max": 120.0, "units": "minutes"},
                    "peak": {"min": 1.5, "max": 3.0, "units": "hours"},
                    "offset": {"min": 5.0, "max": 10.0, "units": "hours"},
                    "total": {"min": 8.0, "max": 14.0, "units": "hours"},
                    "afterglow": {"min": 12.0, "max": 36.0, "units": "hours"},
                },
                "bioavailability": {"min": 75.0, "max": 85.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="莫加顿 / Mogadon",
            half_life="18.0 - 36.0 小时 (健康成人均值约 26.0 小时；高龄与卧床患者可达 40h+，脑脊液半衰期更长)",
            half_life_hours=26.0,
            t_max="口服 1.5 - 3.0 小时 (典型 2.0h)",
            t_max_hours=2.0,
            bioavailability="口服约 78% (范围 54% - 98%)",
            cyp_enzymes=[
                "肝脏硝基还原酶 + NAT2 (N-乙酰转移酶 2 多态性主代谢途径；较少依赖 CYP3A4)",
            ],
            clearance="7-硝基经肝还原为 7-氨基硝西泮后由 NAT2 乙酰化，代谢物基本无药理活性，经尿与粪便排出",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=26.0,
            washout_hours=130.0,
            washout_note="长半衰期（~26h）且稳态需要约 5 - 7 天才完全洗脱；连续每晚服用易出现明显的白天反应迟钝、肌力下降与跌倒蓄积。",
            mechanism_summary="长效 7-硝基苯二氮䓬全激动 PAM：母体直接主导演绎深层睡眠维持、强骨骼肌松弛及肌阵挛抑制。",
            indications=[
                "中重度短期失眠",
                "肌阵挛发作、婴儿痉挛症 (West 综合征) 等癫痫辅助控制",
            ],
            contraindications=[
                "严重呼吸衰竭、重症肌无力、急性闭角型青光眼",
                "慢性肺源性心脏病或严重气道分泌物潴留患者",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (α1/α2/α3 BZD 位点)", "长效高亲和力完全 PAM (兼具强镇静催眠与脊髓水平肌松抗惊厥)", "high", 0.94, "母体主导"),
            ],
        ),
    },
    {
        "name": "Clorazepate",
        "zh_name": "氯拉䓬酸",
        "zh_aliases": ["氯拉䓬酸", "氯氮䓬酸二钾", "氯卓酸钾", "Tranxene"],
        "commonNames": make_common_names(
            ["氯拉䓬酸", "氯氮䓬酸二钾", "氯卓酸钾"],
            ["Tranxene", "Clorazepate", "Clorazepate dipotassium"],
        ),
        "url": "https://go.drugbank.com/drugs/DB00628",
        "isApproved": True,
        "summary": "经典长效苯二氮䓬前药（临床多为二钾盐，Tranxene）：母体本身在血中极不稳定且几乎无活性，口服后在胃酸环境下迅速脱羧转化为活性长效主力 **去甲地西泮（Nordiazepam，半衰期 36 - 100 小时）**；广泛用于焦虑症、酒精戒断综合征及部分性癫痫辅助治疗。",
        "effectsSummary": "平稳持久的日间抗焦虑、抑制酒精戒断交感风暴与震颤，以及长程抗惊厥覆盖，峰谷波动平缓。",
        "dosageRemark": "临床常用口服 7.5 - 30 mg/日（分次或睡前单次给药）；注意长期使用质子泵抑制剂（奥美拉唑）或强抑酸剂使胃内 pH 升高时，前药脱羧活化速率会明显减慢。按 Ashton 口径，约 15 mg 氯拉䓬酸 ≈ 10 mg 地西泮。",
        "generalRisks": "持续嗜睡、注意力下降、共济失调及老年蓄积性认知障碍。",
        "longtermRisks": "超长半衰期前药蓄积需 1 - 2 周达稳态，停药后戒断反应往往延迟至第 5 - 10 天才浮现。",
        "saferUse": [
            "避免同服强抑酸剂/PPI 导致吸收峰值漂移并引起加量误判",
            "肝功能不全者极易造成去甲地西泮滞留超百小时，需显著减量或改用 UGT 代谢药物（如劳拉西泮）",
        ],
        "tolerance": {
            "full": "连续使用 1 - 2 周建立交叉耐受，因血药平稳，部分患者易误以为“没起效”而重复加量",
            "half": "7 - 14 天",
            "zero": "3 - 6 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "中至高躯体依赖风险（虽起效平缓、强化感较弱，但超长半衰期导致撤药期漫长）",
        "toxicities": [
            "连续数周高剂量或合并酒精/阿片类诱发延迟性深度昏迷与呼吸抑制",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "anxiolytic", "anticonvulsant"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "抗焦虑药", "抗惊厥药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / GHB / Barbiturates (持续叠加百小时长效抑制窗，极易引发呼吸衰竭)",
            ],
            "unsafe": [
                "Omeprazole / Fluvoxamine / Fluoxetine / Cimetidine (抑酸减缓前药转化，且 CYP2C19 抑制阻断去甲地西泮清除)",
            ],
            "uncertain": [
                "Antacids (高胃 pH 延迟胃内脱羧生成去甲地西泮的速度)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 3.75,
                    "commonMin": 7.5,
                    "strongMin": 15.0,
                    "heavyMin": 30.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 60.0, "max": 120.0, "units": "minutes"},
                    "peak": {"min": 1.5, "max": 3.0, "units": "hours"},
                    "offset": {"min": 12.0, "max": 30.0, "units": "hours"},
                    "total": {"min": 24.0, "max": 48.0, "units": "hours"},
                    "afterglow": {"min": 48.0, "max": 120.0, "units": "hours"},
                },
                "bioavailability": {"min": 85.0, "max": 95.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Tranxene",
            half_life="前药母体胃酸及首过 < 2 小时即耗尽；核心活性代谢物去甲地西泮 (Nordiazepam) 成人半衰期 36 - 100 小时 (典型 ~60h)",
            half_life_hours=2.0,
            t_max="生成的活性代谢物去甲地西泮约 1.0 - 2.0 小时达峰 (典型 1.5h)",
            t_max_hours=1.5,
            bioavailability="经胃酸脱羧后以去甲地西泮形式吸收入血，生物利用度约 91%",
            cyp_enzymes=[
                "胃酸非酶促快速脱羧 (核心前药活化步骤，受高胃 pH 制酸剂延缓)",
                "CYP2C19 / CYP3A4 (负责活性主力去甲地西泮进一步 3-羟化转化为奥沙西泮并清除)",
            ],
            clearance="胃酸转化为去甲地西泮后经肝 CYP2C19/3A4 羟化生成奥沙西泮，最终与葡萄糖醛酸结合经肾排泄",
            pk_role="PRODRUG",
            effective_half_life_hours=60.0,
            washout_hours=300.0,
            washout_note="典型超长洗脱前药！虽然母体在 2 小时内几乎消失，但由其 1:1 转化而来的去甲地西泮（Nordiazepam）半衰期高达 36 - 100 小时（老年人及肝病者可达 120 小时+），完整洗脱期长达 10 - 14 天！",
            mechanism_summary="前药型超长效苯二氮䓬：胃酸脱羧生成去甲地西泮并下游微弱接力奥沙西泮，实现极平稳长程 GABA-A 调节。",
            indications=[
                "广泛性焦虑障碍的平稳抗焦虑控制",
                "急性酒精戒断综合征的替代平抑与预防戒断性癫痫",
                "局灶性癫痫的辅助抗惊厥治疗",
            ],
            contraindications=[
                "急性闭角型青光眼、重症肌无力与失代偿性肝硬化",
            ],
            active_metabolites=[
                met(
                    "Nordiazepam (去甲地西泮)",
                    "胃酸脱羧直接活化生成（占全部循环活性主导 > 90%）",
                    "36.0 - 100.0 小时 (典型 60.0h)",
                    60.0,
                    1.5,
                    3.0,
                    "几乎全部口服氯拉䓬酸均以去甲地西泮形式进入体循环",
                    "部分至完全 GABA-A PAM 活性，承担抗焦虑、抗酒精戒断及超长尾随滞留的全部药理效应",
                ),
                met(
                    "Oxazepam (奥沙西泮)",
                    "去甲地西泮经 CYP3A4/2C19 3-羟化生成的下游活性次级产物",
                    "5.0 - 15.0 小时 (典型 8.5h)",
                    8.5,
                    8.0,
                    0.2,
                    "低稳态比例（迅速经 UGT 结合排出）",
                    "保留中等短效 GABA-A PAM 活性，作为末端清除枢纽",
                ),
            ],
            receptor_targets=[
                target("GABA-A 受体 (BZD 位点)", "由活性体去甲地西泮主导平稳 PAM 调制 (峰值震荡小、抗惊厥持续力强)", "high", 0.90, "代谢物主导"),
            ],
        ),
    },
    {
        "name": "Clobazam",
        "zh_name": "氯巴占",
        "zh_aliases": ["氯巴占", "氧异安定", "Onfi", "Frisium", "Urbanyl"],
        "commonNames": make_common_names(
            ["氯巴占", "氧异安定"],
            ["Onfi", "Frisium", "Urbanyl", "Sympazan", "Clobazam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB00349",
        "isApproved": True,
        "summary": "独特的 **1,5-苯二氮䓬**（氮原子位于 1,5 位而非传统 1,4 位）：因此嗜睡镇静、认知钝化与骨骼肌松弛明显轻于传统 BZD，是国内罕见病/儿童难治性癫痫（如 Lennox-Gastaut 综合征、Dravet 综合征）的核心一线用药。其长效活性代谢物 **N-去甲氯巴占** 依赖 CYP2C19 清除，在慢代谢人群或合用大麻二酚 (CBD)/奥美拉唑时浓度可飙升 3 - 5 倍！",
        "effectsSummary": "强效广谱抗癫痫惊厥与焦虑平抑，同时保持相对较低的日间过度镇静和肌无力发生率。",
        "dosageRemark": "临床癫痫常规成人 10 - 40 mg/日分两次口服（起始 5 - 10 mg/日缓慢滴定）；已知 CYP2C19 慢代谢者（亚洲人群比例较高，约 15% - 20%！）必须从 5 mg/日减量起始并上限减半！",
        "generalRisks": "嗜睡、流涎、共济失调、易怒躁动、发热与罕见严重皮肤不良反应（SJS/TEN，尤其起始前 8 周）。",
        "longtermRisks": "长半衰期代谢物持续蓄积；抗癫痫患者绝不可突然停药，否则极易诱发致命性癫痫持续状态。",
        "saferUse": [
            "亚洲人群 CYP2C19 慢代谢发生率较高，初次用药或联用奥美拉唑/氟伏沙明/CBD 时务必警惕延迟性嗜睡蓄积中毒",
            "出现不明原因皮疹、口腔溃疡或高热立即停药就医（警惕 SJS/TEN）",
            "切勿骤停，停药需以每周递减 5 - 10 mg 的极缓速度执行",
        ],
        "tolerance": {
            "full": "部分患者长期单药可出现抗癫痫蜜月期后疗效衰减，但比 1,4-BZD 更缓慢",
            "half": "7 - 14 天",
            "zero": "4 - 6 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "中等躯体依赖潜力（高于一般抗癫痫药，略低于高强化速效 1,4-BZD）",
        "toxicities": [
            "CYP2C19 慢代谢者 N-去甲氯巴占严重蓄积引发昏迷、肌张力低下与呼吸抑制",
            "罕见但高危的 Stevens-Johnson 综合征 (SJS) / 中毒性表皮坏死松解症 (TEN)",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "anticonvulsant", "antiepileptic", "anxiolytic"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "抗惊厥药", "抗癫痫药", "抗焦虑药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / CNS Depressants (协同呼吸抑制与深度镇静)",
                "Cannabidiol (CBD / 临床大麻二酚制剂：强力抑制 CYP2C19，可令活性代谢物 N-去甲氯巴占血浓度飙升 3 - 5 倍并导致重度嗜睡与转氨酶升高！)",
            ],
            "unsafe": [
                "Omeprazole / Esomeprazole / Fluvoxamine / Fluconazole / Ticlopidine (CYP2C19 抑制剂大幅升高 N-去甲氯巴占蓄积毒性)",
                "CYP3A4 强效抑制剂 (酮康唑、伊曲康唑升高母体氯巴占暴露)",
            ],
            "uncertain": [
                "Carbamazepine / Phenytoin / Phenobarbital (肝酶诱导可加快母体向 N-去甲氯巴占转化或加速清除，需监测临床发作与嗜睡平衡)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 5.0,
                    "commonMin": 10.0,
                    "strongMin": 20.0,
                    "heavyMin": 40.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 60.0, "max": 120.0, "units": "minutes"},
                    "peak": {"min": 1.0, "max": 4.0, "units": "hours"},
                    "offset": {"min": 12.0, "max": 24.0, "units": "hours"},
                    "total": {"min": 18.0, "max": 36.0, "units": "hours"},
                    "afterglow": {"min": 24.0, "max": 96.0, "units": "hours"},
                },
                "bioavailability": {"min": 85.0, "max": 95.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Onfi / Frisium",
            half_life="母体氯巴占均值 36.0 - 42.0 小时 (典型 38h)；关键活性代谢物 N-去甲氯巴占长达 71.0 - 82.0 小时 (典型 75h)",
            half_life_hours=38.0,
            t_max="口服 0.5 - 4.0 小时 (典型 1.5h)",
            t_max_hours=1.5,
            bioavailability="口服生物利用度 > 87%（食物仅微弱延迟吸收）",
            cyp_enzymes=[
                "CYP3A4 (主要催化母体 N-脱甲基生成 N-去甲氯巴占；CYP2C19/2B6 次要参与)",
                "CYP2C19 (唯一主导清除活性代谢物 N-去甲氯巴占的关键限速多态酶！慢代谢者或联用抑制剂暴露激增 3 - 5 倍)",
            ],
            clearance="肝 CYP3A4 脱甲基为长效活性体 N-去甲氯巴占，随后必须依赖 CYP2C19 羟基化失活并经肾排出",
            pk_role="ACTIVE_METABOLITE",
            effective_half_life_hours=75.0,
            washout_hours=375.0,
            washout_note="全药典最具基因/酶交互教学价值的药物之一：母体半衰期约 38 小时，而其活性代谢物 N-去甲氯巴占半衰期高达 ~75 小时（且稳态血药浓度达母体的 3 - 5 倍，效价约 20%），正常人完全洗脱需约 2 周！亚洲人群高发的 CYP2C19 慢代谢基因型或联用 CBD/奥美拉唑会令其洗脱期与镇静毒副作用暴增！",
            mechanism_summary="1,5-苯二氮䓬部分/亚型选择性倾向 GABA-A PAM：对 α2 亚型亲和保留较好而对 α1 催眠肌松相对温和，并由长效 N-去甲氯巴占接力稳态抗惊厥。",
            indications=[
                "Lennox-Gastaut 综合征 (LGS)、Dravet 综合征等难治性癫痫联合治疗",
                "急性或慢性焦虑障碍的日间温和控制",
            ],
            contraindications=[
                "严重呼吸衰竭、重症肌无力、睡眠呼吸暂停及对苯二氮䓬过敏史",
            ],
            active_metabolites=[
                met(
                    "N-Desmethylclobazam (N-去甲氯巴占 / Norclobazam)",
                    "母体经肝 CYP3A4 N-脱甲基化生成（随后依赖 CYP2C19 清除）",
                    "71.0 - 82.0 小时 (典型 75.0h；CYP2C19 慢代谢者可达 150h+)",
                    75.0,
                    24.0,
                    0.8,
                    "稳态血浆浓度达母体的 3 - 5 倍（因效价约为母体 1/5，综合稳态贡献与母体大致相当甚至超过）",
                    "完整保留 GABA-A PAM 抗惊厥及轻度镇静活性，是维持癫痫稳态保护和导致慢代谢中毒的核心主力",
                )
            ],
            receptor_targets=[
                target("GABA-A 受体 (α2/α1 BZD 位点)", "1,5-BZD 构象正向变构调节剂 (抗惊厥强而镇静肌松相对轻)", "high", 0.92, "双相共同主导"),
            ],
        ),
    },
    {
        "name": "Remimazolam",
        "zh_name": "瑞马唑仑",
        "zh_aliases": ["瑞马唑仑", "甲苯磺酸瑞马唑仑", "苯磺酸瑞马唑仑", "瑞倍宁", "Byfavo"],
        "commonNames": make_common_names(
            ["瑞马唑仑", "甲苯磺酸瑞马唑仑", "苯磺酸瑞马唑仑", "瑞倍宁"],
            ["Byfavo", "Anerem", "Aptimvo", "Remimazolam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB15101",
        "isApproved": True,
        "summary": "新一代**超短效软药物苯二氮䓬**（静脉注射用甲苯磺酸/苯磺酸瑞马唑仑），广泛应用于无痛胃肠镜检查镇静、全麻诱导与维持及 ICU 短时镇静。它融合了咪达唑仑的快速起效与瑞芬太尼的酯酶代谢理念——**不依赖 CYP450，直接由组织羧酸酯酶 CES1 水解为几乎无活性的 CNS7054**，苏醒极快、肝肾功能不全耐受好，且呼吸循环抑制显著轻于丙泊酚，还可随时被氟马西尼彻底拮抗。",
        "effectsSummary": "静注 1 - 2 分钟内快速进入可滴定的镇静催眠与顺行性遗忘状态，停药后约 10 - 15 分钟迅速清醒。",
        "dosageRemark": "临床标准成人操作镇静初始静注 5 mg（缓慢推注 1 分钟；老年或 ASA III-IV 级高危患者减至 2.5 - 5 mg），维持按需每次追加 2.5 mg（间隔 ≥ 2 分钟）；全麻诱导约 0.2 - 0.3 mg/kg。",
        "generalRisks": "低血压、心动过速或过缓、轻中度呼吸抑制/低氧血症、头晕及少数个体麻醉逆转后轻微再镇静。",
        "longtermRisks": "长时间高剂量连续泵注后偶见轻度代谢性蓄积延长苏醒，但远短于咪达唑仑。",
        "saferUse": [
            "仅限具备气道管理、血氧心电监护及拮抗剂氟马西尼的医疗场景使用",
            "与阿片类（芬太尼/瑞芬太尼/阿芬太尼）或右美托咪定联用时务必下调负荷剂量，防协同呼吸暂停",
            "注意甲苯磺酸/苯磺酸瑞马唑仑对赋形剂右旋糖酐-40 的罕见过敏反应",
        ],
        "tolerance": {
            "full": "短程围术期单次操作基本无急性耐受；ICU 连续泵注数日后可缓慢下调敏感度",
            "half": "24 hours",
            "zero": "72 hours",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "潜在强化性高但仅限院内静脉制剂流通，日常非医疗接触面极窄",
        "toxicities": [
            "过快推注或合用阿片类诱发呼吸暂停、低氧血症与一过性低血压（可迅速以氟马西尼静脉拮抗）",
        ],
        "categories": ["depressant", "benzodiazepine", "sedative", "hypnotic", "habit-forming"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "镇静剂", "催眠药", "易成瘾"],
        "interactions": {
            "dangerous": [
                "Opioids (Remifentanil / Alfentanil / Fentanyl) / Propofol / Alcohol (强效协同导致低通气、呼吸暂停与低血压)",
            ],
            "unsafe": [
                "Dexmedetomidine / Antihypertensives (叠加迷走兴奋与血压下降)",
            ],
            "uncertain": [
                "Flumazenil (特异性竞争性拮抗剂，1 - 2 分钟内逆转镇静，需注意极个别高量给药后逆转效应消退的监控)",
            ],
        },
        "roas": [
            {
                "name": "intravenous",
                "dose": {
                    "units": "mg",
                    "lightMin": 2.5,
                    "commonMin": 5.0,
                    "strongMin": 10.0,
                    "heavyMin": 15.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 90.0, "units": "seconds"},
                    "comeup": {"min": 1.0, "max": 2.0, "units": "minutes"},
                    "peak": {"min": 2.0, "max": 5.0, "units": "minutes"},
                    "offset": {"min": 8.0, "max": 20.0, "units": "minutes"},
                    "total": {"min": 15.0, "max": 40.0, "units": "minutes"},
                },
                "bioavailability": {"min": 100.0, "max": 100.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="瑞倍宁 / Byfavo",
            half_life="分布半衰期 0.5 - 2 分钟；终末消除半衰期仅 37 - 53 分钟 (~0.75 小时)；时量相关半衰期恒定约 7 - 8 分钟",
            half_life_hours=0.75,
            t_max="静脉给药后 1 - 3 分钟达大脑效应峰 (~0.05h)",
            t_max_hours=0.05,
            bioavailability="静脉 100%（口服因高首过酯酶水解决定生物利用度仅约 1% - 2%）",
            cyp_enzymes=[
                "完全不经 CYP450 肝药酶代谢！(直接由肝脏与肺/组织羧酸酯酶 CES1 / CES1A1 极速水解脱酯)",
            ],
            clearance="经组织羧酸酯酶 CES1 高速水解为亲和力低约 300 - 400 倍的无活性羧酸代谢物 CNS7054，后主要经尿液排出（无活性体蓄积风险）",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=0.75,
            washout_hours=4.0,
            washout_note="当代麻醉镇静“软药物”标杆：终末半衰期不到 1 小时（约 4 小时体内彻底清零），既规避了丙泊酚强烈的注射痛与低血压，又彻底摆脱咪达唑仑受 CYP3A4 抑制剂干扰及活性代谢物蓄积的痛点。",
            mechanism_summary="超短效可酯酶水解静脉苯二氮䓬：快速高亲和结合 GABA-A 受体并由 CES1 毫秒~分钟级卸载灭活。",
            indications=[
                "成人消化内镜、支气管镜等短时诊断/治疗性操作镇静",
                "全身麻醉诱导与维持",
            ],
            contraindications=[
                "已知对苯二氮䓬类或制剂赋形剂（右旋糖酐-40）严重过敏",
                "无监护及急救气道条件",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (α1/α2 BZD 位点)", "超快起效高选择性完全 PAM (可被氟马西尼快速拮抗)", "high", 0.96, "母体主导"),
            ],
        ),
    },
    {
        "name": "Dimdazenil",
        "zh_name": "地达西尼",
        "zh_aliases": ["地达西尼", "京诺宁", "EVT-201"],
        "commonNames": make_common_names(
            ["地达西尼", "京诺宁"],
            ["EVT-201", "Dimdazenil"],
        ),
        "url": "https://pubmed.ncbi.nlm.nih.gov/38019485/",
        "isApproved": True,
        "summary": "中国自主研发获批的 1 类失眠新药（京诺宁），属高选择性 **GABA-A α1 亚型部分正向变构调节剂（Partial PAM）**。相比传统苯二氮䓬完全激动剂，其仅部分激活氯通道上限，在有效缩短入睡时间、维持夜间睡眠的同时，显著降低次日残余嗜睡宿醉、运动共济失调及呼吸抑制风险。",
        "effectsSummary": "快速诱导平稳睡眠、减少夜间微觉醒，次日清醒度显著优于长效/中效全激动苯二氮䓬类。",
        "dosageRemark": "临床标准成人睡前口服 2.5 mg（每日不超过一次；轻中度肝损或联用中效 CYP3A4 抑制剂时酌情减半至 1.5 mg）；高脂饮食可轻度延迟达峰但总暴露量不变。",
        "generalRisks": "轻度头晕、次日轻微困倦、头痛或口干，总体共济失调与认知损害发生率显著低于传统 BZD。",
        "longtermRisks": "虽然部分激动机制理论依赖潜力低于全激动 BZD，仍建议按临床短期疗程使用并观察停药后睡眠反跳。",
        "saferUse": [
            "睡前即刻服用并保证 7 - 8 小时睡眠窗口",
            "避免联用酒精或强效 CYP3A4 抑制剂（如伊曲康唑、利托那韦）",
        ],
        "tolerance": {
            "full": "部分激动特征使其在短期 2 - 4 周临床试验中极少见明显耐受衰减",
            "half": "3 - 5 天",
            "zero": "1 - 2 周",
        },
        "crossTolerances": ["benzodiazepine", "z-drug", "depressant"],
        "addictionPotential": "明显低于传统全激动 BZD，但长期高频超量使用仍存在心理依赖可能",
        "toxicities": [
            "超量或合用酒精/阿片类可诱发过度镇静与呼吸抑制",
        ],
        "categories": ["depressant", "benzodiazepine", "hypnotic", "sedative"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "催眠药", "镇静剂"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / Propofol (虽为部分激动剂，大剂量混用仍显著放大呼吸与意识抑制)",
            ],
            "unsafe": [
                "强效 CYP3A4 抑制剂 (酮康唑、伊曲康唑、克拉霉素等升高暴露)",
            ],
            "uncertain": [
                "CYP3A4 诱导剂 (利福平、卡马西平可能降低夜间助眠效果)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 1.25,
                    "commonMin": 2.5,
                    "strongMin": 5.0,
                    "heavyMin": 7.5,
                },
                "duration": {
                    "onset": {"min": 15.0, "max": 40.0, "units": "minutes"},
                    "comeup": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "peak": {"min": 0.75, "max": 1.5, "units": "hours"},
                    "offset": {"min": 3.0, "max": 5.0, "units": "hours"},
                    "total": {"min": 5.0, "max": 8.0, "units": "hours"},
                },
                "bioavailability": {"min": 70.0, "max": 85.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="京诺宁",
            half_life="约 3.5 - 4.3 小时 (成人临床试验均值约 4.0 小时；连续每晚服药无明显蓄积)",
            half_life_hours=4.0,
            t_max="空腹口服约 0.5 - 1.5 小时 (典型 1.0 小时；高脂饮食略延后)",
            t_max_hours=1.0,
            bioavailability="口服吸收迅速且生物利用度高（线性药代动力学特征明显）",
            cyp_enzymes=[
                "CYP3A4 (主要参与肝脏氧化生物转化途径 / Substrate)",
            ],
            clearance="主要经肝脏 CYP3A4 等氧化代谢及结合后经尿与粪便排出",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=4.0,
            washout_hours=24.0,
            washout_note="约 4 小时半衰期结合部分激动天花板效应，24 小时内基本完成血浆洗脱，临床设计重点即为消除“次日宿醉残余效应”。",
            mechanism_summary="高选择性 GABA-A α1 亚型部分正向变构调节剂（Partial PAM），通过受控最大效能窗口改善睡眠结构并减少宿醉。",
            indications=[
                "成人失眠症的短期治疗（入睡困难及睡眠维持障碍）",
            ],
            contraindications=[
                "对本品成分过敏、重症肌无力、严重肝功能损害或严重睡眠呼吸暂停",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (α1 偏好 BZD 位点)", "高亲和力部分正向变构调节剂 (Partial PAM，最大增强幅度受限于约 30% - 40% 内在效能)", "high", 0.92, "母体主导"),
            ],
        ),
    },
    {
        "name": "Tofisopam",
        "zh_name": "托菲索帕",
        "zh_aliases": ["托菲索帕", "谷维素衍生物非典型 BZD", "康尔静", "Grandaxin", "Emandaxin"],
        "commonNames": make_common_names(
            ["托菲索帕", "康尔静"],
            ["Grandaxin", "Emandaxin", "Tofisopam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB08811",
        "isApproved": True,
        "summary": "独特的 **2,3-苯二氮䓬**（氮原子位置不同导致空间构象完全改变）：在临床剂量下**几乎不结合经典 GABA-A 苯二氮䓬位点**，而是作为磷酸二酯酶 **PDE4 / PDE10A 抑制剂**与间接多巴胺能/植物神经调节剂发挥作用。最大临床特色是**纯日间抗焦虑与植物神经功能改善——基本无镇静嗜睡、无肌松、无抗惊厥、无健忘与显著躯体戒断风险**！",
        "effectsSummary": "温和的日间焦虑平抑、改善心悸潮热出汗等植物神经紊乱症状及轻度提神清醒感（极少数人反而出现轻度兴奋失眠）。",
        "dosageRemark": "临床常规成人 50 mg/次，每日 1 - 3 次（日总剂量 50 - 300 mg）；建议末次服药不晚于下午，避免偶发的轻度入睡延迟；不可用于替代需要抗惊厥或重度镇静戒断覆盖的传统 1,4-BZD。",
        "generalRisks": "轻度胃肠不适、口干、偶见失眠、激惹或头痛；一般不损伤驾驶与日间认知操作能力。",
        "longtermRisks": "与传统 1,4-BZD 不同，无明显耐受递增或停药大发作戒断综合征，但自身具有 **CYP3A4 抑制潜力**（可升高他克莫司、环孢素、华法林或卡马西平浓度）。",
        "saferUse": [
            "切勿把托菲索帕误当作传统 1,4-苯二氮䓬去应对癫痫持续状态或酒精/阿普唑仑戒断防惊厥（它无抗惊厥保护作用！）",
            "注意其作为 CYP3A4 中/弱抑制剂可升高同服他克莫司、华法林及部分 1,4-BZD 血药浓度",
        ],
        "tolerance": {
            "full": "临床治疗期基本不产生经典 BZD 镇静耐受",
            "half": "24 hours",
            "zero": "72 hours",
        },
        "crossTolerances": [],
        "addictionPotential": "极低（无欣快强化与典型 BZD 戒断反应，但对易冲动焦虑者切忌超量尝试）",
        "toxicities": [
            "极高过量可出现轻中度意识混乱或抽搐阈值下降（不可当作典型 1,4-BZD 依赖替代）",
        ],
        "categories": ["benzodiazepine", "anxiolytic"],
        "categories_zh": ["苯二氮䓬类", "抗焦虑药"],
        "interactions": {
            "dangerous": [
                "Tacrolimus / Cyclosporine (托菲索帕抑制 CYP3A4，可显著升高免疫抑制剂血药浓度导致肾毒/神经毒性！)",
            ],
            "unsafe": [
                "Warfarin / Carbamazepine / Alprazolam (可能因 CYP3A4 抑制轻微升高合用药物暴露)",
                "Alcohol / 1,4-Benzodiazepines (虽自身镇静极轻，仍避免盲目叠加测试)",
            ],
            "uncertain": [
                "Levodopa / Dopaminergics (通过纹状体 PDE10A 间接交互可能轻度调整多巴胺反应)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 25.0,
                    "commonMin": 50.0,
                    "strongMin": 100.0,
                    "heavyMin": 200.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 45.0, "max": 90.0, "units": "minutes"},
                    "peak": {"min": 1.0, "max": 2.0, "units": "hours"},
                    "offset": {"min": 3.0, "max": 6.0, "units": "hours"},
                    "total": {"min": 6.0, "max": 10.0, "units": "hours"},
                },
                "bioavailability": {"min": 60.0, "max": 80.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="康尔静 / Grandaxin",
            half_life="约 6.0 - 8.0 小时 (健康成人均值约 7.0 小时)",
            half_life_hours=7.0,
            t_max="口服约 1.0 - 2.0 小时 (典型 1.5h)",
            t_max_hours=1.5,
            bioavailability="口服吸收迅速完全（肝脏一定首过 O-去甲基化）",
            cyp_enzymes=[
                "CYP3A4 (主要 O-去甲基代谢底物 / Substrate；同时自身对 CYP3A4 呈临床可见的抑制作用 / Inhibitor！)",
            ],
            clearance="主要经肝脏 CYP3A4 O-去甲基化后形成葡萄糖醛酸结合物，约 60% - 80% 经尿排出，余经粪便排出",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=7.0,
            washout_hours=36.0,
            washout_note="约 7 小时半衰期，36 小时完成血浆洗脱；重点留意其对同服 CYP3A4 底物（如他克莫司、咪达唑仑）的抑制滞留。",
            mechanism_summary="非典型 2,3-苯二氮䓬：绕开传统 GABA-A BZD 镇静位点，通过抑制纹状体/边缘系统 PDE4/PDE10A 实现非镇静性抗焦虑与自主神经稳态。",
            indications=[
                "焦虑症、伴明显自主神经症状的躯体化/更年期及心血管神经官能症",
                "需要保持日间高度警觉工作者的轻中度焦虑治疗",
            ],
            contraindications=[
                "妊娠早期、严重激越性精神病、联合使用他克莫司/环孢素者",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("磷酸二酯酶 PDE4 / PDE10A", "竞争性抑制剂 (提升边缘系统 cAMP/cGMP 信号并间接稳定自主神经与抗焦虑)", "high", 0.85, "母体主导"),
                target("GABA-A 受体 (经典 BZD 位点)", "几乎无直接结合亲和力（故不引致传统 BZD 嗜睡、肌松与防惊厥）", "low", 0.10, "母体主导"),
            ],
        ),
    },
    {
        "name": "Lormetazepam",
        "zh_name": "氯美西泮",
        "zh_aliases": ["氯美西泮", "氯甲西泮", "诺克安定", "Noctamid", "Loramet"],
        "commonNames": make_common_names(
            ["氯美西泮", "氯甲西泮", "诺克安定"],
            ["Noctamid", "Loramet", "Pronoctan", "Lormetazepam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB01544",
        "isApproved": True,
        "summary": "欧洲及多国临床指南常用短至中效 3-羟基苯二氮䓬催眠药。与劳拉西泮、奥沙西泮一样，其代谢**几乎完全不依赖 CYP450 肝药酶，直接经 UGT 葡萄糖醛酸化结合失活**，因此在肝功能轻中度减退或同时服用大量 CYP 抑制剂的多药共病老年患者中，动力学稳定性远优于三唑仑、艾司唑仑和咪达唑仑。",
        "effectsSummary": "迅速促进入睡并平稳维持整夜睡眠，正常剂量下无长效活性代谢物残留。",
        "dosageRemark": "临床成人睡前 0.5 - 2 mg 口服（老年患者推荐 0.5 mg 起）；按 Ashton 口径参考，约 1 - 2 mg 氯美西泮 ≈ 10 mg 地西泮。",
        "generalRisks": "次日轻度嗜睡、头晕、顺行性遗忘及高龄患者步态不稳跌倒风险。",
        "longtermRisks": "连续长期服用迅速出现催眠耐受与反跳性失眠；骤停可诱发焦虑与戒断反应。",
        "saferUse": [
            "虽不受 CYP3A4 抑制剂干扰，仍严禁与酒精、阿片类或丙戊酸钠（可轻度抑制 UGT）叠加高剂量",
            "仅作 2 - 4 周短期催眠过渡，配合认知行为疗法 (CBT-I)",
        ],
        "tolerance": {
            "full": "连续每日服用 1 - 2 周出现催眠耐受",
            "half": "4 - 7 天",
            "zero": "2 - 3 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "高躯体与心理依赖潜力（尤其速效口服片剂）",
        "toxicities": [
            "与酒精或阿片类合用引起呼吸衰竭及深度昏迷",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "hypnotic"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "催眠药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / GHB / Propofol (显著叠加中枢与呼吸抑制致死风险)",
            ],
            "unsafe": [
                "Valproic acid / Probenecid (抑制 UGT 葡萄糖醛酸化可轻度升高血浓度约 20% - 40%)",
            ],
            "uncertain": [
                "CYP3A4 Inhibitors (几乎不发生 CYP 介导代谢升高，显著安全于常规 CYP3A4 型 BZD)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 0.5,
                    "commonMin": 1.0,
                    "strongMin": 2.0,
                    "heavyMin": 4.0,
                },
                "duration": {
                    "onset": {"min": 15.0, "max": 30.0, "units": "minutes"},
                    "comeup": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "peak": {"min": 1.0, "max": 2.0, "units": "hours"},
                    "offset": {"min": 4.0, "max": 7.0, "units": "hours"},
                    "total": {"min": 6.0, "max": 10.0, "units": "hours"},
                },
                "bioavailability": {"min": 75.0, "max": 85.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Noctamid",
            half_life="约 10.0 - 12.0 小时 (成人均值约 11.0 小时)",
            half_life_hours=11.0,
            t_max="口服 1.0 - 2.0 小时 (典型 1.5h)",
            t_max_hours=1.5,
            bioavailability="口服生物利用度约 80%",
            cyp_enzymes=[
                "不依赖 CYP450 氧化途径！(约 90% 以上直接经肝脏 UGT 葡萄糖醛酸转移酶结合失活)",
            ],
            clearance="直接经 UGT 葡萄糖醛酸化为无活性水溶性结合物经肾排出（< 6% 微量脱甲基为劳拉西泮后亦迅速 UGT 结合）",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=11.0,
            washout_hours=55.0,
            washout_note="经典“肝病/老年相对友好型 UGT 途径 BZD”：母体半衰期约 11 小时、约 55 小时洗脱完毕，几乎不产生长期蓄积的活性中间体，也不受常见 CYP3A4 抗生素/抗真菌药影响。",
            mechanism_summary="中短效 3-羟基苯二氮䓬完全 PAM：绕开肝药酶氧化直接结合失活，专攻平稳快速催眠。",
            indications=[
                "成人中重度短期失眠及麻醉术前夜镇静",
            ],
            contraindications=[
                "重症肌无力、严重呼吸衰竭及重度阻塞性睡眠呼吸暂停",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (α1/α2 BZD 位点)", "高亲和力完全 PAM (强效镇静催眠与肌松)", "high", 0.95, "母体主导"),
            ],
        ),
    },
    {
        "name": "Flurazepam",
        "zh_name": "氟西泮",
        "zh_aliases": ["氟西泮", "氟安定", "盐酸氟西泮", "Dalmane", "Dalmadorm"],
        "commonNames": make_common_names(
            ["氟西泮", "氟安定", "盐酸氟西泮"],
            ["Dalmane", "Dalmadorm", "Flurazepam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB00690",
        "isApproved": True,
        "summary": "经典超长尾随苯二氮䓬类催眠药：口服母体在首过中即迅速耗竭（半衰期仅约 2.3 小时），但经 CYP3A4 转化为超长半衰期活性代谢物 **N-去烷基氟西泮（半衰期 40 - 120 小时，老年可达 160 小时！）**，因而连服多晚后体内稳态蓄积极强，是老年跌倒与白天持续昏沉宿醉的典型警示代表。",
        "effectsSummary": "入睡迅速且维持整夜深睡，但连续使用数日后白天持久残余镇静、反应迟钝与肌肉无力感极其明显。",
        "dosageRemark": "临床成人常规睡前 15 - 30 mg 口服（老年禁用高量，仅 15 mg 甚至改用短效药）；按 Ashton 口径参考，约 15 - 30 mg 氟西泮 ≈ 10 mg 地西泮。",
        "generalRisks": "严重的次日宿醉嗜睡、平衡协调丧失、老年夜间摔伤骨折与认知障碍。",
        "longtermRisks": "超长活性代谢物需要 2 - 3 周方能完全清零，停药初期无感而 1 周后出现迟发性失眠反跳与焦虑。",
        "saferUse": [
            "65 岁以上老年人应尽量避免使用氟西泮（Beers 老年潜在不适当用药清单重点提示药物）",
            "连续服用切忌根据“第一晚感觉还行”在随后几天盲目加量——稳态血药要在第 7 - 10 天才攀升到顶",
        ],
        "tolerance": {
            "full": "连续使用数周形成交叉耐受，因自身蓄积长，减停周期常需数周",
            "half": "7 - 14 天",
            "zero": "3 - 6 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "中高躯体依赖风险（长半衰期使撤药更缓慢隐蔽）",
        "toxicities": [
            "多日叠加与酒精/阿片混用引发迁延数日的昏迷与低通气",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "hypnotic"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "催眠药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / GHB / Propofol (叠加超长半衰期代谢物导致持久性呼吸抑制)",
            ],
            "unsafe": [
                "CYP3A4 Inhibitors (伊曲康唑、克拉霉素、西咪替丁进一步延长百小时级代谢物残留)",
            ],
            "uncertain": [
                "Phenytoin / Carbamazepine (诱导肝酶改变母体及代谢物比例)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 7.5,
                    "commonMin": 15.0,
                    "strongMin": 30.0,
                    "heavyMin": 60.0,
                },
                "duration": {
                    "onset": {"min": 15.0, "max": 45.0, "units": "minutes"},
                    "comeup": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "peak": {"min": 0.5, "max": 1.5, "units": "hours"},
                    "offset": {"min": 6.0, "max": 12.0, "units": "hours"},
                    "total": {"min": 8.0, "max": 16.0, "units": "hours"},
                    "afterglow": {"min": 48.0, "max": 144.0, "units": "hours"},
                },
                "bioavailability": {"min": 80.0, "max": 95.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Dalmane",
            half_life="母体仅约 2.3 小时；核心长效活性代谢物 N-去烷基氟西泮半衰期 40.0 - 120.0 小时 (典型 75h，高龄男性可达 160h)",
            half_life_hours=2.3,
            t_max="快效羟乙基氟西泮 0.5 - 1.0 小时；长效 N-去烷基氟西泮约 8 - 12 小时 (综合主峰约 1.0h)",
            t_max_hours=1.0,
            bioavailability="口服迅速吸收并在首过中几乎全部转化为活性代谢物群",
            cyp_enzymes=[
                "CYP3A4 / CYP2C19 (催化母体 N-脱烷基与侧链氧化，并缓慢清除 N-去烷基氟西泮)",
            ],
            clearance="极迅速转化为 N-羟乙基氟西泮（短效接力）及超长半衰期 N-去烷基氟西泮，最终经 3-羟化并 UGT 结合从尿液排出",
            pk_role="PRODRUG",
            effective_half_life_hours=75.0,
            washout_hours=375.0,
            washout_note="药典经典“短母体 + 超长活性代谢物”陷阱：口服后数天内的血药几乎全靠 **N-去烷基氟西泮**（t1/2 ≈ 75h）硬扛，完全洗脱需长达 2 周以上，合用酒精或阿片类时哪怕前天停药仍可处于危险叠加窗口！",
            mechanism_summary="前药型双相接力苯二氮䓬：短效羟乙基代谢物负责当夜入睡，超长效 N-去烷基氟西泮接管多日长尾宿醉与蓄积效应。",
            indications=[
                "成人顽固性失眠短期治疗（现多被短中效品种替代）",
            ],
            contraindications=[
                "高龄体弱患者、严重睡眠呼吸暂停、重症肌无力及妊娠期",
            ],
            active_metabolites=[
                met(
                    "N-1-Hydroxyethylflurazepam (N-羟乙基氟西泮)",
                    "母体经肝快速氧化首过生成",
                    "2.0 - 4.0 小时 (典型 3.0h)",
                    3.0,
                    1.0,
                    0.5,
                    "服药初夜快速峰值贡献早期催眠诱发",
                    "强效 GABA-A PAM，主导入睡诱导期效应",
                ),
                met(
                    "N-Desalkylflurazepam (N-去烷基氟西泮)",
                    "母体及羟乙基产物 N-脱侧链生成",
                    "40.0 - 120.0 小时 (典型 75.0h)",
                    75.0,
                    10.0,
                    4.0,
                    "连服数日后血浆稳态 AUC 远超母体十倍以上",
                    "完整强效 GABA-A PAM，导致整周蓄积、日间宿醉与老年跌倒风险",
                ),
            ],
            receptor_targets=[
                target("GABA-A 受体 (BZD 位点)", "通过双级活性代谢物持续提供完全 PAM 抑制", "high", 0.92, "代谢物主导"),
            ],
        ),
    },
    {
        "name": "Brotizolam",
        "zh_name": "溴替唑仑",
        "zh_aliases": ["溴替唑仑", "兰多明", "Lendormin", "Ladormin"],
        "commonNames": make_common_names(
            ["溴替唑仑", "兰多明"],
            ["Lendormin", "Ladormin", "Brotizolam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB09017",
        "isApproved": True,
        "summary": "高活性、短效噻吩并三唑并二氮䓬类催眠药（结构与依托唑仑同源，临床常规单剂仅 **0.125 - 0.25 mg**），在日本、台湾及欧洲地区广泛作为一线入睡困难催眠药。吸收迅速、半衰期约 4 - 7 小时，主要依赖 CYP3A4 羟化失活，几乎无长效活性残余。",
        "effectsSummary": "极速诱导自然样入睡且维持 6 - 7 小时夜间睡眠，常规 0.25 mg 下次日残余困倦较少，但微克/亚毫克级高效价极易因错估剂量导致健忘与行为失控。",
        "dosageRemark": "临床标准成人睡前仅 **0.25 mg**（老年减半为 **0.125 mg**），极微小的毫克差即可带来数倍效应跨度！按 Ashton 口径参考，约 0.25 mg 溴替唑仑 ≈ 5 - 10 mg 地西泮。",
        "generalRisks": "顺行性遗忘（尤其服药后未立即躺床而继续活动/玩手机时）、反跳性早醒及高龄跌倒。",
        "longtermRisks": "短效高效价使心理成瘾与反跳性失眠出现得比长效 BZD 更早更剧烈。",
        "saferUse": [
            "高效价亚毫克制剂（0.25 mg/片），切勿按“一片 5 mg/10 mg”直觉盲目吞服多片",
            "服药后立刻上床休息，严禁同饮酒精或葡萄柚汁/伊曲康唑等 CYP3A4 抑制剂",
        ],
        "tolerance": {
            "full": "连续每日使用 1 - 2 周易出现入睡效价衰减及清晨反跳",
            "half": "3 - 5 天",
            "zero": "1 - 2 周",
        },
        "crossTolerances": ["benzodiazepine", "depressant"],
        "addictionPotential": "高心理与躯体依赖风险（强效快起效特征）",
        "toxicities": [
            "超量或合用酒精/阿片类诱发深度遗忘行为障碍及呼吸抑制昏迷",
        ],
        "categories": ["depressant", "benzodiazepine", "habit-forming", "hypnotic"],
        "categories_zh": ["中枢抑制剂", "苯二氮䓬类", "易成瘾", "催眠药"],
        "interactions": {
            "dangerous": [
                "Alcohol / Opioids / GHB (急速叠加遗忘失控与呼吸抑制昏迷)",
                "强效 CYP3A4 抑制剂 (伊曲康唑、酮康唑、利托那韦令 AUC 成倍暴涨并导致严重昏睡)",
            ],
            "unsafe": [
                "Grapefruit juice / Erythromycin / Fluvoxamine (减慢清除加重次日协调障碍)",
            ],
            "uncertain": [
                "Rifampin / Carbamazepine (强效 CYP3A4 诱导可令催眠彻底失效)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 0.125,
                    "commonMin": 0.25,
                    "strongMin": 0.5,
                    "heavyMin": 1.0,
                },
                "duration": {
                    "onset": {"min": 15.0, "max": 30.0, "units": "minutes"},
                    "comeup": {"min": 25.0, "max": 50.0, "units": "minutes"},
                    "peak": {"min": 0.75, "max": 1.5, "units": "hours"},
                    "offset": {"min": 2.5, "max": 4.5, "units": "hours"},
                    "total": {"min": 5.0, "max": 8.0, "units": "hours"},
                },
                "bioavailability": {"min": 65.0, "max": 75.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Lendormin",
            half_life="约 4.0 - 7.0 小时 (健康成人典型均值约 5.0 小时；老年延长至约 9h)",
            half_life_hours=5.0,
            t_max="口服 0.5 - 2.0 小时 (典型 1.0h)",
            t_max_hours=1.0,
            bioavailability="口服约 70%",
            cyp_enzymes=[
                "CYP3A4 (核心肝羟化清除底物 / Substrate；极敏感于强效 CYP3A4 抑制剂/诱导剂)",
            ],
            clearance="经 CYP3A4 迅速羟化生成微弱活性/短效 1-羟甲基与 4-羟基产物后即刻 UGT 结合并经尿（~65%）与粪便排出",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=5.0,
            washout_hours=25.0,
            washout_note="短效高亲和力催眠药，正常肝功下约 25 小时血浆清零，无显著次日蓄积；但因极度依赖 CYP3A4 灭活，联用伊曲康唑或大量葡萄柚汁后宿醉风险骤增。",
            mechanism_summary="高亲和力噻吩并三唑并二氮䓬完全 PAM，在亚毫克剂量下高效触发 GABA-A 促眠通路。",
            indications=[
                "成人入睡困难与短期失眠症",
            ],
            contraindications=[
                "重症肌无力、严重呼吸衰竭、重度肝硬化与联用强效 CYP3A4 抑制剂",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (BZD 位点)", "亚毫克级极高亲和力完全 PAM (Kd < 1 nM，主导入睡诱导)", "high", 0.97, "母体主导"),
            ],
        ),
    },
    # ==================== 4 Contemporary Non-BZD Sedative / Hypnotic / Neuro Drugs ====================
    {
        "name": "Ciprofol",
        "zh_name": "环泊酚",
        "zh_aliases": ["环泊酚", "环丙泊酚", "思舒宁", "HSK3486", "Cipepofol"],
        "commonNames": make_common_names(
            ["环泊酚", "环丙泊酚", "思舒宁"],
            ["HSK3486", "Cipepofol", "Ciprofol"],
        ),
        "url": "https://pubmed.ncbi.nlm.nih.gov/36120182/",
        "isApproved": True,
        "summary": "中国自主研发的新一代静脉短效 **GABA-A 受体激动剂**（思舒宁），通过向丙泊酚结构引入环丙基实现立体手性优化，对 GABA-A 受体的亲和力与麻醉效价约为**丙泊酚的 4 - 5 倍**。临床大范围用于消化内镜镇静、全麻诱导与维持及 ICU 机械通气镇静，突出优势是**极少引发丙泊酚经典的剧烈静脉注射痛、血压波动与呼吸抑制相对更温和**。",
        "effectsSummary": "静注 30 - 60 秒迅速诱导平稳意识丧失与全身麻醉，停药后约 5 - 15 分钟快速清醒，基本无明显注射部位刺痛。",
        "dosageRemark": "临床成人全麻诱导典型负荷量约 0.4 mg/kg（相当于 60 kg 成人约 24 mg，老年 ≥65 岁减至 0.3 - 0.35 mg/kg，缓慢推注 30 - 60 秒）；维持输注 0.4 - 0.8 mg/kg/h。切勿按丙泊酚“100 - 150 mg”剂量盲目推注——环泊酚效价高 4 - 5 倍！",
        "generalRisks": "低血压、呼吸抑制/一过性呼吸暂停、心动过缓、头晕；无明确特异性化学拮抗剂（依赖气道与血管活性药物支持）。",
        "longtermRisks": "高负荷脂肪乳长程输注理论上仍须警惕血脂升高与类似丙泊酚输注综合征 (PRIS) 的罕见风险监测。",
        "saferUse": [
            "仅限具备正压通气、气管插管抢救及监护条件的手术室、内镜中心或 ICU 使用",
            "严格核对药品标签勿与丙泊酚混淆推注剂量（环泊酚单位效价约为丙泊酚 4 - 5 倍）",
            "与阿片类、咪达唑仑/瑞马唑仑或右美托咪定联用时需减低诱导推注剂量",
        ],
        "tolerance": {
            "full": "常规围术期操作无急性耐受；ICU 连续多日镇静可出现轻度剂量需求微升",
            "half": "24 hours",
            "zero": "72 hours",
        },
        "crossTolerances": ["depressant"],
        "addictionPotential": "极高呼吸骤停致死危险（非医疗场所零容错率，严禁任何个人自行注射）",
        "toxicities": [
            "呼吸骤停、严重低血压休克与深麻醉气道梗阻",
            "过量时缺乏氟马西尼/纳洛酮类直接解毒剂，全赖气道呼吸机与升压支持",
        ],
        "categories": ["depressant", "sedative", "hypnotic", "habit-forming"],
        "categories_zh": ["中枢抑制剂", "镇静剂", "催眠药", "易成瘾"],
        "interactions": {
            "dangerous": [
                "Opioids (Remifentanil / Alfentanil / Fentanyl) / Benzodiazepines (强烈协同诱发呼吸暂停与循环低血压)",
                "Alcohol / Volatile Anesthetics (深层叠加麻醉深度与心肌负性肌力效应)",
            ],
            "unsafe": [
                "Dexmedetomidine / β-Blockers (叠加心动过缓与低血压)",
            ],
            "uncertain": [
                "CYP2B6 / UGT1A9 强诱导或抑制剂 (理论上可微调清除速率)",
            ],
        },
        "roas": [
            {
                "name": "intravenous",
                "dose": {
                    "units": "mg",
                    "lightMin": 10.0,
                    "commonMin": 20.0,
                    "strongMin": 30.0,
                    "heavyMin": 45.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "seconds"},
                    "comeup": {"min": 30.0, "max": 90.0, "units": "seconds"},
                    "peak": {"min": 1.0, "max": 3.0, "units": "minutes"},
                    "offset": {"min": 5.0, "max": 15.0, "units": "minutes"},
                    "total": {"min": 10.0, "max": 25.0, "units": "minutes"},
                },
                "bioavailability": {"min": 100.0, "max": 100.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="思舒宁",
            half_life="快速初始分布半衰期约 2 分钟；终端消除半衰期约 2.7 - 3.5 小时 (典型 ~3.0h，老年人略延至 ~3.4h)",
            half_life_hours=3.0,
            t_max="静脉给药后约 1 - 2 分钟达脑内效应室峰 (~0.03h)",
            t_max_hours=0.03,
            bioavailability="静脉 100%（水溶性差，临床采用脂肪乳注射液给药）",
            cyp_enzymes=[
                "UGT1A9 (主要葡萄糖醛酸结合失活酶 / Primary Glucuronidation)",
                "CYP2B6 (主要肝氧化羟化生物转化酶 / Substrate)",
            ],
            clearance="经肝脏 UGT1A9 直接结合及 CYP2B6 羟化后结合转化为无活性水溶性代谢物，主要经尿排出（总清除率约 0.75 - 0.83 L/h/kg）",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=2.0,
            washout_hours=15.0,
            washout_note="急性麻醉效应凭借向脂肪/肌肉快速再分布而在 5 - 15 分钟迅速消退；血浆终端半衰期约 3 小时，15 小时内完全清零。",
            mechanism_summary="手性环丙基修饰高亲和力 GABA-A 受体直接激活/正向调节剂：脂质体游离水相浓度极低，从而消除血管疼痛并实现 4 - 5 倍于丙泊酚的高效麻醉。",
            indications=[
                "消化内镜等诊断治疗操作的静脉镇静",
                "全身麻醉诱导与维持及 ICU 机械通气镇静",
            ],
            contraindications=[
                "对大豆、鸡蛋磷脂等乳剂成分过敏者",
                "无气道支持及生命体征监护的非医疗环境",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("GABA-A 受体 (β2/β3 等异丙酚结合口袋)", "高亲和力正向调节与高量直接通道开启 (亲和力显著高于丙泊酚，产生更平稳意识消退)", "high", 0.98, "母体主导"),
            ],
        ),
    },
    {
        "name": "Daridorexant",
        "zh_name": "达利雷生",
        "zh_aliases": ["达利雷生", "达利多雷生", "Quviviq", "ACT-541468"],
        "commonNames": make_common_names(
            ["达利雷生", "达利多雷生"],
            ["Quviviq", "ACT-541468", "Daridorexant"],
        ),
        "url": "https://go.drugbank.com/drugs/DB15035",
        "isApproved": True,
        "summary": "最新一代高选择性**双食欲素受体拮抗剂（DORA）**，与已收录的苏沃雷生、莱博雷生共同构成现代非 GABA 促眠三巨头。它通过可逆性阻断下丘脑觉醒神经元 OX1R / OX2R 信号而非强行“泛抑制全脑”，在约 **8 小时黄金半衰期**下兼顾入睡诱导、整夜睡眠维持与优异的次日清醒度（获 FDA 与中国临床广泛关注）。",
        "effectsSummary": "柔和下调过度觉醒冲动促进生理性睡眠结构维持，基本不产生传统苯二氮䓬样肌肉松弛、顺行性遗忘与呼吸抑制。",
        "dosageRemark": "临床成人常规睡前 30 分钟内口服 25 - 50 mg（每日一次，保证至少 7 小时睡眠窗口）；联用中效 CYP3A4 抑制剂（如氟康唑、地尔硫䓬、维拉帕米）上限降至 25 mg，**严禁合用强效 CYP3A4 抑制剂**！",
        "generalRisks": "轻中度头痛、次日轻微困倦、多梦/生动梦境、极罕见睡眠瘫痪（鬼压床）及入睡前幻觉。",
        "longtermRisks": "长达 1 年的临床研究显示无明显药物耐受、无反跳性失眠及躯体依赖戒断反应。",
        "saferUse": [
            "发作性睡病 (Narcolepsy) 患者绝对禁用（阻断食欲素会诱发猝倒危机）",
            "高度依赖 CYP3A4 清除（占约 89%），用药前务必核查避开伊曲康唑、克拉霉素、利托那韦或大量葡萄柚汁",
            "高脂饱餐后立即服药会推迟达峰约 1.3 小时，若追求快速入睡宜避免临睡暴食",
        ],
        "tolerance": {
            "full": "非 GABA 机制，长期临床使用未见显著药物耐受",
            "half": "24 hours",
            "zero": "48 hours",
        },
        "crossTolerances": [],
        "addictionPotential": "极低（无经典 GABA 类欣快与生理戒断；在美国列为 CIV 仅因部分患者过量潜在嗜睡误用）",
        "toxicities": [
            "与强效 CYP3A4 抑制剂或酒精合用诱发次日严重困倦、夜间复杂睡眠行为（梦游等）及肌无力感",
        ],
        "categories": ["hypnotic", "sedative", "depressant"],
        "categories_zh": ["催眠药", "镇静剂", "中枢抑制剂"],
        "interactions": {
            "dangerous": [
                "强效 CYP3A4 抑制剂 (伊曲康唑、酮康唑、利托那韦、克拉霉素——可令达利雷生暴露剧增 2 - 4 倍，FDA 明确禁用！)",
            ],
            "unsafe": [
                "中效 CYP3A4 抑制剂 (地尔硫䓬、红霉素、氟康唑——最大日剂量必须限制在 ≤ 25 mg)",
                "Alcohol / Benzodiazepines / Opioids (协同放大夜间镇静与次日操作警觉下降)",
            ],
            "uncertain": [
                "Rifampin / Efavirenz / Carbamazepine (强效 CYP3A4 诱导剂可降低血药暴露 > 50% 而显著减效)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 12.5,
                    "commonMin": 25.0,
                    "strongMin": 50.0,
                    "heavyMin": 75.0,
                },
                "duration": {
                    "onset": {"min": 20.0, "max": 45.0, "units": "minutes"},
                    "comeup": {"min": 45.0, "max": 90.0, "units": "minutes"},
                    "peak": {"min": 1.0, "max": 2.0, "units": "hours"},
                    "offset": {"min": 4.0, "max": 7.0, "units": "hours"},
                    "total": {"min": 7.0, "max": 10.0, "units": "hours"},
                },
                "bioavailability": {"min": 55.0, "max": 70.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Quviviq",
            half_life="约 6.0 - 10.0 小时 (临床核心终端半衰期约 8.0 小时，完美匹配夜间睡眠周期)",
            half_life_hours=8.0,
            t_max="空腹口服约 1.0 - 2.0 小时 (典型 1.5h；高脂餐延后 ~1.3h)",
            t_max_hours=1.5,
            bioavailability="绝对口服生物利用度约 62%",
            cyp_enzymes=[
                "CYP3A4 (绝对主导清除酶 / Substrate；负责约 89% 的总代谢清除！极度敏感于 CYP3A4 强抑制与诱导)",
            ],
            clearance="广泛经肝 CYP3A4 氧化、O-脱甲基及羟基化生成大量几乎无药理活性的代谢物，约 57% 经粪便、28% 经尿液排出（原形极微）",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=8.0,
            washout_hours=40.0,
            washout_note="设计精妙的 8 小时半衰期 DORA（比莱博雷生 17-19h 和苏沃雷生 12h 更短），次日清晨血药已降至清醒阈值以下，40 小时内基本完全清零；但 89% 走 CYP3A4 的属性使其绝对禁用强效 CYP3A4 抑制剂。",
            mechanism_summary="等亲和力双食欲素受体（OX1R / OX2R）竞争性拮抗剂：精准关闭过度觉醒信号而非强制镇静全脑。",
            indications=[
                "成人伴入睡困难和/或睡眠维持困难的慢性失眠症",
            ],
            contraindications=[
                "发作性睡病 (Narcolepsy)",
                "合并强效 CYP3A4 抑制剂（如伊曲康唑、利托那韦等）",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("食欲素受体 OX1R / OX2R", "高选择性等强可逆拮抗剂 (Ki ≈ 0.5 nM，同时阻断食欲素 A/B 唤醒驱动)", "high", 0.96, "母体主导"),
            ],
        ),
    },
    {
        "name": "Etifoxine",
        "zh_name": "依替福辛",
        "zh_aliases": ["依替福辛", "盐酸依替福辛", "Stresam"],
        "commonNames": make_common_names(
            ["依替福辛", "盐酸依替福辛"],
            ["Stresam", "Etifoxine", "Etifoxine hydrochloride"],
        ),
        "url": "https://go.drugbank.com/drugs/DB12529",
        "isApproved": True,
        "summary": "独特的非苯二氮䓬结构（苯并噁嗪类）临床抗焦虑药，采用**“GABA-A β 亚基直接调制 + 线粒体转运蛋白 TSPO 促神经甾体合成”双重机制**。不结合经典 α-γ BZD 位点，因此**几乎无嗜睡、无顺行性遗忘、无肌松，也不会在停药时引发苯二氮䓬样戒断反跳**，临床广泛用于伴躯体症状焦虑症及协助患者逐步脱离 BZD 依赖的过渡方案。",
        "effectsSummary": "温和有效的抗焦虑与镇定情绪稳定作用，日间保持认知清醒且基本不影响驾驶警觉度。",
        "dosageRemark": "临床成人常规 50 mg/次，每日 2 - 3 次口服（日总量 150 - 200 mg），单疗程建议数周至 12 周；注意极少数病例可出现一过性肝转氨酶升高或皮疹，长期服用应留意肝功信号。",
        "generalRisks": "初期轻微困倦、偶见药疹/荨麻疹，极罕见急性肝细胞型肝损伤、结肠炎或间期突破性出血。",
        "longtermRisks": "停药基本无苯二氮䓬样依赖或抽搐戒断，但极少数个体持续数月使用需警惕特异质药物性肝损 (DILI) 与皮肤超敏反应。",
        "saferUse": [
            "若服药期间出现不明原因皮肤黄染、深色尿、右上腹痛或全身皮疹，应立即停药并查肝功能",
            "不可单靠依替福辛突然替代高剂量传统 BZD（如长期日服 > 2 mg 阿普唑仑）——它虽有 GABA-A β2/β3 与 TSPO 增效，却不能直接阻断 α-γ 位点骤撤引起的癫痫",
        ],
        "tolerance": {
            "full": "临床研究显示连续数周至数月保持抗焦虑疗效，无显著镇静耐受递增",
            "half": "24 hours",
            "zero": "72 hours",
        },
        "crossTolerances": [],
        "addictionPotential": "极低（无欣快强化及典型 BZD 戒断反应）",
        "toxicities": [
            "极罕见特异质急性药物性肝损伤（多在停药后可逆）与严重皮肤超敏反应 (DRESS/多形红斑)",
        ],
        "categories": ["anxiolytic", "depressant"],
        "categories_zh": ["抗焦虑药", "中枢抑制剂"],
        "interactions": {
            "dangerous": [
                "已知有药物性肝损伤史或正合用高肝毒药物时警惕特异质肝损叠加",
            ],
            "unsafe": [
                "Alcohol / Opioids / Benzodiazepines (虽自身镇静极轻，仍可能轻度增强其他中枢抑制剂镇静度)",
            ],
            "uncertain": [
                "CYP3A4 Inhibitors (可影响母体及 N-去乙基活性代谢物清除速率)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 25.0,
                    "commonMin": 50.0,
                    "strongMin": 100.0,
                    "heavyMin": 150.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 60.0, "max": 120.0, "units": "minutes"},
                    "peak": {"min": 2.0, "max": 3.0, "units": "hours"},
                    "offset": {"min": 4.0, "max": 8.0, "units": "hours"},
                    "total": {"min": 8.0, "max": 12.0, "units": "hours"},
                },
                "bioavailability": {"min": 75.0, "max": 90.0},
            }
        ],
        "pharmacokinetics": pk(
            brand_name="Stresam",
            half_life="母体约 2.0 - 6.0 小时 (典型 6.0h)；主要活性代谢物二乙基依替福辛 (Diethyletifoxine) 半衰期约 20.0 小时",
            half_life_hours=6.0,
            t_max="口服 2.0 - 3.0 小时 (典型 2.5h)",
            t_max_hours=2.5,
            bioavailability="口服吸收迅速且生物利用度高",
            cyp_enzymes=[
                "CYP3A4 / 肝微粒体 N-脱乙基酶系 (生成长效活性体二乙基依替福辛)",
            ],
            clearance="广泛经肝脱乙基生成保留药理活性的二乙基依替福辛，随后结合并主要经尿液（部分胆汁）排出，原形极微",
            pk_role="ACTIVE_METABOLITE",
            effective_half_life_hours=16.0,
            washout_hours=80.0,
            washout_note="母体半衰期约 6 小时，而肝脏生成的活性代谢物二乙基依替福辛半衰期达 ~20 小时，规律服用下支持平稳抗焦虑效应，完全洗脱约需 3 - 4 天。",
            mechanism_summary="双轨 GABA-A 增效机制：直接偏好结合 β2/β3 亚基（非 BZD 位点），并激动线粒体 TSPO 促胆固醇转化为内源四氢孕酮 (Allopregnanolone) 协同抗焦虑。",
            indications=[
                "伴自主神经心身症状的焦虑状态",
                "作为减少或替代传统苯二氮䓬长期暴露的辅助抗焦虑过渡用药",
            ],
            contraindications=[
                "休克状态、严重肝肾功能不全、重症肌无力及既往依替福辛致肝损/严重皮疹史",
            ],
            active_metabolites=[
                met(
                    "Diethyletifoxine (二乙基依替福辛 / N-去乙基依替福辛)",
                    "母体经肝脏 N-脱乙基生物转化生成",
                    "约 20.0 小时",
                    20.0,
                    6.0,
                    0.8,
                    "多次给药后在血浆中稳态接力持续暴露",
                    "保留显著抗焦虑活性与部分神经甾体促进作用",
                )
            ],
            receptor_targets=[
                target("线粒体转运蛋白 TSPO (外周苯二氮䓬受体)", "激动促胆固醇转运并合成内源镇静神经甾体（如别孕烯醇酮）", "high", 0.90, "双相共同主导"),
                target("GABA-A 受体 (β2 / β3 亚基非 BZD 位点)", "正向变构调制增强抑制性氯电流（无经典 α-γ 健忘肌松效应）", "high", 0.88, "双相共同主导"),
            ],
        ),
    },
    {
        "name": "Levetiracetam",
        "zh_name": "左乙拉西坦",
        "zh_aliases": ["左乙拉西坦", "开浦兰", "Keppra", "Elepsia"],
        "commonNames": make_common_names(
            ["左乙拉西坦", "开浦兰"],
            ["Keppra", "Elepsia", "Spritam", "Levetiracetam"],
        ),
        "url": "https://go.drugbank.com/drugs/DB01202",
        "isApproved": True,
        "summary": "现代神经科与急诊最核心的广谱抗癫痫药（开浦兰）：在癫痫持续状态急救中，常紧随地西泮/劳拉西泮/咪达唑仑之后静脉负荷给药。机制为高选择性结合**突触囊泡蛋白 SV2A** 调节谷氨酸/GABA 递质释放；药代动力学的最大优势是**完全不经 CYP450 代谢、蛋白结合率 < 10%、几乎零药物-药物相互作用**（仅须按肾功能调整剂量）。",
        "effectsSummary": "广谱强效抗癫痫发作、无显著镇静后循环抑制风险；但部分患者（约 10% - 15%）易出现显著情绪易怒、焦虑或暴躁行为副作用（“Keppra rage”）。",
        "dosageRemark": "临床成人维持常为 500 - 1500 mg 每日两次口服；癫痫持续状态二线静脉负荷剂量高达 60 mg/kg（最大 4500 mg，10 - 15 分钟输注）。中重度肾功能不全（肌酐清除率下降）须按比例减量！",
        "generalRisks": "嗜睡乏力、头晕，以及突出的精神情绪不良反应（易怒、敌意、抑郁情绪或焦虑）。",
        "longtermRisks": "与所有抗癫痫药一样，骤停可反跳诱发癫痫持续状态；长期情绪易激惹者有时需加服维生素 B6 或换用拉科酰胺/布瓦西坦。",
        "saferUse": [
            "绝不可因情绪不适突然自行停用抗癫痫药，需在神经科医生指导下逐步减量换药",
            "肾功能明显下降者务必依据 eGFR 下调日剂量，防止无名蓄积嗜睡",
        ],
        "tolerance": {
            "full": "无明显临床耐受或滥用成瘾潜力",
            "half": "24 hours",
            "zero": "72 hours",
        },
        "crossTolerances": [],
        "addictionPotential": "极低（无欣快与滥用依赖潜力）",
        "toxicities": [
            "严重过量可致深睡、躁动、呼吸抑制及昏迷（血液透析 4 小时可清除约 50%）",
        ],
        "categories": ["anticonvulsant", "antiepileptic", "common"],
        "categories_zh": ["抗惊厥药", "抗癫痫药", "常见物质"],
        "interactions": {
            "dangerous": [],
            "unsafe": [
                "Alcohol / Benzodiazepines / Opioids (非 CYP 干扰，但药效学上轻度叠加日间嗜睡或情绪波动)",
                "Methotrexate (极少数报告提示可竞争肾小管分泌轻度升高大剂量甲氨蝶呤血浓度)",
            ],
            "uncertain": [
                "Probenecid (抑制肾小管分泌主要无活性酸代谢物 ucb L057，但不影响母体血浓度)",
            ],
        },
        "roas": [
            {
                "name": "oral",
                "dose": {
                    "units": "mg",
                    "lightMin": 250.0,
                    "commonMin": 500.0,
                    "strongMin": 1000.0,
                    "heavyMin": 1500.0,
                },
                "duration": {
                    "onset": {"min": 30.0, "max": 60.0, "units": "minutes"},
                    "comeup": {"min": 45.0, "max": 90.0, "units": "minutes"},
                    "peak": {"min": 1.0, "max": 1.5, "units": "hours"},
                    "offset": {"min": 6.0, "max": 12.0, "units": "hours"},
                    "total": {"min": 10.0, "max": 16.0, "units": "hours"},
                },
                "bioavailability": {"min": 95.0, "max": 100.0},
            },
            {
                "name": "intravenous",
                "dose": {
                    "units": "mg",
                    "lightMin": 500.0,
                    "commonMin": 1000.0,
                    "strongMin": 2000.0,
                    "heavyMin": 3000.0,
                },
                "duration": {
                    "onset": {"min": 5.0, "max": 15.0, "units": "minutes"},
                    "comeup": {"min": 10.0, "max": 20.0, "units": "minutes"},
                    "peak": {"min": 15.0, "max": 45.0, "units": "minutes"},
                    "offset": {"min": 6.0, "max": 12.0, "units": "hours"},
                    "total": {"min": 10.0, "max": 16.0, "units": "hours"},
                },
                "bioavailability": {"min": 100.0, "max": 100.0},
            },
        ],
        "pharmacokinetics": pk(
            brand_name="开浦兰 / Keppra",
            half_life="成人 6.0 - 8.0 小时 (典型 7.0 小时；老年及肾功不全可延至 10 - 24h+)",
            half_life_hours=7.0,
            t_max="空腹口服约 1.0 小时达峰；静脉输注结束即刻达峰",
            t_max_hours=1.0,
            bioavailability="口服生物利用度近 100% (口服与静脉片剂剂量 1:1 互换！)",
            cyp_enzymes=[
                "完全不经肝脏 CYP450 系统代谢！(约 66% 原形经肾排泄，24% 经血液/组织酶促水解乙酰胺基生成无活性羧酸 ucb L057)",
            ],
            clearance="约 66% 以未变化原形经肾小球滤过（伴部分肾小管重吸收）排泄，余 24% 由全身 B-酯酶样水解酶失活，几乎不受肝功能或肝药酶诱导剂/抑制剂影响",
            pk_role="PARENT_DOMINANT",
            effective_half_life_hours=7.0,
            washout_hours=36.0,
            washout_note="口服利用度近 100% 且与静脉剂型 1:1 等效换算；正常肾功能下约 36 小时清零，是所有与苯二氮䓬或精神科药物联用时几乎完全不用担心 CYP 冲突的“零酶交互抗惊厥基石”。",
            mechanism_summary="高选择性突触囊泡糖蛋白 2A (SV2A) 调节剂：精准抑制神经细胞高频异常同步放电而不直接强行抑制脑干呼吸中枢。",
            indications=[
                "局灶性发作、肌阵挛发作及全面强直-阵挛发作的一线广谱治疗",
                "癫痫持续状态急救中继地西泮/劳拉西泮/咪达唑仑后的核心二线静脉负荷药物",
            ],
            contraindications=[
                "对左乙拉西坦或其他吡咯烷酮衍生物（如吡拉西坦）严重过敏者",
            ],
            active_metabolites=[],
            receptor_targets=[
                target("突触囊泡蛋白 SV2A", "高选择性立体特异性结合位点调节剂 (抑制过度突触囊泡胞吐与癫痫同步化放电)", "high", 0.96, "母体主导"),
            ],
        ),
    },
]


def _append_unique_roas(sub: dict[str, Any], extra_roas: list[dict[str, Any]]) -> None:
    existing_names = {r.get("name") for r in sub.get("roas", [])}
    roas = sub.setdefault("roas", [])
    for roa in extra_roas:
        if roa["name"] not in existing_names:
            roas.append(copy.deepcopy(roa))
            existing_names.add(roa["name"])


def _append_unique_list(items: list[str], additions: list[str]) -> list[str]:
    seen = set(items)
    for x in additions:
        if x not in seen:
            items.append(x)
            seen.add(x)
    return items


def patch_existing_substances(
    sub_map: dict[str, dict[str, Any]],
    zh_subs: dict[str, Any],
) -> list[str]:
    patched: list[str] = []

    # 1. Midazolam: add IM, Insufflated (Intranasal), Buccal ROAs + clinical remark
    if "Midazolam" in sub_map:
        m = sub_map["Midazolam"]
        _append_unique_roas(
            m,
            [
                {
                    "name": "intramuscular",
                    "dose": {
                        "units": "mg",
                        "lightMin": 2.5,
                        "commonMin": 5.0,
                        "strongMin": 10.0,
                        "heavyMin": 15.0,
                    },
                    "duration": {
                        "onset": {"min": 5.0, "max": 15.0, "units": "minutes"},
                        "comeup": {"min": 10.0, "max": 20.0, "units": "minutes"},
                        "peak": {"min": 15.0, "max": 45.0, "units": "minutes"},
                        "offset": {"min": 1.0, "max": 2.0, "units": "hours"},
                        "total": {"min": 2.0, "max": 4.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 85.0, "max": 95.0},
                },
                {
                    "name": "insufflated",
                    "dose": {
                        "units": "mg",
                        "lightMin": 2.5,
                        "commonMin": 5.0,
                        "strongMin": 10.0,
                        "heavyMin": 15.0,
                    },
                    "duration": {
                        "onset": {"min": 3.0, "max": 8.0, "units": "minutes"},
                        "comeup": {"min": 5.0, "max": 12.0, "units": "minutes"},
                        "peak": {"min": 10.0, "max": 25.0, "units": "minutes"},
                        "offset": {"min": 0.75, "max": 1.5, "units": "hours"},
                        "total": {"min": 1.5, "max": 3.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 55.0, "max": 80.0},
                },
                {
                    "name": "buccal",
                    "dose": {
                        "units": "mg",
                        "lightMin": 2.5,
                        "commonMin": 5.0,
                        "strongMin": 10.0,
                        "heavyMin": 15.0,
                    },
                    "duration": {
                        "onset": {"min": 5.0, "max": 15.0, "units": "minutes"},
                        "comeup": {"min": 10.0, "max": 25.0, "units": "minutes"},
                        "peak": {"min": 20.0, "max": 45.0, "units": "minutes"},
                        "offset": {"min": 1.0, "max": 2.5, "units": "hours"},
                        "total": {"min": 2.0, "max": 4.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 65.0, "max": 80.0},
                },
            ],
        )
        m["crossTolerances"] = _append_unique_list(
            list(m.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        if not m.get("dosageRemark"):
            m["dosageRemark"] = (
                "临床麻醉前诱导或癫痫持续状态院前急救常采用肌注/鼻喷 5 - 10 mg（成人 0.1 - 0.2 mg/kg，最大单次 10 mg）；"
                "口服受 CYP3A4 强首过消除影响利用度仅约 36%（约 7.5 - 15 mg 口服 ≈ 5 mg 肌注/静滴起始参考）。"
            )
        m["commonNames"] = _append_unique_list(
            list(m.get("commonNames") or []),
            ["力月西", "盐酸咪达唑仑", "lyx", "li'yue'xi", "liyuexi"],
        )
        if "Midazolam" in zh_subs:
            zh_subs["Midazolam"]["categories"] = list(m["categories"])
            zh_subs["Midazolam"]["categories_zh"] = [
                CATEGORY_ZH_MAP.get(c, c) for c in m["categories"]
            ]
        patched.append("Midazolam")

    # 2. Diazepam: add IV, IM, Rectal ROAs
    if "Diazepam" in sub_map:
        d = sub_map["Diazepam"]
        _append_unique_roas(
            d,
            [
                {
                    "name": "intravenous",
                    "dose": {
                        "units": "mg",
                        "lightMin": 2.5,
                        "commonMin": 5.0,
                        "strongMin": 10.0,
                        "heavyMin": 20.0,
                    },
                    "duration": {
                        "onset": {"min": 1.0, "max": 3.0, "units": "minutes"},
                        "comeup": {"min": 2.0, "max": 5.0, "units": "minutes"},
                        "peak": {"min": 5.0, "max": 15.0, "units": "minutes"},
                        "offset": {"min": 0.5, "max": 2.0, "units": "hours"},
                        "total": {"min": 2.0, "max": 6.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 100.0, "max": 100.0},
                },
                {
                    "name": "intramuscular",
                    "dose": {
                        "units": "mg",
                        "lightMin": 5.0,
                        "commonMin": 10.0,
                        "strongMin": 15.0,
                        "heavyMin": 20.0,
                    },
                    "duration": {
                        "onset": {"min": 15.0, "max": 30.0, "units": "minutes"},
                        "comeup": {"min": 20.0, "max": 45.0, "units": "minutes"},
                        "peak": {"min": 45.0, "max": 90.0, "units": "minutes"},
                        "offset": {"min": 2.0, "max": 6.0, "units": "hours"},
                        "total": {"min": 4.0, "max": 12.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 70.0, "max": 90.0},
                },
                {
                    "name": "rectal",
                    "dose": {
                        "units": "mg",
                        "lightMin": 5.0,
                        "commonMin": 10.0,
                        "strongMin": 15.0,
                        "heavyMin": 20.0,
                    },
                    "duration": {
                        "onset": {"min": 5.0, "max": 15.0, "units": "minutes"},
                        "comeup": {"min": 10.0, "max": 25.0, "units": "minutes"},
                        "peak": {"min": 30.0, "max": 90.0, "units": "minutes"},
                        "offset": {"min": 2.0, "max": 8.0, "units": "hours"},
                        "total": {"min": 6.0, "max": 16.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 80.0, "max": 95.0},
                },
            ],
        )
        d["crossTolerances"] = _append_unique_list(
            list(d.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        if not d.get("dosageRemark"):
            d["dosageRemark"] = (
                "地西泮为苯二氮䓬等效减停换算基准（Ashton 基准 10 mg）；癫痫持续状态临床静注缓慢推注 5 - 10 mg（≤ 5 mg/min）；"
                "肌注吸收不规则且局部刺激强，急诊现多首选静注、直肠凝胶或改用咪达唑仑肌注。"
            )
        patched.append("Diazepam")

    # 3. Lorazepam: add IV, IM, Sublingual ROAs
    if "Lorazepam" in sub_map:
        l = sub_map["Lorazepam"]
        _append_unique_roas(
            l,
            [
                {
                    "name": "intravenous",
                    "dose": {
                        "units": "mg",
                        "lightMin": 0.5,
                        "commonMin": 1.0,
                        "strongMin": 2.0,
                        "heavyMin": 4.0,
                    },
                    "duration": {
                        "onset": {"min": 2.0, "max": 5.0, "units": "minutes"},
                        "comeup": {"min": 5.0, "max": 15.0, "units": "minutes"},
                        "peak": {"min": 15.0, "max": 30.0, "units": "minutes"},
                        "offset": {"min": 3.0, "max": 8.0, "units": "hours"},
                        "total": {"min": 6.0, "max": 12.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 100.0, "max": 100.0},
                },
                {
                    "name": "intramuscular",
                    "dose": {
                        "units": "mg",
                        "lightMin": 0.5,
                        "commonMin": 1.0,
                        "strongMin": 2.0,
                        "heavyMin": 4.0,
                    },
                    "duration": {
                        "onset": {"min": 15.0, "max": 30.0, "units": "minutes"},
                        "comeup": {"min": 20.0, "max": 45.0, "units": "minutes"},
                        "peak": {"min": 45.0, "max": 90.0, "units": "minutes"},
                        "offset": {"min": 4.0, "max": 8.0, "units": "hours"},
                        "total": {"min": 6.0, "max": 12.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 90.0, "max": 100.0},
                },
                {
                    "name": "sublingual",
                    "dose": {
                        "units": "mg",
                        "lightMin": 0.5,
                        "commonMin": 1.0,
                        "strongMin": 2.0,
                        "heavyMin": 4.0,
                    },
                    "duration": {
                        "onset": {"min": 10.0, "max": 25.0, "units": "minutes"},
                        "comeup": {"min": 20.0, "max": 45.0, "units": "minutes"},
                        "peak": {"min": 45.0, "max": 90.0, "units": "minutes"},
                        "offset": {"min": 4.0, "max": 8.0, "units": "hours"},
                        "total": {"min": 6.0, "max": 12.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 85.0, "max": 95.0},
                },
            ],
        )
        l["crossTolerances"] = _append_unique_list(
            list(l.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        if not l.get("dosageRemark"):
            l["dosageRemark"] = (
                "经 UGT 结合代谢而不依赖 CYP450，肝病及酒精戒断高危患者首选；"
                "按 Ashton 口径约 1 mg 劳拉西泮 ≈ 10 mg 地西泮。癫痫持续状态国际一线静注为 0.1 mg/kg（通常 2 - 4 mg 缓慢推注）。"
            )
        patched.append("Lorazepam")

    # 4. Clonazepam: add IV ROA + dosageRemark
    if "Clonazepam" in sub_map:
        c = sub_map["Clonazepam"]
        _append_unique_roas(
            c,
            [
                {
                    "name": "intravenous",
                    "dose": {
                        "units": "mg",
                        "lightMin": 0.5,
                        "commonMin": 1.0,
                        "strongMin": 2.0,
                        "heavyMin": 4.0,
                    },
                    "duration": {
                        "onset": {"min": 1.0, "max": 5.0, "units": "minutes"},
                        "comeup": {"min": 3.0, "max": 10.0, "units": "minutes"},
                        "peak": {"min": 10.0, "max": 30.0, "units": "minutes"},
                        "offset": {"min": 4.0, "max": 10.0, "units": "hours"},
                        "total": {"min": 8.0, "max": 18.0, "units": "hours"},
                    },
                    "bioavailability": {"min": 100.0, "max": 100.0},
                },
            ],
        )
        c["crossTolerances"] = _append_unique_list(
            list(c.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        if not c.get("dosageRemark"):
            c["dosageRemark"] = (
                "国内急诊常用氯硝西泮注射液 1 - 2 mg 缓慢静注控制癫痫持续状态；口服按 Ashton 口径参考，约 0.5 mg 氯硝西泮 ≈ 10 mg 地西泮（高效价，减药需 0.125 mg 级别精细递减）。"
            )
        patched.append("Clonazepam")

    # 5. Chlordiazepoxide: fix missing benzodiazepine/anxiolytic/habit-forming categories
    if "Chlordiazepoxide" in sub_map:
        ch = sub_map["Chlordiazepoxide"]
        ch["categories"] = _append_unique_list(
            list(ch.get("categories") or []),
            ["depressant", "benzodiazepine", "habit-forming", "anxiolytic"],
        )
        ch["crossTolerances"] = _append_unique_list(
            list(ch.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        if not ch.get("dosageRemark"):
            ch["dosageRemark"] = (
                "人类史上首个上市苯二氮䓬（利眠宁），常用于酒精戒断递减替代；按 Ashton 口径约 25 mg 氯氮䓬 ≈ 10 mg 地西泮。"
            )
        if "Chlordiazepoxide" in zh_subs:
            zh_subs["Chlordiazepoxide"]["categories"] = list(ch["categories"])
            zh_subs["Chlordiazepoxide"]["categories_zh"] = [
                CATEGORY_ZH_MAP.get(c, c) for c in ch["categories"]
            ]
        patched.append("Chlordiazepoxide")

    # 6. Cinolazepam: fix missing benzodiazepine/hypnotic categories + Chinese commonNames
    if "Cinolazepam" in sub_map:
        ci = sub_map["Cinolazepam"]
        ci["categories"] = _append_unique_list(
            list(ci.get("categories") or []),
            ["depressant", "benzodiazepine", "habit-forming", "hypnotic"],
        )
        ci["crossTolerances"] = _append_unique_list(
            list(ci.get("crossTolerances") or []), ["benzodiazepine", "depressant"]
        )
        ci["commonNames"] = _append_unique_list(
            list(ci.get("commonNames") or []),
            make_common_names(["西诺西泮", "欣诺西泮", "杰罗多姆"], ["Gerodorm"]),
        )
        if "Cinolazepam" in zh_subs:
            zh_subs["Cinolazepam"]["categories"] = list(ci["categories"])
            zh_subs["Cinolazepam"]["categories_zh"] = [
                CATEGORY_ZH_MAP.get(c, c) for c in ci["categories"]
            ]
        patched.append("Cinolazepam")

    # 7. Anexate: preserve primary key, enrich Flumazenil/安易醒 aliases & reversal note
    if "Anexate" in sub_map:
        an = sub_map["Anexate"]
        an["commonNames"] = _append_unique_list(
            list(an.get("commonNames") or []),
            make_common_names(
                ["氟马西尼", "安易醒"],
                ["Flumazenil", "Romazicon", "Anexate"],
            ),
        )
        if not an.get("dosageRemark"):
            an["dosageRemark"] = (
                "特异性苯二氮䓬受体拮抗剂（氟马西尼）：成人初始静注 0.2 mg（15 - 30 秒推注），必要时间隔 1 分钟追加 0.1 - 0.2 mg（极量通常 1 - 3 mg）。"
                "严重警示：极短半衰期（~50 分钟）远短于多数 BZD，拮抗后 1 - 2 小时可能发生“再镇静/呼吸再抑制”！且长期 BZD 依赖者或三环类抗抑郁药混服过量者推注可诱发致命难治性癫痫持续状态！"
            )
        if "Anexate" in zh_subs:
            aliases = ["氟马西尼", "安易醒", "Flumazenil", "Romazicon", "Anexate"]
            spaced, joined, abbrs = build_pinyin_tokens(["氟马西尼", "安易醒"])
            zh_subs["Anexate"]["zh_aliases"] = _append_unique_list(
                list(zh_subs["Anexate"].get("zh_aliases") or []), aliases
            )
            zh_subs["Anexate"]["pinyin"] = _append_unique_list(
                list(zh_subs["Anexate"].get("pinyin") or []),
                [x for pair in zip(spaced, joined) for x in pair],
            )
            zh_subs["Anexate"]["pinyin_abbr"] = _append_unique_list(
                list(zh_subs["Anexate"].get("pinyin_abbr") or []), abbrs
            )
            zh_subs["Anexate"]["categories_zh"] = [
                CATEGORY_ZH_MAP.get(c, c) for c in zh_subs["Anexate"].get("categories", [])
            ]
        patched.append("Anexate")

    # 8. Vistaril: preserve primary key, enrich Hydroxyzine/安泰乐 aliases & clinical categories
    if "Vistaril" in sub_map:
        vi = sub_map["Vistaril"]
        vi["categories"] = _append_unique_list(
            list(vi.get("categories") or []),
            ["depressant", "antihistamine", "anxiolytic", "sedative"],
        )
        vi["commonNames"] = _append_unique_list(
            list(vi.get("commonNames") or []),
            make_common_names(
                ["羟嗪", "盐酸羟嗪", "安泰乐", "阿他拉"],
                ["Hydroxyzine", "Atarax", "Vistaril"],
            ),
        )
        if "Vistaril" in zh_subs:
            aliases = ["羟嗪", "盐酸羟嗪", "安泰乐", "阿他拉", "Hydroxyzine", "Atarax", "Vistaril"]
            spaced, joined, abbrs = build_pinyin_tokens(["羟嗪", "盐酸羟嗪", "安泰乐", "阿他拉"])
            zh_subs["Vistaril"]["zh_aliases"] = _append_unique_list(
                list(zh_subs["Vistaril"].get("zh_aliases") or []), aliases
            )
            zh_subs["Vistaril"]["pinyin"] = _append_unique_list(
                list(zh_subs["Vistaril"].get("pinyin") or []),
                [x for pair in zip(spaced, joined) for x in pair],
            )
            zh_subs["Vistaril"]["pinyin_abbr"] = _append_unique_list(
                list(zh_subs["Vistaril"].get("pinyin_abbr") or []), abbrs
            )
            zh_subs["Vistaril"]["categories"] = list(vi["categories"])
            zh_subs["Vistaril"]["categories_zh"] = [
                CATEGORY_ZH_MAP.get(c, c) for c in vi["categories"]
            ]
        patched.append("Vistaril")

    return patched


def update_zh_dict(zh_dict_data: dict[str, Any]) -> list[str]:
    subs = zh_dict_data.setdefault("substances", {})
    synced: list[str] = []
    for item in NEW_PHASE6_DRUGS:
        name_en = item["name"]
        zh_name = item["zh_name"]
        zh_aliases = item["zh_aliases"]
        spaced, joined, abbrs = build_pinyin_tokens(zh_aliases)
        pinyin_list: list[str] = []
        for sp, jn in zip(spaced, joined):
            pinyin_list.append(sp)
            pinyin_list.append(jn)
        subs[name_en] = {
            "name_en": name_en,
            "name_zh": zh_name,
            "zh_aliases": zh_aliases,
            "pinyin": pinyin_list,
            "pinyin_abbr": abbrs,
            "categories": item["categories"],
            "categories_zh": item["categories_zh"],
            "url": item["url"],
        }
        synced.append(name_en)
    return synced


def validate_phase6(
    substances_data: dict[str, Any],
    zh_dict_data: dict[str, Any],
    new_names: list[str],
    patched_names: list[str],
) -> None:
    valid_categories = {
        c["name"] if isinstance(c, dict) else str(c)
        for c in substances_data["categories"]
    }
    sub_list: list[dict[str, Any]] = substances_data["substances"]
    sub_map: dict[str, dict[str, Any]] = {s["name"]: s for s in sub_list}

    seen: set[str] = set()
    for s in sub_list:
        name = s["name"]
        assert name not in seen, f"Duplicate substance name: {name}"
        seen.add(name)
        for cat in s.get("categories", []):
            assert cat in valid_categories, f"Invalid category '{cat}' on {name}"
        for roa in s.get("roas", []):
            rname = roa.get("name")
            assert rname in VALID_ROA_NAMES, f"Invalid ROA '{rname}' on {name}"
            dose = roa.get("dose")
            if isinstance(dose, dict):
                assert isinstance(dose.get("units"), str) and dose["units"].strip()
                prev_val: float | None = None
                prev_key: str | None = None
                for k in ("threshold", "lightMin", "commonMin", "strongMin", "heavyMin"):
                    v = dose.get(k)
                    if isinstance(v, (int, float)):
                        assert v >= 0
                        if prev_val is not None:
                            if name in new_names or name in patched_names:
                                if prev_key != "threshold":
                                    assert prev_val < v, (
                                        f"Non-strictly increasing dose on {name} {rname}: "
                                        f"{prev_key}={prev_val} >= {k}={v}"
                                    )
                        prev_val = float(v)
                        prev_key = k
            dur = roa.get("duration")
            if isinstance(dur, dict):
                for phase_name, rng in dur.items():
                    if isinstance(rng, dict):
                        assert rng.get("units") in VALID_DURATION_UNITS
                        mn, mx = rng.get("min"), rng.get("max")
                        if isinstance(mn, (int, float)) and isinstance(mx, (int, float)):
                            assert mn <= mx, f"Duration min > max on {name}.{rname}.{phase_name}"

    for name in new_names:
        sub = sub_map[name]
        assert len(sub["categories"]) > 0
        assert len(sub["roas"]) > 0
        pk_obj = sub.get("pharmacokinetics")
        assert isinstance(pk_obj, dict)
        assert pk_obj.get("pkRole") in VALID_PK_ROLES
        for num_field in ("halfLifeHours", "tMaxHours", "effectiveHalfLifeHours", "washoutHours"):
            assert (pk_obj.get(num_field) or 0) > 0, f"Invalid {num_field} on {name}"
        assert len(pk_obj.get("cypEnzymes", [])) > 0
        assert len(pk_obj.get("receptorTargets", [])) > 0

    assert "benzodiazepine" in sub_map["Chlordiazepoxide"]["categories"]
    assert "benzodiazepine" in sub_map["Cinolazepam"]["categories"]
    for roa_req in ("oral", "intravenous", "intramuscular", "insufflated", "buccal"):
        assert any(r["name"] == roa_req for r in sub_map["Midazolam"]["roas"]), (
            f"Midazolam missing {roa_req}"
        )
    for roa_req in ("oral", "intravenous", "intramuscular", "rectal"):
        assert any(r["name"] == roa_req for r in sub_map["Diazepam"]["roas"]), (
            f"Diazepam missing {roa_req}"
        )
    for roa_req in ("oral", "intravenous", "intramuscular", "sublingual"):
        assert any(r["name"] == roa_req for r in sub_map["Lorazepam"]["roas"]), (
            f"Lorazepam missing {roa_req}"
        )
    for roa_req in ("oral", "intravenous"):
        assert any(r["name"] == roa_req for r in sub_map["Clonazepam"]["roas"]), (
            f"Clonazepam missing {roa_req}"
        )

    zh_subs = zh_dict_data["substances"]
    kt_content = HELPER_KT_PATH.read_text(encoding="utf-8")
    for item in NEW_PHASE6_DRUGS:
        name = item["name"]
        assert name in zh_subs
        assert zh_subs[name]["name_zh"] == item["zh_name"]
        assert f'"{name}" to "{item["zh_name"]}"' in kt_content


def main() -> None:
    with SUBSTANCES_PATH.open("r", encoding="utf-8") as f:
        substances_data = json.load(f)
    with ZH_DICT_PATH.open("r", encoding="utf-8") as f:
        zh_dict_data = json.load(f)

    valid_categories = {
        c["name"] if isinstance(c, dict) else str(c)
        for c in substances_data["categories"]
    }
    sub_list: list[dict[str, Any]] = substances_data["substances"]
    sub_map: dict[str, dict[str, Any]] = {s["name"]: s for s in sub_list}

    newly_inserted: list[str] = []
    updated_existing_new: list[str] = []
    new_names: list[str] = []
    for raw_new in NEW_PHASE6_DRUGS:
        entry = {
            k: copy.deepcopy(v)
            for k, v in raw_new.items()
            if k not in ("zh_name", "zh_aliases", "categories_zh")
        }
        unknown_cats = [c for c in entry["categories"] if c not in valid_categories]
        if unknown_cats:
            raise ValueError(f"Unknown categories {unknown_cats} in {entry['name']}")
        if entry["name"] in sub_map:
            sub_map[entry["name"]].update(entry)
            updated_existing_new.append(entry["name"])
        else:
            sub_list.append(entry)
            sub_map[entry["name"]] = entry
            newly_inserted.append(entry["name"])
        new_names.append(entry["name"])

    zh_synced = update_zh_dict(zh_dict_data)
    patched_names = patch_existing_substances(sub_map, zh_dict_data["substances"])

    with SUBSTANCES_PATH.open("w", encoding="utf-8", newline="\n") as f:
        json.dump(substances_data, f, ensure_ascii=False, indent=2)
        f.write("\n")

    with ZH_DICT_PATH.open("w", encoding="utf-8", newline="\n") as f:
        json.dump(zh_dict_data, f, ensure_ascii=False, indent=2)
        f.write("\n")

    helper_mappings = {item["name"]: item["zh_name"] for item in NEW_PHASE6_DRUGS}
    helper_mappings["Flumazenil"] = "氟马西尼"
    kt_inserted = update_localization_helper(helper_mappings)

    validate_phase6(substances_data, zh_dict_data, new_names, patched_names)

    pk_total = sum(1 for s in sub_list if s.get("pharmacokinetics"))
    roa_total = sum(len(s.get("roas", [])) for s in sub_list)
    print(
        f"Phase 6 clinical BZD & sedatives complete: total substances={len(sub_list)}, "
        f"with_pk={pk_total}, total_roas={roa_total}"
    )
    print(f"New clinical drugs inserted={newly_inserted}, updated={updated_existing_new}")
    print(f"Existing BZD/related entries patched={patched_names}")
    print(f"zh_dict synced={len(zh_synced)}; ZH_NAME_MAP newly inserted={kt_inserted}")


if __name__ == "__main__":
    main()

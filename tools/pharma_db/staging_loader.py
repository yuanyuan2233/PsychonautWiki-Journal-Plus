# -*- coding: utf-8 -*-
"""
多源药典 Staging 数据加载与融合工具（work/staging/task01..task06 -> core-pharma & pharma-ext-tcm-common）。

严格执行：
1. 主键归一化：ing:sub_<x> / ing:<x> -> moi:<x>（已验证无碰撞）；
2. 完整保留 Task01–04 采集的临床与既有物质 L1/L2（含 frm:sub_* 与无 ATC 的娱乐/本土物质），仅过滤显式废弃（且无活跃覆盖）的条目；
3. frm:apap_codeine:tablet:ir:500_8_4mg 归一化并入探针 frm:acetaminophen_codeine:tablet:ir:500_8_4mg；
4. 西药核心与中成药扩展（frm:tcm_*）分片路由：core-pharma 承载西药/既有物质及带标准 WHO ATC 的化学成分，pharma-ext-tcm-common 独立分片承载中成药与闭合 L1。
"""

from __future__ import annotations

import json
import math
import re
from collections import defaultdict
from pathlib import Path
from typing import Any

from clinical_seed_data import normalize_approval_number

FORMULATION_ID_REMAP: dict[str, str] = {
    "frm:apap_codeine:tablet:ir:500_8_4mg": "frm:acetaminophen_codeine:tablet:ir:500_8_4mg",
}

METABOLITE_ID_REMAP: dict[str, str] = {
    "met:aripiprazole:dehydroaripiprazole": "met:aripiprazole:dehydro_aripiprazole",
    "met:losartan:e3174": "met:losartan:exp3174",
    "met:risperidone:9_oh_risperidone": "met:risperidone:paliperidone",
}

ONE_CMT_KE_HL_MAX_REL_DIFF = 0.10


def map_metabolite_id(raw_id: str) -> str:
    return METABOLITE_ID_REMAP.get(raw_id, raw_id)


def map_moiety_id(raw_id: str) -> str:
    if raw_id.startswith("moi:"):
        return raw_id
    if raw_id.startswith("ing:sub_"):
        return "moi:" + raw_id[len("ing:sub_") :]
    if raw_id.startswith("ing:"):
        return "moi:" + raw_id[len("ing:") :]
    return raw_id


def map_formulation_id(raw_id: str) -> str:
    return FORMULATION_ID_REMAP.get(raw_id, raw_id)


_DOSAGE_FORM_EN_TO_ZH: dict[str, str] = {
    "tablet": "片剂",
    "tablets": "片剂",
    "capsule": "胶囊",
    "capsules": "胶囊",
    "injection": "注射液",
    "injectable": "注射液",
    "solution": "溶液剂",
    "oral solution": "口服溶液",
    "suspension": "混悬液",
    "oral suspension": "口服混悬液",
    "powder": "散剂",
    "powder for injection": "注射用粉针",
    "granule": "颗粒剂",
    "granules": "颗粒剂",
    "syrup": "糖浆剂",
    "cream": "乳膏剂",
    "ointment": "软膏剂",
    "gel": "凝胶剂",
    "lotion": "洗剂",
    "patch": "贴剂",
    "transdermal patch": "透皮贴剂",
    "suppository": "栓剂",
    "spray": "喷雾剂",
    "nasal spray": "鼻喷雾剂",
    "aerosol": "气雾剂",
    "inhaler": "吸入剂",
    "drops": "滴剂",
    "lozenge": "含片",
    "film": "膜剂",
    "emulsion": "乳剂",
    "liquid": "液体制剂",
    "pill": "丸剂",
    "implant": "植入剂",
    "enema": "灌肠剂",
    "paste": "糊剂",
    "foam": "泡沫剂",
}

_ZH_TRAILING_EN_PAREN_RE = re.compile(r"\s*[（(][A-Za-z0-9 ,./+\-']+[）)]\s*$")
_CHEM_PREFIX_RE = re.compile(r"^(?:[dlnomprs]|dl|cis|trans|sec|tert|alpha|beta|gamma|delta|α|β|γ|δ|[0-9]+(?:,[0-9]+)*)-(.+)$", re.IGNORECASE)
_LOWER_CONNECTORS = frozenset({"and", "with", "in", "of", "for", "to", "or", "sodium", "hydrochloride", "sulfate", "maleate", "tartrate", "citrate", "phosphate", "acetate", "fumarate", "mesylate", "succinate", "calcium", "potassium", "magnesium", "disodium"})


def _normalize_dosage_form(raw: str) -> str:
    s = (raw or "").strip()
    if not s:
        return s
    return _DOSAGE_FORM_EN_TO_ZH.get(s.lower(), s)


def _clean_canonical_zh(raw: str) -> str:
    s = (raw or "").strip()
    if not s:
        return s
    if any("\u4e00" <= ch <= "\u9fff" for ch in s):
        cleaned = _ZH_TRAILING_EN_PAREN_RE.sub("", s).strip()
        if cleaned:
            return cleaned
    return s


_UPPERCASE_ACRONYMS = frozenset({
    "htp", "dmt", "lsd", "thc", "cbd", "cbn", "gaba", "ghb", "gbl", "nmda",
    "maoi", "ssri", "snri", "nsaid", "ace", "arb", "b1", "b2", "b3", "b5",
    "b6", "b9", "b12", "d2", "d3", "k1", "k2", "atp", "nad", "nadh", "dna",
    "rna", "mrna", "edta", "peg", "hiv", "hcv", "hbv", "pvp", "mdp", "mdma",
    "mda", "pcp", "pce", "dxm", "dph", "nbome", "nboh", "tca", "cns",
})
_LONG_ASCII_TAIL_RE = re.compile(r"^(?P<prefix>[^A-Za-z]*[\u4e00-\u9fff][^：:]*[：:])\s*(?P<tail>[A-Za-z0-9 ,.;:!?()'\"/\-\[\]%]+)$")


def _title_case_token(token: str, is_first_word: bool) -> str:
    if not token:
        return token
    if "/" in token:
        parts = token.split("/")
        return "/".join(_title_case_token(p, is_first_word=(i == 0 and is_first_word)) for i, p in enumerate(parts))
    lead = ""
    trail = ""
    core = token
    while core and core[0] in "([":
        lead += core[0]
        core = core[1:]
    while core and core[-1] in ")].,;":
        trail = core[-1] + trail
        core = core[:-1]
    if not core:
        return token
    low = core.lower()
    if not is_first_word and low in _LOWER_CONNECTORS:
        return lead + low + trail
    if low in _UPPERCASE_ACRONYMS:
        return lead + low.upper() + trail
    m = _CHEM_PREFIX_RE.match(core)
    if m:
        prefix = core[: len(core) - len(m.group(1))]
        body = m.group(1)
        body_low = body.lower()
        formatted_body = body_low.upper() if body_low in _UPPERCASE_ACRONYMS else (body[0].upper() + body[1:] if body else "")
        return lead + prefix + formatted_body + trail
    return lead + core[0].upper() + core[1:] + trail


def _normalize_en_title_case(raw: str | None) -> str | None:
    if raw is None:
        return None
    s = raw.strip()
    if not s or any(ch.isupper() for ch in s):
        return s
    words = [w for w in s.split(" ") if w]
    return " ".join(_title_case_token(w, is_first_word=(idx == 0)) for idx, w in enumerate(words))


def _clean_ddi_zh_text(raw: str | None) -> str | None:
    if raw is None:
        return None
    s = raw.strip()
    if not s:
        return s
    s = s.replace("重度（Major）", "重度").replace("中度（Moderate）", "中度").replace("轻度（Minor）", "轻度")
    s = s.replace("DDInter 静态库分级：Major", "DDInter 静态库分级：重度")
    s = s.replace("DDInter 静态库分级：Moderate", "DDInter 静态库分级：中度")
    s = s.replace("DDInter 静态库分级：Minor", "DDInter 静态库分级：轻度")
    s = s.replace("TripSit：DANGEROUS", "TripSit：危险")
    s = s.replace("TripSit：UNSAFE", "TripSit：不安全")
    s = s.replace("TripSit：CAUTION", "TripSit：需谨慎")
    s = s.replace("TripSit：INFO", "TripSit：提示")
    m = _LONG_ASCII_TAIL_RE.match(s)
    if m and len(m.group("tail").strip()) >= 24:
        prefix = m.group("prefix").rstrip("：:")
        return f"{prefix}（详见英文临床说明）。"
    return s


def _normalize_cyp_dict(cyp: dict[str, Any] | None) -> dict[str, list[str]]:
    out: dict[str, list[str]] = {}
    if not cyp:
        return out
    for k, arr in cyp.items():
        if isinstance(arr, list) and arr:
            out[k] = [str(x) for x in arr]
    return out


def _convert_moiety(m: dict[str, Any]) -> dict[str, Any]:
    return {
        "moiety_id": map_moiety_id(m["moiety_id"]),
        "canonical_name_zh": _clean_canonical_zh(m["canonical_name_zh"]),
        "canonical_name_en": _normalize_en_title_case(m.get("canonical_name_en")),
        "inn_name": m.get("inn_name"),
        "atc_code": m.get("atc_code"),
        "pharma_class_codes_json": json.dumps(m.get("pharma_class_codes") or [], ensure_ascii=False, separators=(",", ":")),
        "receptor_profile_json": json.dumps(m.get("receptor_profile") or [], ensure_ascii=False, separators=(",", ":")),
        "cyp450_profile_json": json.dumps(_normalize_cyp_dict(m.get("cyp450_profile")), ensure_ascii=False, separators=(",", ":")),
        "reference_half_life_hours": m.get("reference_half_life_hours"),
        "default_washout_hours": m.get("default_washout_hours"),
        "pregnancy_lactation_warning_zh": m.get("pregnancy_lactation_warning_zh"),
        "hepatic_renal_warning_zh": m.get("hepatic_renal_warning_zh"),
        "contraindication_summary_zh": m.get("contraindication_summary_zh"),
        "pregnancy_lactation_warning_en": m.get("pregnancy_lactation_warning_en"),
        "hepatic_renal_warning_en": m.get("hepatic_renal_warning_en"),
        "contraindication_summary_en": m.get("contraindication_summary_en"),
    }


def _merge_moiety(base: dict[str, Any], incoming: dict[str, Any], protect_seed_classes: bool = False) -> dict[str, Any]:
    merged = dict(base)
    protected_warning_fields = (
        "pregnancy_lactation_warning_zh",
        "hepatic_renal_warning_zh",
        "contraindication_summary_zh",
        "pregnancy_lactation_warning_en",
        "hepatic_renal_warning_en",
        "contraindication_summary_en",
    )
    for k in (
        "canonical_name_zh",
        "canonical_name_en",
        "inn_name",
        "atc_code",
        "reference_half_life_hours",
        "default_washout_hours",
        *protected_warning_fields,
    ):
        val = incoming.get(k)
        if val is not None and (not isinstance(val, str) or val.strip()):
            if k == "default_washout_hours" and protect_seed_classes and merged.get(k) is not None:
                # 保留基线精修过的 Depot 长洗脱期，或取较大者避免缩水
                merged[k] = max(float(merged[k]), float(val))
            elif protect_seed_classes and k in protected_warning_fields and merged.get(k):
                continue
            else:
                merged[k] = val

    # 合并列表类 JSON（保护种子药理类以便 L4 DDI 规则 100% 有效）
    if protect_seed_classes:
        base_cls = json.loads(merged["pharma_class_codes_json"])
        inc_cls = json.loads(incoming["pharma_class_codes_json"])
        seen = set(base_cls)
        merged["pharma_class_codes_json"] = json.dumps(
            base_cls + [c for c in inc_cls if c not in seen], ensure_ascii=False, separators=(",", ":")
        )
        base_rec = json.loads(merged["receptor_profile_json"])
        if not base_rec:
            merged["receptor_profile_json"] = incoming["receptor_profile_json"]
        base_cyp = json.loads(merged["cyp450_profile_json"])
        inc_cyp = json.loads(incoming["cyp450_profile_json"])
        if not base_cyp and inc_cyp:
            merged["cyp450_profile_json"] = incoming["cyp450_profile_json"]
    else:
        for jk in ("pharma_class_codes_json", "receptor_profile_json", "cyp450_profile_json"):
            inc_obj = json.loads(incoming[jk])
            if inc_obj:
                merged[jk] = incoming[jk]
    return merged


def _convert_metabolite(met: dict[str, Any]) -> dict[str, Any]:
    return {
        "metabolite_id": map_metabolite_id(met["metabolite_id"]),
        "parent_moiety_id": map_moiety_id(met["parent_moiety_id"]),
        "name_zh": met["name_zh"],
        "name_en": met.get("name_en"),
        "pathway_enzyme": met.get("pathway_enzyme"),
        "formation_fraction": met.get("formation_fraction") if met.get("formation_fraction") is not None else 1.0,
        "half_life_hours": met["half_life_hours"],
        "tmax_hours": met.get("tmax_hours"),
        "exposure_ratio": met.get("exposure_ratio") if met.get("exposure_ratio") is not None else 1.0,
        "potency_weight": met.get("potency_weight"),
        "pharmacological_role": met.get("pharmacological_role") or "ACTIVE_METABOLITE",
    }


def _convert_formulation(f: dict[str, Any]) -> dict[str, Any]:
    fid = map_formulation_id(f["formulation_id"])
    comps = []
    for c in f.get("components") or []:
        comps.append(
            [
                map_moiety_id(c["moiety_id"]),
                c.get("strength_value"),
                c.get("strength_unit"),
                c.get("strength_mg_equivalent"),
                c.get("sort_order", 0),
            ]
        )
    return {
        "formulation_id": fid,
        "generic_name_zh": _clean_canonical_zh(f["generic_name_zh"]),
        "generic_name_en": _normalize_en_title_case(f.get("generic_name_en")),
        "dosage_form": _normalize_dosage_form(f["dosage_form"]),
        "release_mechanism": f["release_mechanism"],
        "route": f["route"],
        "is_compound": int(f.get("is_compound") or 0),
        "compartment_count": int(f.get("compartment_count") or 1),
        "half_life_hours": f.get("half_life_hours"),
        "tmax_hours": f.get("tmax_hours"),
        "ka_hours_inv": f.get("ka_hours_inv"),
        "ke_hours_inv": f.get("ke_hours_inv"),
        "kcp_hours_inv": f.get("kcp_hours_inv"),
        "kpc_hours_inv": f.get("kpc_hours_inv"),
        "k13_hours_inv": f.get("k13_hours_inv"),
        "k31_hours_inv": f.get("k31_hours_inv"),
        "clearance_l_per_h": f.get("clearance_l_per_h"),
        "vd_central_l": f.get("vd_central_l"),
        "lag_time_hours": float(f.get("lag_time_hours") if f.get("lag_time_hours") is not None else 0.0),
        "release_duration_hours": float(f.get("release_duration_hours") if f.get("release_duration_hours") is not None else 0.0),
        "bioavailability_fraction": f.get("bioavailability_fraction"),
        "food_effect": f.get("food_effect") or "UNKNOWN",
        "pk_role": f.get("pk_role") or "STANDARD",
        "max_single_dose_mg": f.get("max_single_dose_mg"),
        "max_daily_dose_mg": f.get("max_daily_dose_mg"),
        "min_interval_hours": f.get("min_interval_hours"),
        "risk_banner_zh": f.get("risk_banner_zh"),
        "risk_banner_en": f.get("risk_banner_en"),
        "components": comps,
    }


MIN_VALID_HALF_LIFE_HOURS = 0.05
MAX_VALID_HALF_LIFE_HOURS = 2000.0
MIN_VALID_VD_CENTRAL_L = 2.0


def _is_poppk_physically_invalid(rec: dict[str, Any]) -> bool:
    """拦截明显违背人体药代物理边界的自动 PopPK 记录（如 half_life=0.0 或 Vd=0.51 L）。"""
    hl = rec.get("half_life_hours")
    if hl is not None:
        hl_f = float(hl)
        if hl_f < MIN_VALID_HALF_LIFE_HOURS or hl_f > MAX_VALID_HALF_LIFE_HOURS:
            return True
    vd = rec.get("vd_central_l")
    if vd is not None and float(vd) < MIN_VALID_VD_CENTRAL_L:
        return True
    cl = rec.get("clearance_l_per_h")
    if cl is not None and (float(cl) <= 0.0 or float(cl) > 600.0):
        return True
    ke = rec.get("ke_hours_inv")
    if ke is not None and (float(ke) <= 0.0 or float(ke) > 20.0):
        return True
    return False


def _is_one_cmt_ke_inconsistent(
    half_life_hours: Any,
    ke_hours_inv: Any,
    clearance_l_per_h: Any,
    vd_central_l: Any,
    compartment_count: Any,
    pk_role: Any,
    release_mechanism: Any,
) -> bool:
    if half_life_hours is not None and float(half_life_hours) < MIN_VALID_HALF_LIFE_HOURS:
        return True
    if vd_central_l is not None and float(vd_central_l) < MIN_VALID_VD_CENTRAL_L:
        return True
    if int(compartment_count or 1) != 1:
        return False
    if pk_role == "DEPOT_FLIP_FLOP" or release_mechanism == "DEPOT":
        return False
    if not half_life_hours:
        return False
    hl = float(half_life_hours)
    if ke_hours_inv and float(ke_hours_inv) > 0:
        hl_from_ke = math.log(2.0) / float(ke_hours_inv)
        if abs(hl_from_ke - hl) / hl > ONE_CMT_KE_HL_MAX_REL_DIFF:
            return True
    if clearance_l_per_h and vd_central_l and float(clearance_l_per_h) > 0 and float(vd_central_l) > 0:
        hl_from_cl_vd = math.log(2.0) / (float(clearance_l_per_h) / float(vd_central_l))
        if abs(hl_from_cl_vd - hl) / hl > ONE_CMT_KE_HL_MAX_REL_DIFF:
            return True
    return False


_SEED_PROTECTED_FORMULATION_FIELDS = frozenset(
    {
        "generic_name_zh",
        "generic_name_en",
        "dosage_form",
        "release_mechanism",
        "route",
        "is_compound",
        "compartment_count",
        "half_life_hours",
        "tmax_hours",
        "ka_hours_inv",
        "ke_hours_inv",
        "kcp_hours_inv",
        "kpc_hours_inv",
        "k13_hours_inv",
        "k31_hours_inv",
        "clearance_l_per_h",
        "vd_central_l",
        "lag_time_hours",
        "release_duration_hours",
        "bioavailability_fraction",
        "food_effect",
        "pk_role",
        "max_single_dose_mg",
        "max_daily_dose_mg",
        "min_interval_hours",
        "risk_banner_zh",
        "risk_banner_en",
    }
)


def _has_meaningful_formulation_val(key: str, val: Any) -> bool:
    if val is None:
        return False
    if isinstance(val, str):
        if not val.strip():
            return False
        if key == "food_effect" and val == "UNKNOWN":
            return False
        if key == "pk_role" and val == "STANDARD":
            return False
        return True
    if key in ("lag_time_hours", "release_duration_hours"):
        return float(val) > 0.0
    return True


def _merge_formulation(base: dict[str, Any], incoming: dict[str, Any], source_task: str, protect_seed_pk: bool = False) -> dict[str, Any]:
    merged = dict(base)
    skip_inconsistent_poppk = (
        source_task == "task03_pubmed_poppk"
        and _is_one_cmt_ke_inconsistent(
            half_life_hours=incoming.get("half_life_hours") or base.get("half_life_hours"),
            ke_hours_inv=incoming.get("ke_hours_inv"),
            clearance_l_per_h=incoming.get("clearance_l_per_h"),
            vd_central_l=incoming.get("vd_central_l"),
            compartment_count=incoming.get("compartment_count") or base.get("compartment_count"),
            pk_role=incoming.get("pk_role") or base.get("pk_role"),
            release_mechanism=incoming.get("release_mechanism") or base.get("release_mechanism"),
        )
    )
    for k, v in incoming.items():
        if skip_inconsistent_poppk and k in ("ke_hours_inv", "clearance_l_per_h", "vd_central_l"):
            # 单室非 Depot 制剂若 PopPK 局部拟合 ke/CL/Vd 与权威说明书半衰期偏差 > 10%，
            # 拒绝覆盖微常数，交由运行时按权威 half_life_hours 推导 ln(2)/t1/2，避免双口径冲突。
            continue
        if k == "components":
            if v and not (protect_seed_pk and merged.get("components")):
                merged[k] = v
            elif k not in merged:
                merged[k] = v
            continue

        cur = merged.get(k)
        # 绝不用低信息量占位值退化已有精修字段
        if k == "food_effect" and v == "UNKNOWN" and _has_meaningful_formulation_val(k, cur):
            continue
        if k == "pk_role" and v == "STANDARD" and _has_meaningful_formulation_val(k, cur):
            continue
        if k in ("lag_time_hours", "release_duration_hours") and (v is None or float(v) == 0.0) and _has_meaningful_formulation_val(k, cur):
            continue
        if k == "compartment_count" and v is not None and cur is not None and int(v) < int(cur):
            continue
        if isinstance(v, str) and not v.strip() and cur is not None:
            continue

        # 保护种子库精修字段：种子已有有效值时仅补缺，不覆盖
        if protect_seed_pk and k in _SEED_PROTECTED_FORMULATION_FIELDS:
            if k == "compartment_count":
                if cur is not None and int(cur) > 1:
                    continue
                if cur is not None and source_task != "task03_pubmed_poppk":
                    continue
            elif _has_meaningful_formulation_val(k, cur):
                continue

        if k in ("generic_name_zh", "generic_name_en", "max_single_dose_mg", "max_daily_dose_mg", "min_interval_hours", "risk_banner_zh", "risk_banner_en"):
            # Task 04 NMPA 临床边界优先于 Task 03，且保留已有非空值
            if source_task == "task03_pubmed_poppk" and _has_meaningful_formulation_val(k, cur):
                continue
            if v is not None and (not isinstance(v, str) or v.strip()):
                merged[k] = v
        elif v is not None or k not in merged:
            merged[k] = v
    return merged


def _convert_rule(r: dict[str, Any]) -> dict[str, Any]:
    subj_type = r["subject_type"]
    obj_type = r["object_type"]
    subj_id = map_moiety_id(r["subject_id"]) if subj_type == "MOIETY" else r["subject_id"]
    obj_id = map_moiety_id(r["object_id"]) if obj_type == "MOIETY" else r["object_id"]
    return {
        "rule_id": r["rule_id"],
        "subject_type": subj_type,
        "subject_id": subj_id,
        "object_type": obj_type,
        "object_id": obj_id,
        "mechanism_type": r["mechanism_type"],
        "enzyme_code": r.get("enzyme_code"),
        "half_life_multiplier": r.get("half_life_multiplier"),
        "active_metabolite_multiplier": r.get("active_metabolite_multiplier"),
        "is_prodrug_blocked": int(r.get("is_prodrug_blocked") or 0),
        "severity_level": r["severity_level"],
        "summary_zh": _clean_ddi_zh_text(r["summary_zh"]) or r["summary_zh"],
        "detail_zh": _clean_ddi_zh_text(r.get("detail_zh")),
        "summary_en": r.get("summary_en"),
        "detail_en": r.get("detail_en"),
        "source_ref": r.get("source_ref"),
        "subject_route": r.get("subject_route"),
    }


def _staging_file_sort_key(path: Path) -> tuple[int, str]:
    """确保自动流水线产物（auto_*.json）先加载，手工精修基线（如 202612_*.json）后加载并覆盖。"""
    return (0 if path.name.startswith("auto_") else 1, path.name)


def load_staging_bundle(
    staging_dir: Path,
    seed_moieties: list[dict[str, Any]],
    seed_metabolites: list[dict[str, Any]],
    seed_formulations: list[dict[str, Any]],
    seed_variants: list[dict[str, Any]],
    seed_rules: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """
    加载 work/staging/task01..task07，并与 seed/extended 目录数据做分层融合，
    返回供 core-pharma 与 pharma-ext-tcm-common 构建使用的结构化字典。
    """
    task_files: dict[str, list[Path]] = {}
    auto_file_count = 0
    curated_file_count = 0
    for tname in (
        "task01_intl_baseline",
        "task02_fda_ema_pk",
        "task03_pubmed_poppk",
        "task04_nmpa_formulations",
        "task05_nmpa_l3_variants",
        "task06_l3_package_codes",
        "task07_ddi_rules",
    ):
        tdir = staging_dir / tname
        files = sorted(tdir.glob("*.json"), key=_staging_file_sort_key) if tdir.is_dir() else []
        task_files[tname] = files
        for jf in files:
            if jf.name.startswith("auto_"):
                auto_file_count += 1
            else:
                curated_file_count += 1

    # 1. 收集并融合 L1 (seed -> task01 -> task02 -> task04)
    seed_m_ids = {m["moiety_id"] for m in seed_moieties}
    l1_all: dict[str, dict[str, Any]] = {m["moiety_id"]: dict(m) for m in seed_moieties}
    deprecated_l1: set[str] = set()
    tcm_only_l1_ids: set[str] = set()
    staging_l1_raw_by_task: list[tuple[str, str, dict[str, Any]]] = []

    for tname in ("task01_intl_baseline", "task02_fda_ema_pk", "task04_nmpa_formulations"):
        for jf in task_files[tname]:
            d = json.loads(jf.read_text(encoding="utf-8"))
            for m in d.get("active_moieties", []):
                if m.get("deprecated_at"):
                    deprecated_l1.add(map_moiety_id(m["moiety_id"]))
                    continue
                conv = _convert_moiety(m)
                mid = conv["moiety_id"]
                deprecated_l1.discard(mid)
                if "tcm_ext" in jf.name:
                    tcm_only_l1_ids.add(mid)
                staging_l1_raw_by_task.append((tname, jf.name, conv))
                if mid in l1_all:
                    l1_all[mid] = _merge_moiety(l1_all[mid], conv, protect_seed_classes=(mid in seed_m_ids))
                else:
                    l1_all[mid] = conv

    # 2. 收集并融合 L2 (seed -> task02 -> task04 -> task03)
    seed_f_ids = {f["formulation_id"] for f in seed_formulations}
    l2_all: dict[str, dict[str, Any]] = {f["formulation_id"]: dict(f) for f in seed_formulations}
    l2_sources_map: dict[str, list[str]] = defaultdict(list)
    for fid in seed_f_ids:
        l2_sources_map[fid].append("seed")

    for tname in ("task02_fda_ema_pk", "task04_nmpa_formulations", "task03_pubmed_poppk"):
        for jf in task_files[tname]:
            d = json.loads(jf.read_text(encoding="utf-8"))
            for f in d.get("clinical_formulations", []):
                if f.get("deprecated_at"):
                    continue
                conv = _convert_formulation(f)
                if tname == "task03_pubmed_poppk" and _is_poppk_physically_invalid(conv):
                    # 拒绝明显违背物理边界的自动 PopPK 记录（无论新建还是合并）
                    continue
                fid = conv["formulation_id"]
                l2_sources_map[fid].append(tname)
                if fid in l2_all:
                    l2_all[fid] = _merge_formulation(
                        l2_all[fid],
                        conv,
                        source_task=tname,
                        protect_seed_pk=(fid in seed_f_ids),
                    )
                else:
                    l2_all[fid] = conv

    western_l2 = [f for fid, f in sorted(l2_all.items()) if not fid.startswith("frm:tcm_")]
    tcm_l2 = [f for fid, f in sorted(l2_all.items()) if fid.startswith("frm:tcm_")]

    # 3. 收集 L1 活性代谢物 (seed -> task02 -> task03)，按规范 metabolite_id 与同母药规范英文名合并防重
    def _met_name_key(rec: dict[str, Any]) -> tuple[str, str] | None:
        raw_en = (rec.get("name_en") or "").strip()
        if not raw_en:
            return None
        base_en = re.sub(r"[^a-z0-9]+", "", raw_en.split("(")[0].strip().lower())
        if not base_en:
            return None
        return (rec["parent_moiety_id"], base_en)

    met_all: dict[str, dict[str, Any]] = {}
    met_name_to_id: dict[tuple[str, str], str] = {}
    seed_met_ids: set[str] = set()
    for m in seed_metabolites:
        norm_m = dict(m)
        norm_m["metabolite_id"] = map_metabolite_id(norm_m["metabolite_id"])
        mid = norm_m["metabolite_id"]
        met_all[mid] = norm_m
        seed_met_ids.add(mid)
        nkey = _met_name_key(norm_m)
        if nkey is not None:
            met_name_to_id[nkey] = mid

    for tname in ("task02_fda_ema_pk", "task03_pubmed_poppk"):
        for jf in task_files[tname]:
            is_auto = jf.name.startswith("auto_")
            d = json.loads(jf.read_text(encoding="utf-8"))
            for met in d.get("active_metabolites", []):
                conv = _convert_metabolite(met)
                mid = conv["metabolite_id"]
                nkey = _met_name_key(conv)
                existing_id = mid if mid in met_all else (met_name_to_id.get(nkey) if nkey is not None else None)
                if existing_id is not None:
                    if is_auto:
                        # 保护已有 seed/精修代谢物记录，不以自动抓取结果重复或降级覆盖
                        continue
                    conv["metabolite_id"] = existing_id
                    met_all[existing_id] = conv
                    if nkey is not None:
                        met_name_to_id[nkey] = existing_id
                else:
                    met_all[mid] = conv
                    if nkey is not None:
                        met_name_to_id[nkey] = mid

    # 4. 筛选核心西药库有效 L1（剔除无 ATC 且未被引用的娱乐/非临床物质及纯 TCM 独占成分）
    used_in_western_l2 = {c[0] for f in western_l2 for c in f.get("components", [])}
    used_in_tcm_l2 = {c[0] for f in tcm_l2 for c in f.get("components", [])}
    used_in_mets = {m["parent_moiety_id"] for m in met_all.values()}

    # 注意：判断是否为临床物质时，需参考原始 staging ID 是否非 sub_、是否有 atc_code 或被引用
    raw_non_sub_ids: set[str] = set(seed_m_ids)
    for tname in ("task01_intl_baseline", "task02_fda_ema_pk", "task04_nmpa_formulations"):
        for jf in task_files[tname]:
            if "tcm_ext" in jf.name:
                continue
            d = json.loads(jf.read_text(encoding="utf-8"))
            for m in d.get("active_moieties", []):
                if not m.get("deprecated_at") and not m["moiety_id"].startswith("ing:sub_"):
                    raw_non_sub_ids.add(map_moiety_id(m["moiety_id"]))

    core_l1: list[dict[str, Any]] = []
    core_l1_ids: set[str] = set()
    for mid, m in sorted(l1_all.items()):
        if mid in deprecated_l1 and mid not in seed_m_ids:
            continue
        is_tcm_exclusive = (mid in tcm_only_l1_ids) and (mid not in raw_non_sub_ids) and (mid not in used_in_western_l2)
        if is_tcm_exclusive:
            continue
        # 保留全部非 TCM 独占成分（包括娱乐/研究化学品与临床活性成分），不丢弃娱乐用药
        core_l1.append(m)
        core_l1_ids.add(mid)

    core_mets = [m for m in sorted(met_all.values(), key=lambda x: x["metabolite_id"]) if m["parent_moiety_id"] in core_l1_ids]

    tcm_l1 = [l1_all[mid] for mid in sorted(used_in_tcm_l2 | tcm_only_l1_ids) if mid in l1_all]

    # 5. 分流 L3 变体与包装码（西药 -> core；中成药 -> tcm_ext）
    # 生产合库路径仅使用 Task 05/06 的真实 NMPA L3 变体与条码，不混入 seed_variants 早期 8199/6999 演示占位码
    core_variants_by_id: dict[str, dict[str, Any]] = {}

    tcm_variants_by_id: dict[str, dict[str, Any]] = {}
    for jf in task_files["task05_nmpa_l3_variants"]:
        d = json.loads(jf.read_text(encoding="utf-8"))
        is_tcm = "tcm_ext" in jf.name
        for v in d.get("manufactured_product_variants", []):
            if v.get("deprecated_at"):
                continue
            fid = map_formulation_id(v["formulation_id"])
            vrec = {
                "variant_id": v["variant_id"],
                "formulation_id": fid,
                "brand_name_zh": v.get("brand_name_zh"),
                "manufacturer_zh": v.get("manufacturer_zh"),
                "origin_type": v["origin_type"],
                "approval_number": v.get("approval_number"),
                "approval_number_normalized": normalize_approval_number(
                    v.get("approval_number") or v.get("approval_number_normalized")
                ),
                "insurance_code_prefix": v.get("insurance_code_prefix"),
                "spec_label_zh": v["spec_label_zh"],
                "quantity_unit_zh": v["quantity_unit_zh"],
                "units_per_pack": v.get("units_per_pack"),
                "strength_per_unit": v.get("strength_per_unit"),
                "strength_unit": v.get("strength_unit"),
                "codes": [],
            }
            if is_tcm:
                tcm_variants_by_id[vrec["variant_id"]] = vrec
            else:
                core_variants_by_id[vrec["variant_id"]] = vrec

    for jf in task_files["task06_l3_package_codes"]:
        d = json.loads(jf.read_text(encoding="utf-8"))
        is_tcm = "tcm_ext" in jf.name
        target_map = tcm_variants_by_id if is_tcm else core_variants_by_id
        for pc in d.get("package_code_mappings", []):
            vid = pc["variant_id"]
            if vid in target_map:
                target_map[vid]["codes"].append([pc["code_type"], pc["code_prefix_or_gtin"], pc["pack_quantity"]])

    core_variants = [core_variants_by_id[k] for k in sorted(core_variants_by_id)]
    tcm_variants = [tcm_variants_by_id[k] for k in sorted(tcm_variants_by_id)]

    # 6. 收集并映射 Staging 别名，按核心包/扩展包各自目标闭包过滤
    core_f_ids = {f["formulation_id"] for f in western_l2}
    core_v_ids = set(core_variants_by_id.keys())
    tcm_l1_ids = {m["moiety_id"] for m in tcm_l1}
    tcm_f_ids = {f["formulation_id"] for f in tcm_l2}
    tcm_v_ids = set(tcm_variants_by_id.keys())

    core_aliases: list[tuple[str, str, str, str]] = []
    tcm_aliases: list[tuple[str, str, str, str]] = []

    for tname in ("task01_intl_baseline", "task04_nmpa_formulations", "task05_nmpa_l3_variants"):
        for jf in task_files[tname]:
            d = json.loads(jf.read_text(encoding="utf-8"))
            for a in d.get("legacy_name_aliases", []):
                tt = a["target_type"]
                raw_tid = a["target_id"]
                txt = a["alias_text"]
                loc = a.get("locale") or "zh"
                if tt == "MOIETY":
                    tid = map_moiety_id(raw_tid)
                    if tid in core_l1_ids:
                        core_aliases.append((txt, "MOIETY", tid, loc))
                    if tid in tcm_l1_ids:
                        tcm_aliases.append((txt, "MOIETY", tid, loc))
                elif tt == "FORMULATION":
                    tid = map_formulation_id(raw_tid)
                    if tid in core_f_ids:
                        core_aliases.append((txt, "FORMULATION", tid, loc))
                    if tid in tcm_f_ids:
                        tcm_aliases.append((txt, "FORMULATION", tid, loc))
                elif tt == "VARIANT":
                    if raw_tid in core_v_ids:
                        core_aliases.append((txt, "VARIANT", raw_tid, loc))
                    if raw_tid in tcm_v_ids:
                        tcm_aliases.append((txt, "VARIANT", raw_tid, loc))

    # 7. 收集并融合 L4 相互作用规则（seed -> task07_ddi_rules），按 core_l1_ids 过滤有效规则
    rules_by_id: dict[str, dict[str, Any]] = {
        r["rule_id"]: dict(r) for r in (seed_rules or [])
    }
    for jf in task_files["task07_ddi_rules"]:
        d = json.loads(jf.read_text(encoding="utf-8"))
        for r in d.get("drug_interaction_rules", []):
            if r.get("deprecated_at"):
                continue
            conv_rule = _convert_rule(r)
            rules_by_id[conv_rule["rule_id"]] = conv_rule

    core_rules = [
        rules_by_id[k]
        for k in sorted(rules_by_id)
        if (rules_by_id[k]["subject_type"] != "MOIETY" or rules_by_id[k]["subject_id"] in core_l1_ids)
        and (rules_by_id[k]["object_type"] != "MOIETY" or rules_by_id[k]["object_id"] in core_l1_ids)
    ]

    return {
        "core_moieties": core_l1,
        "core_metabolites": core_mets,
        "core_formulations": western_l2,
        "core_variants": core_variants,
        "core_rules": core_rules,
        "core_aliases": core_aliases,
        "tcm_moieties": tcm_l1,
        "tcm_formulations": tcm_l2,
        "tcm_variants": tcm_variants,
        "tcm_aliases": tcm_aliases,
        "staging_meta": {
            "has_curated_staging": curated_file_count > 0,
            "auto_file_count": auto_file_count,
            "curated_file_count": curated_file_count,
        },
    }

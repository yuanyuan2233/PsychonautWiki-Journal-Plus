#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
v6 精修基线 + Wave 3 全量药典增量 -> core-pharma-v2.db (data_version=7) 合库与生产签名脚本。

设计原则：
  1. 零退化：无损保留 main v6 精修基线的全部 L1/代谢物/L2/NMPA L3/条码/L4/别名，不丢弃任何国内精修条目；
  2. 全量融合：合入 Wave 3 经 verify_built_db --strict 零 P0 校验的新增 L1 成分、活性代谢物、L2 制剂、
     2-cmt PopPK 模型、FDA NDC L3 商品变体与条码、L4 DDI 规则及多语别名；
  3. 严格去重与自洽：
     - 代谢物按显式同物异名映射 + (parent_moiety_id, normalized_name) 去重，避免同名多 ID；
     - L1/L2 重叠条目采用 fill-null-only（仅 2-cmt PopPK 在 v6 缺二室时整组升级）；
     - L3 同时保留国内 NMPA 变体与 FDA NDC 变体，并补齐 v7 双向双语门禁所需的中文商品名/药企名；
     - L4 按 rule_id 与机制签名去重，外键严格闭合；
  4. 发版硬门禁：
     - data_version = 7、prod-ed25519-primary-v1 生产签名；
     - 对齐 Android BilingualArchitectureGateTest (dataVersion >= 7)：全部双语配对列双向非空、en 列零汉字、
       dosage_form 零纯 ASCII 英文；
     - 通过 build_pharma_packs.validate_clinical_catalog 全部数值/物理/外键校验。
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
from build_v6_merge import (  # noqa: E402
    BLOCKED_DEMO_ALIASES,
    CJK_RE,
    DOSAGE_FORM_CANONICAL_MAP,
    STRENGTH_UNIT_CANONICAL_MAP,
    VALID_CYP_KEYS,
)
from clinical_seed_data import normalize_alias  # noqa: E402

DATA_VERSION_V7 = 7
ASCII_ONLY_RE = re.compile(r"^[A-Za-z0-9 /\-]+$")
DIRTY_ALIAS_HTML_RE = re.compile(r"(?:<|>|https?://|www\.)", re.IGNORECASE)

# Wave 3 与 v6 同物异名活性代谢物精确归并表：wave3_metabolite_id -> v6_metabolite_id
WAVE3_METABOLITE_ALIAS_TO_V6: dict[str, str] = {
    "met:aripiprazole:dehydroaripiprazole": "met:aripiprazole:dehydro_aripiprazole",
    "met:buspirone:1_pp": "met:buspirone:1_pyrimidinylpiperazine",
    "met:carbamazepine:10_11_epoxide": "met:carbamazepine:carbamazepine_10_11_epoxide",
    "met:cariprazine:dcar": "met:cariprazine:dc_cariprazine",
    "met:cariprazine:ddcar": "met:cariprazine:ddc_cariprazine",
    "met:clomipramine:norclomipramine": "met:clomipramine:desmethylclomipramine",
    "met:nordiazepam": "met:clorazepate:nordiazepam",
    "met:ketamine:norketamine": "met:sub_ketamine:norketamine",
    "met:losartan:e3174": "met:losartan:exp3174",
    "met:morphine:m6g": "met:morphine:morphine_6_glucuronide",
    "met:oxcarbazepine:mhd": "met:oxcarbazepine:licarbazepine_mhd",
    "met:prasugrel:r_138727": "met:prasugrel:r138727",
    "met:risperidone:9_oh_risperidone": "met:risperidone:paliperidone",
}

# 常见跨国药企规范中文简称前缀映射（其余药企保留英文原名，满足 v7 双向非空门禁且不编造）
KNOWN_MANUFACTURER_ZH: list[tuple[str, str]] = [
    ("eli lilly", "礼来制药（Eli Lilly）"),
    ("pfizer", "辉瑞制药（Pfizer）"),
    ("novartis", "诺华制药（Novartis）"),
    ("sanofi", "赛诺菲（Sanofi）"),
    ("astrazeneca", "阿斯利康（AstraZeneca）"),
    ("glaxosmithkline", "葛兰素史克（GSK）"),
    ("gsk", "葛兰素史克（GSK）"),
    ("merck sharp", "默沙东（MSD）"),
    ("merck & co", "默沙东（MSD）"),
    ("bayer", "拜耳医药（Bayer）"),
    ("roche", "罗氏制药（Roche）"),
    ("genentech", "基因泰克（Genentech）"),
    ("abbvie", "艾伯维（AbbVie）"),
    ("takeda", "武田制药（Takeda）"),
    ("amgen", "安进（Amgen）"),
    ("gilead", "吉利德科学（Gilead）"),
    ("bristol-myers squibb", "百时美施贵宝（BMS）"),
    ("bristol myers squibb", "百时美施贵宝（BMS）"),
    ("boehringer ingelheim", "勃林格殷格翰（Boehringer Ingelheim）"),
    ("novo nordisk", "诺和诺德（Novo Nordisk）"),
    ("janssen", "杨森制药（Janssen）"),
    ("johnson & johnson", "强生（Johnson & Johnson）"),
    ("teva", "梯瓦制药（Teva）"),
    ("sandoz", "山德士（Sandoz）"),
    ("viatris", "晖致（Viatris）"),
    ("mylan", "迈兰（Mylan）"),
    ("fresenius kabi", "费森尤斯卡比（Fresenius Kabi）"),
    ("hikma", "希克玛制药（Hikma）"),
    ("aurobindo", "阿拉宾度制药（Aurobindo）"),
    ("zydus", "齐德斯制药（Zydus）"),
    ("dr. reddy", "瑞迪博士实验室（Dr. Reddy's）"),
    ("sun pharmaceutical", "太阳制药（Sun Pharma）"),
    ("cipla", "西普拉（Cipla）"),
    ("lupin", "鲁宾制药（Lupin）"),
    ("otsuka", "大冢制药（Otsuka）"),
    ("eisai", "卫材（Eisai）"),
    ("astellas", "安斯泰来（Astellas）"),
    ("daiichi sankyo", "第一三共（Daiichi Sankyo）"),
    ("ucb", "优时比（UCB）"),
    ("lundbeck", "灵北制药（Lundbeck）"),
    ("baxter", "百特医疗（Baxter）"),
    ("hospira", "赫士睿（Hospira）"),
    ("abbott", "雅培（Abbott）"),
    ("organon", "欧加隆（Organon）"),
    ("biogen", "渤健（Biogen）"),
    ("vertex", "福泰制药（Vertex）"),
    ("regeneron", "再生元（Regeneron）"),
    ("jazz pharmaceuticals", "爵士制药（Jazz Pharmaceuticals）"),
    ("amneal", "安尼尔制药（Amneal）"),
    ("alembic", "阿伦比克制药（Alembic）"),
]


def _has_cjk(text: str | None) -> bool:
    return bool(text and CJK_RE.search(text))


def _norm_met_key(name_en: str | None) -> str:
    return re.sub(r"[^a-z0-9]+", "", (name_en or "").lower())


def _localize_manufacturer_zh(mfr_en: str | None) -> str | None:
    s = (mfr_en or "").strip()
    if not s:
        return None
    low = s.lower()
    for needle, zh_name in KNOWN_MANUFACTURER_ZH:
        if needle in low:
            return zh_name
    return s


def load_catalog_from_db(
    db_path: Path,
) -> tuple[
    dict[str, str],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[tuple[str, str, str, str]],
]:
    """无损读取任意 v2 schema core-pharma-v2.db 全部业务表记录。"""
    conn = sqlite3.connect(str(db_path))
    conn.row_factory = sqlite3.Row
    try:
        meta = dict(conn.execute("SELECT meta_key, meta_value FROM pack_meta").fetchall())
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
        aliases: list[tuple[str, str, str, str]] = [
            (r["display_alias"], r["target_type"], r["target_id"], r["locale"])
            for r in conn.execute(
                "SELECT display_alias, target_type, target_id, locale FROM legacy_name_alias "
                "ORDER BY alias_normalized, target_type, target_id"
            )
        ]
    finally:
        conn.close()

    return meta, moieties, metabolites, formulations, variants, rules, aliases


def _merge_l1(
    base_moieties: list[dict[str, Any]],
    w3_moieties: list[dict[str, Any]],
) -> dict[str, int]:
    stats = {
        "added": 0,
        "atc_filled": 0,
        "classes_enriched": 0,
        "receptor_filled": 0,
        "cyp_filled": 0,
        "ref_hl_filled": 0,
        "warning_pairs_filled": 0,
    }
    by_id = {m["moiety_id"]: m for m in base_moieties}

    for inc in w3_moieties:
        mid = inc["moiety_id"]
        target = by_id.get(mid)
        if target is None:
            row = dict(inc)
            # 保障双向双语配对：若某条警示单边为空则置双空（不放行半边残缺）
            for zh_col, en_col in (
                ("pregnancy_lactation_warning_zh", "pregnancy_lactation_warning_en"),
                ("hepatic_renal_warning_zh", "hepatic_renal_warning_en"),
                ("contraindication_summary_zh", "contraindication_summary_en"),
            ):
                zh_s = (row.get(zh_col) or "").strip()
                en_s = (row.get(en_col) or "").strip()
                if (zh_s and not en_s) or (en_s and not zh_s) or (en_s and _has_cjk(en_s)):
                    row[zh_col] = None
                    row[en_col] = None
            base_moieties.append(row)
            by_id[mid] = row
            stats["added"] += 1
            continue

        # 存量 v6 严格 fill-null-only
        if not (target.get("atc_code") or "").strip() and (inc.get("atc_code") or "").strip():
            target["atc_code"] = inc["atc_code"].strip()
            stats["atc_filled"] += 1

        if target.get("reference_half_life_hours") is None and inc.get("reference_half_life_hours") is not None:
            target["reference_half_life_hours"] = inc["reference_half_life_hours"]
            stats["ref_hl_filled"] += 1

        # pharma_class_codes 并集追加
        base_cls = json.loads(target.get("pharma_class_codes_json") or "[]")
        inc_cls = json.loads(inc.get("pharma_class_codes_json") or "[]")
        if inc_cls:
            seen = set(base_cls)
            extra_cls = [c for c in inc_cls if isinstance(c, str) and c.strip() and c not in seen]
            if extra_cls:
                target["pharma_class_codes_json"] = json.dumps(
                    base_cls + extra_cls, ensure_ascii=False, separators=(",", ":")
                )
                stats["classes_enriched"] += 1

        # receptor_profile 仅补空
        base_rec = json.loads(target.get("receptor_profile_json") or "[]")
        inc_rec = json.loads(inc.get("receptor_profile_json") or "[]")
        if not base_rec and isinstance(inc_rec, list) and inc_rec and all(isinstance(x, str) for x in inc_rec):
            target["receptor_profile_json"] = json.dumps(inc_rec, ensure_ascii=False, separators=(",", ":"))
            stats["receptor_filled"] += 1

        # cyp450_profile 仅补空
        base_cyp = json.loads(target.get("cyp450_profile_json") or "{}")
        inc_cyp = json.loads(inc.get("cyp450_profile_json") or "{}")
        if not base_cyp and isinstance(inc_cyp, dict) and inc_cyp:
            clean_cyp = {
                k: [str(x) for x in v]
                for k, v in inc_cyp.items()
                if k in VALID_CYP_KEYS and isinstance(v, list) and v
            }
            if clean_cyp:
                target["cyp450_profile_json"] = json.dumps(clean_cyp, ensure_ascii=False, separators=(",", ":"))
                stats["cyp_filled"] += 1

        # 三类临床警示仅在 v6 双空且 Wave 3 双向齐全零汉字污染时整对回填
        for zh_col, en_col in (
            ("pregnancy_lactation_warning_zh", "pregnancy_lactation_warning_en"),
            ("hepatic_renal_warning_zh", "hepatic_renal_warning_en"),
            ("contraindication_summary_zh", "contraindication_summary_en"),
        ):
            base_zh = (target.get(zh_col) or "").strip()
            base_en = (target.get(en_col) or "").strip()
            inc_zh = (inc.get(zh_col) or "").strip()
            inc_en = (inc.get(en_col) or "").strip()
            if not base_zh and not base_en and inc_zh and inc_en and not _has_cjk(inc_en):
                target[zh_col] = inc_zh
                target[en_col] = inc_en
                stats["warning_pairs_filled"] += 1

    return stats


def _merge_metabolites(
    base_metabolites: list[dict[str, Any]],
    w3_metabolites: list[dict[str, Any]],
    valid_moiety_ids: set[str],
) -> dict[str, int]:
    stats = {"added": 0, "deduped_and_filled": 0, "skipped_orphan": 0}
    by_id = {m["metabolite_id"]: m for m in base_metabolites}
    by_parent_name = {
        (m["parent_moiety_id"], _norm_met_key(m.get("name_en"))): m for m in base_metabolites
    }

    for inc in w3_metabolites:
        pid = inc["parent_moiety_id"]
        if pid not in valid_moiety_ids:
            stats["skipped_orphan"] += 1
            continue

        mapped_id = WAVE3_METABOLITE_ALIAS_TO_V6.get(inc["metabolite_id"], inc["metabolite_id"])
        target = by_id.get(mapped_id) or by_parent_name.get((pid, _norm_met_key(inc.get("name_en"))))
        if target is not None:
            for field in ("tmax_hours", "formation_fraction", "potency_ratio", "half_life_hours"):
                if target.get(field) is None and inc.get(field) is not None:
                    target[field] = inc[field]
            stats["deduped_and_filled"] += 1
            continue

        row = dict(inc)
        if not (row.get("name_zh") or "").strip() or not (row.get("name_en") or "").strip():
            continue
        if _has_cjk(row.get("name_en")):
            continue
        base_metabolites.append(row)
        by_id[row["metabolite_id"]] = row
        by_parent_name[(pid, _norm_met_key(row.get("name_en")))] = row
        stats["added"] += 1

    return stats


def _merge_l2(
    base_formulations: list[dict[str, Any]],
    w3_formulations: list[dict[str, Any]],
    valid_moiety_ids: set[str],
) -> dict[str, int]:
    stats = {
        "added": 0,
        "upgraded_to_2cmt": 0,
        "pk_or_dose_filled": 0,
        "risk_banner_filled": 0,
        "skipped_orphan": 0,
    }
    by_id = {f["formulation_id"]: f for f in base_formulations}

    for inc in w3_formulations:
        fid = inc["formulation_id"]
        comps = inc.get("components") or []
        if not comps or any(c[0] not in valid_moiety_ids for c in comps):
            stats["skipped_orphan"] += 1
            continue

        target = by_id.get(fid)
        if target is None:
            # 拦截 0mg/0mcg 等规格解析异常条目
            if re.search(r":0(?:mg|mcg)(?:$|_)", fid) or any(
                c[1] is not None and float(c[1]) <= 0.0 for c in comps
            ):
                stats["skipped_zero_strength"] = stats.get("skipped_zero_strength", 0) + 1
                continue

            row = dict(inc)
            df = (row.get("dosage_form") or "").strip()
            if df in DOSAGE_FORM_CANONICAL_MAP:
                row["dosage_form"] = DOSAGE_FORM_CANONICAL_MAP[df]
            # 规范化组分单位
            norm_comps: list[list[Any]] = []
            for comp in comps:
                c = list(comp)
                if isinstance(c[2], str) and c[2].strip().lower() in STRENGTH_UNIT_CANONICAL_MAP:
                    c[2] = STRENGTH_UNIT_CANONICAL_MAP[c[2].strip().lower()]
                norm_comps.append(c)
            row["components"] = norm_comps
            # 保障 risk_banner 双向双语
            rb_zh = (row.get("risk_banner_zh") or "").strip()
            rb_en = (row.get("risk_banner_en") or "").strip()
            if (rb_zh and not rb_en) or (rb_en and not rb_zh) or (rb_en and _has_cjk(rb_en)):
                row["risk_banner_zh"] = None
                row["risk_banner_en"] = None
            # 修正 2 条新增 ER/长效肌注储库制剂角色与缓释时长
            if fid == "frm:aripiprazole:injection:er:300mg_vial":
                row["pk_role"] = "DEPOT_FLIP_FLOP"
                row["release_duration_hours"] = 672.0
            elif fid == "frm:potassium_chloride:tablet:er:600mg" and not float(row.get("release_duration_hours") or 0.0):
                row["release_duration_hours"] = 8.0
            # 若自动抓取单室制剂仅有 CL/Vd_ss（无 ke）且与终末 half_life_hours 偏差 >10%，清除不满足单室假设的 CL/Vd，保留权威 half_life_hours
            if (
                int(row.get("compartment_count") or 1) == 1
                and row.get("pk_role") != "DEPOT_FLIP_FLOP"
                and row.get("release_mechanism") != "DEPOT"
                and row.get("ke_hours_inv") is None
                and row.get("half_life_hours")
                and row.get("clearance_l_per_h")
                and row.get("vd_central_l")
            ):
                hl = float(row["half_life_hours"])
                hl_cl_vd = math.log(2.0) / (float(row["clearance_l_per_h"]) / float(row["vd_central_l"]))
                if abs(hl_cl_vd - hl) / hl > 0.10:
                    row["clearance_l_per_h"] = None
                    row["vd_central_l"] = None
                    stats["cmt1_cl_vd_cleared"] = stats.get("cmt1_cl_vd_cleared", 0) + 1
            base_formulations.append(row)
            by_id[fid] = row
            stats["added"] += 1
            continue

        # 重叠制剂：若 Wave 3 有完整 2-cmt PopPK 参数而 v6 无 2-cmt，则整组升级 2-cmt
        inc_has_2cmt = (
            int(inc.get("compartment_count") or 1) == 2
            and inc.get("kcp_hours_inv") is not None
            and inc.get("kpc_hours_inv") is not None
            and inc.get("ke_hours_inv") is not None
            and inc.get("clearance_l_per_h") is not None
            and inc.get("vd_central_l") is not None
        )
        base_has_2cmt = (
            int(target.get("compartment_count") or 1) == 2
            and target.get("kcp_hours_inv") is not None
            and target.get("kpc_hours_inv") is not None
        )
        if inc_has_2cmt and not base_has_2cmt:
            target["compartment_count"] = 2
            for k in (
                "clearance_l_per_h",
                "vd_central_l",
                "ke_hours_inv",
                "kcp_hours_inv",
                "kpc_hours_inv",
            ):
                target[k] = inc[k]
            if target.get("ka_hours_inv") is None and inc.get("ka_hours_inv") is not None:
                target["ka_hours_inv"] = inc["ka_hours_inv"]
            stats["upgraded_to_2cmt"] += 1

        # 其余 PK 与剂量边界仅在 v6 为空时补齐（避免单字段覆盖破坏既有 1-cmt 自洽）
        filled = False
        for k in (
            "half_life_hours",
            "tmax_hours",
            "bioavailability_fraction",
            "release_duration_hours",
            "max_single_dose_mg",
            "max_daily_dose_mg",
            "min_interval_hours",
        ):
            if target.get(k) is None and inc.get(k) is not None:
                target[k] = inc[k]
                filled = True
        # 若 v6 没有 CL/Vd/ke，则整套补齐 1-cmt 参数
        if (
            target.get("clearance_l_per_h") is None
            and target.get("vd_central_l") is None
            and target.get("ke_hours_inv") is None
            and inc.get("clearance_l_per_h") is not None
            and inc.get("vd_central_l") is not None
            and inc.get("ke_hours_inv") is not None
        ):
            for k in ("clearance_l_per_h", "vd_central_l", "ke_hours_inv"):
                target[k] = inc[k]
            if target.get("ka_hours_inv") is None and inc.get("ka_hours_inv") is not None:
                target["ka_hours_inv"] = inc["ka_hours_inv"]
            filled = True
        if filled:
            stats["pk_or_dose_filled"] += 1

        # 修正最大单次 > 最大日剂量防御
        if (
            target.get("max_single_dose_mg") is not None
            and target.get("max_daily_dose_mg") is not None
            and float(target["max_single_dose_mg"]) > float(target["max_daily_dose_mg"])
        ):
            target["max_daily_dose_mg"] = target["max_single_dose_mg"]

        rb_base_zh = (target.get("risk_banner_zh") or "").strip()
        rb_base_en = (target.get("risk_banner_en") or "").strip()
        rb_inc_zh = (inc.get("risk_banner_zh") or "").strip()
        rb_inc_en = (inc.get("risk_banner_en") or "").strip()
        if not rb_base_zh and not rb_base_en and rb_inc_zh and rb_inc_en and not _has_cjk(rb_inc_en):
            target["risk_banner_zh"] = rb_inc_zh
            target["risk_banner_en"] = rb_inc_en
            stats["risk_banner_filled"] += 1

    return stats


def _merge_l3(
    base_variants: list[dict[str, Any]],
    w3_variants: list[dict[str, Any]],
    valid_formulation_ids: set[str],
) -> dict[str, int]:
    stats = {
        "added_variants": 0,
        "merged_dup_approval_variants": 0,
        "added_codes": 0,
        "skipped_duplicate_code": 0,
        "skipped_orphan_variant": 0,
        "mfr_zh_localized": 0,
        "brand_zh_backfilled": 0,
    }
    by_id = {v["variant_id"]: v for v in base_variants}
    seen_codes: set[tuple[str, str]] = set()
    seen_approval_spec: dict[tuple[str, str, str, Any], dict[str, Any]] = {}
    for v in base_variants:
        for c in v.get("codes") or []:
            seen_codes.add((str(c[0]), str(c[1])))
        norm_app = bpp.normalize_approval_number(v.get("approval_number") or v.get("approval_number_normalized"))
        if norm_app:
            seen_approval_spec[(norm_app, v["formulation_id"], str(v.get("spec_label_zh") or ""), v.get("units_per_pack"))] = v

    for inc in w3_variants:
        vid = inc["variant_id"]
        if inc["formulation_id"] not in valid_formulation_ids:
            stats["skipped_orphan_variant"] += 1
            continue
        if vid in by_id:
            continue

        row = dict(inc)
        # 双向双语补全（满足 v7 门禁）：FDA NDC 变体无中文品牌名/药企名时补全
        if (row.get("brand_name_en") or "").strip() and not (row.get("brand_name_zh") or "").strip():
            row["brand_name_zh"] = row["brand_name_en"].strip()
            stats["brand_zh_backfilled"] += 1
        if (row.get("manufacturer_en") or "").strip() and not (row.get("manufacturer_zh") or "").strip():
            row["manufacturer_zh"] = _localize_manufacturer_zh(row["manufacturer_en"])
            stats["mfr_zh_localized"] += 1
        if (row.get("spec_label_en") or "").strip() and not (row.get("spec_label_zh") or "").strip():
            row["spec_label_zh"] = row["spec_label_en"].strip()
        if (row.get("quantity_unit_en") or "").strip() and not (row.get("quantity_unit_zh") or "").strip():
            row["quantity_unit_zh"] = row["quantity_unit_en"].strip()

        norm_app = bpp.normalize_approval_number(row.get("approval_number") or row.get("approval_number_normalized"))
        if norm_app:
            row["approval_number_normalized"] = norm_app

        kept_codes: list[list[Any]] = []
        for c in row.get("codes") or []:
            ck = (str(c[0]), str(c[1]))
            if ck in seen_codes:
                stats["skipped_duplicate_code"] += 1
                continue
            seen_codes.add(ck)
            kept_codes.append(list(c))
            stats["added_codes"] += 1

        if norm_app:
            dup_key = (norm_app, row["formulation_id"], str(row.get("spec_label_zh") or ""), row.get("units_per_pack"))
            existing = seen_approval_spec.get(dup_key)
            if existing is not None:
                # 同批准文号同规格的重复 NDC 变体：无损将条码归并至已有变体，不创建重复行
                existing.setdefault("codes", []).extend(kept_codes)
                stats["merged_dup_approval_variants"] += 1
                continue
            seen_approval_spec[dup_key] = row

        row["codes"] = kept_codes
        base_variants.append(row)
        by_id[vid] = row
        stats["added_variants"] += 1

    return stats


def _rule_dedup_key(r: dict[str, Any]) -> tuple[str, ...]:
    st, sid = str(r["subject_type"]), str(r["subject_id"])
    ot, oid = str(r["object_type"]), str(r["object_id"])
    mech = str(r.get("mechanism_type") or "")
    enz = str(r.get("enzyme_code") or "").upper()
    if st == "MOIETY" and ot == "MOIETY" and mech.startswith("PD_"):
        a, b = sorted((sid, oid))
        return ("PAIR_UNORDERED", a, b, mech, enz)
    return (st, sid, ot, oid, mech, enz)


def _merge_l4(
    base_rules: list[dict[str, Any]],
    w3_rules: list[dict[str, Any]],
    valid_moiety_ids: set[str],
) -> dict[str, int]:
    stats = {"added": 0, "skipped_duplicate": 0, "skipped_orphan": 0, "skipped_bilingual": 0}
    seen_ids = {r["rule_id"] for r in base_rules}
    seen_keys = {_rule_dedup_key(r) for r in base_rules}

    for inc in w3_rules:
        rid = inc["rule_id"]
        if rid in seen_ids:
            stats["skipped_duplicate"] += 1
            continue
        if inc["subject_type"] == "MOIETY" and inc["subject_id"] not in valid_moiety_ids:
            stats["skipped_orphan"] += 1
            continue
        if inc["object_type"] == "MOIETY" and inc["object_id"] not in valid_moiety_ids:
            stats["skipped_orphan"] += 1
            continue
        dk = _rule_dedup_key(inc)
        if dk in seen_keys:
            stats["skipped_duplicate"] += 1
            continue

        s_zh = (inc.get("summary_zh") or "").strip()
        s_en = (inc.get("summary_en") or "").strip()
        d_zh = (inc.get("detail_zh") or "").strip()
        d_en = (inc.get("detail_en") or "").strip()
        if not s_zh or not s_en or not d_zh or not d_en or _has_cjk(s_en) or _has_cjk(d_en):
            stats["skipped_bilingual"] += 1
            continue

        base_rules.append(dict(inc))
        seen_ids.add(rid)
        seen_keys.add(dk)
        stats["added"] += 1

    return stats


def _merge_aliases(
    base_aliases: list[tuple[str, str, str, str]],
    w3_aliases: list[tuple[str, str, str, str]],
    valid_targets: dict[str, set[str]],
) -> tuple[list[tuple[str, str, str, str]], dict[str, int]]:
    stats = {"kept_base": 0, "added_w3": 0, "filtered_dirty": 0, "locale_fixed": 0}
    out: list[tuple[str, str, str, str]] = []
    seen: set[tuple[str, str, str]] = set()

    for is_base, seq in ((True, base_aliases), (False, w3_aliases)):
        for display_alias, target_type, target_id, locale in seq:
            txt = (display_alias or "").strip()
            if not txt or txt.startswith("-") or DIRTY_ALIAS_HTML_RE.search(txt):
                stats["filtered_dirty"] += 1
                continue
            low = txt.lower()
            if low in {"1r", "1s", "2r", "2s", "3r", "3s", "4r", "4s"}:
                stats["filtered_dirty"] += 1
                continue
            if (txt, target_type, target_id) in BLOCKED_DEMO_ALIASES:
                stats["filtered_dirty"] += 1
                continue
            if target_id not in valid_targets.get(target_type, set()):
                continue
            norm = normalize_alias(txt)
            if not norm:
                continue
            key = (norm, target_type, target_id)
            if key in seen:
                continue
            seen.add(key)
            fixed_loc = locale
            if fixed_loc == "zh" and not _has_cjk(txt):
                fixed_loc = "en"
                stats["locale_fixed"] += 1
            out.append((txt, target_type, target_id, fixed_loc))
            if is_base:
                stats["kept_base"] += 1
            else:
                stats["added_w3"] += 1

    return out, stats


def validate_all_bilingual_columns_v7_strict(db_bytes: bytes) -> None:
    """对齐 Android BilingualArchitectureGateTest (dataVersion >= 7)：双向双语非空、en 零汉字、dosage_form 非纯 ASCII。"""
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
                    if en_s and not zh_s:
                        errors.append(f"{table}.{zh_col} missing for {row_id}")
                    if en_s and _has_cjk(en_s):
                        errors.append(f"{table}.{en_col} contains CJK for {row_id}: {en_s!r}")

            for fid, df in conn.execute("SELECT formulation_id, dosage_form FROM clinical_formulation"):
                s = (df or "").strip()
                if s and ASCII_ONLY_RE.match(s):
                    errors.append(f"clinical_formulation.dosage_form pure ASCII for {fid}: {s!r}")

            if errors:
                raise RuntimeError(f"v7 双向双语硬门禁失败（共 {len(errors)} 处）: {errors[:15]}")
        finally:
            conn.close()
    finally:
        tmp_path.unlink(missing_ok=True)


def main() -> None:
    default_base_db = bpp.REPO_ROOT / "app" / "src" / "main" / "assets" / "pharma_packs" / "core-pharma-v2.db"
    default_w3_db = Path(r"G:\Dev\journal\pharma-pipeline\work\out_full\core-pharma-v2.db")
    default_out_dir = bpp.REPO_ROOT / "work" / "out_v7"

    parser = argparse.ArgumentParser(description="融合 v6 精修基线与 Wave 3 全量产物，构建 core-pharma-v2.db (v7)")
    parser.add_argument("--base-db", default=str(default_base_db), help="当前 main v6 精修 core-pharma-v2.db 路径")
    parser.add_argument("--wave3-db", default=str(default_w3_db), help="Wave 3 全量 core-pharma-v2.db 路径")
    parser.add_argument("--out-dir", default=str(default_out_dir), help="v7 输出目录")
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

    base_db = Path(args.base_db)
    w3_db = Path(args.wave3_db)
    out_dir = Path(args.out_dir)
    if not base_db.is_file():
        raise FileNotFoundError(f"基线数据库不存在: {base_db}")
    if not w3_db.is_file():
        raise FileNotFoundError(f"Wave 3 数据库不存在: {w3_db}")

    priv_key = bpp.resolve_signing_key(args)
    issued_at, expires_at, _snapshot_date, built_at_ms = bpp.resolve_build_timestamps(args)

    # 1. 读取 v6 精修基线与 Wave 3 全量产物
    base_meta, moieties, metabolites, formulations, variants, rules, base_aliases = load_catalog_from_db(base_db)
    w3_meta, w3_moieties, w3_metabolites, w3_formulations, w3_variants, w3_rules, w3_aliases = load_catalog_from_db(w3_db)

    base_counts = {
        "active_moiety": len(moieties),
        "active_metabolite": len(metabolites),
        "clinical_formulation": len(formulations),
        "manufactured_product_variant": len(variants),
        "package_code_mapping": sum(len(v["codes"]) for v in variants),
        "drug_interaction_rule": len(rules),
        "legacy_name_alias": len(base_aliases),
    }

    # 2. 逐层无损合并
    l1_delta = _merge_l1(moieties, w3_moieties)
    valid_moiety_ids = {m["moiety_id"] for m in moieties}

    met_delta = _merge_metabolites(metabolites, w3_metabolites, valid_moiety_ids)
    l2_delta = _merge_l2(formulations, w3_formulations, valid_moiety_ids)
    valid_formulation_ids = {f["formulation_id"] for f in formulations}

    l3_delta = _merge_l3(variants, w3_variants, valid_formulation_ids)
    valid_variant_ids = {v["variant_id"] for v in variants}

    l4_delta = _merge_l4(rules, w3_rules, valid_moiety_ids)
    merged_aliases, alias_delta = _merge_aliases(
        base_aliases,
        w3_aliases,
        {
            "MOIETY": valid_moiety_ids,
            "FORMULATION": valid_formulation_ids,
            "VARIANT": valid_variant_ids,
        },
    )

    # 3. 强校验 + 构建 v7 SQLite
    bpp.validate_clinical_catalog(
        moieties, metabolites, formulations, rules, variants=variants, strict_2cmt_beta=False
    )
    bpp.DATA_VERSION = DATA_VERSION_V7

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
            extra_aliases=merged_aliases,
            pack_id="core-pharma",
            require_bilingual_en=True,
        )

    # 4. 对齐 Android BilingualArchitectureGateTest (dataVersion >= 7) 双向双语校验
    validate_all_bilingual_columns_v7_strict(core_raw)

    # 5. 零退化门禁断言
    for key in (
        "active_moiety",
        "active_metabolite",
        "clinical_formulation",
        "manufactured_product_variant",
        "drug_interaction_rule",
        "legacy_name_alias",
    ):
        if core_counts[key] < base_counts[key]:
            raise RuntimeError(f"v7 退化拦截：{key} 从基线={base_counts[key]} 降至 v7={core_counts[key]}")

    if args.asset_encoding == "raw":
        core_artifact_bytes = core_raw
        core_artifact_name = "core-pharma-v2.db"
    else:
        core_artifact_bytes = bpp.deterministic_gzip(core_raw, "core-pharma-v2.db")
        core_artifact_name = "core-pharma-v2.db.gz"
    (out_dir / core_artifact_name).write_bytes(core_artifact_bytes)

    min_rows = {
        "active_moiety": max(base_counts["active_moiety"], int(core_counts["active_moiety"] * 0.95)),
        "active_metabolite": max(base_counts["active_metabolite"], int(core_counts["active_metabolite"] * 0.95)),
        "clinical_formulation": max(base_counts["clinical_formulation"], int(core_counts["clinical_formulation"] * 0.95)),
        "manufactured_product_variant": max(base_counts["manufactured_product_variant"], int(core_counts["manufactured_product_variant"] * 0.95)),
        "drug_interaction_rule": max(base_counts["drug_interaction_rule"], int(core_counts["drug_interaction_rule"] * 0.95)),
        "legacy_name_alias": max(3500, int(core_counts["legacy_name_alias"] * 0.90)),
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
                "data_version": DATA_VERSION_V7,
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
        "data_version": DATA_VERSION_V7,
        "base_data_version": base_meta.get("data_version"),
        "wave3_data_version": w3_meta.get("data_version"),
        "key_id": args.key_id,
        "artifact": core_artifact_name,
        "size_bytes": len(core_artifact_bytes),
        "size_mb": round(len(core_artifact_bytes) / (1024 * 1024), 2),
        "sha256": bpp.sha256_bytes(core_artifact_bytes),
        "v6_baseline_counts": base_counts,
        "v7_final_counts": core_counts,
        "golden_min_table_rows": min_rows,
        "merge_delta": {
            "l1": l1_delta,
            "metabolites": met_delta,
            "l2": l2_delta,
            "l3": l3_delta,
            "l4": l4_delta,
            "aliases": alias_delta,
        },
    }
    (out_dir / "v7_merge_report.json").write_bytes(
        (json.dumps(report, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    )
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

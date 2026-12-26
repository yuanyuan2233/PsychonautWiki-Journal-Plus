#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
幂等构建与 Ed25519 签名 v2 只读 SQLite 分片包：
  1. app/src/main/assets/pharma_packs/core-pharma-v2.db.gz
  2. app/src/main/assets/pharma_packs/region-cn-shanghai-v2.db.gz
  3. app/src/main/assets/pharma_packs/manifest.json

打包铁律：
  - 严格依据 docs/contracts/core-pharma-schema-v2.sql 与 region-pharmacy-schema-v2.sql 建表；
  - 落盘前顺序执行 PRAGMA foreign_key_check、user_version=2、journal_mode=DELETE、VACUUM、integrity_check；
  - 跨包强校验：城市药房包中所有 formulation_id / variant_id 必须 100% 命中核心药理库；
  - gzip 固定 mtime=0，JSON 固定 UTF-8 + LF，确保跨平台重复运行字节与 SHA-256 完全一致。
"""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import json
import math
import os
import sqlite3
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import (
    Encoding,
    PublicFormat,
    load_pem_private_key,
)

from clinical_seed_data import (
    ACTIVE_METABOLITES,
    ACTIVE_MOIETIES,
    CLINICAL_FORMULATIONS,
    INTERACTION_RULES,
    PRODUCT_VARIANTS,
    SHANGHAI_DEMO_PHARMACIES,
    normalize_alias,
    normalize_approval_number,
)
from clinical_extended_catalog import (
    EXTENDED_BRAND_ALIASES,
    EXTENDED_FORMULATIONS,
    EXTENDED_INTERACTION_RULES,
    EXTENDED_METABOLITES,
    EXTENDED_MOIETIES,
)
from clinical_interaction_rules_expanded import EXPANDED_CLINICAL_INTERACTION_RULES
from staging_loader import load_staging_bundle

REPO_ROOT = Path(__file__).resolve().parents[2]
CORE_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "core-pharma-schema-v2.sql"
REGION_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "region-pharmacy-schema-v2.sql"
SUBSTANCES_JSON_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "Substances.json"
ZH_DICT_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "substances_zh_dict.json"
STAGING_DIR_DEFAULT = REPO_ROOT / "work" / "staging"
OUT_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "pharma_packs"

PACK_SCHEMA_VERSION = 2
DATA_VERSION = 5
DEMO_KEY_SEED_ENV = "PHARMA_DEMO_KEY_SEED"
DEMO_DEFAULT_KEY_IDS = ("demo-ed25519-primary-v1", "demo-ed25519-backup-v1")

PHARMSOL_VERIFY_DIR = STAGING_DIR_DEFAULT / "_runners" / "task03"
if PHARMSOL_VERIFY_DIR.is_dir() and str(PHARMSOL_VERIFY_DIR) not in sys.path:
    sys.path.insert(0, str(PHARMSOL_VERIFY_DIR))
try:
    import pharmsol_verify  # type: ignore
except ImportError:
    pharmsol_verify = None


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def deterministic_gzip(raw_bytes: bytes, filename: str) -> bytes:
    import io

    buf = io.BytesIO()
    with gzip.GzipFile(filename=filename, mode="wb", fileobj=buf, compresslevel=9, mtime=0) as gz:
        gz.write(raw_bytes)
    return buf.getvalue()


def finalize_readonly_sqlite(conn: sqlite3.Connection, expected_user_version: int) -> None:
    if not isinstance(expected_user_version, int) or isinstance(expected_user_version, bool) or expected_user_version < 0:
        raise ValueError(f"expected_user_version 必须为非负整数，实际为: {expected_user_version!r}")
    fk_errors = conn.execute("PRAGMA foreign_key_check").fetchall()
    if fk_errors:
        raise RuntimeError(f"外键校验失败: {fk_errors}")
    conn.execute(f"PRAGMA user_version = {expected_user_version}")
    conn.execute("PRAGMA journal_mode = DELETE")
    conn.commit()
    conn.execute("VACUUM")
    integrity_rows = conn.execute("PRAGMA integrity_check").fetchall()
    if not integrity_rows or len(integrity_rows) != 1 or str(integrity_rows[0][0]).lower() != "ok":
        raise RuntimeError(f"完整性校验失败: {integrity_rows}")
    jm = conn.execute("PRAGMA journal_mode").fetchone()
    if not jm or jm[0].lower() != "delete":
        raise RuntimeError(f"journal_mode 必须为 delete，当前为: {jm}")
    uv = conn.execute("PRAGMA user_version").fetchone()
    if not uv or int(uv[0]) != expected_user_version:
        raise RuntimeError(f"user_version 必须为 {expected_user_version}，当前为: {uv}")


def _is_clean_alias(raw: str) -> bool:
    """过滤 Substances.json 中用于旧拼音搜索的简拼/带单引号拼音及无效短串。"""
    s = raw.strip()
    if len(s) < 2 or len(s) > 48:
        return False
    if "'" in s or s.startswith("-") or s.endswith("-") or "--" in s:
        return False
    lower_s = s.lower()
    if lower_s in {"user", "nor", "alpha-o", "1r", "1s", "2r", "2s", "3r", "3s", "4r", "4s"} or "skeletal" in lower_s or lower_s.startswith("or "):
        return False
    if lower_s.endswith(("-n", "-o", "-s")):
        return False
    # 仅过滤纯小写无元音拉丁拼音首字母缩写（避免误杀 aspirin/morphine/xanax 等常见英文药名）
    has_zh = any("\u4e00" <= ch <= "\u9fff" for ch in s)
    if (
        not has_zh
        and s.isascii()
        and s.isalpha()
        and s.islower()
        and len(s) <= 8
        and not any(ch in "aeiouy" for ch in s)
    ):
        return False
    return True


def _slugify_id(raw: str) -> str:
    import re
    slug = re.sub(r"[^a-z0-9]+", "_", raw.lower()).strip("_")
    return slug or "unknown"


def _load_zh_dict() -> dict[str, Any]:
    """加载 substances_zh_dict.json 并正确解包顶层 substances 字典。"""
    if not ZH_DICT_PATH.is_file():
        return {}
    raw = json.loads(ZH_DICT_PATH.read_text(encoding="utf-8"))
    if not isinstance(raw, dict):
        return {}
    nested = raw.get("substances")
    if isinstance(nested, dict):
        return nested
    return raw


def _extract_zh_candidates(zh_entry: Any) -> list[str]:
    out: list[str] = []
    if isinstance(zh_entry, dict):
        for k in ("zh_name", "name_zh", "display_name"):
            val = zh_entry.get(k)
            if isinstance(val, str) and val.strip():
                out.append(val.strip())
        for alias in zh_entry.get("zh_aliases") or []:
            if isinstance(alias, str) and alias.strip():
                out.append(alias.strip())
    elif isinstance(zh_entry, str) and zh_entry.strip():
        out.append(zh_entry.strip())
    return out


def _to_mg_equiv(val: float | None, unit: str | None) -> float | None:
    if val is None:
        return None
    u = (unit or "").strip().lower()
    factors = {"mg": 1.0, "g": 1000.0, "ug": 0.001, "mcg": 0.001, "μg": 0.001}
    if u in factors:
        return float(val) * factors[u]
    return None


def validate_clinical_catalog(
    moieties: list[dict[str, Any]],
    metabolites: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    rules: list[dict[str, Any]],
    variants: list[dict[str, Any]] | None = None,
    strict_2cmt_beta: bool = False,
) -> None:
    """构建期强校验：确保主键前缀、无自动桥接垃圾、2/3 房室数学一致、CYP 键合法、DDI 类一致及 Depot 洗脱合理。"""
    moieties_by_id = {m["moiety_id"]: m for m in moieties}
    valid_cyp_keys = {
        "substrates",
        "strongInhibitors",
        "moderateInhibitors",
        "weakInhibitors",
        "strongInducers",
        "moderateInducers",
    }

    all_classes: set[str] = set()
    for mid, m in moieties_by_id.items():
        if not mid.startswith("moi:"):
            raise RuntimeError(f"L1 moiety_id 必须使用 moi: 前缀，发现: {mid}")
        cyp_obj = json.loads(m["cyp450_profile_json"])
        bad_keys = set(cyp_obj.keys()) - valid_cyp_keys
        if bad_keys:
            raise RuntimeError(f"{mid} 含非法 CYP450 键: {sorted(bad_keys)}")
        for cls in json.loads(m["pharma_class_codes_json"]):
            all_classes.add(str(cls).strip().upper())

    seen_met_ids: set[str] = set()
    seen_met_name_keys: dict[tuple[str, str], str] = {}
    for met in metabolites:
        if met["parent_moiety_id"] not in moieties_by_id:
            raise RuntimeError(f"代谢物 {met['metabolite_id']} 的母体不存在: {met['parent_moiety_id']}")
        mid = met["metabolite_id"]
        if mid in seen_met_ids:
            raise RuntimeError(f"发现重复 active_metabolite 主键: {mid}")
        seen_met_ids.add(mid)
        # 防止同一母药下混入拼写不同但指代同一化学实体的同义代谢物
        raw_en = (met.get("name_en") or "").strip()
        if raw_en:
            norm_en = normalize_alias(raw_en.split("(")[0])
            if norm_en:
                key = (met["parent_moiety_id"], norm_en)
                if key in seen_met_name_keys:
                    raise RuntimeError(
                        f"母药 {met['parent_moiety_id']} 存在重复/同义活性代谢物: "
                        f"{seen_met_name_keys[key]} 与 {mid} ({raw_en})"
                    )
                seen_met_name_keys[key] = mid

    formulations_by_id: dict[str, dict[str, Any]] = {}
    formulations_by_moiety: dict[str, list[dict[str, Any]]] = {}
    for f in formulations:
        fid = f["formulation_id"]
        formulations_by_id[fid] = f
        for cid, *_ in f.get("components") or []:
            if cid not in moieties_by_id:
                raise RuntimeError(f"制剂 {fid} 引用未知组分: {cid}")
            formulations_by_moiety.setdefault(cid, []).append(f)

        # 剂量安全边界一致性校验（拒绝零/负值及单次极量 > 每日极量倒挂）
        ms_dose = f.get("max_single_dose_mg")
        md_dose = f.get("max_daily_dose_mg")
        min_iv = f.get("min_interval_hours")
        if ms_dose is not None and float(ms_dose) <= 0:
            raise RuntimeError(f"{fid} max_single_dose_mg={ms_dose} 必须为正数")
        if md_dose is not None and float(md_dose) <= 0:
            raise RuntimeError(f"{fid} max_daily_dose_mg={md_dose} 必须为正数")
        if min_iv is not None and float(min_iv) <= 0:
            raise RuntimeError(f"{fid} min_interval_hours={min_iv} 必须为正数")
        if ms_dose is not None and md_dose is not None and float(ms_dose) > float(md_dose):
            raise RuntimeError(
                f"{fid} 剂量安全边界倒挂: max_single_dose_mg={ms_dose} > max_daily_dose_mg={md_dose}"
            )

        # 非 Depot 缓控释制剂必须提供正值 release_duration_hours（供 ClinicalPkSimulator 缓释积分）
        if (
            f.get("release_mechanism") in ("ER", "CR")
            and f.get("pk_role") != "DEPOT_FLIP_FLOP"
            and float(f.get("release_duration_hours") or 0.0) <= 0.0
        ):
            raise RuntimeError(
                f"{fid} ({f.get('release_mechanism')}) 缺少正值 release_duration_hours"
            )

        # 非 Depot 单室制剂 half_life_hours 与 ke / (CL/Vd) 自洽性校验（偏差上限 10%）
        if (
            int(f.get("compartment_count") or 1) == 1
            and f.get("pk_role") != "DEPOT_FLIP_FLOP"
            and f.get("release_mechanism") != "DEPOT"
        ):
            hl = f.get("half_life_hours")
            ke = f.get("ke_hours_inv")
            cl = f.get("clearance_l_per_h")
            vd = f.get("vd_central_l")
            if hl and float(hl) > 0:
                if ke and float(ke) > 0:
                    hl_from_ke = math.log(2.0) / float(ke)
                    rel_diff = abs(hl_from_ke - float(hl)) / float(hl)
                    if rel_diff > 0.10:
                        raise RuntimeError(
                            f"{fid} 单室 half_life_hours={hl}h 与 ln(2)/ke={hl_from_ke:.2f}h 偏差 {rel_diff:.1%} > 10%"
                        )
                if cl and vd and float(cl) > 0 and float(vd) > 0:
                    hl_from_cl_vd = math.log(2.0) / (float(cl) / float(vd))
                    rel_diff = abs(hl_from_cl_vd - float(hl)) / float(hl)
                    if rel_diff > 0.10:
                        raise RuntimeError(
                            f"{fid} 单室 half_life_hours={hl}h 与 ln(2)/(CL/Vd)={hl_from_cl_vd:.2f}h 偏差 {rel_diff:.1%} > 10%"
                        )

        # 二房室模型微常数数学自洽校验（判别式/特征根/CL=ke*Vd）
        if f.get("compartment_count") == 2:
            ke = f.get("ke_hours_inv")
            kcp = f.get("kcp_hours_inv")
            kpc = f.get("kpc_hours_inv")
            hl = f.get("half_life_hours")
            if ke and kcp and kpc:
                s = ke + kcp + kpc
                p = ke * kpc
                disc_raw = s * s - 4.0 * p
                if disc_raw <= 0:
                    raise RuntimeError(f"{fid} 二房室判别式非正: {disc_raw}")
                disc = math.sqrt(disc_raw)
                beta = 0.5 * (s - disc)
                if beta <= 0:
                    raise RuntimeError(f"{fid} 二房室特征根 beta={beta} 非正")
                if strict_2cmt_beta and hl:
                    t_half_beta = math.log(2.0) / beta
                    if abs(t_half_beta - hl) / hl > 0.02:
                        raise RuntimeError(
                            f"{fid} 二房室微常数推算 t1/2_beta={t_half_beta:.2f}h 与标称 half_life_hours={hl}h 不一致"
                        )
            cl = f.get("clearance_l_per_h")
            vd = f.get("vd_central_l")
            if ke and cl and vd:
                ke_vd = ke * vd
                if abs(ke_vd - cl) / cl > 0.02:
                    raise RuntimeError(
                        f"{fid} ke*Vd={ke_vd:.3f} L/h 与标称 clearance_l_per_h={cl} L/h 不一致"
                    )

        # 对含微常数的多室/PopPK 制剂运行 pharmsol 解析核校验
        if pharmsol_verify is not None and any(
            f.get(k) is not None for k in ("ka_hours_inv", "ke_hours_inv", "kcp_hours_inv", "k13_hours_inv")
        ):
            pv_res = pharmsol_verify.verify_formulation(f)
            if not pv_res.get("ok"):
                raise RuntimeError(f"{fid} pharmsol 解析核校验失败: {pv_res.get('errors')}")

    # Depot 洗脱期校验：ClinicalPkSimulator 运行时对 DEPOT/DEPOT_FLIP_FLOP 取 max(defaultL1Washout, overallEffectiveHl * 5.0)；
    # 当仅含 DEPOT 剂型且非口服基线继承成分时，确保 L1 default_washout_hours 不小于 3 * t1/2（或由运行时兜底）
    for mid, m_frms in formulations_by_moiety.items():
        if m_frms and all(
            (fr.get("release_mechanism") == "DEPOT" or fr.get("pk_role") == "DEPOT_FLIP_FLOP")
            for fr in m_frms
        ):
            max_depot_hl = max((fr.get("half_life_hours") or 0.0) for fr in m_frms)
            l1_hl = moieties_by_id[mid].get("reference_half_life_hours")
            l1_wo = moieties_by_id[mid].get("default_washout_hours")
            # 仅当 L1 自身参考半衰期已是 Depot 长半衰期（非口服基线继承），且 default_washout_hours < 3 * l1_hl 时报错
            if l1_hl is not None and l1_wo is not None and l1_hl > 100.0 and max_depot_hl > 0 and l1_wo < max_depot_hl * 3.0:
                raise RuntimeError(
                    f"{mid} 仅含 DEPOT 剂型 (max t1/2={max_depot_hl}h)，但 L1 default_washout_hours={l1_wo}h 过小"
                )

    target_variants = PRODUCT_VARIANTS if variants is None else variants
    seen_approval_spec_keys: dict[tuple[str, str, str, Any], str] = {}
    for v in target_variants:
        fid = v["formulation_id"]
        if fid not in formulations_by_id:
            raise RuntimeError(f"商品变种 {v['variant_id']} 引用未知制剂: {fid}")
        norm_app = normalize_approval_number(v.get("approval_number") or v.get("approval_number_normalized"))
        raw_norm = v.get("approval_number_normalized")
        if raw_norm is not None and raw_norm != norm_app:
            raise RuntimeError(
                f"商品 {v['variant_id']} approval_number_normalized='{raw_norm}' 未遵循统一规范格式 '{norm_app}'"
            )
        if norm_app:
            dup_key = (norm_app, fid, str(v.get("spec_label_zh") or ""), v.get("units_per_pack"))
            if dup_key in seen_approval_spec_keys:
                raise RuntimeError(
                    f"商品 {v['variant_id']} 与 {seen_approval_spec_keys[dup_key]} 存在同批准文号同规格重复: {dup_key}"
                )
            seen_approval_spec_keys[dup_key] = v["variant_id"]
        f = formulations_by_id[fid]
        comps = f.get("components") or []
        v_strength = v.get("strength_per_unit")
        if comps and v_strength is not None:
            v_mg = _to_mg_equiv(float(v_strength), v.get("strength_unit"))
            if v_mg is not None:
                comp_mgs = [
                    _to_mg_equiv(float(c[1]), c[2]) if c[1] is not None else c[3]
                    for c in comps
                ]
                comparable = [cm for cm in comp_mgs if cm is not None and cm > 0]
                if comparable and not any(abs(v_mg - cm) / cm <= 0.05 for cm in comparable):
                    # 允许滴眼液/软膏/粉雾剂等按百分比/总装量标注
                    if f.get("route") not in ("OPHTHALMIC", "TOPICAL", "INHALATION", "NASAL") and not fid.startswith("frm:tcm_"):
                        raise RuntimeError(
                            f"商品 {v['variant_id']} strength={v_strength}{v.get('strength_unit')} 与制剂 {fid} 组分含量={comparable} 失配"
                        )

    for r in rules:
        for side in ("subject", "object"):
            ttype = r[f"{side}_type"]
            tid = r[f"{side}_id"]
            if ttype == "MOIETY" and tid not in moieties_by_id:
                raise RuntimeError(f"规则 {r['rule_id']} 引用未知 MOIETY: {tid}")
            if ttype == "PHARMA_CLASS" and tid.strip().upper() not in all_classes:
                raise RuntimeError(f"规则 {r['rule_id']} 引用未定义的 PHARMA_CLASS: {tid}")
        mech = r.get("mechanism_type")
        hlm = r.get("half_life_multiplier")
        amm = r.get("active_metabolite_multiplier")
        if mech in ("PK_CYP_INHIBITION", "PK_CYP_INDUCTION") and r.get("severity_level") != "INFO":
            if hlm is None and amm is None:
                raise RuntimeError(f"PK 机制规则 {r['rule_id']} ({mech}) 缺少定量乘子")
            if mech == "PK_CYP_INHIBITION" and hlm is not None and float(hlm) < 1.0:
                raise RuntimeError(f"抑制规则 {r['rule_id']} half_life_multiplier={hlm} < 1.0")
            if mech == "PK_CYP_INDUCTION" and hlm is not None and float(hlm) > 1.0:
                raise RuntimeError(f"诱导规则 {r['rule_id']} half_life_multiplier={hlm} > 1.0")


def collect_combined_clinical_catalog(
    staging_dir: Path | None = None,
) -> tuple[
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[tuple[str, str, str, str]],
    dict[str, Any] | None,
]:
    """
    合并：1) 核心种子表 + 2) 临床高频扩展精修表 + 3)（可选）work/staging 经清洗验收的全量西药/PopPK/L3 数据。
    严禁向核心临床库自动灌入未精修的 Substances.json 非临床/娱乐物质或 frm:sub_* 自动桥接制剂。
    """
    moieties_by_id: dict[str, dict[str, Any]] = {}
    for m in [*ACTIVE_MOIETIES, *EXTENDED_MOIETIES]:
        moieties_by_id.setdefault(m["moiety_id"], m)

    metabolites_by_id: dict[str, dict[str, Any]] = {}
    for met in [*ACTIVE_METABOLITES, *EXTENDED_METABOLITES]:
        if met["parent_moiety_id"] in moieties_by_id:
            metabolites_by_id.setdefault(met["metabolite_id"], met)

    formulations_by_id: dict[str, dict[str, Any]] = {}
    for f in [*CLINICAL_FORMULATIONS, *EXTENDED_FORMULATIONS]:
        formulations_by_id.setdefault(f["formulation_id"], f)

    rules_by_id: dict[str, dict[str, Any]] = {}
    for r in [*INTERACTION_RULES, *EXTENDED_INTERACTION_RULES]:
        rules_by_id.setdefault(r["rule_id"], r)

    extra_aliases: list[tuple[str, str, str, str]] = list(EXTENDED_BRAND_ALIASES)

    seed_moieties = list(moieties_by_id.values())
    seed_metabolites = list(metabolites_by_id.values())
    seed_formulations = list(formulations_by_id.values())
    rules = list(rules_by_id.values())

    if staging_dir is not None and staging_dir.is_dir():
        for r in EXPANDED_CLINICAL_INTERACTION_RULES:
            rules_by_id.setdefault(r["rule_id"], r)
        rules = list(rules_by_id.values())
        bundle = load_staging_bundle(
            staging_dir=staging_dir,
            seed_moieties=seed_moieties,
            seed_metabolites=seed_metabolites,
            seed_formulations=seed_formulations,
            seed_variants=list(PRODUCT_VARIANTS),
            seed_rules=rules,
        )
        moieties = bundle["core_moieties"]
        metabolites = bundle["core_metabolites"]
        formulations = bundle["core_formulations"]
        variants = bundle["core_variants"]
        rules = bundle.get("core_rules", rules)
        extra_aliases.extend(bundle["core_aliases"])
        for v in variants:
            for code_type, code_val, _qty in v.get("codes") or []:
                if str(code_val).startswith(("8199", "6999", "06999")):
                    raise RuntimeError(f"Staging 生产包禁止包含保留演示前缀条码: ({code_type}, {code_val}) -> {v['variant_id']}")
        validate_clinical_catalog(moieties, metabolites, formulations, rules, variants=variants, strict_2cmt_beta=False)
        return moieties, metabolites, formulations, variants, rules, extra_aliases, bundle

    variants = list(PRODUCT_VARIANTS)
    validate_clinical_catalog(seed_moieties, seed_metabolites, seed_formulations, rules, variants=variants, strict_2cmt_beta=True)
    return seed_moieties, seed_metabolites, seed_formulations, variants, rules, extra_aliases, None


def build_legacy_aliases(
    conn: sqlite3.Connection,
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    variants: list[dict[str, Any]],
    extra_aliases: list[tuple[str, str, str, str]],
) -> int:
    """
    为 L1/L2/L3 注册中英文、INN、商品名规范别名，并解包 substances_zh_dict.json 与 Substances.json，
    将匹配临床成分的中文名称与干净别名全部写入 legacy_name_alias。
    """
    alias_rows: dict[tuple[str, str, str], tuple[str, str]] = {}

    BLOCKED_LEGACY_ALIASES = {
        ("methylguanidoaceticacid", "MOIETY", "moi:sam_e"),
        ("甲基胍基乙酸", "MOIETY", "moi:sam_e"),
        ("jiajiguajiyisuan", "MOIETY", "moi:sam_e"),
        ("莫达非尼", "MOIETY", "moi:armodafinil"),
        ("modafeini", "MOIETY", "moi:armodafinil"),
        ("1s", "MOIETY", "moi:pseudoephedrine"),
        ("2s", "MOIETY", "moi:pseudoephedrine"),
        ("2r", "MOIETY", "moi:n_acetylcysteine"),
    }

    def add(raw: str | None, target_type: str, target_id: str, locale: str) -> None:
        if not raw or not raw.strip():
            return
        norm = normalize_alias(raw)
        if not norm:
            return
        key = (norm, target_type, target_id)
        if key in BLOCKED_LEGACY_ALIASES:
            return
        if key not in alias_rows:
            alias_rows[key] = (raw.strip(), locale)

    en_to_moiety: dict[str, str] = {}
    for m in moieties:
        mid = m["moiety_id"]
        add(m["canonical_name_zh"], "MOIETY", mid, "zh")
        add(m["canonical_name_en"], "MOIETY", mid, "en")
        add(m["inn_name"], "MOIETY", mid, "en")
        for candidate in (m["canonical_name_en"], m["inn_name"], m["canonical_name_zh"]):
            if candidate:
                en_to_moiety[normalize_alias(candidate)] = mid

    for f in formulations:
        fid = f["formulation_id"]
        add(f["generic_name_zh"], "FORMULATION", fid, "zh")
        add(f["generic_name_en"], "FORMULATION", fid, "en")

    for v in variants:
        vid = v["variant_id"]
        bzh = v.get("brand_name_zh")
        if bzh:
            bzh_loc = "zh" if any("\u4e00" <= ch <= "\u9fff" for ch in bzh) else "en"
            add(bzh, "VARIANT", vid, bzh_loc)
        appr = v.get("approval_number")
        if appr:
            appr_loc = "zh" if any("\u4e00" <= ch <= "\u9fff" for ch in appr) else "en"
            add(appr, "VARIANT", vid, appr_loc)

    for alias_text, target_type, target_id, locale in extra_aliases:
        add(alias_text, target_type, target_id, locale)
        if target_type == "MOIETY":
            en_to_moiety.setdefault(normalize_alias(alias_text), target_id)

    zh_dict = _load_zh_dict()
    zh_norm_index: dict[str, Any] = {}
    for k, entry in zh_dict.items():
        if isinstance(k, str):
            zh_norm_index[normalize_alias(k)] = entry

    # 1) 直接匹配解包后的 substances_zh_dict.json 中文主名及 zh_aliases
    for raw_key, zh_entry in zh_dict.items():
        zh_cands = _extract_zh_candidates(zh_entry)
        candidates = [raw_key, *zh_cands]
        matched_moiety: str | None = None
        for c in candidates:
            norm_c = normalize_alias(c)
            if norm_c in en_to_moiety:
                matched_moiety = en_to_moiety[norm_c]
                break
        if matched_moiety:
            for c in candidates:
                if not _is_clean_alias(c):
                    continue
                has_zh = any("\u4e00" <= ch <= "\u9fff" for ch in c)
                add(c, "MOIETY", matched_moiety, "zh" if has_zh else "en")

    # 2) 读取存量 Substances.json，将命中的老物质名与干净别名桥接到对应 L1 moiety
    if SUBSTANCES_JSON_PATH.is_file():
        substances_data = json.loads(SUBSTANCES_JSON_PATH.read_text(encoding="utf-8"))
        for sub in substances_data.get("substances", []):
            name = sub.get("name", "")
            common_names = [c for c in (sub.get("commonNames") or []) if isinstance(c, str) and _is_clean_alias(c)]
            candidates = [name, *common_names]
            zh_entry = zh_dict.get(name) or zh_norm_index.get(normalize_alias(name))
            candidates.extend(_extract_zh_candidates(zh_entry))

            matched_moiety = None
            for c in candidates:
                norm_c = normalize_alias(c)
                if norm_c in en_to_moiety:
                    matched_moiety = en_to_moiety[norm_c]
                    break
            if matched_moiety:
                for c in candidates:
                    if not _is_clean_alias(c):
                        continue
                    has_zh = any("\u4e00" <= ch <= "\u9fff" for ch in c)
                    add(c, "MOIETY", matched_moiety, "zh" if has_zh else "en")

    conn.executemany(
        """
        INSERT OR IGNORE INTO legacy_name_alias
            (alias_normalized, target_type, target_id, display_alias, locale)
        VALUES (?, ?, ?, ?, ?)
        """,
        [(k[0], k[1], k[2], v[0], v[1]) for k, v in sorted(alias_rows.items())],
    )
    return len(alias_rows)


def apply_i18n_en_overlay(
    i18n_dir: Path | None,
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    variants: list[dict[str, Any]],
    rules: list[dict[str, Any]],
) -> bool:
    """从独立英文覆盖层目录 work/staging/i18n_en/ 幂等填充 10 个 *_en 列。"""
    if i18n_dir is None or not i18n_dir.is_dir():
        return False

    moiety_map: dict[str, dict[str, Any]] = {}
    merged_moiety_path = i18n_dir / "moiety_warnings_en.json"
    if merged_moiety_path.is_file():
        moiety_map.update(json.loads(merged_moiety_path.read_text(encoding="utf-8")))
    else:
        for part_path in sorted(i18n_dir.glob("moiety_warnings_en_part*.json")):
            moiety_map.update(json.loads(part_path.read_text(encoding="utf-8")))

    banner_path = i18n_dir / "formulation_risk_banners_en.json"
    banner_map: dict[str, str] = json.loads(banner_path.read_text(encoding="utf-8")) if banner_path.is_file() else {}

    rule_path = i18n_dir / "interaction_rules_en.json"
    rule_map: dict[str, dict[str, Any]] = json.loads(rule_path.read_text(encoding="utf-8")) if rule_path.is_file() else {}

    l3_path = i18n_dir / "l3_variants_en_rules.json"
    l3_rules: dict[str, dict[str, str]] = json.loads(l3_path.read_text(encoding="utf-8")) if l3_path.is_file() else {}

    if not (moiety_map or banner_map or rule_map or l3_rules):
        return False

    for m in moieties:
        en_entry = moiety_map.get(m["moiety_id"])
        if en_entry:
            for field in (
                "pregnancy_lactation_warning_en",
                "hepatic_renal_warning_en",
                "contraindication_summary_en",
            ):
                if en_entry.get(field):
                    m[field] = en_entry[field]

    for f in formulations:
        fid = f["formulation_id"]
        if fid in banner_map:
            f["risk_banner_en"] = banner_map[fid]

    for r in rules:
        en_entry = rule_map.get(r["rule_id"])
        if en_entry:
            if en_entry.get("summary_en"):
                r["summary_en"] = en_entry.get("summary_en")
            if en_entry.get("detail_en"):
                r["detail_en"] = en_entry.get("detail_en")

    brand_map = l3_rules.get("brand_name_map", {})
    mfr_map = l3_rules.get("manufacturer_map", {})
    spec_map = l3_rules.get("spec_label_map", {})
    unit_map = l3_rules.get("quantity_unit_map", {})

    for v in variants:
        bzh = v.get("brand_name_zh")
        if bzh and bzh.strip() and brand_map.get(bzh):
            v["brand_name_en"] = brand_map[bzh]
        mzh = v.get("manufacturer_zh")
        if mzh and mzh.strip() and mfr_map.get(mzh):
            v["manufacturer_en"] = mfr_map[mzh]
        szh = v.get("spec_label_zh")
        if szh and szh.strip() and spec_map.get(szh):
            v["spec_label_en"] = spec_map[szh]
        uzh = v.get("quantity_unit_zh")
        if uzh and uzh.strip() and unit_map.get(uzh):
            v["quantity_unit_en"] = unit_map[uzh]

    return True


def apply_i18n_zh_overlay(
    i18n_zh_dir: Path | None,
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    rules: list[dict[str, Any]],
) -> bool:
    """可选加载 work/staging/i18n_zh/ 中文补齐覆盖层（补全有 *_en 无 *_zh 的警示与 DDI 中文）。"""
    if i18n_zh_dir is None or not i18n_zh_dir.is_dir():
        return False

    moiety_path = i18n_zh_dir / "moiety_warnings_zh.json"
    moiety_map: dict[str, dict[str, Any]] = json.loads(moiety_path.read_text(encoding="utf-8")) if moiety_path.is_file() else {}

    banner_path = i18n_zh_dir / "formulation_risk_banners_zh.json"
    banner_map: dict[str, str] = json.loads(banner_path.read_text(encoding="utf-8")) if banner_path.is_file() else {}

    rule_path = i18n_zh_dir / "interaction_rules_zh.json"
    rule_map: dict[str, dict[str, Any]] = json.loads(rule_path.read_text(encoding="utf-8")) if rule_path.is_file() else {}

    if not (moiety_map or banner_map or rule_map):
        return False

    for m in moieties:
        zh_entry = moiety_map.get(m["moiety_id"])
        if zh_entry:
            for field in (
                "pregnancy_lactation_warning_zh",
                "hepatic_renal_warning_zh",
                "contraindication_summary_zh",
            ):
                if zh_entry.get(field):
                    m[field] = zh_entry[field]

    for f in formulations:
        fid = f["formulation_id"]
        if banner_map.get(fid):
            f["risk_banner_zh"] = banner_map[fid]

    for r in rules:
        zh_entry = rule_map.get(r["rule_id"])
        if zh_entry:
            if zh_entry.get("summary_zh"):
                r["summary_zh"] = zh_entry["summary_zh"]
            if zh_entry.get("detail_zh"):
                r["detail_zh"] = zh_entry["detail_zh"]

    return True


def validate_bilingual_columns(conn: sqlite3.Connection, require_bilingual_zh: bool = False) -> None:
    """双语硬校验：*_zh -> *_en 非空、*_en 0 汉字、dosage_form 禁纯英文；当加载 i18n_zh 时额外启用 *_en -> *_zh 反向非空校验。"""
    import re

    cjk_re = re.compile(r"[\u4e00-\u9fff]")
    ascii_only_re = re.compile(r"^[A-Za-z0-9 /\-]+$")
    checks = [
        ("active_moiety", "moiety_id", "pregnancy_lactation_warning_zh", "pregnancy_lactation_warning_en"),
        ("active_moiety", "moiety_id", "hepatic_renal_warning_zh", "hepatic_renal_warning_en"),
        ("active_moiety", "moiety_id", "contraindication_summary_zh", "contraindication_summary_en"),
        ("clinical_formulation", "formulation_id", "risk_banner_zh", "risk_banner_en"),
        ("drug_interaction_rule", "rule_id", "summary_zh", "summary_en"),
        ("drug_interaction_rule", "rule_id", "detail_zh", "detail_en"),
        ("manufactured_product_variant", "variant_id", "brand_name_zh", "brand_name_en"),
        ("manufactured_product_variant", "variant_id", "manufacturer_zh", "manufacturer_en"),
        ("manufactured_product_variant", "variant_id", "spec_label_zh", "spec_label_en"),
        ("manufactured_product_variant", "variant_id", "quantity_unit_zh", "quantity_unit_en"),
    ]
    errors: list[str] = []
    for table, id_col, zh_col, en_col in checks:
        rows = conn.execute(f"SELECT {id_col}, {zh_col}, {en_col} FROM {table}").fetchall()
        for row_id, zh_val, en_val in rows:
            has_zh = zh_val is not None and bool(str(zh_val).strip())
            has_en = en_val is not None and bool(str(en_val).strip())
            if has_zh and not has_en:
                errors.append(f"{table}.{en_col} missing for {row_id}")
            if require_bilingual_zh and has_en and not has_zh:
                errors.append(f"{table}.{zh_col} missing for {row_id}")
            if has_en and cjk_re.search(str(en_val)):
                errors.append(f"{table}.{en_col} contains CJK for {row_id}: {en_val!r}")

    for fid, dosage_form in conn.execute("SELECT formulation_id, dosage_form FROM clinical_formulation").fetchall():
        df = str(dosage_form or "").strip()
        if df and ascii_only_re.match(df):
            errors.append(f"clinical_formulation.dosage_form unlocalized English for {fid}: {df!r}")

    if errors:
        raise RuntimeError(f"双语列强校验失败（共 {len(errors)} 处）: {errors[:10]}")


def build_core_pharma_db(
    db_path: Path,
    issued_at: str,
    built_at_epoch_millis: int,
    moieties: list[dict[str, Any]],
    metabolites: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    variants: list[dict[str, Any]],
    rules: list[dict[str, Any]],
    extra_aliases: list[tuple[str, str, str, str]],
    pack_id: str = "core-pharma",
    require_bilingual_en: bool = False,
    require_bilingual_zh: bool = False,
) -> tuple[bytes, dict[str, int]]:
    ddl = CORE_SCHEMA_PATH.read_text(encoding="utf-8")
    conn = sqlite3.connect(str(db_path))
    try:
        conn.executescript(ddl)

        # 写入 L1 active_moiety
        normalized_moieties = [
            {
                **m,
                "pregnancy_lactation_warning_en": m.get("pregnancy_lactation_warning_en"),
                "hepatic_renal_warning_en": m.get("hepatic_renal_warning_en"),
                "contraindication_summary_en": m.get("contraindication_summary_en"),
            }
            for m in moieties
        ]
        conn.executemany(
            """
            INSERT INTO active_moiety (
                moiety_id, canonical_name_zh, canonical_name_en, inn_name, atc_code,
                pharma_class_codes_json, receptor_profile_json, cyp450_profile_json,
                reference_half_life_hours, default_washout_hours,
                pregnancy_lactation_warning_zh, hepatic_renal_warning_zh, contraindication_summary_zh,
                pregnancy_lactation_warning_en, hepatic_renal_warning_en, contraindication_summary_en
            ) VALUES (
                :moiety_id, :canonical_name_zh, :canonical_name_en, :inn_name, :atc_code,
                :pharma_class_codes_json, :receptor_profile_json, :cyp450_profile_json,
                :reference_half_life_hours, :default_washout_hours,
                :pregnancy_lactation_warning_zh, :hepatic_renal_warning_zh, :contraindication_summary_zh,
                :pregnancy_lactation_warning_en, :hepatic_renal_warning_en, :contraindication_summary_en
            )
            """,
            normalized_moieties,
        )

        # 写入 L1 子表 active_metabolite
        conn.executemany(
            """
            INSERT INTO active_metabolite (
                metabolite_id, parent_moiety_id, name_zh, name_en, pathway_enzyme,
                formation_fraction, half_life_hours, tmax_hours, exposure_ratio,
                potency_weight, pharmacological_role
            ) VALUES (
                :metabolite_id, :parent_moiety_id, :name_zh, :name_en, :pathway_enzyme,
                :formation_fraction, :half_life_hours, :tmax_hours, :exposure_ratio,
                :potency_weight, :pharmacological_role
            )
            """,
            metabolites,
        )

        # 写入 L2 clinical_formulation 与 formulation_component
        comp_rows = []
        for f in formulations:
            f_row = {**f, "risk_banner_en": f.get("risk_banner_en")}
            conn.execute(
                """
                INSERT INTO clinical_formulation (
                    formulation_id, generic_name_zh, generic_name_en, dosage_form,
                    release_mechanism, route, is_compound,
                    compartment_count, half_life_hours, tmax_hours,
                    ka_hours_inv, ke_hours_inv, kcp_hours_inv, kpc_hours_inv, k13_hours_inv, k31_hours_inv,
                    clearance_l_per_h, vd_central_l, lag_time_hours, release_duration_hours,
                    bioavailability_fraction, food_effect, pk_role,
                    max_single_dose_mg, max_daily_dose_mg, min_interval_hours, risk_banner_zh, risk_banner_en
                ) VALUES (
                    :formulation_id, :generic_name_zh, :generic_name_en, :dosage_form,
                    :release_mechanism, :route, :is_compound,
                    :compartment_count, :half_life_hours, :tmax_hours,
                    :ka_hours_inv, :ke_hours_inv, :kcp_hours_inv, :kpc_hours_inv, :k13_hours_inv, :k31_hours_inv,
                    :clearance_l_per_h, :vd_central_l, :lag_time_hours, :release_duration_hours,
                    :bioavailability_fraction, :food_effect, :pk_role,
                    :max_single_dose_mg, :max_daily_dose_mg, :min_interval_hours, :risk_banner_zh, :risk_banner_en
                )
                """,
                f_row,
            )
            for moiety_id, val, unit, mg_eq, order in f["components"]:
                comp_rows.append((f["formulation_id"], moiety_id, val, unit, mg_eq, order))

        conn.executemany(
            """
            INSERT INTO formulation_component
                (formulation_id, moiety_id, strength_value, strength_unit, strength_mg_equivalent, sort_order)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            comp_rows,
        )

        # 写入 L3 manufactured_product_variant 与 package_code_mapping
        code_rows_dedup: dict[tuple[str, str], tuple[str, str, str, float]] = {}
        for v in variants:
            conn.execute(
                """
                INSERT INTO manufactured_product_variant (
                    variant_id, formulation_id, brand_name_zh, manufacturer_zh, origin_type,
                    approval_number, approval_number_normalized, insurance_code_prefix,
                    spec_label_zh, quantity_unit_zh, units_per_pack, strength_per_unit, strength_unit,
                    brand_name_en, manufacturer_en, spec_label_en, quantity_unit_en
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    v["variant_id"],
                    v["formulation_id"],
                    v.get("brand_name_zh"),
                    v.get("manufacturer_zh"),
                    v["origin_type"],
                    v.get("approval_number"),
                    normalize_approval_number(v.get("approval_number") or v.get("approval_number_normalized")),
                    v.get("insurance_code_prefix"),
                    v["spec_label_zh"],
                    v["quantity_unit_zh"],
                    v.get("units_per_pack"),
                    v.get("strength_per_unit"),
                    v.get("strength_unit"),
                    v.get("brand_name_en"),
                    v.get("manufacturer_en"),
                    v.get("spec_label_en"),
                    v.get("quantity_unit_en"),
                ),
            )
            for code_type, code_val, qty in v.get("codes") or []:
                code_rows_dedup.setdefault((code_type, code_val), (code_type, code_val, v["variant_id"], qty))

        code_rows = list(code_rows_dedup.values())
        conn.executemany(
            """
            INSERT INTO package_code_mapping (code_type, code_prefix_or_gtin, variant_id, pack_quantity)
            VALUES (?, ?, ?, ?)
            """,
            code_rows,
        )

        # 写入 L4 drug_interaction_rule
        normalized_rules = [
            {
                **r,
                "subject_route": r.get("subject_route"),
                "summary_en": r.get("summary_en"),
                "detail_en": r.get("detail_en"),
            }
            for r in rules
        ]
        conn.executemany(
            """
            INSERT INTO drug_interaction_rule (
                rule_id, subject_type, subject_id, object_type, object_id,
                mechanism_type, enzyme_code, half_life_multiplier, active_metabolite_multiplier,
                is_prodrug_blocked, severity_level, summary_zh, detail_zh, summary_en, detail_en, source_ref, subject_route
            ) VALUES (
                :rule_id, :subject_type, :subject_id, :object_type, :object_id,
                :mechanism_type, :enzyme_code, :half_life_multiplier, :active_metabolite_multiplier,
                :is_prodrug_blocked, :severity_level, :summary_zh, :detail_zh, :summary_en, :detail_en, :source_ref, :subject_route
            )
            """,
            normalized_rules,
        )

        alias_count = build_legacy_aliases(conn, moieties, formulations, variants, extra_aliases)

        meta_rows = [
            ("pack_id", pack_id),
            ("pack_schema_version", str(PACK_SCHEMA_VERSION)),
            ("data_version", str(DATA_VERSION)),
            ("min_app_version", "73"),
            ("max_app_version", ""),
            ("built_at_epoch_millis", str(built_at_epoch_millis)),
            ("issued_at", issued_at),
            ("data_policy", "authoritative_pk_null_on_missing"),
        ]
        conn.executemany("INSERT INTO pack_meta (meta_key, meta_value) VALUES (?, ?)", meta_rows)

        if require_bilingual_en:
            validate_bilingual_columns(conn, require_bilingual_zh=require_bilingual_zh)

        finalize_readonly_sqlite(conn, PACK_SCHEMA_VERSION)
        counts = {
            "active_moiety": len(moieties),
            "active_metabolite": len(metabolites),
            "clinical_formulation": len(formulations),
            "formulation_component": len(comp_rows),
            "manufactured_product_variant": len(variants),
            "package_code_mapping": len(code_rows),
            "drug_interaction_rule": len(rules),
            "legacy_name_alias": alias_count,
        }
    finally:
        conn.close()

    return db_path.read_bytes(), counts


def build_shanghai_region_db(
    db_path: Path,
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    formulation_to_variant: dict[str, str],
    snapshot_date: str,
    built_at_epoch_millis: int,
) -> tuple[bytes, dict[str, int]]:
    ddl = REGION_SCHEMA_PATH.read_text(encoding="utf-8")
    conn = sqlite3.connect(str(db_path))
    try:
        conn.executescript(ddl)

        conn.executemany(
            """
            INSERT INTO pharmacy_poi (
                pharmacy_id, city_code, name, address, district,
                lat, lng, coord_crs, is_med_insurance, is_24h, phone, open_hours, snapshot_date
            ) VALUES (?, 'cn-shanghai', ?, ?, ?, ?, ?, 'WGS84', ?, ?, ?, ?, ?)
            """,
            [
                (pid, name, addr, dist, lat, lng, ins, h24, phone, hours, snapshot_date)
                for (pid, dist, name, addr, lat, lng, ins, h24, phone, hours) in SHANGHAI_DEMO_PHARMACIES
            ],
        )

        # 过滤出合规零售药房在售制剂池：
        # 严禁写入未精修桥接物质 (frm:sub_*)、一/二类精麻管制药品及非零售注射储库剂型
        classes_by_moiety = {
            m["moiety_id"]: set(json.loads(m["pharma_class_codes_json"]))
            for m in moieties
        }
        controlled_classes = {"OPIOID", "BENZODIAZEPINE", "Z_DRUG", "CNS_STIMULANT"}
        disallowed_routes = {"INTRAMUSCULAR", "INTRAVENOUS", "SUBCUTANEOUS", "PARENTERAL"}
        valid_formulation_ids = {f["formulation_id"] for f in formulations}
        retail_formulation_ids = sorted(
            f["formulation_id"]
            for f in formulations
            if not f["formulation_id"].startswith("frm:sub_")
            and f.get("release_mechanism") != "DEPOT"
            and f.get("route") not in disallowed_routes
            and not any(
                classes_by_moiety.get(comp[0], set()) & controlled_classes
                for comp in f["components"]
            )
        )
        if len(retail_formulation_ids) < 8:
            raise RuntimeError(f"合规零售制剂池数量不足: {len(retail_formulation_ids)}")
        retail_set = set(retail_formulation_ids)

        snapshot_rows = []
        otc_set = {
            "frm:acetaminophen:tablet:ir:500mg",
            "frm:compound_cold_apap_dxm:tablet:ir:325_15mg",
            "frm:ibuprofen:tablet:ir:200mg",
            "frm:ibuprofen:capsule:er:300mg",
            "frm:loratadine:tablet:ir:10mg",
            "frm:cetirizine:tablet:ir:10mg",
        }
        for idx, (pid, *_rest) in enumerate(SHANGHAI_DEMO_PHARMACIES):
            picked = [
                retail_formulation_ids[(idx * 3 + offset) % len(retail_formulation_ids)]
                for offset in range(4)
            ]
            # 18 号精神卫生专科示范药房仅配置非管制精神科处方药（禁止精麻一/二类）
            if pid == "sh_demo_18":
                picked = [
                    "frm:sertraline:tablet:ir:50mg",
                    "frm:fluoxetine:capsule:ir:20mg",
                    "frm:escitalopram:tablet:ir:10mg",
                    "frm:atomoxetine:capsule:ir:25mg",
                ]
            for fid in dict.fromkeys(picked):
                if fid not in valid_formulation_ids:
                    raise RuntimeError(f"跨包校验失败：未知 formulation_id={fid}")
                if fid not in retail_set:
                    raise RuntimeError(f"合规校验失败：非零售/管制制剂 {fid} 不得写入上海示范药房快照")
                vid = formulation_to_variant.get(fid)
                status = "IN_STOCK" if fid in otc_set else "PRESCRIPTION_ONLY"
                snapshot_rows.append((pid, fid, vid, None, status, snapshot_date))

        conn.executemany(
            """
            INSERT INTO pharmacy_product_snapshot
                (pharmacy_id, formulation_id, variant_id, ref_price_cents, stock_status, snapshot_date)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            snapshot_rows,
        )

        meta_rows = [
            ("pack_id", "region-cn-shanghai"),
            ("city_code", "cn-shanghai"),
            ("city_name_zh", "上海市"),
            ("coord_crs", "WGS84"),
            ("pack_schema_version", str(PACK_SCHEMA_VERSION)),
            ("data_version", str(DATA_VERSION)),
            ("min_app_version", "73"),
            ("built_at_epoch_millis", str(built_at_epoch_millis)),
            ("snapshot_date", snapshot_date),
            ("is_demo_sample", "true"),
        ]
        conn.executemany("INSERT INTO pack_meta (meta_key, meta_value) VALUES (?, ?)", meta_rows)


        finalize_readonly_sqlite(conn, PACK_SCHEMA_VERSION)
        counts = {
            "pharmacy_poi": len(SHANGHAI_DEMO_PHARMACIES),
            "pharmacy_product_snapshot": len(snapshot_rows),
        }
    finally:
        conn.close()

    return db_path.read_bytes(), counts


def load_external_ed25519_private_key(raw_bytes: bytes) -> Ed25519PrivateKey:
    if len(raw_bytes) == 32:
        return Ed25519PrivateKey.from_private_bytes(raw_bytes)
    stripped = raw_bytes.strip()
    if stripped.startswith(b"-----BEGIN"):
        loaded = load_pem_private_key(stripped, password=None)
        if not isinstance(loaded, Ed25519PrivateKey):
            raise ValueError("外部 PEM 私钥不是 Ed25519 类型")
        return loaded
    text = stripped.decode("ascii")
    try:
        decoded_b64 = base64.b64decode(text, validate=True)
        if len(decoded_b64) == 32:
            return Ed25519PrivateKey.from_private_bytes(decoded_b64)
    except Exception:
        pass
    try:
        decoded_hex = bytes.fromhex(text)
        if len(decoded_hex) == 32:
            return Ed25519PrivateKey.from_private_bytes(decoded_hex)
    except Exception:
        pass
    raise ValueError("无法解析外部 Ed25519 私钥（需为 32B 原始字节 / Base64 / Hex 或 PKCS8 PEM）")


def resolve_demo_private_key(args: argparse.Namespace) -> Ed25519PrivateKey:
    seed_text = args.demo_seed or os.environ.get(DEMO_KEY_SEED_ENV, "")
    if seed_text.strip():
        digest = hashlib.sha256(f"{args.key_id}:{seed_text.strip()}".encode("utf-8")).digest()
        return Ed25519PrivateKey.from_private_bytes(digest)
    print(
        "[WARN] 未设置 --demo-seed 或 PHARMA_DEMO_KEY_SEED，正在生成一次性随机临时 Ed25519 Demo 密钥",
        file=sys.stderr,
    )
    return Ed25519PrivateKey.generate()


def resolve_signing_key(args: argparse.Namespace) -> Ed25519PrivateKey:
    if args.private_key_file:
        return load_external_ed25519_private_key(Path(args.private_key_file).read_bytes())
    if args.private_key_env:
        val = os.environ.get(args.private_key_env, "")
        if not val.strip():
            raise RuntimeError(f"环境变量 {args.private_key_env} 未设置或为空")
        return load_external_ed25519_private_key(val.encode("utf-8"))
    if args.allow_demo_keys:
        if args.key_id not in DEMO_DEFAULT_KEY_IDS:
            raise RuntimeError(f"未知 Demo key_id={args.key_id}，可选：{list(DEMO_DEFAULT_KEY_IDS)}")
        print(
            "[WARN] 正在使用外部注入或随机生成的本地 Demo 测试 Ed25519 私钥签名（严禁用于生产发版）",
            file=sys.stderr,
        )
        return resolve_demo_private_key(args)
    raise RuntimeError(
        "拒绝静默使用测试密钥签名：请通过 --private-key-env / --private-key-file 提供外部生产私钥，"
        "或仅在本地测试时显式传入 --allow-demo-keys。"
    )


def sign_manifest(payload: dict, key_id: str, priv: Ed25519PrivateKey) -> dict:
    payload_utf8 = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), sort_keys=False)
    sig = priv.sign(payload_utf8.encode("utf-8"))
    return {
        "schema_version": 1,
        "key_id": key_id,
        "payload_utf8": payload_utf8,
        "signature_base64": base64.b64encode(sig).decode("ascii"),
    }


def print_public_keys(args: argparse.Namespace) -> None:
    if args.private_key_file or args.private_key_env or args.allow_demo_keys:
        priv = resolve_signing_key(args)
        pub = priv.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
        print(f"Ed25519 public key (32B raw Base64) for key_id={args.key_id}:")
        print(f"  {args.key_id}: {base64.b64encode(pub).decode('ascii')}")
        return
    print(
        "未提供私钥或 --allow-demo-keys；源码中已移除硬编码测试私钥种子。"
        f"请配合 --private-key-env / --private-key-file 或 --allow-demo-keys --demo-seed / {DEMO_KEY_SEED_ENV} 使用。",
        file=sys.stderr,
    )


def resolve_build_timestamps(args: argparse.Namespace) -> tuple[str, str, str, int]:
    now = datetime.now(timezone.utc).replace(microsecond=0)
    if args.reproducible_demo:
        if not args.allow_demo_keys:
            raise RuntimeError("--reproducible-demo 必须显式配合 --allow-demo-keys 使用")
        if not args.issued_at or not args.expires_at or not args.snapshot_date or args.built_at_epoch_millis is None:
            raise RuntimeError(
                "--reproducible-demo 必须显式传入 --issued-at、--expires-at、--snapshot-date 与 --built-at-epoch-millis"
            )
    issued_at = args.issued_at or now.isoformat().replace("+00:00", "Z")
    expires_at = args.expires_at or (now + timedelta(days=365)).isoformat().replace("+00:00", "Z")
    snapshot_date = args.snapshot_date or now.strftime("%Y-%m-%d")
    built_at_ms = (
        args.built_at_epoch_millis
        if args.built_at_epoch_millis is not None
        else int(now.timestamp() * 1000)
    )
    # 校验 ISO-8601 格式合法且 expires_at >= issued_at
    issued_dt = datetime.fromisoformat(issued_at.replace("Z", "+00:00"))
    expires_dt = datetime.fromisoformat(expires_at.replace("Z", "+00:00"))
    if expires_dt < issued_dt:
        raise ValueError(f"expires_at ({expires_at}) 不得早于 issued_at ({issued_at})")
    return issued_at, expires_at, snapshot_date, built_at_ms


def main() -> None:
    parser = argparse.ArgumentParser(description="构建并签名 v2 只读临床药理与上海样例药房分片包")
    parser.add_argument("--key-id", default=None)
    parser.add_argument("--private-key-env", default=None, help="外部 Ed25519 私钥所在环境变量名（32B Base64/Hex/PEM）")
    parser.add_argument("--private-key-file", default=None, help="外部 Ed25519 私钥文件路径（32B raw/Base64/Hex/PEM）")
    parser.add_argument("--allow-demo-keys", action="store_true", help="显式允许使用本地 Demo 测试密钥签名")
    parser.add_argument("--demo-seed", default=None, help=f"可选 Demo 测试密钥派生种子（亦可设环境变量 {DEMO_KEY_SEED_ENV}）")
    parser.add_argument("--reproducible-demo", action="store_true", help="使用显式传入的基准时间戳产出字节可复现 Demo 包")
    parser.add_argument("--issued-at", default=None, help="清单签发时间 ISO-8601 UTC")
    parser.add_argument("--expires-at", default=None, help="清单过期时间 ISO-8601 UTC")
    parser.add_argument("--snapshot-date", default=None, help="药房快照日期 YYYY-MM-DD")
    parser.add_argument("--built-at-epoch-millis", type=int, default=None, help="构建时间戳（毫秒）")
    parser.add_argument("--out-dir", default=str(OUT_DIR), help="产物输出目录")
    parser.add_argument(
        "--asset-encoding",
        choices=["raw", "gzip"],
        default="raw",
        help="内置资产打包编码（raw 直接输出 .db，避免 AGP 自动解压剥离 .gz 后缀；gzip 输出 .db.gz）",
    )
    parser.add_argument("--include-demo-region", action="store_true", help="是否同时构建并签入上海测试样例药房包（默认仅构建核心药理库）")
    parser.add_argument("--staging-dir", default=str(STAGING_DIR_DEFAULT), help="Staging 数据目录（存在时自动融合）")
    parser.add_argument("--no-staging", action="store_true", help="禁用 Staging 融合，仅构建内置种子目录")
    parser.add_argument("--strict-release-gate", action="store_true", help="强制使用全量发版 golden_check 门禁（即使仅有 auto_* 自动化分片）")
    parser.add_argument("--allow-partial-staging", action="store_true", help="允许不满足 golden_check 最低行数门禁的局部 Staging 调试构建")
    parser.add_argument("--build-tcm-extension-out", default=None, help="可选：构建并签名中成药扩展包（pharma-ext-tcm-common）及 SAF 导入 zip 的输出目录")
    parser.add_argument("--print-keys", action="store_true")
    args = parser.parse_args()

    if args.key_id is None:
        args.key_id = DEMO_DEFAULT_KEY_IDS[0] if args.allow_demo_keys else "prod-ed25519-primary-v1"

    if args.print_keys:
        print_public_keys(args)
        return

    priv_key = resolve_signing_key(args)
    issued_at, expires_at, snapshot_date, built_at_ms = resolve_build_timestamps(args)

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    staging_path = None if args.no_staging else Path(args.staging_dir)
    moieties, metabolites, formulations, variants, rules, extra_aliases, staging_bundle = collect_combined_clinical_catalog(
        staging_dir=staging_path
    )
    i18n_en_dir = (staging_path / "i18n_en") if staging_path is not None else None
    has_i18n_en = apply_i18n_en_overlay(i18n_en_dir, moieties, formulations, variants, rules)
    i18n_zh_dir = (staging_path / "i18n_zh") if staging_path is not None else None
    has_i18n_zh = apply_i18n_zh_overlay(i18n_zh_dir, moieties, formulations, rules)
    formulation_to_variant = {v["formulation_id"]: v["variant_id"] for v in variants}

    sh_raw: bytes | None = None
    sh_counts: dict[str, int] | None = None
    tcm_raw: bytes | None = None
    tcm_counts: dict[str, int] | None = None
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        core_raw, core_counts = build_core_pharma_db(
            tmp_dir / "core-pharma-v2.db",
            issued_at=issued_at,
            built_at_epoch_millis=built_at_ms,
            moieties=moieties,
            metabolites=metabolites,
            formulations=formulations,
            variants=variants,
            rules=rules,
            extra_aliases=extra_aliases,
            pack_id="core-pharma",
            require_bilingual_en=has_i18n_en,
            require_bilingual_zh=has_i18n_zh,
        )
        if args.build_tcm_extension_out and staging_bundle is not None:
            tcm_moieties = staging_bundle["tcm_moieties"]
            tcm_formulations = staging_bundle["tcm_formulations"]
            tcm_variants = staging_bundle["tcm_variants"]
            tcm_aliases = staging_bundle["tcm_aliases"]
            validate_clinical_catalog(tcm_moieties, [], tcm_formulations, [], variants=tcm_variants, strict_2cmt_beta=False)
            tcm_raw, tcm_counts = build_core_pharma_db(
                tmp_dir / "pharma-ext-tcm-common-v2.db",
                issued_at=issued_at,
                built_at_epoch_millis=built_at_ms,
                moieties=tcm_moieties,
                metabolites=[],
                formulations=tcm_formulations,
                variants=tcm_variants,
                rules=[],
                extra_aliases=tcm_aliases,
                pack_id="pharma-ext-tcm-common",
            )
        if args.include_demo_region:
            sh_raw, sh_counts = build_shanghai_region_db(
                tmp_dir / "region-cn-shanghai-v2.db",
                moieties=moieties,
                formulations=formulations,
                formulation_to_variant=formulation_to_variant,
                snapshot_date=snapshot_date,
                built_at_epoch_millis=built_at_ms,
            )

    core_gz: bytes | None = None
    if args.asset_encoding == "raw":
        core_artifact_bytes = core_raw
        core_artifact_name = "core-pharma-v2.db"
    else:
        core_gz = deterministic_gzip(core_raw, "core-pharma-v2.db")
        core_artifact_bytes = core_gz
        core_artifact_name = "core-pharma-v2.db.gz"
    (out_dir / core_artifact_name).write_bytes(core_artifact_bytes)

    staging_meta = (staging_bundle or {}).get("staging_meta") or {}
    use_full_release_gate = bool(args.strict_release_gate) or bool(staging_meta.get("has_curated_staging"))
    if staging_bundle is not None and use_full_release_gate:
        min_rows = {
            "active_moiety": 430,
            "active_metabolite": 50,
            "clinical_formulation": 480,
            "drug_interaction_rule": 200,
            "legacy_name_alias": 3500,
        }
    elif staging_bundle is not None:
        # 纯自动化流水线（仅含 auto_* 分片、尚未叠加人工全量精修基线）门禁：确保高于内置 Seed+Extended 且零退化
        min_rows = {
            "active_moiety": 78,
            "active_metabolite": 18,
            "clinical_formulation": 105,
            "drug_interaction_rule": 20,
            "legacy_name_alias": 952,
        }
    else:
        min_rows = {
            "active_moiety": 70,
            "active_metabolite": 15,
            "clinical_formulation": 85,
            "drug_interaction_rule": 18,
            "legacy_name_alias": 300,
        }

    packs: list[dict[str, Any]] = [
        {
            "pack_id": "core-pharma",
            "pack_type": "CORE_PHARMA",
            "city_code": None,
            "data_version": DATA_VERSION,
            "requires": {},
            "artifacts": [
                {
                    "encoding": args.asset_encoding,
                    "url": f"asset://pharma_packs/{core_artifact_name}",
                    "sha256": sha256_bytes(core_artifact_bytes),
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
    ]

    # 构建期自校验：确保生成的 core-pharma-v2.db 满足 manifest.json 声明的 golden_check 门禁
    core_gc = packs[0]["golden_check"]
    gc_failures: list[str] = []
    for tbl, min_cnt in core_gc["min_table_rows"].items():
        actual_cnt = core_counts.get(tbl, 0)
        if actual_cnt < min_cnt:
            gc_failures.append(f"{tbl}={actual_cnt} < {min_cnt}")
    built_fids = {f["formulation_id"] for f in formulations}
    missing_probes = [pid for pid in core_gc["required_probe_ids"] if pid not in built_fids]
    if missing_probes:
        gc_failures.append(f"missing_probes={missing_probes}")
    if gc_failures:
        msg = f"core-pharma golden_check 未通过: {'; '.join(gc_failures)}"
        if args.allow_partial_staging:
            print(f"[WARN] {msg}（已指定 --allow-partial-staging，继续输出调试包）")
        else:
            raise RuntimeError(f"{msg}（如为局部样本调试请显式传入 --allow-partial-staging）")

    sh_gz: bytes | None = None
    if args.include_demo_region and sh_raw is not None:
        sh_gz = deterministic_gzip(sh_raw, "region-cn-shanghai-v2.db")
        (out_dir / "region-cn-shanghai-v2.db.gz").write_bytes(sh_gz)
        packs.append(
            {
                "pack_id": "region-cn-shanghai",
                "pack_type": "REGION_PHARMACY",
                "city_code": "cn-shanghai",
                "data_version": DATA_VERSION,
                "requires": {"core-pharma": f">={DATA_VERSION}"},
                "artifacts": [
                    {
                        "encoding": "gzip",
                        "url": "asset://pharma_packs/region-cn-shanghai-v2.db.gz",
                        "sha256": sha256_bytes(sh_gz),
                        "size": len(sh_gz),
                        "uncompressed_size": len(sh_raw),
                    }
                ],
                "patches": [],
                "golden_check": {
                    "min_table_rows": {
                        "pharmacy_poi": 20,
                        "pharmacy_product_snapshot": 60,
                    },
                    "required_probe_ids": [
                        "sh_demo_01",
                        "sh_demo_10",
                        "sh_demo_18",
                        "sh_demo_20",
                    ],
                },
            }
        )

    payload = {
        "manifest_version": 1,
        "issued_at": issued_at,
        "expires_at": expires_at,
        "pack_schema_version": PACK_SCHEMA_VERSION,
        "min_app_version": 73,
        "max_app_version": None,
        "revoked_versions": {},
        "packs": packs,
    }

    envelope = sign_manifest(payload, args.key_id, priv_key)
    manifest_text = json.dumps(envelope, ensure_ascii=False, indent=2) + "\n"
    (out_dir / "manifest.json").write_bytes(manifest_text.encode("utf-8"))

    print("Built v2 read-only packs successfully:")
    print(
        f"  {core_artifact_name} ({args.asset_encoding}): {len(core_artifact_bytes)} B "
        f"(raw {len(core_raw)} B) counts={core_counts}"
    )
    if sh_gz is not None and sh_raw is not None:
        print(f"  region-cn-shanghai-v2.db.gz: {len(sh_gz)} B (raw {len(sh_raw)} B) counts={sh_counts}")
    if args.build_tcm_extension_out and tcm_raw is not None and tcm_counts is not None:
        import zipfile

        tcm_dir = Path(args.build_tcm_extension_out)
        tcm_dir.mkdir(parents=True, exist_ok=True)
        tcm_db_name = "pharma-ext-tcm-common-v2.db"
        (tcm_dir / tcm_db_name).write_bytes(tcm_raw)
        tcm_payload = {
            "manifest_version": 1,
            "issued_at": issued_at,
            "expires_at": expires_at,
            "pack_schema_version": PACK_SCHEMA_VERSION,
            "min_app_version": 73,
            "max_app_version": None,
            "revoked_versions": {},
            "packs": [
                {
                    "pack_id": "pharma-ext-tcm-common",
                    "pack_type": "PHARMA_EXTENSION",
                    "city_code": None,
                    "data_version": DATA_VERSION,
                    "requires": {"core-pharma": f">={DATA_VERSION}"},
                    "artifacts": [
                        {
                            "encoding": "raw",
                            "url": tcm_db_name,
                            "sha256": sha256_bytes(tcm_raw),
                            "size": len(tcm_raw),
                            "uncompressed_size": len(tcm_raw),
                        }
                    ],
                    "patches": [],
                    "golden_check": {
                        "min_table_rows": {
                            "active_moiety": 10,
                            "clinical_formulation": 25,
                            "manufactured_product_variant": 90,
                            "package_code_mapping": 150,
                            "legacy_name_alias": 100,
                        },
                        "required_probe_ids": [
                            "frm:tcm_xiaoke:pill:ir:0_25mg",
                            "frm:tcm_ganmaoling_999:granule:ir:10g",
                            "frm:tcm_vc_yinqiao:tablet:ir:49_5_105_1_05mg",
                            "frm:tcm_zhenju_jiangya:tablet:ir:0_03_5_20mg",
                        ],
                    },
                }
            ],
        }
        tcm_env = sign_manifest(tcm_payload, args.key_id, priv_key)
        tcm_manifest_text = json.dumps(tcm_env, ensure_ascii=False, indent=2) + "\n"
        (tcm_dir / "manifest.json").write_bytes(tcm_manifest_text.encode("utf-8"))
        zip_path = tcm_dir / "pharma-ext-tcm-common-v2.zip"
        with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
            zf.writestr("manifest.json", tcm_manifest_text.encode("utf-8"))
            zf.writestr(tcm_db_name, tcm_raw)
        print(f"  {tcm_db_name}: {len(tcm_raw)} B counts={tcm_counts}")
        print(f"  {zip_path} signed with key_id={args.key_id}")
    print(f"  manifest.json signed with key_id={args.key_id}")


if __name__ == "__main__":
    main()

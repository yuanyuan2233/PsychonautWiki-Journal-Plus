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

REPO_ROOT = Path(__file__).resolve().parents[2]
CORE_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "core-pharma-schema-v2.sql"
REGION_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "region-pharmacy-schema-v2.sql"
SUBSTANCES_JSON_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "Substances.json"
ZH_DICT_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "substances_zh_dict.json"
OUT_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "pharma_packs"

PACK_SCHEMA_VERSION = 2
DATA_VERSION = 2
DEFAULT_DEMO_ISSUED_AT = "2026-12-02T00:00:00Z"
DEFAULT_DEMO_EXPIRES_AT = "2027-12-02T00:00:00Z"
DEFAULT_DEMO_SNAPSHOT_DATE = "2026-12-02"
DEFAULT_DEMO_BUILT_AT_EPOCH_MILLIS = 1796169600000

# 仅限本地 Demo/单测使用的确定性 Ed25519 测试密钥对（严禁用于真实生产环境，须显式传 --allow-demo-keys）
DEMO_TEST_KEYS: dict[str, bytes] = {
    "demo-ed25519-primary-v1": hashlib.sha256(b"journal-v2-demo-primary-key-seed").digest(),
    "demo-ed25519-backup-v1": hashlib.sha256(b"journal-v2-demo-backup-key-seed").digest(),
}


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
    if "'" in s:
        return False
    # 过滤纯小写拉丁拼音缩写（如 jjja / 2aj-jjjw）
    has_zh = any("\u4e00" <= ch <= "\u9fff" for ch in s)
    if not has_zh and s.islower() and len(s) <= 8 and " " not in s and not any(ch.isdigit() for ch in s):
        return False
    return True


def _slugify_id(raw: str) -> str:
    import re
    slug = re.sub(r"[^a-z0-9]+", "_", raw.lower()).strip("_")
    return slug or "unknown"


def collect_combined_clinical_catalog() -> tuple[
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[tuple[str, str, str, str]],
]:
    """
    合并：1) 核心种子表 + 2) 临床高频扩展精修表 + 3) Substances.json 存量带权威 PK 的非 RC 药物桥接。
    保证主键归一化零重复、严禁伪造房室微常数（缺失显式置 None）。
    """
    moieties_by_id: dict[str, dict[str, Any]] = {}
    name_norm_to_mid: dict[str, str] = {}

    def register_moiety(m: dict[str, Any]) -> None:
        mid = m["moiety_id"]
        if mid in moieties_by_id:
            return
        moieties_by_id[mid] = m
        for cand in (m.get("canonical_name_zh"), m.get("canonical_name_en"), m.get("inn_name")):
            if cand:
                name_norm_to_mid[normalize_alias(cand)] = mid

    for m in [*ACTIVE_MOIETIES, *EXTENDED_MOIETIES]:
        register_moiety(m)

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

    # 3) 从 Substances.json 自动桥接具备实测 halfLifeHours 且非纯 research-chemical 的存量临床/常用物质
    if SUBSTANCES_JSON_PATH.is_file():
        substances_data = json.loads(SUBSTANCES_JSON_PATH.read_text(encoding="utf-8"))
        zh_dict: dict[str, Any] = {}
        if ZH_DICT_PATH.is_file():
            zh_dict = json.loads(ZH_DICT_PATH.read_text(encoding="utf-8"))

        for sub in substances_data.get("substances", []):
            pk = sub.get("pharmacokinetics")
            if not isinstance(pk, dict):
                continue
            hl = pk.get("halfLifeHours")
            if not isinstance(hl, (int, float)) or hl <= 0:
                continue
            cats = [str(c).lower() for c in (sub.get("categories") or [])]
            if "research-chemical" in cats:
                continue

            en_name = str(sub.get("name") or "").strip()
            if not en_name:
                continue

            zh_name = None
            zh_entry = zh_dict.get(en_name)
            if isinstance(zh_entry, dict):
                for k in ("zh_name", "name_zh", "display_name"):
                    val = zh_entry.get(k)
                    if isinstance(val, str) and val.strip():
                        zh_name = val.strip()
                        break
            elif isinstance(zh_entry, str) and zh_entry.strip():
                zh_name = zh_entry.strip()

            if not zh_name:
                for cn in sub.get("commonNames") or []:
                    if isinstance(cn, str) and any("\u4e00" <= ch <= "\u9fff" for ch in cn) and _is_clean_alias(cn):
                        zh_name = cn.strip()
                        break
            if not zh_name:
                continue

            # 若已被精修表覆盖，跳过建重复主键
            if normalize_alias(en_name) in name_norm_to_mid or normalize_alias(zh_name) in name_norm_to_mid:
                continue

            slug = _slugify_id(en_name)
            mid = f"ing:sub_{slug}"
            if mid in moieties_by_id:
                continue

            washout = pk.get("washoutHours")
            washout_val = float(washout) if isinstance(washout, (int, float)) and washout > 0 else round(float(hl) * 5.0, 1)
            tmax = pk.get("tMaxHours")
            tmax_val = float(tmax) if isinstance(tmax, (int, float)) and tmax > 0 else None

            raw_pk_role = str(pk.get("pkRole") or "STANDARD").upper()
            mapped_pk_role = raw_pk_role if raw_pk_role in {
                "STANDARD", "PRODRUG", "EXTENDED_RELEASE", "DEPOT_FLIP_FLOP", "IRREVERSIBLE_INHIBITOR", "ZERO_ORDER"
            } else "STANDARD"

            class_codes = [c.upper().replace("-", "_") for c in cats if c] or ["OTHER"]
            receptors = []
            for rt in pk.get("receptorTargets") or []:
                if isinstance(rt, dict) and rt.get("target"):
                    receptors.append(str(rt["target"]).strip())

            register_moiety({
                "moiety_id": mid,
                "canonical_name_zh": zh_name,
                "canonical_name_en": en_name,
                "inn_name": en_name,
                "atc_code": None,
                "pharma_class_codes_json": json.dumps(class_codes, ensure_ascii=False, separators=(",", ":")),
                "receptor_profile_json": json.dumps(receptors[:8], ensure_ascii=False, separators=(",", ":")),
                "cyp450_profile_json": "{}",
                "reference_half_life_hours": float(hl),
                "default_washout_hours": washout_val,
                "pregnancy_lactation_warning_zh": None,
                "hepatic_renal_warning_zh": None,
                "contraindication_summary_zh": str(pk.get("mechanismSummary") or "").strip() or None,
            })

            fid = f"frm:sub_{slug}:oral:ir"
            formulations_by_id[fid] = {
                "formulation_id": fid,
                "generic_name_zh": zh_name,
                "generic_name_en": en_name,
                "dosage_form": "常规口服制剂",
                "release_mechanism": "IR",
                "route": "ORAL",
                "is_compound": 0,
                "compartment_count": 1,
                "half_life_hours": float(hl),
                "tmax_hours": tmax_val,
                "ka_hours_inv": None,
                "ke_hours_inv": None,
                "kcp_hours_inv": None,
                "kpc_hours_inv": None,
                "k13_hours_inv": None,
                "k31_hours_inv": None,
                "clearance_l_per_h": None,
                "vd_central_l": None,
                "lag_time_hours": 0.0,
                "release_duration_hours": 0.0,
                "bioavailability_fraction": None,
                "food_effect": "UNKNOWN",
                "pk_role": mapped_pk_role,
                "max_single_dose_mg": None,
                "max_daily_dose_mg": None,
                "min_interval_hours": None,
                "risk_banner_zh": None,
                "components": [(mid, None, None, None, 0)],
            }

            brand_str = pk.get("brandName")
            if isinstance(brand_str, str):
                for b in brand_str.replace("，", ",").split(","):
                    b_clean = b.strip()
                    if _is_clean_alias(b_clean):
                        loc = "zh" if any("\u4e00" <= ch <= "\u9fff" for ch in b_clean) else "en"
                        extra_aliases.append((b_clean, "MOIETY", mid, loc))

    return (
        list(moieties_by_id.values()),
        list(metabolites_by_id.values()),
        list(formulations_by_id.values()),
        list(rules_by_id.values()),
        extra_aliases,
    )


def build_legacy_aliases(
    conn: sqlite3.Connection,
    moieties: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    extra_aliases: list[tuple[str, str, str, str]],
) -> int:
    """
    为 L1/L2/L3 注册中英文、INN、商品名规范别名，并基于 Substances.json 自动桥接匹配的存量物质名。
    """
    alias_rows: dict[tuple[str, str, str], tuple[str, str]] = {}

    def add(raw: str | None, target_type: str, target_id: str, locale: str) -> None:
        if not raw or not raw.strip():
            return
        norm = normalize_alias(raw)
        if not norm:
            return
        key = (norm, target_type, target_id)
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

    for v in PRODUCT_VARIANTS:
        vid = v["variant_id"]
        add(v["brand_name_zh"], "VARIANT", vid, "zh")
        add(v["approval_number"], "VARIANT", vid, "zh")

    for alias_text, target_type, target_id, locale in extra_aliases:
        add(alias_text, target_type, target_id, locale)

    # 读取存量 Substances.json + substances_zh_dict.json，将命中的老物质名与干净别名桥接到对应 L1 moiety
    if SUBSTANCES_JSON_PATH.is_file():
        substances_data = json.loads(SUBSTANCES_JSON_PATH.read_text(encoding="utf-8"))
        zh_dict: dict[str, Any] = {}
        if ZH_DICT_PATH.is_file():
            zh_dict = json.loads(ZH_DICT_PATH.read_text(encoding="utf-8"))

        for sub in substances_data.get("substances", []):
            name = sub.get("name", "")
            common_names = [c for c in (sub.get("commonNames") or []) if isinstance(c, str) and _is_clean_alias(c)]
            candidates = [name, *common_names]
            zh_entry = zh_dict.get(name)
            if isinstance(zh_entry, dict):
                for k in ("zh_name", "name_zh", "display_name"):
                    if isinstance(zh_entry.get(k), str):
                        candidates.append(zh_entry[k])
            elif isinstance(zh_entry, str):
                candidates.append(zh_entry)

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

    conn.executemany(
        """
        INSERT OR IGNORE INTO legacy_name_alias
            (alias_normalized, target_type, target_id, display_alias, locale)
        VALUES (?, ?, ?, ?, ?)
        """,
        [(k[0], k[1], k[2], v[0], v[1]) for k, v in sorted(alias_rows.items())],
    )
    return len(alias_rows)


def build_core_pharma_db(
    db_path: Path,
    issued_at: str,
    built_at_epoch_millis: int,
    moieties: list[dict[str, Any]],
    metabolites: list[dict[str, Any]],
    formulations: list[dict[str, Any]],
    rules: list[dict[str, Any]],
    extra_aliases: list[tuple[str, str, str, str]],
) -> tuple[bytes, dict[str, int]]:
    ddl = CORE_SCHEMA_PATH.read_text(encoding="utf-8")
    conn = sqlite3.connect(str(db_path))
    try:
        conn.executescript(ddl)

        # 写入 L1 active_moiety
        conn.executemany(
            """
            INSERT INTO active_moiety (
                moiety_id, canonical_name_zh, canonical_name_en, inn_name, atc_code,
                pharma_class_codes_json, receptor_profile_json, cyp450_profile_json,
                reference_half_life_hours, default_washout_hours,
                pregnancy_lactation_warning_zh, hepatic_renal_warning_zh, contraindication_summary_zh
            ) VALUES (
                :moiety_id, :canonical_name_zh, :canonical_name_en, :inn_name, :atc_code,
                :pharma_class_codes_json, :receptor_profile_json, :cyp450_profile_json,
                :reference_half_life_hours, :default_washout_hours,
                :pregnancy_lactation_warning_zh, :hepatic_renal_warning_zh, :contraindication_summary_zh
            )
            """,
            moieties,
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
            conn.execute(
                """
                INSERT INTO clinical_formulation (
                    formulation_id, generic_name_zh, generic_name_en, dosage_form,
                    release_mechanism, route, is_compound,
                    compartment_count, half_life_hours, tmax_hours,
                    ka_hours_inv, ke_hours_inv, kcp_hours_inv, kpc_hours_inv, k13_hours_inv, k31_hours_inv,
                    clearance_l_per_h, vd_central_l, lag_time_hours, release_duration_hours,
                    bioavailability_fraction, food_effect, pk_role,
                    max_single_dose_mg, max_daily_dose_mg, min_interval_hours, risk_banner_zh
                ) VALUES (
                    :formulation_id, :generic_name_zh, :generic_name_en, :dosage_form,
                    :release_mechanism, :route, :is_compound,
                    :compartment_count, :half_life_hours, :tmax_hours,
                    :ka_hours_inv, :ke_hours_inv, :kcp_hours_inv, :kpc_hours_inv, :k13_hours_inv, :k31_hours_inv,
                    :clearance_l_per_h, :vd_central_l, :lag_time_hours, :release_duration_hours,
                    :bioavailability_fraction, :food_effect, :pk_role,
                    :max_single_dose_mg, :max_daily_dose_mg, :min_interval_hours, :risk_banner_zh
                )
                """,
                f,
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
        code_rows = []
        for v in PRODUCT_VARIANTS:
            conn.execute(
                """
                INSERT INTO manufactured_product_variant (
                    variant_id, formulation_id, brand_name_zh, manufacturer_zh, origin_type,
                    approval_number, approval_number_normalized, insurance_code_prefix,
                    spec_label_zh, quantity_unit_zh, units_per_pack, strength_per_unit, strength_unit
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    v["variant_id"],
                    v["formulation_id"],
                    v["brand_name_zh"],
                    v["manufacturer_zh"],
                    v["origin_type"],
                    v["approval_number"],
                    normalize_approval_number(v["approval_number"]),
                    v["insurance_code_prefix"],
                    v["spec_label_zh"],
                    v["quantity_unit_zh"],
                    v["units_per_pack"],
                    v["strength_per_unit"],
                    v["strength_unit"],
                ),
            )
            for code_type, code_val, qty in v["codes"]:
                code_rows.append((code_type, code_val, v["variant_id"], qty))

        conn.executemany(
            """
            INSERT INTO package_code_mapping (code_type, code_prefix_or_gtin, variant_id, pack_quantity)
            VALUES (?, ?, ?, ?)
            """,
            code_rows,
        )

        # 写入 L4 drug_interaction_rule
        conn.executemany(
            """
            INSERT INTO drug_interaction_rule (
                rule_id, subject_type, subject_id, object_type, object_id,
                mechanism_type, enzyme_code, half_life_multiplier, active_metabolite_multiplier,
                is_prodrug_blocked, severity_level, summary_zh, detail_zh, source_ref
            ) VALUES (
                :rule_id, :subject_type, :subject_id, :object_type, :object_id,
                :mechanism_type, :enzyme_code, :half_life_multiplier, :active_metabolite_multiplier,
                :is_prodrug_blocked, :severity_level, :summary_zh, :detail_zh, :source_ref
            )
            """,
            rules,
        )

        alias_count = build_legacy_aliases(conn, moieties, formulations, extra_aliases)

        meta_rows = [
            ("pack_id", "core-pharma"),
            ("pack_schema_version", str(PACK_SCHEMA_VERSION)),
            ("data_version", str(DATA_VERSION)),
            ("min_app_version", "73"),
            ("max_app_version", ""),
            ("built_at_epoch_millis", str(built_at_epoch_millis)),
            ("issued_at", issued_at),
            ("data_policy", "authoritative_pk_null_on_missing"),
        ]
        conn.executemany("INSERT INTO pack_meta (meta_key, meta_value) VALUES (?, ?)", meta_rows)

        finalize_readonly_sqlite(conn, PACK_SCHEMA_VERSION)
        counts = {
            "active_moiety": len(moieties),
            "active_metabolite": len(metabolites),
            "clinical_formulation": len(formulations),
            "formulation_component": len(comp_rows),
            "manufactured_product_variant": len(PRODUCT_VARIANTS),
            "package_code_mapping": len(code_rows),
            "drug_interaction_rule": len(rules),
            "legacy_name_alias": alias_count,
        }
    finally:
        conn.close()

    return db_path.read_bytes(), counts


def build_shanghai_region_db(
    db_path: Path,
    valid_formulation_ids: set[str],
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

        # 为每家测试药房分配 4 个确定性在售品种快照（覆盖常规药、慢病药与专科精麻提示）
        formulation_ids_sorted = sorted(valid_formulation_ids)
        snapshot_rows = []
        controlled_set = {
            "frm:midazolam:tablet:ir:15mg",
            "frm:diazepam:tablet:ir:5mg",
            "frm:alprazolam:tablet:ir:0.4mg",
            "frm:zolpidem:tablet:ir:10mg",
            "frm:methylphenidate:tablet:cr:18mg",
            "frm:acetaminophen_codeine:tablet:ir:500_30mg",
        }
        otc_set = {
            "frm:acetaminophen:tablet:ir:500mg",
            "frm:compound_cold_apap_dxm:tablet:ir:325_15mg",
            "frm:ibuprofen:tablet:ir:200mg",
            "frm:ibuprofen:capsule:er:300mg",
        }
        for idx, (pid, *_rest) in enumerate(SHANGHAI_DEMO_PHARMACIES):
            picked = [
                formulation_ids_sorted[(idx * 3 + offset) % len(formulation_ids_sorted)]
                for offset in range(4)
            ]
            # 确保第 18 号专科医院样例药房包含咪达唑仑、舍曲林、氟西汀与哌甲酯
            if pid == "sh_demo_18":
                picked = [
                    "frm:midazolam:tablet:ir:15mg",
                    "frm:sertraline:tablet:ir:50mg",
                    "frm:fluoxetine:capsule:ir:20mg",
                    "frm:methylphenidate:tablet:cr:18mg",
                ]
            for fid in dict.fromkeys(picked):
                if fid not in valid_formulation_ids:
                    raise RuntimeError(f"跨包校验失败：未知 formulation_id={fid}")
                vid = formulation_to_variant.get(fid)
                if fid in controlled_set:
                    status = "CONTROLLED"
                elif fid in otc_set:
                    status = "IN_STOCK"
                else:
                    status = "PRESCRIPTION_ONLY"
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


def resolve_signing_key(args: argparse.Namespace) -> Ed25519PrivateKey:
    if args.private_key_file:
        return load_external_ed25519_private_key(Path(args.private_key_file).read_bytes())
    if args.private_key_env:
        val = os.environ.get(args.private_key_env, "")
        if not val.strip():
            raise RuntimeError(f"环境变量 {args.private_key_env} 未设置或为空")
        return load_external_ed25519_private_key(val.encode("utf-8"))
    if args.allow_demo_keys:
        if args.key_id not in DEMO_TEST_KEYS:
            raise RuntimeError(f"未知 Demo key_id={args.key_id}，可选：{sorted(DEMO_TEST_KEYS.keys())}")
        print(
            "[WARN] 正在使用本地 Demo 测试 Ed25519 私钥签名（仅限开发与单元测试，严禁用于生产发版）",
            file=sys.stderr,
        )
        return Ed25519PrivateKey.from_private_bytes(DEMO_TEST_KEYS[args.key_id])
    raise RuntimeError(
        "拒绝静默使用内置 Demo 密钥签名：请通过 --private-key-env / --private-key-file 提供外部生产私钥，"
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


def print_public_keys() -> None:
    print("Built-in DEMO Ed25519 public keys (32B raw Base64):")
    for kid, seed in DEMO_TEST_KEYS.items():
        pub = Ed25519PrivateKey.from_private_bytes(seed).public_key().public_bytes(
            Encoding.Raw, PublicFormat.Raw
        )
        print(f"  {kid}: {base64.b64encode(pub).decode('ascii')}")


def resolve_build_timestamps(args: argparse.Namespace) -> tuple[str, str, str, int]:
    if args.reproducible_demo:
        issued_at = args.issued_at or DEFAULT_DEMO_ISSUED_AT
        expires_at = args.expires_at or DEFAULT_DEMO_EXPIRES_AT
        snapshot_date = args.snapshot_date or DEFAULT_DEMO_SNAPSHOT_DATE
        built_at_ms = (
            args.built_at_epoch_millis
            if args.built_at_epoch_millis is not None
            else DEFAULT_DEMO_BUILT_AT_EPOCH_MILLIS
        )
    else:
        now = datetime.now(timezone.utc).replace(microsecond=0)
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
    parser.add_argument("--key-id", default="demo-ed25519-primary-v1")
    parser.add_argument("--private-key-env", default=None, help="外部 Ed25519 私钥所在环境变量名（32B Base64/Hex/PEM）")
    parser.add_argument("--private-key-file", default=None, help="外部 Ed25519 私钥文件路径（32B raw/Base64/Hex/PEM）")
    parser.add_argument("--allow-demo-keys", action="store_true", help="显式允许使用内置本地 Demo 测试密钥签名")
    parser.add_argument("--reproducible-demo", action="store_true", help="使用固定基准时间戳以产出字节可复现 Demo 包")
    parser.add_argument("--issued-at", default=None, help="清单签发时间 ISO-8601 UTC")
    parser.add_argument("--expires-at", default=None, help="清单过期时间 ISO-8601 UTC")
    parser.add_argument("--snapshot-date", default=None, help="药房快照日期 YYYY-MM-DD")
    parser.add_argument("--built-at-epoch-millis", type=int, default=None, help="构建时间戳（毫秒）")
    parser.add_argument("--out-dir", default=str(OUT_DIR), help="产物输出目录")
    parser.add_argument("--print-keys", action="store_true")
    args = parser.parse_args()

    if args.print_keys:
        print_public_keys()

    priv_key = resolve_signing_key(args)
    issued_at, expires_at, snapshot_date, built_at_ms = resolve_build_timestamps(args)

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    moieties, metabolites, formulations, rules, extra_aliases = collect_combined_clinical_catalog()
    valid_formulation_ids = {f["formulation_id"] for f in formulations}
    formulation_to_variant = {v["formulation_id"]: v["variant_id"] for v in PRODUCT_VARIANTS}

    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        core_raw, core_counts = build_core_pharma_db(
            tmp_dir / "core-pharma-v2.db",
            issued_at=issued_at,
            built_at_epoch_millis=built_at_ms,
            moieties=moieties,
            metabolites=metabolites,
            formulations=formulations,
            rules=rules,
            extra_aliases=extra_aliases,
        )
        sh_raw, sh_counts = build_shanghai_region_db(
            tmp_dir / "region-cn-shanghai-v2.db",
            valid_formulation_ids=valid_formulation_ids,
            formulation_to_variant=formulation_to_variant,
            snapshot_date=snapshot_date,
            built_at_epoch_millis=built_at_ms,
        )

    core_gz = deterministic_gzip(core_raw, "core-pharma-v2.db")
    sh_gz = deterministic_gzip(sh_raw, "region-cn-shanghai-v2.db")

    (out_dir / "core-pharma-v2.db.gz").write_bytes(core_gz)
    (out_dir / "region-cn-shanghai-v2.db.gz").write_bytes(sh_gz)

    payload = {
        "manifest_version": 1,
        "issued_at": issued_at,
        "expires_at": expires_at,
        "pack_schema_version": PACK_SCHEMA_VERSION,
        "min_app_version": 73,
        "max_app_version": None,
        "revoked_versions": {},
        "packs": [
            {
                "pack_id": "core-pharma",
                "pack_type": "CORE_PHARMA",
                "city_code": None,
                "data_version": DATA_VERSION,
                "requires": {},
                "artifacts": [
                    {
                        "encoding": "gzip",
                        "url": "asset://pharma_packs/core-pharma-v2.db.gz",
                        "sha256": sha256_bytes(core_gz),
                        "size": len(core_gz),
                        "uncompressed_size": len(core_raw),
                    }
                ],
                "patches": [],
                "golden_check": {
                    # 核心药理库以 L1/L2/L4 为必需资产；L3 manufactured_product_variant 为可选兼容表，不再设强行数门禁
                    "min_table_rows": {
                        "active_moiety": 20,
                        "active_metabolite": 8,
                        "clinical_formulation": 20,
                        "drug_interaction_rule": 8,
                    },
                    "required_probe_ids": [
                        "frm:acetaminophen:tablet:ir:500mg",
                        "frm:acetaminophen_codeine:tablet:ir:500_30mg",
                        "frm:ibuprofen:capsule:er:300mg",
                        "frm:aspirin:tablet:ec:100mg",
                        "frm:midazolam:tablet:ir:15mg",
                        "frm:paliperidone_palmitate:injection:depot:100mg",
                    ],
                },
            },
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
            },
        ],
    }

    envelope = sign_manifest(payload, args.key_id, priv_key)
    manifest_text = json.dumps(envelope, ensure_ascii=False, indent=2) + "\n"
    (out_dir / "manifest.json").write_bytes(manifest_text.encode("utf-8"))

    print("Built v2 read-only packs successfully:")
    print(f"  core-pharma-v2.db.gz: {len(core_gz)} B (raw {len(core_raw)} B) counts={core_counts}")
    print(f"  region-cn-shanghai-v2.db.gz: {len(sh_gz)} B (raw {len(sh_raw)} B) counts={sh_counts}")
    print(f"  manifest.json signed with key_id={args.key_id}")


if __name__ == "__main__":
    main()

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
import sqlite3
import tempfile
from pathlib import Path

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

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

REPO_ROOT = Path(__file__).resolve().parents[2]
CORE_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "core-pharma-schema-v2.sql"
REGION_SCHEMA_PATH = REPO_ROOT / "docs" / "contracts" / "region-pharmacy-schema-v2.sql"
SUBSTANCES_JSON_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "Substances.json"
ZH_DICT_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "substances_zh_dict.json"
OUT_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "pharma_packs"

PACK_SCHEMA_VERSION = 2
DATA_VERSION = 1
ISSUED_AT = "2026-12-02T00:00:00Z"
EXPIRES_AT = "2027-12-02T00:00:00Z"
SNAPSHOT_DATE = "2026-12-02"
BUILT_AT_EPOCH_MILLIS = 1796169600000

# 仅限本地 Demo/单测使用的确定性 Ed25519 测试密钥对（严禁用于真实生产环境）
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
    fk_errors = conn.execute("PRAGMA foreign_key_check").fetchall()
    if fk_errors:
        raise RuntimeError(f"外键校验失败: {fk_errors}")
    conn.execute(f"PRAGMA user_version = {expected_user_version}")
    conn.execute("PRAGMA journal_mode = DELETE")
    conn.commit()
    conn.execute("VACUUM")
    integrity = conn.execute("PRAGMA integrity_check").fetchone()
    if not integrity or integrity[0].lower() != "ok":
        raise RuntimeError(f"完整性校验失败: {integrity}")
    jm = conn.execute("PRAGMA journal_mode").fetchone()
    if not jm or jm[0].lower() != "delete":
        raise RuntimeError(f"journal_mode 必须为 delete，当前为: {jm}")
    uv = conn.execute("PRAGMA user_version").fetchone()
    if not uv or int(uv[0]) != expected_user_version:
        raise RuntimeError(f"user_version 必须为 {expected_user_version}，当前为: {uv}")


def build_legacy_aliases(conn: sqlite3.Connection) -> int:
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
    for m in ACTIVE_MOIETIES:
        mid = m["moiety_id"]
        add(m["canonical_name_zh"], "MOIETY", mid, "zh")
        add(m["canonical_name_en"], "MOIETY", mid, "en")
        add(m["inn_name"], "MOIETY", mid, "en")
        for candidate in (m["canonical_name_en"], m["inn_name"], m["canonical_name_zh"]):
            if candidate:
                en_to_moiety[normalize_alias(candidate)] = mid

    for f in CLINICAL_FORMULATIONS:
        fid = f["formulation_id"]
        add(f["generic_name_zh"], "FORMULATION", fid, "zh")
        add(f["generic_name_en"], "FORMULATION", fid, "en")

    for v in PRODUCT_VARIANTS:
        vid = v["variant_id"]
        add(v["brand_name_zh"], "VARIANT", vid, "zh")
        add(v["approval_number"], "VARIANT", vid, "zh")

    # 读取存量 Substances.json + substances_zh_dict.json，将命中的老物质名与常见别名桥接到对应 L1 moiety
    if SUBSTANCES_JSON_PATH.is_file():
        substances_data = json.loads(SUBSTANCES_JSON_PATH.read_text(encoding="utf-8"))
        zh_dict: dict[str, Any] = {}
        if ZH_DICT_PATH.is_file():
            zh_dict = json.loads(ZH_DICT_PATH.read_text(encoding="utf-8"))

        for sub in substances_data.get("substances", []):
            name = sub.get("name", "")
            common_names = sub.get("commonNames") or []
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


def build_core_pharma_db(db_path: Path) -> tuple[bytes, dict[str, int]]:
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
            ACTIVE_MOIETIES,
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
            ACTIVE_METABOLITES,
        )

        # 写入 L2 clinical_formulation 与 formulation_component
        comp_rows = []
        for f in CLINICAL_FORMULATIONS:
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
            INTERACTION_RULES,
        )

        alias_count = build_legacy_aliases(conn)

        meta_rows = [
            ("pack_id", "core-pharma"),
            ("pack_schema_version", str(PACK_SCHEMA_VERSION)),
            ("data_version", str(DATA_VERSION)),
            ("min_app_version", "73"),
            ("max_app_version", ""),
            ("built_at_epoch_millis", str(BUILT_AT_EPOCH_MILLIS)),
            ("issued_at", ISSUED_AT),
            ("data_policy", "authoritative_pk_null_on_missing"),
        ]
        conn.executemany("INSERT INTO pack_meta (meta_key, meta_value) VALUES (?, ?)", meta_rows)

        finalize_readonly_sqlite(conn, PACK_SCHEMA_VERSION)
        counts = {
            "active_moiety": len(ACTIVE_MOIETIES),
            "active_metabolite": len(ACTIVE_METABOLITES),
            "clinical_formulation": len(CLINICAL_FORMULATIONS),
            "formulation_component": len(comp_rows),
            "manufactured_product_variant": len(PRODUCT_VARIANTS),
            "package_code_mapping": len(code_rows),
            "drug_interaction_rule": len(INTERACTION_RULES),
            "legacy_name_alias": alias_count,
        }
    finally:
        conn.close()

    return db_path.read_bytes(), counts


def build_shanghai_region_db(
    db_path: Path,
    valid_formulation_ids: set[str],
    formulation_to_variant: dict[str, str],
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
                (pid, name, addr, dist, lat, lng, ins, h24, phone, hours, SNAPSHOT_DATE)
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
                snapshot_rows.append((pid, fid, vid, None, status, SNAPSHOT_DATE))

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
            ("built_at_epoch_millis", str(BUILT_AT_EPOCH_MILLIS)),
            ("snapshot_date", SNAPSHOT_DATE),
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


def sign_manifest(payload: dict, key_id: str) -> dict:
    seed = DEMO_TEST_KEYS[key_id]
    priv = Ed25519PrivateKey.from_private_bytes(seed)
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


def main() -> None:
    parser = argparse.ArgumentParser(description="构建并签名 v2 只读临床药理与上海样例药房分片包")
    parser.add_argument("--key-id", default="demo-ed25519-primary-v1", choices=sorted(DEMO_TEST_KEYS.keys()))
    parser.add_argument("--print-keys", action="store_true")
    args = parser.parse_args()

    if args.print_keys:
        print_public_keys()

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    valid_formulation_ids = {f["formulation_id"] for f in CLINICAL_FORMULATIONS}
    formulation_to_variant = {v["formulation_id"]: v["variant_id"] for v in PRODUCT_VARIANTS}

    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        core_raw, core_counts = build_core_pharma_db(tmp_dir / "core-pharma-v2.db")
        sh_raw, sh_counts = build_shanghai_region_db(
            tmp_dir / "region-cn-shanghai-v2.db",
            valid_formulation_ids=valid_formulation_ids,
            formulation_to_variant=formulation_to_variant,
        )

    core_gz = deterministic_gzip(core_raw, "core-pharma-v2.db")
    sh_gz = deterministic_gzip(sh_raw, "region-cn-shanghai-v2.db")

    (OUT_DIR / "core-pharma-v2.db.gz").write_bytes(core_gz)
    (OUT_DIR / "region-cn-shanghai-v2.db.gz").write_bytes(sh_gz)

    payload = {
        "manifest_version": 1,
        "issued_at": ISSUED_AT,
        "expires_at": EXPIRES_AT,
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
                    "min_table_rows": {
                        "active_moiety": 20,
                        "active_metabolite": 8,
                        "clinical_formulation": 20,
                        "manufactured_product_variant": 20,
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

    envelope = sign_manifest(payload, args.key_id)
    manifest_text = json.dumps(envelope, ensure_ascii=False, indent=2) + "\n"
    (OUT_DIR / "manifest.json").write_bytes(manifest_text.encode("utf-8"))

    print("Built v2 read-only packs successfully:")
    print(f"  core-pharma-v2.db.gz: {len(core_gz)} B (raw {len(core_raw)} B) counts={core_counts}")
    print(f"  region-cn-shanghai-v2.db.gz: {len(sh_gz)} B (raw {len(sh_raw)} B) counts={sh_counts}")
    print(f"  manifest.json signed with key_id={args.key_id}")


if __name__ == "__main__":
    main()
